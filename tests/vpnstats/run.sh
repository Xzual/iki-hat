#!/bin/sh
# Use the same offline Robolectric 4.18.1 layout as the UI checks. ROBO_DIR
# contains lib/*.jar, generated/R.java, the API 37 instrumented jar, and
# classes/com/android/tools/test_config.properties pointing at the test APK.
set -eu
cd "$(dirname "$0")"
: "${ROBO_DIR:?set absolute Robolectric workspace}" "${ANDROID_JAR:?set absolute android.jar path}"
dest=$(mktemp -d)
trap 'rm -rf "$dest"' EXIT
CLASSPATH="$dest:$ROBO_DIR/lib/*:$ROBO_DIR/classes:$ANDROID_JAR"
export CLASSPATH
javac -encoding UTF-8 -d "$dest" VpnStatsTest.java ../../src/dev/ikihat/mobile/*.java "$ROBO_DIR/generated/R.java"
"${JAVA21:-java}" --add-opens=java.base/java.io=ALL-UNNAMED -Drobolectric.dependency.dir="$ROBO_DIR" -Drobolectric.offline=true org.junit.runner.JUnitCore dev.ikihat.mobile.VpnStatsTest
