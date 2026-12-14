/* SPDX-License-Identifier: GPL-3.0-or-later
 * Exercise the production split-ring code on simulated guest RAM.
 * No VM, network access, guest images, or USB devices are needed.
 */
#include "devices/ih_vsock.c"
#include <assert.h>
#include <stdio.h>

static _Alignas(16) uint8_t ram[512 * 1024];
static bool irq;
static unsigned txcount;
static size_t rxlen;

void* rvvm_get_dma_ptr(rvvm_machine_t* m, rvvm_addr_t addr, size_t len)
{
    (void)m;
    assert(len && addr <= UINT64_MAX - len);
    return addr + len <= sizeof(ram) ? ram + addr : NULL;
}

void rvvm_irq_set(rvvm_irq_dev_t* d, rvvm_irq_t pin, bool level)
{
    (void)d;
    (void)pin;
    irq = level;
}
void* rvvm_region_data(rvvm_reg_dev_t* d) { return d; }
void rvvm_thread_join(rvvm_thread_t* t) { (void)t; abort(); }
void rvvm_irq_dealloc(rvvm_irq_dev_t* d, rvvm_irq_t pin) { (void)d; (void)pin; abort(); }

void ih_tx(struct ih_stream* s, const uint8_t* pkt, size_t len)
{
    (void)s;
    assert(len == MAX_PACKET);
    for (unsigned i = 0; i < len; ++i) assert(pkt[i] == (uint8_t)i);
    ++txcount;
}

size_t ih_rx(struct ih_stream* s, uint8_t* pkt, size_t len)
{
    (void)s;
    memset(pkt, 42, len);
    return rxlen;
}

static void descriptor(uint8_t* d, uint64_t addr, uint32_t len, uint16_t flags, uint16_t next)
{
    write_uint64_le(d, addr);
    write_uint32_le(d + 8, len);
    write_uint16_le(d + 12, flags);
    write_uint16_le(d + 14, next);
}

static uint32_t reg_read(struct vsock* v, size_t offset)
{
    uint32_t data;
    vsock_read((rvvm_reg_dev_t*)v, &data, 4, offset);
    return read_uint32_le(&data);
}

static void reg_write(struct vsock* v, size_t offset, uint32_t value)
{
    uint32_t data;
    write_uint32_le(&data, value);
    vsock_write((rvvm_reg_dev_t*)v, &data, 4, offset);
}

static void negotiate(struct vsock* v)
{
    assert(reg_read(v, 0) == 0x74726976 && reg_read(v, 4) == 2);
    assert(reg_read(v, 8) == 19 && reg_read(v, 0x100) == 3 && reg_read(v, 0x104) == 0);
    reg_write(v, 0x30, NQUEUE);
    assert(reg_read(v, 0x34) == 0);
    assert(reg_read(v, 0x10) == 0);
    reg_write(v, 0x14, 1);
    assert(reg_read(v, 0x10) == 1);
    reg_write(v, 0x70, 3);
    reg_write(v, 0x70, 11);
    assert(!(reg_read(v, 0x70) & FEATURES_OK));
    reg_write(v, 0x24, 1);
    reg_write(v, 0x20, 1);
    reg_write(v, 0x70, 11);
    assert(reg_read(v, 0x70) == 11);
}

static void queues(struct vsock* v)
{
    for (unsigned i = 0; i < NQUEUE; ++i) {
        struct queue* q = &v->queues[i];
        reg_write(v, 0x30, i);
        assert(reg_read(v, 0x34) == QMAX);
        reg_write(v, 0x38, QMAX - 1);
        assert(!setup_queue(v, q));
        reg_write(v, 0x38, QMAX);
        for (unsigned j = 0; j < NRING; ++j)
            reg_write(v, 0x80 + 16 * j, (i * NRING + j) * 4096);
        uint64_t used = q->ring[USED].addr;
        q->ring[USED].addr = UINT64_MAX - 3;
        assert(!setup_queue(v, q));
        q->ring[USED].addr = q->ring[DESC].addr;
        assert(!setup_queue(v, q));
        q->ring[USED].addr = used + 1;
        assert(!setup_queue(v, q));
        if (i) {
            q->ring[USED].addr = v->queues[0].ring[USED].addr;
            assert(!setup_queue(v, q));
        }
        q->ring[USED].addr = used;
        reg_write(v, 0x44, 1);
        assert(reg_read(v, 0x44) == 1);
        reg_write(v, 0xa0, 0);
        assert(q->ring[USED].addr == used);
    }
    reg_write(v, 0x70, 15);
    assert(active(v));
}

