#!/bin/sh
# Local JVM only. This isolates decoder CPU, without radio, ART or TUN costs.
# Supply the path to a baseline PacketPipe.java as $1 for A/B comparisons.
set -eu
src=$(dirname "$0")
implementation=${1:-$src/../../src/dev/ikihat/mobile/PacketPipe.java}
dest=$(mktemp -d)
trap 'rm -rf "$dest"' EXIT
javac --release 8 -encoding UTF-8 -d "$dest" "$implementation" "$src/ReadBench.java"
java -Xms256m -Xmx256m -cp "$dest" dev.ikihat.mobile.ReadBench
