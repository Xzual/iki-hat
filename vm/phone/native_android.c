#include <jni.h>
#include <stdint.h>
#include <unistd.h>
#include "_cgo_export.h"

JNIEXPORT void JNICALL
Java_dev_ikihat_mobile_PhoneStack_runNative(JNIEnv *env, jclass clazz, jint fd,
                                            jlong network, jstring dns) {
    (void)clazz;
    // Modified UTF-8 has at most three bytes per UTF-16 code unit. Reject
    // non-IPv4 values again in Go, without passing VM objects into goroutines.
    jsize n = dns ? (*env)->GetStringLength(env, dns) : 0;
    if (n < 7 || n > 15 || network == 0) {
        close(fd);
        return;
    }
    char addr[3 * 15 + 1] = {0};
    (*env)->GetStringUTFRegion(env, dns, 0, n, addr);
    if ((*env)->ExceptionCheck(env)) {
        close(fd);
        return;
    }
    PhoneRun(fd, (uint64_t)network, addr);
}
