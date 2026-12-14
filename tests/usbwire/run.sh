#!/bin/sh
# Host-only mock. Run with a JDK on PATH. Never include these stubs in the APK.
set -eu
cd "$(dirname "$0")"
classes=$(mktemp -d)
trap 'rm -rf "$classes"' EXIT
javac -encoding UTF-8 -d "$classes" android/hardware/usb/*.java TestWire.java TestStatus.java TestBurst.java TestAggregate.java ../../src/dev/ikihat/mobile/UsbWire.java
java -ea -cp "$classes" TestWire
timeout 20s java -ea -cp "$classes" TestStatus
timeout 30s java -ea -cp "$classes" TestAggregate
