#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
# Linux host. Set SANITIZE=0 if the compiler lacks ASan/UBSan.
set -eu
rvvm=$(CDPATH= cd -- "$(dirname -- "$0")/../../vm/rvvm" && pwd)
tmp=$(mktemp -d "${TMPDIR:-/tmp}/ih-stream.XXXXXXXX")
trap 'rm -r -- "$tmp"' EXIT
set -- -std=gnu11 -g -O1 -pthread -ffunction-sections -fdata-sections -Wl,--gc-sections
if [ "${SANITIZE:-1}" = 1 ]; then
    set -- "$@" -fsanitize=address,undefined -fno-sanitize-recover=all
fi
"${CC:-cc}" "$@" -I"$rvvm/src" -I"$rvvm/include" "$(dirname -- "$0")/stream.c" -o "$tmp/stream"
"$tmp/stream"
