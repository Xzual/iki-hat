#!/bin/sh
set -eu
cd "$(dirname "$0")"
dest=$(mktemp -d)
trap 'rm -rf "$dest"' EXIT
javac --release 8 -encoding UTF-8 -d "$dest" ../../src/dev/ikihat/mobile/FlowRouter.java FlowRouterTest.java
java -cp "$dest" dev.ikihat.mobile.FlowRouterTest
