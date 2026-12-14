#!/bin/sh
set -eu
cd "$(dirname "$0")"
dest=$(mktemp -d)
trap 'rm -rf "$dest"' EXIT
src=../../src/dev/ikihat/mobile
javac --release 8 -encoding UTF-8 -d "$dest" android/webkit/*.java TestWebFile.java BrowserIntegration.java ../TransferTest.java "$src/WebFile.java" "$src/Transfer.java"
java -cp "$dest" dev.ikihat.mobile.TestWebFile
java -cp "$dest" dev.ikihat.mobile.BrowserIntegration
