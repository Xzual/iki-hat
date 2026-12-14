#!/bin/sh
set -eu
build() {
 make -j3 USE_GUI=0 USE_RV32=0 USE_GDBSTUB=0 USE_VFIO=0 USE_SOUND=0 USE_LIB=0 USE_LTO=0 USE_NO_STACKTRACE=1 "$@"
}
if [ "${1:-}" = android ]; then
 export PATH="${NDK:-/tmp/android-ndk-r27c}/toolchains/llvm/prebuilt/linux-x86_64/bin:$PATH"
 build USE_ISOLATION=0 CC=aarch64-linux-android29-clang CXX=aarch64-linux-android29-clang++ STRIP=llvm-strip AR=llvm-ar OS=android ARCH=arm64 CFLAGS="-fPIE -O2" LDFLAGS="-pie -Wl,-z,max-page-size=16384 -llog"
else
 build
fi
