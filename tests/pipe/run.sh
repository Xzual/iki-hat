#!/bin/sh
# JVM only: in-process loopback peers, no Android device or external network.
set -eu
cd "$(dirname "$0")"
dest=$(mktemp -d)
trap 'rm -rf "$dest"' EXIT
src=../../src/dev/ikihat/mobile
javac --release 8 -encoding UTF-8 -d "$dest" "$src/FlowRouter.java" "$src/PacketPipe.java" PipeTest.java
timeout 30s java -cp "$dest" dev.ikihat.mobile.PipeTest
