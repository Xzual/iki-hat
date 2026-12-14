#!/bin/sh
# Linux host, Python 3 and a JDK. Set --vm, --kernel, --initrd and --firmware
# to the x86_64 RVVM build and matching guest images when using other paths.
set -eu
tests=$(CDPATH='' cd "$(dirname "$0")" && pwd)
classes=$(mktemp -d)
trap 'rm -rf "$classes"' EXIT
javac -encoding UTF-8 -d "$classes" "$tests/GuestWire.java" \
   "$tests"/usbwire/android/hardware/usb/*.java \
   "$tests/../src/dev/ikihat/mobile/UsbWire.java"
python3 "$tests/guest_test.py" --java-bridge "$classes" "$@"
