// SPDX-License-Identifier: GPL-3.0-or-later
// Minimal guest-initiated virtio-vsock STREAM peer for Iki Hat.
// No listeners, DNS, arbitrary destinations or host filesystem sockets.
#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif
#include "ih_stream.h"
#if defined(__linux__)
#include <string.h>
#include <stdlib.h>
#include <unistd.h>
#include <errno.h>
#include <poll.h>
#include <sys/socket.h>
#include <netinet/in.h>
#include <netinet/tcp.h>

enum { HDR=44, MAX_PEERS=96, WINDOW=256*1024, RESET_Q=64 };
enum { REQUEST=1, RESPONSE, RST, SHUTDOWN, RW, CREDIT, ASK };
enum { SHUT_RX=1, SHUT_TX=2 };

struct peer {
    int fd;
    uint32_t port, sent, remote_fwd, remote_buf, fwd, advertised;
    bool connecting, reply, readable, credit, eof, write_closed;
    unsigned shutdown;
    uint8_t *buffer;
    size_t head, used;
};
struct ih_stream {
    uint16_t port;
    struct peer p[MAX_PEERS];
    unsigned next, limit, first, nreset;
    struct { uint32_t src, dst; } resets[RESET_Q];
};

static uint32_t get32(const uint8_t *b)
{
    return b[0] | b[1]<<8 | b[2]<<16 | (uint32_t)b[3]<<24;
}
static void put32(uint8_t *b, uint32_t v)
{
    b[0]=v; b[1]=v>>8; b[2]=v>>16; b[3]=v>>24;
}
static size_t frame(uint8_t *b, uint32_t src, uint32_t dst, unsigned op, size_t len, unsigned flags, struct peer *p)
{
    put32(b,2); put32(b+4,0); put32(b+8,3); put32(b+12,0);
    put32(b+16,src); put32(b+20,dst); put32(b+24,len);
    put32(b+28,1u | (op<<16)); put32(b+32,flags);
    put32(b+36,p ? WINDOW : 0); put32(b+40,p ? p->fwd : 0);
    if (p) {
        p->advertised=p->fwd;
        p->credit=false;
    }
    return HDR+len;
}

struct ih_stream *ih_create(uint16_t port)
{
    if (port<1024) return NULL;
    struct ih_stream *s=calloc(1,sizeof(*s));
    if (!s) return NULL;
    s->port=port;
    for (unsigned i=0;i<MAX_PEERS;i++) s->p[i].fd=-1;
    return s;
}
static void drop_peer(struct peer *p)
{
    if (p->fd>=0) close(p->fd);
    free(p->buffer);
    memset(p,0,sizeof(*p));
    p->fd=-1;
}
void ih_free(struct ih_stream *s)
{
    if (!s) return;
    for (unsigned i=0;i<s->limit;i++) drop_peer(s->p+i);
    free(s);
}
static void queue_reset(struct ih_stream *s, uint32_t src, uint32_t dst)
{
    if (s->nreset==RESET_Q) return;
    unsigned n=(s->first+s->nreset++)%RESET_Q;
    s->resets[n].src=src;
    s->resets[n].dst=dst;
}
static void reset_peer(struct ih_stream *s, struct peer *p)
{
    queue_reset(s,s->port,p->port);
    drop_peer(p);
}
static bool dial_app(struct peer *p, uint16_t port)
{
    p->fd=socket(AF_INET,SOCK_STREAM|SOCK_CLOEXEC|SOCK_NONBLOCK,0);
    if (p->fd<0) return false;
    int one=1;
    setsockopt(p->fd,IPPROTO_TCP,TCP_NODELAY,&one,sizeof(one));
    struct sockaddr_in a={ .sin_family=AF_INET, .sin_port=htons(port),
                           .sin_addr={.s_addr=htonl(INADDR_LOOPBACK)} };
    if (connect(p->fd,(struct sockaddr *)&a,sizeof(a))<0) {
        if (errno!=EINPROGRESS) return false;
        p->connecting=true;
    }
    p->reply=true;
    return true;
}
// Unsigned counts deliberately wrap at 4 GiB (virtio 5.10.6).
static uint32_t available(struct peer *p)
{
    uint32_t in_flight=p->sent-p->remote_fwd;
    return in_flight<p->remote_buf ? p->remote_buf-in_flight : 0;
}
static bool temporary(void)
{
    return errno==EINTR || errno==EAGAIN || errno==EWOULDBLOCK;
}
static bool forward(struct peer *p, const uint8_t *data, size_t n)
{
    if (p->used+n>WINDOW || (p->shutdown&SHUT_TX)) return false;
    if (!p->used) {
        ssize_t out=send(p->fd,data,n,MSG_NOSIGNAL);
        if (out<0 && !temporary()) return false;
        if (out>0) {
            p->fwd+=out;
            n-=out;
            data+=out;
        }
        if (!n) return true;
    }
    // Allocate a bounded ring only when the Android consumer is behind.
    if (!p->buffer && !(p->buffer=malloc(WINDOW))) return false;
    size_t tail=(p->head+p->used)%WINDOW;
    size_t first=n<WINDOW-tail ? n : WINDOW-tail;
    memcpy(p->buffer+tail,data,first);
    memcpy(p->buffer,data+first,n-first);
    p->used+=n;
    return true;
}
static void drain_peer(struct ih_stream *s, struct peer *p)
{
    while (p->used) {
        size_t n=WINDOW-p->head;
        if (n>p->used) n=p->used;
        ssize_t out=send(p->fd,p->buffer+p->head,n,MSG_NOSIGNAL);
        if (out<0 && temporary()) return;
        if (out<=0) { reset_peer(s,p); return; }
        p->used-=out;
        p->head=(p->head+out)%WINDOW;
        p->fwd+=out;
    }
    if ((p->shutdown&SHUT_TX) && !p->write_closed) {
        shutdown(p->fd,SHUT_WR);
        p->write_closed=true;
    }
    if (p->shutdown==(SHUT_RX|SHUT_TX)) reset_peer(s,p);
}

