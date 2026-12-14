/* SPDX-License-Identifier: GPL-3.0-or-later
 * İkiHat virtio-mmio v2 vsock, split rings, one fixed guest CID.
 * Only the worker touches the stream backend. MMIO and DMA publication
 * share a lock so resetting a queue synchronously stops access to its RAM.
 */
#include <util/feature_test.h>
#include "ih_vsock.h"

#if defined(__linux__)
#include "ih_stream.h"

#include <rvvm/rvvm_fdt.h>
#include <rvvm/rvvm_irq.h>
#include <rvvm/rvvm_region.h>
#include <util/atomics.h>
#include <util/mem_ops.h>
#include <util/threading.h>

#include <errno.h>
#include <poll.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include <sys/eventfd.h>
#include <unistd.h>

enum { RX, TX, EVENT, NQUEUE };
enum { DESC, AVAIL, USED, NRING };
enum { QMAX = 256, HDR = 44, MAX_PACKET = 65536 + HDR, BATCH = 16 };
enum { NEXT = 1, WRITE = 2 };
enum { DRIVER_OK = 4, FEATURES_OK = 8, NEEDS_RESET = 64, FAILED = 128 };
enum { IRQ_USED = 1, IRQ_CONFIG = 2 };

struct ring {
    uint64_t addr;
    uint8_t* ptr;
    size_t len;
};

struct queue {
    struct ring ring[NRING];
    uint32_t num;
    uint16_t last;
    bool ready;
};

struct vsock {
    rvvm_machine_t* machine;
    rvvm_irq_dev_t* intc;
    rvvm_irq_t irq;
    uint16_t port;
    int wake;
    pthread_mutex_t lock;
    rvvm_thread_t* worker;
    bool stopping, disconnect;
    uint32_t status, isr, select, dev_sel, drv_sel, features[2];
    struct queue queues[NQUEUE];
    uint8_t packet[MAX_PACKET];
};

static void kick(struct vsock* v)
{
    uint64_t one = 1;
    // EAGAIN means a wakeup is already pending.
    while (write(v->wake, &one, sizeof(one)) < 0 && errno == EINTR) {}
}

static void set_isr(struct vsock* v, uint32_t isr)
{
    if (!!isr != !!v->isr) rvvm_irq_set(v->intc, v->irq, isr != 0);
    v->isr = isr;
}

static void fault(struct vsock* v)
{
    v->status |= NEEDS_RESET;
    v->disconnect = true;
    set_isr(v, v->isr | IRQ_CONFIG);
    kick(v);
}

// RVVM takes a physical address and size. Reject wraparound before
// asking RVVM to resolve these to a contiguous range of guest RAM.
static uint8_t* dma(struct vsock* v, uint64_t addr, size_t len)
{
    if (!len || addr > UINT64_MAX - len) return NULL;
    return rvvm_get_dma_ptr(v->machine, addr, len);
}

static bool overlaps(const struct ring* r, uint64_t addr, size_t len)
{
    return addr < r->addr + r->len && r->addr < addr + len;
}

static bool touches_ring(struct vsock* v, uint64_t addr, size_t len)
{
    for (unsigned i = 0; i < NQUEUE; ++i) {
        if (!v->queues[i].ready) continue;
        for (unsigned j = 0; j < NRING; ++j) {
            if (overlaps(&v->queues[i].ring[j], addr, len)) return true;
        }
    }
    return false;
}

static bool setup_queue(struct vsock* v, struct queue* q)
{
    if (!q->num || q->num > QMAX || (q->num & (q->num - 1))) return false;
    struct ring* r = q->ring;
    if ((r[DESC].addr & 15) || (r[AVAIL].addr & 1) || (r[USED].addr & 3)) return false;
    r[DESC].len = 16 * q->num;
    r[AVAIL].len = 4 + 2 * q->num;
    r[USED].len = 4 + 8 * q->num;
    for (unsigned i = 0; i < NRING; ++i) {
        r[i].ptr = dma(v, r[i].addr, r[i].len);
        if (!r[i].ptr || touches_ring(v, r[i].addr, r[i].len)) return false;
        for (unsigned j = 0; j < i; ++j) {
            if (overlaps(&r[j], r[i].addr, r[i].len)) return false;
        }
    }
    q->last = 0;
    q->ready = true;
    return true;
}

