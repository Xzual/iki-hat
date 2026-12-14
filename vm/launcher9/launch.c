// SPDX-License-Identifier: GPL-3.0-or-later
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <poll.h>
#include <signal.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

int relay_init(int fd, unsigned port);
void relay_input(void);
void relay_poll(void);
void relay_tick(void);

static volatile sig_atomic_t done;
static void stop(int sig) { (void)sig; done = 1; }

static int fail(const char* stage)
{
    fprintf(stderr, "IH:LAUNCH_ERROR %s\n", stage);
    return 1;
}

static bool trusted(const char* path)
{
    struct stat st;
    if (*path != '/' || strlen(path) >= PATH_MAX ||
        strstr(path, "/../") || strstr(path, "/./") ||
        strpbrk(path, " \r\n\t") || lstat(path, &st)) return false;
    return S_ISREG(st.st_mode) && !(st.st_mode & 022) &&
           (st.st_uid == getuid() || !st.st_uid || st.st_uid == 1000);
}

static int64_t now_ms(void)
{
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (int64_t)t.tv_sec * 1000 + t.tv_nsec / 1000000;
}

// Never forward the kernel command line, launch key, or partial long lines.
// Logging is best effort: a stalled reader must not stall networking or exit.
static void console(int fd, const char* key)
{
    static char line[2048];
    static size_t pos;
    char buf[4096];
    ssize_t n = read(fd, buf, sizeof(buf));
    for (ssize_t i = 0; i < n; ++i) {
        if (buf[i] != '\n') {
            if (pos < sizeof(line) - 1) line[pos++] = buf[i] ? buf[i] : ' ';
            continue;
        }
        line[pos] = 0;
        if (pos < sizeof(line) - 1 && !strstr(line, "ikkey=") && !strstr(line, key)) {
            line[pos++] = '\n';
            ssize_t written = write(1, line, pos);
            (void)written;
        }
        pos = 0;
    }
}

static void run_uml(char** a, int netfd, int logfd, pid_t launcher)
{
    // UML and all its helpers belong to a fresh group. The kernel also
    // receives SIGKILL if this supervisor is itself forcibly terminated.
    if (prctl(PR_SET_PDEATHSIG, SIGKILL) || getppid() != launcher || setsid() < 0)
        _exit(121);
    int nullfd = open("/dev/null", O_RDONLY | O_CLOEXEC);
    if (nullfd < 0 || dup2(nullfd, 0) < 0 || dup2(logfd, 1) < 0 ||
        dup2(logfd, 2) < 0 || fcntl(netfd, F_SETFD, 0)) _exit(122);

    char stub[PATH_MAX + 16], image[PATH_MAX + 16], vec[100], port[20], key[48];
    snprintf(stub, sizeof(stub), "stub_exe=%s", a[2]);
    snprintf(image, sizeof(image), "initrd=%s", a[3]);
    snprintf(vec, sizeof(vec), "vec0:transport=fd,fd=%d,mac=02:00:00:00:00:02,mtu=1500", netfd);
    snprintf(port, sizeof(port), "ikport=%s", a[4]);
    snprintf(key, sizeof(key), "ikkey=%s", a[5]);
    char* cmd[] = {a[1], "mem=192M", "panic=-1", "con=null", "con0=null,fd:1",
                   stub, "seccomp=auto", image, "init=/init", vec, port, key,
                   *a[6] == '1' ? "ikht=1" : "ikht=0",
                   *a[7] == '1' ? "rt2800usb.n14_rxagg=1" : "rt2800usb.n14_rxagg=0", NULL};
    execv(a[1], cmd);
    _exit(127);
}

