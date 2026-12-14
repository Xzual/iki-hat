#!/usr/bin/env bash
# Private offline device fixture inside a disposable ARM64 Linux VM.
# Usage: NDK=/path/to/android-ndk-r27c ./experiment.sh /absolute/scratch/directory
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd -P)
: "${NDK:?Set NDK to the absolute path of Android NDK r27c}"
work=${1:?Supply a scratch directory separate from the source tree}
case "$work" in /*) ;; *) echo "Use an absolute work path" >&2; exit 2 ;; esac
case "$work$NDK$here" in *[!a-zA-Z0-9_./-]*) echo "Use simple paths without spaces" >&2; exit 2 ;; esac
mkdir -p "$work"
cd "$work"
if [[ "$PWD" = / || "$PWD" = "$here" ]]; then exit 2; fi
tool=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin
test -x "$tool/aarch64-linux-android30-clang"
export TMPDIR=$PWD TREE=$PWD/linux O=$PWD/out ART=$PWD/artifacts
export API=30 JOBS=2 EXTRA_CONFIG=$here/n14.config
export PATH=$PWD/tools/usr/bin:$PATH
export BISON_PKGDATADIR=$PWD/tools/usr/share/bison M4=$PWD/tools/usr/bin/m4
mkdir -p cache test
fetch() {
    local url=$1 sum=$2 dest=$3
    if [[ ! -f $dest ]]; then
        curl --retry 3 -fsSL "$url" -o "$dest.part"
        mv "$dest.part" "$dest"
    fi
    printf '%s  %s\n' "$sum" "$dest" | sha256sum --check
}
packages() {
    local sum path dest
    while read -r sum path; do
        fetch "${DEBIAN_MIRROR:-https://deb.debian.org/debian}/$path" "$sum" "cache/${path##*/}"
        case "$path" in
          *_arm64.deb) dest=test/arm ;;
          *) dest=$2 ;;
        esac
        dpkg-deb -x "cache/${path##*/}" "$dest"
    done <"$here/$1.sha256"
}
commit=32e5e10b81d8882bdaf77b71e4106a941840c750
fetch "https://codeload.github.com/zalexdev/linux-um-arm64/tar.gz/$commit" \
    b58657d80497bbae80277652f66350da9b73b6462146a5d9902bbb8db96e31c3 cache/uml.tar.gz
packages build tools
if [[ ! -f .source-$commit ]]; then
    mkdir "$TREE"
    tar xzf cache/uml.tar.gz -C "$TREE" --strip-components=1
    touch ".source-$commit"
fi
# Compile the native kernel tools with the workstation's GCC. The ARM64 guest
# and stub still use the upstream compiler shim targeting NDK bionic API 30.
sed 's|HOSTCC=/usr/bin/clang HOSTCXX=/usr/bin/clang++|HOSTCC=/usr/bin/gcc HOSTCXX=/usr/bin/g++|' \
    "$TREE/tools/um-arm64/harness/build-bionic.sh" >build-bionic.sh
bash build-bionic.sh >build.log 2>&1 || { tail -40 build.log; exit 1; }
for option in STATIC_LINK PAGE_SIZE_16KB UML_ARM64 USBIP_VHCI_HCD RT2800USB RT2800USB_RT53XX UML_NET_VECTOR; do
    grep -qx "CONFIG_$option=y" "$O/.config"
done
if grep -Eq '^CONFIG_(HOSTFS|MCONSOLE|BLK_DEV_UBD|USBIP_HOST|MODULES)=y' "$O/.config"; then exit 1; fi
test -x "$ART/stub_exe_bionic"
sha256sum "$ART/linux-bionic" "$ART/stub_exe_bionic" "$O/.config"
packages test test/qemu
cd test
"$tool/aarch64-linux-android30-clang" -Wall -O2 -static -Wl,-z,max-page-size=16384 "$here/probe.c" -o probe
python3 "$here/pack.py"
export LD_LIBRARY_PATH=$PWD/qemu/usr/lib/x86_64-linux-gnu
timeout 110 qemu/usr/bin/qemu-system-aarch64 -L "$PWD/qemu/usr/share/qemu" \
    -machine virt,gic-version=3 -cpu max -accel tcg,thread=single -smp 1 -m 768 \
    -nodefaults -nic none -nographic -serial stdio -monitor none -no-reboot \
    -kernel arm/boot/vmlinuz-6.12.117+deb13-arm64 -initrd outer.gz \
    -append 'console=ttyAMA0 panic=-1 rdinit=/init quiet' </dev/null >boot.log 2>&1 \
    || { tail -40 boot.log; exit 1; }
for marker in 'uid=10001(' 'IKIHAT_UML_INIT_OK' 'IKIHAT_UML_USB_N14_ENUM_OK' 'probe rc=0' 'UML rc=0'; do
    grep -F "$marker" boot.log || { tail -40 boot.log; exit 1; }
done
if grep -E 'BUG:|WARNING:|Kernel panic' boot.log; then exit 1; fi