// Gather a single TX or scatter a single RX. Return -1 on malformed input,
// 0 if no progress, 1 on completion. Only use locally captured descriptor
// fields after validation; a guest may change the table at any point.
static int transfer(struct vsock* v, struct ih_stream* stream, unsigned which, bool* posted)
{
    struct queue* q = &v->queues[which];
    uint8_t* avail = q->ring[AVAIL].ptr;
    uint8_t* used = q->ring[USED].ptr;
    uint16_t pending = (uint16_t)(atomic_load_uint16_le(avail + 2) - q->last);
    if (!pending) return 0;
    if (pending > q->num) return -1;
    unsigned slot = q->last & (q->num - 1);
    uint16_t head = atomic_load_uint16_le(avail + 4 + slot * 2);
    uint16_t id = head;
    struct { uint8_t* ptr; size_t len; } seg[QMAX];
    size_t count = 0, total = 0;
    for (;;) {
        if (count >= q->num || id >= q->num) return -1;
        const uint8_t* d = q->ring[DESC].ptr + 16 * id;
        uint64_t addr = atomic_load_uint64_le(d);
        size_t len = atomic_load_uint32_le(d + 8);
        uint16_t flags = atomic_load_uint16_le(d + 12);
        if ((flags & ~NEXT) != (which == RX ? WRITE : 0) || len > MAX_PACKET - total) return -1;
        uint8_t* ptr = dma(v, addr, len);
        if (!ptr || touches_ring(v, addr, len)) return -1;
        seg[count].ptr = ptr;
        seg[count++].len = len;
        total += len;
        if (!(flags & NEXT)) break;
        id = atomic_load_uint16_le(d + 14);
    }
    if (total < HDR) return -1;
    size_t bytes = 0;
    if (which == RX) {
        bytes = ih_rx(stream, v->packet, total);
        if (!bytes) {
            *posted = true;
            return 0;
        }
        if (bytes < HDR || bytes > total) return -1;
    }
    size_t n = which == RX ? bytes : total;
    for (size_t i = 0, pos = 0; pos < n; ++i) {
        size_t len = seg[i].len < n - pos ? seg[i].len : n - pos;
        if (which == RX) memcpy(seg[i].ptr, v->packet + pos, len);
        else memcpy(v->packet + pos, seg[i].ptr, len);
        pos += len;
    }
    if (which == TX) ih_tx(stream, v->packet, total);
    write_uint32_le(used + 4 + slot * 8, head);
    write_uint32_le(used + 8 + slot * 8, (uint32_t)bytes);
    atomic_store_uint16_le(used + 2, ++q->last);
    // Publish used.idx before sampling callback suppression. Otherwise a
    // driver enabling callbacks concurrently could miss the last completion.
    if (!(v->isr & IRQ_USED)) {
        atomic_fence_ex(ATOMIC_SEQ_CST);
        if (!(atomic_load_uint16_le(avail) & 1)) set_isr(v, v->isr | IRQ_USED);
    }
    return 1;
}

static bool active(const struct vsock* v)
{
    return (v->status & (15 | FAILED | NEEDS_RESET)) == 15 &&
           v->queues[RX].ready && v->queues[TX].ready && v->queues[EVENT].ready;
}

