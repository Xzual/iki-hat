#!/bin/sh
# Local-only integration test for the unmodified Link.java. JDK 17 or newer.
set -eu
cd "$(dirname "$0")"
TESTROOT=$(mktemp -d)
export TESTROOT
trap 'rm -rf "$TESTROOT"' EXIT
p=../../src/dev/ikihat/mobile
javac --release 8 -encoding UTF-8 -d "$TESTROOT" android/net/*.java android/content/*.java android/hardware/usb/*.java *.java "$p/Link.java" "$p/Transfer.java" "$p/Upload.java"
# Disposable keys for the TLS server in the fake guest. Never trusted system-wide.
keytool -genkeypair -alias local -keyalg RSA -storetype PKCS12 -keystore "$TESTROOT/local.p12" -storepass test-local -validity 1 -dname CN=guest.test -ext SAN=dns:guest.test >/dev/null 2>&1
cat >"$TESTROOT/libguest.so" <<'FAKE'
#!/bin/sh
exec java -Djavax.net.ssl.keyStore="$TESTROOT/local.p12" -Djavax.net.ssl.keyStorePassword=test-local -cp "$TESTROOT" dev.ikihat.mobile.FakeGuest "$@"
FAKE
cat >"$TESTROOT/liblaunch.so" <<'FAKE'
#!/bin/sh
set -eu
[ "$#" = 7 ] && [ "$6" = 1 ] || exit 42
[ "$(stat -c %a "$3")" = 600 ] || exit 42
[ "$(stat -c %a .)" = 700 ] || exit 42
if test -f "$TESTROOT/armUnsupported"; then
    exec java -cp "$TESTROOT" dev.ikihat.mobile.FakeGuest -smp 1 "ikport=$4 ikkey=$5" -rejectArm
fi
exec "$TESTROOT/libguest.so" -smp 1 "ikport=$4 ikkey=$5 ikagg=$7"
FAKE
touch "$TESTROOT/libuml.so" "$TESTROOT/libstub.so"
chmod +x "$TESTROOT"/*.so
timeout 55s java -Djavax.net.ssl.trustStore="$TESTROOT/local.p12" -Djavax.net.ssl.trustStorePassword=test-local -cp "$TESTROOT" dev.ikihat.mobile.TestLink
