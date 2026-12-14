#!/bin/sh
# Usage: NDK=/opt/android-ndk-r27c GO=/opt/go/bin/go ./build.sh /tmp/vm/libphone.so
set -eu
cd "$(dirname "$0")"
out=${1:-/tmp/vm/libphone.so}
GO=${GO:-/tmp/go/bin/go}
NDK=${NDK:-/tmp/android-ndk-r27c}
tool="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
export CC="$tool/aarch64-linux-android29-clang" GOOS=android GOARCH=arm64 CGO_ENABLED=1 GOTOOLCHAIN=local
mkdir -p "$(dirname "$out")"
"$GO" build -mod=vendor -trimpath -buildvcs=false -buildmode=c-shared \
  -ldflags='-s -w -buildid= -extldflags=-Wl,-z,max-page-size=16384,-z,relro,-z,now,-soname,libphone.so' -o "$out" .
"$tool/llvm-readelf" --dyn-syms -W "$out" | grep -F Java_dev_ikihat_mobile_PhoneStack_runNative
"$tool/llvm-readelf" --dyn-syms -W "$out" | grep -F android_setsocknetwork
"$tool/llvm-readelf" -lW "$out" | awk '/LOAD/{print; seen++; if($NF!="0x4000" && $NF!="0x10000") bad=1} END{exit bad || !seen}'