void ih_tx(struct ih_stream *s, const uint8_t *b, size_t len)
{
    if (len<HDR || get32(b)!=3 || get32(b+4) || get32(b+8)!=2 || get32(b+12)) return;
    uint32_t src=get32(b+16),dst=get32(b+20),n=get32(b+24);
    unsigned op=get32(b+28)>>16;
    if (dst!=s->port || (get32(b+28)&65535)!=1 || n!=len-HDR ||
        n>65536 || (op!=RW && n)) {
        if (op!=RST) queue_reset(s,dst,src);
        return;
    }
    struct peer *p=NULL,*empty=NULL;
    for (unsigned i=0;i<s->limit;i++) {
        if (s->p[i].fd<0) { if (!empty) empty=s->p+i; }
        else if (s->p[i].port==src) { p=s->p+i; break; }
    }
    if (op==RST) { if (p) drop_peer(p); return; }
    if (op==REQUEST && !p) {
        if (!empty && s->limit<MAX_PEERS) empty=s->p+s->limit++;
        if (!empty) { queue_reset(s,dst,src); return; }
        p=empty;
        p->port=src;
        if (!dial_app(p,s->port)) { reset_peer(s,p); return; }
    } else if (!p) {
        queue_reset(s,dst,src);
        return;
    } else if (p->reply || op==REQUEST) {
        reset_peer(s,p);
        return;
    }
    p->remote_buf=get32(b+36);
    p->remote_fwd=get32(b+40);
    switch (op) {
    case REQUEST: case CREDIT: break;
    case ASK: p->credit=true; break;
    case RW:
        if (n && !forward(p,b+HDR,n)) reset_peer(s,p);
        break;
    case SHUTDOWN:
        p->shutdown|=get32(b+32)&3;
        drain_peer(s,p);
        break;
    default: reset_peer(s,p); break;
    }
}

static bool can_read(struct peer *p)
{
    return !p->eof && !(p->shutdown&SHUT_RX) && available(p);
}
static bool needs_credit(struct peer *p)
{
    return p->credit || (uint32_t)(p->fwd-p->advertised)>=WINDOW/4;
}
size_t ih_rx(struct ih_stream *s, uint8_t *b, size_t capacity)
{
    if (capacity<HDR) return 0;
    if (s->nreset) {
        unsigned n=s->first;
        s->first=(n+1)%RESET_Q;
        s->nreset--;
        return frame(b,s->resets[n].src,s->resets[n].dst,RST,0,0,NULL);
    }
    // Rotate through active sockets. Control, USB and bulk data share a queue.
    for (unsigned i=0;i<s->limit;i++) {
        if (s->next>=s->limit) s->next=0;
        struct peer *p=s->p+s->next++;
        if (p->fd<0 || p->connecting) continue;
        if (p->reply) {
            p->reply=false;
            return frame(b,s->port,p->port,RESPONSE,0,0,p);
        }
        if (p->readable && can_read(p) && capacity>HDR) {
            size_t n=capacity-HDR;
            if (n>65536) n=65536;
            if (n>available(p)) n=available(p);
            ssize_t got=recv(p->fd,b+HDR,n,0);
            if (got>0) {
                p->sent+=got;
                return frame(b,s->port,p->port,RW,got,0,p);
            }
            p->readable=false;
            if (!got) {
                p->eof=true;
                return frame(b,s->port,p->port,SHUTDOWN,0,SHUT_TX,p);
            }
            if (!temporary()) {
                uint32_t port=p->port;
                drop_peer(p);
                return frame(b,s->port,port,RST,0,0,NULL);
            }
        }
        if (needs_credit(p)) return frame(b,s->port,p->port,CREDIT,0,0,p);
    }
    return 0;
}

void ih_wait(struct ih_stream *s, int wake, bool allow_rx)
{
    struct pollfd fds[MAX_PEERS+1];
    struct peer *map[MAX_PEERS+1];
    unsigned count=1;
    fds[0]=(struct pollfd){.fd=wake,.events=POLLIN};
    int timeout=(wake<0 || (allow_rx && s->nreset)) ? 0 : 100;
    while (s->limit && s->p[s->limit-1].fd<0) s->limit--;
    for (unsigned i=0;i<s->limit;i++) {
        struct peer *p=s->p+i;
        if (p->fd<0) continue;
        short events=(p->connecting || p->used) ? POLLOUT : 0;
        if (allow_rx && !p->connecting) {
            if (p->reply || needs_credit(p) || (p->readable && can_read(p))) timeout=0;
            if (can_read(p)) events|=POLLIN;
        }
        if (!events) continue;
        map[count]=p;
        fds[count++]=(struct pollfd){.fd=p->fd,.events=events};
    }
    if (poll(fds,count,timeout)<=0) return;
    for (unsigned i=1;i<count;i++) {
        short events=fds[i].revents;
        if (!events) continue;
        struct peer *p=map[i];
        if (p->connecting) {
            int err=0;
            socklen_t len=sizeof(err);
            if (getsockopt(p->fd,SOL_SOCKET,SO_ERROR,&err,&len)<0 || err) {
                reset_peer(s,p);
                continue;
            }
            p->connecting=false;
        }
        if (events&(POLLIN|POLLHUP|POLLERR|POLLNVAL)) p->readable=true;
        if (p->used) drain_peer(s,p);
    }
}

#endif
