#!/bin/sh
# SPDX-License-Identifier: GPL-3.0-or-later
set -eu
cd "$(dirname "$0")"
out=${1:-/tmp/launch9/liblaunch.so}
mkdir -p "$(dirname "$out")"
ndk=${NDK:-/tmp/android-ndk-r27c}/toolchains/llvm/prebuilt/linux-x86_64/bin
r=../rvvm
u=$r/src/util
if [ "${HOST:-0}" = 1 ]; then
    cc=${CC:-cc}
    set -- -pthread
else
    cc="$ndk/aarch64-linux-android30-clang"
    set -- -static -Wl,-z,max-page-size=16384
fi
"$cc" "$@" -std=gnu11 -O2 -fstack-protector-strong -D_FORTIFY_SOURCE=2 \
    -ffunction-sections -fdata-sections -Wl,--gc-sections -DUSE_NO_STACKTRACE \
    -I"$r/src" -I"$r/include" -I"$u" launch.c relay.c \
    "$u/utils.c" "$u/locking.c" "$u/rvtimer.c" "$u/atomics.c" "$u/threading.c" \
    "$u/vector.c" "$u/hashmap.c" "$u/blk_io.c" "$u/stacktrace.c" -o "$out"
if [ "${HOST:-0}" != 1 ]; then "$ndk/llvm-strip" "$out"; fi
