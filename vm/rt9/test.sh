#!/bin/sh
# SPDX-License-Identifier: GPL-2.0-or-later
# No device or network. Extract the actual kernel splitter, compile it with
# simple stand-ins for the kernel skb allocator and receiver.
set -eu
cd "$(dirname "$0")"
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
awk '/^\+static void rt2x00lib_n14_rxdone\(/ {copy=1}
     copy {if (substr($0,1,1)!="+") exit 1; print substr($0,2)}
     copy && /^\+}$/ {exit}' n14.patch >"$tmp/splitter.h"
test -s "$tmp/splitter.h"
# shellcheck disable=SC2086
"${CC:-cc}" -std=c11 -O1 -g -Wall -Wextra -Werror ${CFLAGS:-} \
    -I"$tmp" test.c -o "$tmp/test"
"$tmp/test"
