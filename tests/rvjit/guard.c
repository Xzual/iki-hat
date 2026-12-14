// RV64 guest test for normal load/store alignment and translated-page boundaries.
// Freestanding Linux system calls keep libc and compiler-generated copies out.
typedef unsigned long word;
typedef unsigned char byte;

static long call(long id, long x, long y, long z, long w, long v, long r) {
    register long a0 asm("a0") = x, a1 asm("a1") = y, a2 asm("a2") = z;
    register long a3 asm("a3") = w, a4 asm("a4") = v, a5 asm("a5") = r, a7 asm("a7") = id;
    asm volatile("ecall" : "+r"(a0) : "r"(a1),"r"(a2),"r"(a3),"r"(a4),"r"(a5),"r"(a7) : "memory");
    return a0;
}
#define EXIT(code) call(93, code, 0, 0, 0, 0, 0)
#define CHECK(test) do { if (!(test)) EXIT(1); } while (0)
#define ACCESS(store, load, width) do { \
    word expected = (1ul << (8 * (width) - 1)) | 0x7f, got; \
    asm volatile(#store " %1,0(%2)\n" #load " %0,0(%2)" \
                 : "=&r"(got) : "r"(expected), "r"(p) : "memory"); \
    CHECK(got == expected); \
    for (int k = 0; k < (width); k++) CHECK(p[k] == (byte)(expected >> (k * 8))); \
} while (0)

void _start(void) {
    volatile byte *base = (volatile byte *)call(222, 0, 4096 * 19, 3, 0x22, -1, 0);
    CHECK((long)base > 0);
    // Fault in anonymous pages out of order and test every offset, including split accesses.
    for (int i = 0; i < 19; i++) base[(i * 7 % 19) * 4096] = i;
    for (int r = 0; r < 4; r++) for (int i = 0; i < 4096 + 16; i++) {
        volatile byte *p = base + i;
        ACCESS(sh, lhu, 2);
        ACCESS(sw, lwu, 4);
        ACCESS(sd, ld, 8);
    }

    // A trained 8-byte access ending at the last legal byte may proceed.
    // A one-byte shift must fault on the protected next page. Test both directions.
    CHECK(call(226, (long)(base + 4096), 4096, 0, 0, 0, 0) == 0);
    for (int store = 0; store <= 1; store++) {
        long pid = call(220, 17, 0, 0, 0, 0, 0); // clone(SIGCHLD)
        CHECK(pid >= 0);
        if (pid == 0) {
            for (int i = 0; i < 64; i++) {
                volatile byte *p = base + 4088 + (i == 63);
                word value;
                if (store) asm volatile("sd zero,0(%0)" :: "r"(p) : "memory");
                else asm volatile("ld %0,0(%1)" : "=r"(value) : "r"(p) : "memory");
            }
            EXIT(2);
        }
        int status = 0;
        CHECK(call(260, pid, (long)&status, 0, 0, 0, 0) == pid); // wait4
        CHECK((status & 127) == 11); // SIGSEGV
    }
    EXIT(0);
}
