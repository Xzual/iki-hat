#!/bin/sh
set -eu
cd "$(dirname "$0")"
dest=$(mktemp -d)
trap 'rm -rf "$dest"' EXIT
src=../../src/dev/ikihat/mobile
javac --release 8 -encoding UTF-8 -d "$dest" android/content/*.java android/net/*.java TestUpload.java "$src/Upload.java" "$src/Transfer.java"
timeout 12s java -cp "$dest" dev.ikihat.mobile.TestUpload
