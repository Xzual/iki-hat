// SPDX-License-Identifier: GPL-3.0-or-later
#include "devices/ih_stream.c"
#include <assert.h>
#include <stdio.h>
static uint8_t buf[HDR+65536];

static void tx(struct ih_stream *s, unsigned op, unsigned flags, unsigned n,
               unsigned port, uint32_t alloc, uint32_t fwd)
{
    frame(buf,12345,port,op,n,flags,NULL);
    put32(buf,3); put32(buf+8,2); put32(buf+36,alloc); put32(buf+40,fwd);
    ih_tx(s,buf,HDR+n);
}
static unsigned receive_frame(struct ih_stream *s)
{
    for (int i=0;i<2000;i++) {
        ih_wait(s,-1,true);
        size_t n=ih_rx(s,buf,4096);
        if (n) {
            assert(n==HDR+get32(buf+24) && get32(buf)==2 && get32(buf+8)==3);
            assert(get32(buf+20)==12345);
            return get32(buf+28)>>16;
        }
        usleep(100);
    }
    assert(0);
}
static void real_loopback(void)
{
    int l=socket(AF_INET,SOCK_STREAM,0);
    struct sockaddr_in addr={.sin_family=AF_INET,.sin_addr={.s_addr=htonl(INADDR_LOOPBACK)}};
    socklen_t sz=sizeof(addr);
    assert(l>=0 && !bind(l,(struct sockaddr *)&addr,sz) && !listen(l,2));
    assert(!getsockname(l,(struct sockaddr *)&addr,&sz));
    unsigned port=ntohs(addr.sin_port);
    struct ih_stream *s=ih_create(port);
    assert(s && !ih_create(0) && !ih_create(1023));
    tx(s,REQUEST,0,0,port-1,4,0);
    assert(receive_frame(s)==RST && get32(buf+16)==port-1);
    assert(poll(&(struct pollfd){.fd=l,.events=POLLIN},1,0)==0);
    tx(s,REQUEST,0,0,port,4,0);
    assert(receive_frame(s)==RESPONSE && get32(buf+36)==WINDOW);
    int fd=accept(l,NULL,NULL);
    assert(fd>=0);
    assert(send(fd,"0123456",7,0)==7);
    assert(receive_frame(s)==RW && get32(buf+24)==4 && !memcmp(buf+HDR,"0123",4));
    ih_wait(s,-1,true);
    assert(ih_rx(s,buf,sizeof(buf))==0);
    tx(s,CREDIT,0,0,port,4,4);
    assert(receive_frame(s)==RW && get32(buf+24)==3 && !memcmp(buf+HDR,"456",3));
    tx(s,ASK,0,0,port,4,7);
    assert(receive_frame(s)==CREDIT);
    assert(!shutdown(fd,SHUT_WR));
    assert(receive_frame(s)==SHUTDOWN && get32(buf+32)==SHUT_TX);
    memcpy(buf+HDR,"hello",5);
    tx(s,RW,0,5,port,4,7);
    tx(s,SHUTDOWN,3,0,port,4,7);
    assert(receive_frame(s)==RST);
    assert(recv(fd,buf,5,MSG_WAITALL)==5 && !memcmp(buf,"hello",5));
    assert(recv(fd,buf,5,0)==0);
    close(fd); close(l);
    tx(s,REQUEST,0,0,port,4,0);
    assert(receive_frame(s)==RST);
    ih_free(s);
}

static void pressure(void)
{
    int fd[2],size=4096;
    assert(!socketpair(AF_UNIX,SOCK_STREAM|SOCK_NONBLOCK,0,fd));
    assert(!setsockopt(fd[0],SOL_SOCKET,SO_SNDBUF,&size,sizeof(size)));
    struct ih_stream *s=ih_create(41234);
    struct peer *p=&s->p[0];
    s->limit=1; p->fd=fd[0]; p->port=12345;
    p->remote_buf=8; p->remote_fwd=UINT32_MAX-2; p->sent=1;
    assert(available(p)==4);
    p->fwd=p->advertised=UINT32_MAX-2;
    size_t out=0,in=0;
    // Force partial writes, ring wrap and a pending close with queued bytes.
    for (unsigned i=0;i<4096 && in<4*WINDOW;i++) {
        while (out<4*WINDOW && p->used+16384<=WINDOW) {
            for (size_t j=0;j<16384;j++) buf[HDR+j]=(out+j)%251;
            tx(s,RW,0,16384,41234,4,0);
            out+=16384;
            if (out==4*WINDOW) {
                assert(p->used);
                tx(s,SHUTDOWN,3,0,41234,4,0);
            }
        }
        ssize_t n=recv(fd[1],buf,sizeof(buf),0);
        if (n<0) assert(temporary());
        for (ssize_t j=0;j<n;j++) assert(buf[j]==(in+j)%251);
        if (n>0) in+=n;
        ih_wait(s,-1,false);
    }
    assert(in==4*WINDOW && receive_frame(s)==RST);
    close(fd[1]);
    ih_free(s);
}
int main(void)
{
    alarm(10);
    real_loopback();
    pressure();
    puts("PASS private port, refused connect, credits, half close, wraparound, 1 MiB backpressure");
}

