// Inside the disposable ARM64 test VM only. Reuse the RAM-only USB-N14 descriptors.
#define main standalone_guest_fixture
#include "../uml-arm64/probe.c"
#undef main
#include <signal.h>
#include <sys/wait.h>

#define TOKEN "00112233445566778899aabbccddeeff"

static int line(int fd, char *s, size_t cap) {
    for (size_t i = 0; i < cap; i++) {
        if (recv(fd, s + i, 1, 0) != 1) return -1;
        if (s[i] == '\n') {
            s[i] = 0;
            return 0;
        }
    }
    return -1;
}

#ifdef RADIO_TEST
#include "test/wifi.h"
#else
static int usb_step(int fd) {
    uint32_t h[12] = {}, reply[12] = {};
    u8 data[4096];
    CHECK(recv(fd, h, sizeof(h), MSG_WAITALL) == sizeof(h));
    unsigned in = ntohl(h[3]), n = ntohl(h[6]);
    CHECK(ntohl(h[0]) == 1 && ntohl(h[2]) == 65538 && in <= 1 && !h[4] && n <= sizeof(data));
    if (!in && n) CHECK(recv(fd, data, n, MSG_WAITALL) == n);
    int len = ctrl((u8 *)h + 40, data, n);
    reply[0] = htonl(3);
    reply[1] = h[1];
    reply[5] = htonl(len < 0 ? -32 : 0);
    reply[6] = htonl(len < 0 ? 0 : len);
    CHECK(write(fd, reply, sizeof(reply)) == sizeof(reply));
    if (in && len > 0) CHECK(write(fd, data, len) == len);
    return 0;
}

#endif

int main(int argc, char **argv) {
    setbuf(stdout, NULL);
    alarm(85);
    int listener = socket(AF_INET, SOCK_STREAM | SOCK_CLOEXEC, 0);
    struct sockaddr_in local = {.sin_family=AF_INET, .sin_addr.s_addr=htonl(INADDR_LOOPBACK)};
    socklen_t size = sizeof(local);
    CHECK(listener >= 0 && bind(listener, (void *)&local, size) == 0 && listen(listener, 4) == 0);
    CHECK(getsockname(listener, (void *)&local, &size) == 0);
    char port[8];
    snprintf(port, sizeof(port), "%u", ntohs(local.sin_port));
    int life[2];
    CHECK(pipe2(life, O_CLOEXEC) == 0);
    pid_t pid = fork();
    CHECK(pid >= 0);
    if (!pid) {
        CHECK(dup2(life[0], STDIN_FILENO) == STDIN_FILENO);
        execl("/bin/liblaunch.so", "liblaunch.so", "/bin/libuml.so", "/bin/libstub.so",
              "/root.gz", port, TOKEN, argc > 1 ? argv[1] : "0", argc > 2 ? argv[2] : "0",
              (char *)NULL);
        perror("launcher");
        _exit(127);
    }
    close(life[0]);
#ifdef RADIO_TEST
    int chan[1];
    chan[0]=accept(listener,NULL,NULL);
    CHECK(chan[0]>=0 && test_wifi(listener,chan[0])==0);
    close(listener);
#else
    int chan[2], yes=1;
    char buf[80];
    for (int i=0; i<2; i++) {
        chan[i]=accept(listener,NULL,NULL);
        CHECK(chan[i]>=0);
        setsockopt(chan[i],IPPROTO_TCP,TCP_NODELAY,&yes,sizeof(yes));
        CHECK(line(chan[i],buf,sizeof(buf))==0);
        CHECK(!strcmp(buf, i==0 ? TOKEN " CTL" : TOKEN " USB"));
        puts(i==0 ? "TEST_CTL" : "TEST_USB");
    }
    close(listener);
    int driver=0, wlan=0;
    for (int n=0;n<160 && !wlan;n++) {
        struct pollfd p[2]={{.fd=chan[0],.events=POLLIN},{.fd=chan[1],.events=POLLIN}};
        CHECK(poll(p,2,32000)>0);
        if (p[1].revents) CHECK(usb_step(chan[1])==0);
        if (p[0].revents) {
            CHECK(line(chan[0],buf,sizeof(buf))==0);
            if(!strcmp(buf,"DRIVER")) {driver=1;puts("TEST_DRIVER");}
            else if(!strcmp(buf,"WLAN")) {wlan=1;puts("TEST_WLAN");}
            else {fprintf(stderr,"Unexpected status: %.64s\n",buf);return 1;}
        }
    }
    CHECK(driver && wlan && mac && ee);
    puts("IKIHAT_UML9_ENUM_OK");
#endif
    // End the fixture conversation. Keep the launcher's lifetime pipe open
    // while the guest observes EOF and has a chance to shut down normally.
    shutdown(chan[0], SHUT_WR);
    int status=0;
    for(int i=0; i<120; i++) {
        pid_t done=waitpid(pid,&status,WNOHANG);
        CHECK(done>=0);
        if(done==pid) {
            printf("TEST_LAUNCH_EXIT %d\n",status);
            return status==0 ? 0 : 1;
        }
        if(i==60) close(life[1]);
        usleep(100000);
    }
    fputs("Launcher did not exit\n",stderr);
    return 1;
}