static void* vsock_worker(void* arg)
{
    struct vsock* v = arg;
    struct ih_stream* stream = NULL;
    struct pollfd idle = { .fd = v->wake, .events = POLLIN };
    for (;;) {
        bool posted = false, busy = false;
        pthread_mutex_lock(&v->lock);
        if (v->stopping) {
            pthread_mutex_unlock(&v->lock);
            break;
        }
        if (v->disconnect) {
            v->disconnect = false;
            pthread_mutex_unlock(&v->lock);
            if (stream) ih_free(stream);
            stream = NULL;
            continue;
        }
        if (active(v)) {
            if (!stream) stream = ih_create(v->port);
            if (!stream) fault(v);
            for (unsigned i = 0; stream && i < BATCH; ++i) {
                posted = false;
                int tx = transfer(v, stream, TX, &posted);
                int rx = tx < 0 ? -1 : transfer(v, stream, RX, &posted);
                if (rx < 0) {
                    fault(v);
                    break;
                }
                if (!tx && !rx) break;
                busy = i + 1 == BATCH;
            }
            if (busy) {
                struct queue* rx = &v->queues[RX];
                posted = atomic_load_uint16_le(rx->ring[AVAIL].ptr + 2) != rx->last;
            }
        }
        pthread_mutex_unlock(&v->lock);
        if (busy) {
            // Pump loopback sockets even while the transmit queue is full.
            ih_wait(stream, -1, posted);
            continue;
        }
        if (stream) ih_wait(stream, v->wake, posted);
        else while (poll(&idle, 1, -1) < 0 && errno == EINTR) {}
        uint64_t count;
        while (read(v->wake, &count, sizeof(count)) < 0 && errno == EINTR) {}
    }
    if (stream) ih_free(stream);
    return NULL;
}

static void reset_locked(struct vsock* v)
{
    v->status = v->select = v->dev_sel = v->drv_sel = 0;
    v->features[0] = v->features[1] = 0;
    memset(v->queues, 0, sizeof(v->queues));
    set_isr(v, 0);
    v->disconnect = true;
    kick(v);
}

static void vsock_reset(rvvm_reg_dev_t* dev)
{
    struct vsock* v = rvvm_region_data(dev);
    pthread_mutex_lock(&v->lock);
    reset_locked(v);
    pthread_mutex_unlock(&v->lock);
}

static void vsock_read(rvvm_reg_dev_t* dev, void* data, size_t size, size_t off)
{
    struct vsock* v = rvvm_region_data(dev);
    uint32_t val = 0;
    (void)size;
    pthread_mutex_lock(&v->lock);
    switch (off) {
        case 0x000: val = 0x74726976; break; // virt
        case 0x004: val = 2; break;
        case 0x008: val = 19; break; // VIRTIO_ID_VSOCK
        case 0x00c: val = 0x54414849; break; // IHAT
        case 0x010: val = v->dev_sel == 1 ? 1 : 0; break; // VERSION_1 only
        case 0x034: val = v->select < NQUEUE ? QMAX : 0; break;
        case 0x044: val = v->select < NQUEUE && v->queues[v->select].ready; break;
        case 0x060: val = v->isr; break;
        case 0x070: val = v->status; break;
        case 0x100: val = 3; break; // 64-bit little-endian guest CID
        default: break;
    }
    pthread_mutex_unlock(&v->lock);
    write_uint32_le(data, val);
}

