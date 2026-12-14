// Self-contained offline USB/IP control fixture. No device file or network outside UML.
#include <arpa/inet.h>
#include <fcntl.h>
#include <netinet/tcp.h>
#include <poll.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <sys/socket.h>
#include <unistd.h>

#define CHECK(cond)                                                                                \
    do {                                                                                           \
        if (!(cond)) {                                                                             \
            perror(#cond);                                                                         \
            return 1;                                                                              \
        }                                                                                          \
    } while (0)
typedef unsigned char u8;
// Same synthetic USB-N14 descriptors and initial MAC_CSR0 / EEPROM values
// as tests/guest_test.py. The driver never starts the radio in this test.
static const u8 dev[] = {18, 1, 0, 2, 0, 0, 0, 64, 5, 11, 232, 23, 1, 1, 0, 0, 0, 1};
#define ENDPOINT(ep) 7, 5, ep, 2, 0, 2, 0
static const u8 cfg[] = {
    9, 2, 67, 0, 1, 1, 0, 128, 250,
    9, 4, 0, 0, 7, 255, 255, 255, 0,
    ENDPOINT(129), ENDPOINT(1), ENDPOINT(2), ENDPOINT(3),
    ENDPOINT(4), ENDPOINT(5), ENDPOINT(6)
};
static const u8 eeprom[512] = {0x72, 0x53, 0, 0, 2, 1, 2, 3, 4, 5, [0x34] = 0x22};
static u8 reg[65536] = {[0x1000] = 0x22, 2, 0x92, 0x53};
static int mac, ee;
static unsigned le(const u8 *p) { return p[0] + (p[1] << 8); }
// EP0 setup words are little-endian. All writes affect RAM in this process.
static int ctrl(const u8 *q, u8 *r, unsigned n) {
    unsigned t = q[0], c = q[1], v = le(q + 2), i = le(q + 4);
    if (n != le(q + 6) || n > 4096)
        return -1;
    if (t == 128 && c == 6 && (v == 256 || v == 512)) {
        unsigned cap = v == 256 ? sizeof(dev) : sizeof(cfg);
        if (n > cap)
            n = cap;
        memcpy(r, v == 256 ? dev : cfg, n);
        return n;
    }
    if (t <= 2 && (c == 1 || c == 5 || c == 9 || c == 11))
        return 0;
    if ((t == 128 && c == 0) || (t == 192 && c == 1)) {
        memset(r, 0, n);
        return n;
    }
    if (t == 192 && c == 7 && i + n <= sizeof(reg)) {
        mac |= i == 4096;
        memcpy(r, reg + i, n);
        return n;
    }
    if (t == 192 && c == 9 && i + n <= sizeof(eeprom)) {
        ee = 1;
        memcpy(r, eeprom + i, n);
        return n;
    }
    if (t == 64 && c == 6 && i + n <= sizeof(reg)) {
        memcpy(reg + i, r, n);
        return n;
    }
    if (t == 64 && c == 2 && i + 2 <= sizeof(reg)) {
        reg[i] = v;
        reg[i + 1] = v >> 8;
        return 0;
    }
    return -1;
}
int main(void) {
    int srv = socket(AF_INET, SOCK_STREAM, 0), cli = socket(AF_INET, SOCK_STREAM, 0), yes = 1;
    struct sockaddr_in a = {.sin_family = AF_INET, .sin_addr.s_addr = htonl(INADDR_LOOPBACK)};
    socklen_t al = sizeof(a);
    CHECK(srv >= 0 && cli >= 0 && bind(srv, (void *)&a, al) == 0 && listen(srv, 1) == 0);
    CHECK(getsockname(srv, (void *)&a, &al) == 0 && connect(cli, (void *)&a, al) == 0);
    int fd = accept(srv, NULL, NULL);
    CHECK(fd >= 0);
    setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &yes, sizeof(yes));
    setsockopt(cli, IPPROTO_TCP, TCP_NODELAY, &yes, sizeof(yes));
    // vhci needs a TCP socket owned by a process inside this guest.
    int s = open("/sys/devices/platform/vhci_hcd.0/attach", O_WRONLY);
    CHECK(s >= 0);
    char cmd[80];
    int size = snprintf(cmd, sizeof(cmd), "0 %d 65538 3", cli);
    CHECK(write(s, cmd, size) == size);
    close(s);
    for (int k = 0; k < 120; k++) {
        if (mac && ee && access("/sys/class/net/wlan0", F_OK) == 0) {
            puts("IKIHAT_UML_USB_N14_ENUM_OK");
            fflush(stdout);
            return 0;
        }
        struct pollfd p = {.fd = fd, .events = POLLIN};
        int rc = poll(&p, 1, 200);
        if (rc == 0)
            continue;
        CHECK(rc == 1);
        // USB/IP headers are 48 bytes and big-endian. Accept only requests
        // targeting EP0 on our synthetic device.
        uint32_t h[12] = {}, out[12] = {};
        u8 data[4096];
        CHECK(recv(fd, h, 48, MSG_WAITALL) == 48);
        unsigned dir = ntohl(h[3]), n = ntohl(h[6]);
        CHECK(ntohl(h[0]) == 1 && ntohl(h[2]) == 65538 && dir <= 1 && !h[4] && n <= sizeof(data));
        if (!dir && n)
            CHECK(recv(fd, data, n, MSG_WAITALL) == n);
        int ret = ctrl((u8 *)h + 40, data, n);
        out[0] = htonl(3);
        out[1] = h[1];
        out[5] = htonl(ret < 0 ? -32 : 0);
        out[6] = htonl(ret < 0 ? 0 : ret);
        CHECK(write(fd, out, 48) == 48);
        if (dir && ret > 0)
            CHECK(write(fd, data, ret) == ret);
    }
    fprintf(stderr, "no wlan0 mac=%d eeprom=%d\n", mac, ee);
    return 2;
}
