#!/usr/bin/env bash
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd -P)
: "${NDK:?Android NDK r27c full path}"
: "${LAB:?Absolute path to the scratch work directory of vm/uml-arm64/experiment.sh}"
: "${UML9:?Directory containing libuml.so and libstub.so}"
: "${LAUNCH:?Full path to ARM64 liblaunch.so}"
: "${ROOT_GZ:?Full path to the ARM64 root.gz}"
work=${1:?Supply an empty scratch work directory}
mkdir -p "$work"
cd "$work"
export TMPDIR=$PWD
testdir=$LAB/test
flags=()
markers=(TEST_CTL TEST_USB TEST_DRIVER TEST_WLAN IKIHAT_UML9_ENUM_OK)
if [[ ${RADIO_TEST:-0} == 1 ]]; then
    grep -qx 'CONFIG_MAC80211_HWSIM=y' "$UML9/out/.config"
    flags=(-DRADIO_TEST)
    markers=(TEST_CTL TEST_WLAN TEST_SCAN TEST_READY TEST_STATS IKIHAT_UML9_BRIDGE_OK)
fi
"$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android30-clang" \
    -D_GNU_SOURCE "${flags[@]}" -Wall -Werror -O2 -static -ffunction-sections -Wl,--gc-sections \
    -Wl,-z,max-page-size=16384 "$here/host.c" -o host
python3 "$here/pack.py" "$UML9/libuml.so" "$UML9/libstub.so" "$LAUNCH" \
    "$testdir/arm/usr/bin/busybox" "$ROOT_GZ" "${HT:-0}" "${AGG:-0}"
export LD_LIBRARY_PATH=$testdir/qemu/usr/lib/x86_64-linux-gnu
timeout 110 "$testdir/qemu/usr/bin/qemu-system-aarch64" -L "$testdir/qemu/usr/share/qemu" \
    -machine virt,gic-version=3 -cpu "${CPU:-max}" -accel tcg,thread=single -smp 1 -m 1024 \
    -nodefaults -nic none -nographic -serial stdio -monitor none -no-reboot \
    -kernel "${HOST_KERNEL:-$testdir/arm/boot/vmlinuz-6.12.117+deb13-arm64}" -initrd host.gz \
    -append 'console=ttyAMA0 panic=-1 rdinit=/init quiet' </dev/null >boot.log 2>&1 \
    || { tail -40 boot.log; exit 1; }
for marker in 'uid=10001(' "${markers[@]}" 'TEST_HOST_EXIT 0'; do
    grep -F "$marker" boot.log || { tail -40 boot.log; exit 1; }
done
if grep -E 'BUG:|WARNING:|Kernel panic' boot.log; then exit 1; fi
