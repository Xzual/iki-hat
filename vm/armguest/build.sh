#!/bin/sh
# Build the ARM64 UML userspace in a dedicated local work directory.
set -eu
unset CDPATH
umask 077
work=${1:-/tmp/armfs9}
mkdir -p "$work"
work=$(cd "$work" && pwd -P)
cd "$(dirname "$0")/.."
CGO_ENABLED=0 GOOS=linux GOARCH=arm64 GOPROXY=off go build \
    -mod=vendor -trimpath -ldflags='-s -w -R 65536' \
    -o "$work/linkagent" linkagent.go vpn.go
python3 armguest/assemble.py "$work" "$work/linkagent"
