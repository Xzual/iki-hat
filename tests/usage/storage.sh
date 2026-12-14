#!/bin/sh
# Use the same API 37 workspace as tests/vpnstats/run.sh with regenerated resources.
set -eu
cd "$(dirname "$0")"
: "${ROBO_DIR:?set absolute Robolectric workspace}" "${ANDROID_JAR:?set absolute android.jar path}"
dest=$(mktemp -d)
trap 'rm -rf "$dest"' EXIT
CLASSPATH="$dest:$ROBO_DIR/lib/*:$ROBO_DIR/classes:$ANDROID_JAR"
export CLASSPATH
javac -encoding UTF-8 -d "$dest" StorageTest.java ../vpnstats/VpnStatsTest.java ../../src/dev/ikihat/mobile/*.java "${RESOURCES:-$ROBO_DIR/generated/R.java}"
"${JAVA21:-java}" --add-opens=java.base/java.io=ALL-UNNAMED -Drobolectric.dependency.dir="$ROBO_DIR" -Drobolectric.offline=true org.junit.runner.JUnitCore dev.ikihat.mobile.StorageTest dev.ikihat.mobile.VpnStatsTest
