#!/bin/sh
set -eu
cd "$(dirname "$0")"
dest=$(mktemp -d)
trap 'rm -rf "$dest"' EXIT
src=../../src/dev/ikihat/mobile
javac --release 8 -encoding UTF-8 -d "$dest" "$src/Transfer.java" "$src/UsbSpeed.java" UsbSpeedTest.java
timeout 15s java -cp "$dest" dev.ikihat.mobile.UsbSpeedTest