int main(int argc, char** a)
{
    if (argc != 8 || !trusted(a[1]) || !trusted(a[2]) || !trusted(a[3]) ||
        !*a[4] || strlen(a[4]) > 5 || a[4][strspn(a[4], "0123456789")] ||
        strlen(a[5]) != 32 || strspn(a[5], "0123456789abcdef") != 32 ||
        strlen(a[6]) != 1 || !strchr("01", *a[6]) ||
        strlen(a[7]) != 1 || !strchr("01", *a[7])) return fail("arguments");
    int port = atoi(a[4]);
    if (port < 1024 || port > 65535) return fail("port");
    struct stat st;
    char cwd[PATH_MAX];
    umask(077);
    if (!getcwd(cwd, sizeof(cwd)) || stat(".", &st) || st.st_uid != getuid() ||
        (st.st_mode & 022) || setenv("HOME", cwd, 1) || setenv("TMPDIR", cwd, 1))
        return fail("directory");

    int net[2], logs[2];
    if (socketpair(AF_UNIX, SOCK_DGRAM | SOCK_CLOEXEC, 0, net) ||
        pipe2(logs, O_CLOEXEC)) return fail("pipes");
    for (int i = 0; i < 2; ++i) {
        int size = 1 << 20;
        setsockopt(net[i], SOL_SOCKET, SO_SNDBUF, &size, sizeof(size));
        setsockopt(net[i], SOL_SOCKET, SO_RCVBUF, &size, sizeof(size));
    }
    struct sigaction sa = {.sa_handler = stop, .sa_flags = SA_NOCLDSTOP};
    sigemptyset(&sa.sa_mask);
    if (sigaction(SIGCHLD, &sa, NULL) || sigaction(SIGTERM, &sa, NULL) ||
        sigaction(SIGHUP, &sa, NULL) || sigaction(SIGINT, &sa, NULL)) return fail("signals");
    // A native child of a managed runtime can inherit a blocked SIGCHLD.
    sigset_t unblock;
    sigemptyset(&unblock);
    sigaddset(&unblock, SIGCHLD);
    sigaddset(&unblock, SIGTERM);
    sigaddset(&unblock, SIGINT);
    sigaddset(&unblock, SIGHUP);
    if (sigprocmask(SIG_UNBLOCK, &unblock, NULL)) return fail("signal mask");

    pid_t owner = getppid(), launcher = getpid();
    pid_t child = fork();
    if (child < 0) return fail("fork");
    if (!child) run_uml(a, net[1], logs[1], launcher);
    close(net[1]);
    close(logs[1]);
    signal(SIGPIPE, SIG_IGN);
    fcntl(1, F_SETFL, fcntl(1, F_GETFL) | O_NONBLOCK);
    fcntl(logs[0], F_SETFL, O_NONBLOCK);
    int events = relay_init(net[0], (unsigned)port);
    struct pollfd p[] = {{0, POLLIN, 0}, {net[0], POLLIN, 0},
                         {events, POLLIN, 0}, {logs[0], POLLIN, 0}};
    int64_t tick = now_ms() + 200;
    while (!done && events >= 0 && getppid() == owner) {
        int n = poll(p, 4, 200);
        if (n < 0 && errno != EINTR) break;
        if (n > 0) {
            if (p[0].revents) {
                char buf[32];
                if ((p[0].revents & ~POLLIN) || read(0, buf, sizeof(buf)) <= 0) break;
            }
            if (p[3].revents & POLLIN) console(logs[0], a[5]);
            if (p[3].revents & ~POLLIN) p[3].fd = -1;
            if ((p[1].revents | p[2].revents) & ~POLLIN) break;
            if (p[1].revents) relay_input();
            if (p[2].revents) relay_poll();
        }
        if (now_ms() >= tick) {
            relay_tick();
            tick = now_ms() + 200;
        }
    }
    // Keep the leader unreaped until after group cleanup to avoid PID reuse.
    kill(-child, SIGKILL);
    kill(child, SIGKILL);
    int status = 0;
    while (waitpid(child, &status, 0) < 0 && errno == EINTR) {}
    close(net[0]);
    close(logs[0]);
    if (events < 0) return fail("network");
    return WIFEXITED(status) ? WEXITSTATUS(status) : 128 + WTERMSIG(status);
}