static void vsock_write(rvvm_reg_dev_t* dev, const void* data, size_t size, size_t off)
{
    struct vsock* v = rvvm_region_data(dev);
    uint32_t val = read_uint32_le(data);
    (void)size;
    pthread_mutex_lock(&v->lock);
    struct queue* q = v->select < NQUEUE ? &v->queues[v->select] : NULL;
    switch (off) {
        case 0x014: v->dev_sel = val; break;
        case 0x020:
            if (v->drv_sel < 2 && !(v->status & FEATURES_OK)) v->features[v->drv_sel] = val;
            break;
        case 0x024: v->drv_sel = val; break;
        case 0x030: v->select = val; break;
        case 0x038:
            if (q && !q->ready) q->num = val;
            break;
        case 0x044:
            if (!q) break;
            if (val == 1 && !q->ready) {
                if (!setup_queue(v, q)) fault(v);
                kick(v);
            } else if (!val && q->ready) {
                q->ready = false;
                v->disconnect = true;
                kick(v);
            }
            break;
        case 0x050:
            if (val < NQUEUE && v->queues[val].ready) kick(v);
            break;
        case 0x064: set_isr(v, v->isr & ~val); break;
        case 0x070:
            if (!val) {
                reset_locked(v);
                break;
            }
            v->status |= val & (15 | FAILED);
            if (v->features[0] != 0 || v->features[1] != 1)
                v->status &= ~(FEATURES_OK | DRIVER_OK);
            if (v->status & FAILED) v->disconnect = true;
            kick(v);
            break;
        case 0x080: case 0x084:
        case 0x090: case 0x094:
        case 0x0a0: case 0x0a4:
            if (q && !q->ready) {
                struct ring* r = &q->ring[(off - 0x080) >> 4];
                if (off & 4) r->addr = (uint32_t)r->addr | ((uint64_t)val << 32);
                else r->addr = (r->addr & 0xffffffff00000000ULL) | val;
            }
            break;
        default: break;
    }
    pthread_mutex_unlock(&v->lock);
}

static void vsock_cleanup(rvvm_reg_dev_t* dev)
{
    struct vsock* v = rvvm_region_data(dev);
    if (v->worker) {
        pthread_mutex_lock(&v->lock);
        v->stopping = true;
        kick(v);
        pthread_mutex_unlock(&v->lock);
        rvvm_thread_join(v->worker);
    }
    set_isr(v, 0);
    rvvm_irq_dealloc(v->intc, v->irq);
    close(v->wake);
    pthread_mutex_destroy(&v->lock);
    free(v);
}

static const rvvm_reg_type_t vsock_type = {
    .name = "ih-vsock", .read = vsock_read, .write = vsock_write,
    .reset = vsock_reset, .cleanup = vsock_cleanup,
    .min_size = 4, .max_size = 4,
};

bool ih_vsock_init(rvvm_machine_t* machine, uint16_t port)
{
    rvvm_fdt_node_t* soc = rvvm_get_fdt_soc(machine);
    rvvm_irq_dev_t* intc = rvvm_get_intc(machine);
    if (!soc || !intc || port < 1024) return false;
    struct vsock* v = calloc(1, sizeof(*v));
    if (!v) return false;
    v->machine = machine;
    v->port = port;
    v->wake = eventfd(0, EFD_CLOEXEC | EFD_NONBLOCK);
    if (v->wake < 0 || pthread_mutex_init(&v->lock, NULL)) {
        if (v->wake >= 0) close(v->wake);
        free(v);
        return false;
    }
    v->intc = intc;
    v->irq = rvvm_irq_alloc(intc, 0);
    if (!v->irq) {
        close(v->wake);
        pthread_mutex_destroy(&v->lock);
        free(v);
        return false;
    }
    rvvm_reg_desc_t desc = {
        .addr = 0x10001000, .size = 0x1000, .data = v, .type = &vsock_type,
    };
    rvvm_reg_dev_t* dev = rvvm_region_init_auto(machine, &desc);
    if (!dev) return false; // rvvm_region_init_auto called cleanup
    v->worker = rvvm_thread_create_ex(vsock_worker, v, 512 * 1024);
    if (!v->worker) {
        rvvm_region_remove(dev);
        return false;
    }
    rvvm_fdt_node_t* fdt = rvvm_fdt_init_reg("virtio_mmio", desc.addr);
    rvvm_fdt_prop_set_reg(fdt, "reg", desc.addr, desc.size);
    rvvm_fdt_prop_set_str(fdt, "compatible", "virtio,mmio");
    rvvm_fdt_prop_set_flag(fdt, "dma-coherent");
    rvvm_irq_fdt_describe(fdt, intc, v->irq);
    rvvm_fdt_attach(soc, fdt);
    return true;
}

#endif
