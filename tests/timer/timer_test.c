// Freestanding RV64 Linux microbenchmark. All times measured inside the
// guest, so host pipe buffering does not contribute to the result.
static long call(long id, long x, long y, long z, long w, long v, long r) {
    register long a0 asm("a0") = x, a1 asm("a1") = y, a2 asm("a2") = z;
    register long a3 asm("a3") = w, a4 asm("a4") = v, a5 asm("a5") = r, a7 asm("a7") = id;
    asm volatile("ecall" : "+r"(a0) : "r"(a1),"r"(a2),"r"(a3),"r"(a4),"r"(a5),"r"(a7) : "memory");
    return a0;
}
#define EXIT(code) call(93, code, 0, 0, 0, 0, 0)
#define CHECK(test) do { if (!(test)) EXIT(1); } while (0)

static long now_ns(void) {
    long ts[2];
    CHECK(!call(113, 1, (long)ts, 0, 0, 0, 0)); // clock_gettime(CLOCK_MONOTONIC)
    return ts[0] * 1000000000 + ts[1];
}

static void number(long n) {
    char s[20];
    unsigned i = sizeof(s);
    do {
        s[--i] = '0' + n % 10;
        n /= 10;
    } while (n);
    call(64, 1, (long)(s + i), sizeof(s) - i, 0, 0, 0);
}

static void measure(int busy) {
    long elapsed[48], nap[2] = {0, 1000000};
    for (int i = 0; i < 48; ++i) {
        long before = now_ns();
        CHECK(!call(101, (long)nap, 0, 0, 0, 0, 0)); // nanosleep(1 ms)
        elapsed[i] = (now_ns() - before) / 1000;
    }
    for (int i = 0; i < 48; ++i) {
        for (int j = i + 1; j < 48; ++j) {
            if (elapsed[j] < elapsed[i]) {
                long temp = elapsed[i];
                elapsed[i] = elapsed[j];
                elapsed[j] = temp;
            }
        }
    }
    call(64, 1, (long)(busy ? "TIMER busy " : "TIMER idle "), 11, 0, 0, 0);
    number((elapsed[23] + elapsed[24]) / 2);
    call(64, 1, (long)" ", 1, 0, 0, 0);
    number(elapsed[45]);
    call(64, 1, (long)"\n", 1, 0, 0, 0);
}

void _start(void) {
    measure(0);
    long pid = call(220, 17, 0, 0, 0, 0, 0); // clone(SIGCHLD)
    CHECK(pid >= 0);
    if (!pid) for (;;) asm volatile("nop");
    measure(1);
    CHECK(!call(129, pid, 9, 0, 0, 0, 0)); // kill CPU-bound child
    CHECK(call(260, pid, 0, 0, 0, 0, 0) == pid); // wait4
    EXIT(0);
}