static void transmit(struct vsock* v)
{
    struct queue* q = &v->queues[TX];
    uint8_t *d = q->ring[DESC].ptr, *a = q->ring[AVAIL].ptr, *u = q->ring[USED].ptr;
    bool posted = false;
    write_uint16_le(a + 2, 1);
    descriptor(d, 65536, HDR, NEXT, 1);
    descriptor(d + 16, 65536 + HDR, 65536, 0, 0);
    for (unsigned i = 0; i < MAX_PACKET; ++i) ram[65536 + i] = (uint8_t)i;
    assert(transfer(v, NULL, TX, &posted) == 1);
    assert(txcount == 1 && irq && read_uint16_le(u + 2) == 1 && read_uint32_le(u + 8) == 0);
    assert(transfer(v, NULL, TX, &posted) == 0);
    assert(reg_read(v, 0x60) == IRQ_USED);
    reg_write(v, 0x64, IRQ_USED);
    assert(!irq);

    write_uint16_le(a + 2, 2);
    const struct { uint64_t addr; uint32_t len; uint16_t flags, next; } bad[] = {
        {65536, HDR, NEXT, 0}, {65536, HDR, NEXT, QMAX}, // cycle and out-of-range
        {65536, HDR, 4, 0}, {65536, HDR, WRITE, 0},     // indirect and wrong direction
        {1, HDR, 0, 0}, {UINT64_MAX - 2, HDR, 0, 0}, {sizeof(ram), HDR, 0, 0},
        {65536, MAX_PACKET + 1, 0, 0}, {65536, HDR - 1, 0, 0}, {65536, 0, 0, 0},
    };
    for (size_t i = 0; i < sizeof(bad) / sizeof(bad[0]); ++i) {
        descriptor(d, bad[i].addr, bad[i].len, bad[i].flags, bad[i].next);
        assert(transfer(v, NULL, TX, &posted) < 0 && q->last == 1 && txcount == 1);
    }
    descriptor(d, 65536, MAX_PACKET, 0, 0);
    write_uint16_le(a + 2, QMAX + 2);
    assert(transfer(v, NULL, TX, &posted) < 0);

    // The index wraps at 16 bits. The driver has suppressed callbacks.
    q->last = UINT16_MAX;
    write_uint16_le(a, 1);
    write_uint16_le(a + 2, 0);
    assert(transfer(v, NULL, TX, &posted) == 1);
    assert(txcount == 2 && q->last == 0 && read_uint16_le(u + 2) == 0 && !irq);
}

static void receive(struct vsock* v)
{
    struct queue* q = &v->queues[RX];
    uint8_t *d = q->ring[DESC].ptr, *a = q->ring[AVAIL].ptr, *u = q->ring[USED].ptr;
    bool posted = false;
    write_uint16_le(a + 2, 1);
    descriptor(d, 131200, HDR, WRITE | NEXT, 5);
    descriptor(d + 16 * 5, 136200, 4096, WRITE, 0);
    assert(transfer(v, NULL, RX, &posted) == 0 && posted);
    rxlen = HDR - 1;
    assert(transfer(v, NULL, RX, &posted) < 0);
    rxlen = HDR + 4097;
    assert(transfer(v, NULL, RX, &posted) < 0);
    rxlen = 4012;
    assert(transfer(v, NULL, RX, &posted) == 1 && irq);
    assert(ram[131200] == 42 && ram[131243] == 42 && !ram[131244]);
    assert(ram[136200] == 42 && ram[136200 + 3967] == 42 && !ram[136200 + 3968]);
    assert(read_uint32_le(u + 8) == rxlen);
}

int main(void)
{
    struct vsock v = {0};
    v.wake = eventfd(0, EFD_CLOEXEC | EFD_NONBLOCK);
    assert(v.wake >= 0 && pthread_mutex_init(&v.lock, NULL) == 0);
    negotiate(&v);
    queues(&v);
    transmit(&v);
    receive(&v);
    reg_write(&v, 0x70, 0);
    assert(!irq && v.disconnect && !active(&v) && !reg_read(&v, 0x70));
    for (unsigned i = 0; i < NQUEUE; ++i) assert(!v.queues[i].ready);
    close(v.wake);
    pthread_mutex_destroy(&v.lock);
    puts("PASS virtio MMIO negotiation, DMA bounds, TX/RX chains, index wrap, IRQ, reset");
    return 0;
}
