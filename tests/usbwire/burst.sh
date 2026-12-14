#!/bin/sh
set -eu
cd "$(dirname "$0")"
classes=$(mktemp -d)
trap 'rm -rf "$classes"' EXIT
javac -encoding UTF-8 -d "$classes" android/hardware/usb/*.java TestBurst.java "${1:-../../src/dev/ikihat/mobile/UsbWire.java}"
java -ea -cp "$classes" TestBurst
if [ "$#" = 0 ]; then java -ea -cp "$classes" TestBurst --race; fi
