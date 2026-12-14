#!/bin/sh
# Linux JDK17 smoke test. Android socket binding is replaced by an unconditional
# failure. The JNI function, Java wrapper and Go fd management are unmodified.
set -eu
cd "$(dirname "$0")"
GO=${GO:-/tmp/go/bin/go}
: "${JAVA_HOME:?point JAVA_HOME at a JDK}"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir -p "$work"/android/os
cp stack.go "$work/"
cp native_android.c "$work/native.c"
sed '/#cgo LDFLAGS/d' native_android.go > "$work/native.go"
cp ../go.mod ../go.sum "$work/"
ln -s "$(cd ../vendor && pwd)" "$work/vendor"
cp ../../src/dev/ikihat/mobile/PhoneStack.java "$work/"
cd "$work"
cat >android/multinetwork.h <<'HEADER'
#include <errno.h>
#include <stdint.h>
typedef uint64_t net_handle_t;
static inline int android_setsocknetwork(net_handle_t network, int fd) {
    errno = EACCES;
    return -1;
}
HEADER
cat >android/os/ParcelFileDescriptor.java <<'JAVA'
package android.os;
public final class ParcelFileDescriptor {
    public static ParcelFileDescriptor adoptFd(int fd) {throw new AssertionError("JNI unavailable");}
    public void close() throws java.io.IOException {}
}
JAVA
cat >Probe.java <<'JAVA'
package dev.ikihat.mobile;
public class Probe {
    public static void main(String[] args) {
        for (String fd:args) PhoneStack.run(Integer.parseInt(fd),0x83543210cafecafeL,"192.0.2.1");
    }
}
JAVA
export GOTOOLCHAIN=local CGO_ENABLED=1
export CGO_CFLAGS="-I$work -I$JAVA_HOME/include -I$JAVA_HOME/include/linux"
"$GO" build -mod=vendor -buildvcs=false -buildmode=c-shared -o libphone.so .
"$JAVA_HOME/bin/javac" -d . android/os/ParcelFileDescriptor.java PhoneStack.java Probe.java
python3 - <<'PY'
import os,socket,subprocess
pairs=[socket.socketpair() for _ in range(3)]
fds=tuple(child.fileno() for _,child in pairs)
proc=subprocess.Popen([os.environ["JAVA_HOME"]+"/bin/java","-Djava.library.path=.","dev.ikihat.mobile.Probe",*map(str,fds)],pass_fds=fds)
try:
    for peer,child in pairs:
        child.close()
        peer.settimeout(6)
        assert peer.recv(3,socket.MSG_WAITALL)==b"OK\n"
        peer.close()
    assert proc.wait(timeout=5)==0
finally:
    if proc.poll() is None: proc.kill(); proc.wait()
print("Java -> JNI -> Go: stream handoff, readiness, shutdown and restart OK")
PY
