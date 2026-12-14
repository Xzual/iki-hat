#!/bin/sh
set -eu
cd "$(dirname "$0")"
dest=$(mktemp -d)
trap 'rm -rf "$dest"' EXIT
src=../../src/dev/ikihat/mobile
javac --release 8 -encoding UTF-8 -d "$dest" "$src/Transfer.java" ResumeTest.java
java -cp "$dest" dev.ikihat.mobile.ResumeTest "$dest" interrupt
java -cp "$dest" dev.ikihat.mobile.ResumeTest "$dest"
