// SPDX-License-Identifier: GPL-3.0-or-later
// The RVVM networking implementation is MPL-2.0. Use its existing private
// TCP endpoint and frame helpers, without a TAP worker or forwarding rules.
#define _GNU_SOURCE
#include <sys/syscall.h>
#if !defined(__NR_epoll_create) && defined(__NR_epoll_create1)
// RVVM probes for the old syscall to detect libc epoll_create(). Bionic
// implements the function through epoll_create1 on AArch64.
#define __NR_epoll_create __NR_epoll_create1
#endif
#include <util/networking.c>
#include <devices/tap_user.c>
#ifndef EPOLL_NET_IMPL
#error Linux epoll is required
#endif

enum { MAX_FLOWS = 96, MAX_SEGMENTS = 256 };
static tap_dev_t device;
static int wire;
static unsigned port;
static const uint8_t guest_mac[] = { 2, 0, 0, 0, 0, 2 };

static bool emit(void* unused, const void* data, size_t n)
{
    (void)unused;
    return n <= TAP_FRAME_SIZE && send(wire, data, n, MSG_NOSIGNAL | MSG_DONTWAIT) == (ssize_t)n;
}

static void input(uint8_t* f, size_t n)
{
    if (n < 42 || n > TAP_FRAME_SIZE || memcmp(f + 6, guest_mac, 6)) return;
    uint16_t type = read_uint16_be_m(f + 12);
    if (type == ETH2_ARP) {
        if (memcmp(f + 14, "\x00\x01\x08\x00\x06\x04\x00\x01", 8) ||
            memcmp(f + 22, guest_mac, 6) || memcmp(f + 28, CLIENT_IP, 4) ||
            memcmp(f + 38, GATEWAY_IP, 4)) return;
        uint8_t reply[42];
        uint8_t* arp = create_eth_frame(&device, reply, ETH2_ARP);
        create_arp_frame(&device, arp, GATEWAY_IP);
        memcpy(arp + 24, CLIENT_IP, 4);
        emit(NULL, reply, sizeof(reply));
        return;
    }
    uint8_t* ip = f + 14;
    if (type != ETH2_IPv4 || n < 54 || memcmp(f, GATEWAY_MAC, 6) ||
        ip[0] != 0x45 || ip[9] != IP_PROTO_TCP || (read_uint16_be_m(ip + 6) & 0x3fff) ||
        memcmp(ip + 12, CLIENT_IP, 4) || memcmp(ip + 16, GATEWAY_IP, 4)) return;
    size_t len = read_uint16_be_m(ip + 2);
    uint8_t* tcp = ip + 20;
    if (len < 40 || len > n - 14 || read_uint16_be_m(tcp + 2) != port) return;
    if ((tcp[13] & TCP_FLAG_SYN) && device.tcp_map.count >= MAX_FLOWS) return;

    // The source port is the only variable in tap_tcp_lookup's tuple.
    net_addr_t src = { .type = NET_TYPE_IPV4 }, dst = { .type = NET_TYPE_IPV4 };
    memcpy(src.ip, CLIENT_IP, 4);
    memcpy(dst.ip, GATEWAY_IP, 4);
    handle_tcp(&device, tcp, len - 20, &dst, &src);
}

int relay_init(int fd, unsigned hostport)
{
    wire = fd;
    port = hostport;
    device.poll = net_poll_create();
    if (!device.poll) return -1;
    hashmap_init(&device.tcp_map, 16);
    device.net.feed_rx = emit;
    tap_set_mac(&device, guest_mac);
    return device.poll->fd;
}

void relay_input(void)
{
    uint8_t data[TAP_FRAME_SIZE + 1];
    for (unsigned i = 0; i < 64; ++i) {
        ssize_t n = recv(wire, data, sizeof(data), MSG_DONTWAIT);
        if (n < 0) return;
        input(data, (size_t)n);
    }
}

void relay_poll(void)
{
    net_event_t events[64];
    size_t n = net_poll_wait(device.poll, events, 64, 0);
    for (size_t i = 0; i < n; ++i) {
        tap_sock_t* s = events[i].data;
        if (s->tcp->state == TCP_STATE_CLOSED) {
            tap_tcp_close(&device, s);
        } else if (events[i].flags & NET_POLL_SEND) {
            if (!net_tcp_status(s->sock)) {
                tap_tcp_close(&device, s);
                continue;
            }
            net_poll_remove(device.poll, s->sock);
            s->tcp->state |= TCP_STATE_RECV_OPEN;
            ++s->tcp->seq;
            tap_tcp_segment(&device, s, TCP_FLAG_SYN | TCP_FLAG_ACK);
        } else {
            // The unscaled TCP window bounds outstanding payload to 65535
            // bytes. Also cap per-segment overhead for many tiny writes.
            // handle_tcp() re-arms the socket on the next guest ACK.
            unsigned count = 0;
            for (tcp_segment_t* p = s->tcp->head; p; p = p->next) ++count;
            if (count >= MAX_SEGMENTS) {
                net_poll_remove(device.poll, s->sock);
                s->tcp->win_full = true;
                continue;
            }
            tap_tcp_recv(&device, s);
        }
    }
}

void relay_tick(void)
{
    // Collect first: a timeout may erase a map entry.
    tap_sock_t* sockets[MAX_FLOWS];
    size_t n = 0;
    hashmap_foreach(&device.tcp_map, hash, value) {
        (void)hash;
        ts_vec_t* vec = (ts_vec_t*)value;
        vector_foreach(*vec, i) {
            if (n < MAX_FLOWS) sockets[n++] = vector_at(*vec, i);
        }
    }
    for (size_t i = 0; i < n; i++) tap_tcp_periodic(&device, sockets[i]);
}
