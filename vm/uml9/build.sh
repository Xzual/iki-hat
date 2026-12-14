#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-2.0-only
# NDK=/path/to/android-ndk-r27c ./build.sh /absolute/fresh/work
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd -P)
: "${NDK:?Set NDK to the absolute path of Android NDK r27c}"
work=${1:?Specify a fresh, absolute scratch directory}
case "$work" in /*) ;; *) echo "Use an absolute work path" >&2; exit 2 ;; esac
case "$work$NDK$here" in *[!a-zA-Z0-9_./-]*) echo "Use paths without spaces" >&2; exit 2 ;; esac
mkdir -p "$work"
cd "$work"
if [[ "$PWD" = / || "$PWD" = "$here" || -e linux || -e out || -e libuml.so ]]; then
    echo "A fresh scratch directory is needed for each configuration" >&2
    exit 2
fi
export NDK TMPDIR=$PWD TREE=$PWD/linux O=$PWD/out ART=$PWD/artifacts
export API=30 JOBS=2
unset KBUILD_BUILD_VERSION
export KBUILD_BUILD_TIMESTAMP='Thu Jan  1 00:00:00 UTC 1970'
export EXTRA_CONFIG=$here/../uml-arm64/n14.config
case "${2:-}" in
    '') ;;
    --test-radios)
        [[ ${PWD##*/} = test-build ]] || { echo "Use a separate test-build directory" >&2; exit 2; }
        EXTRA_CONFIG="$EXTRA_CONFIG $here/test/radios.config"
        ;;
    *) exit 2 ;;
esac
cache=${UML_CACHE:-$PWD/cache}
mkdir -p "$cache"
tool=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin
test -x "$tool/aarch64-linux-android30-clang"
fetch() {
    local url=$1 sum=$2 dest=$3
    if [[ ! -f $dest ]]; then
        curl --retry 3 -fsSL "$url" -o "$dest.part"
        mv "$dest.part" "$dest"
    fi
    printf '%s  %s\n' "$sum" "$dest" | sha256sum --check
}
commit=32e5e10b81d8882bdaf77b71e4106a941840c750
fetch "https://codeload.github.com/zalexdev/linux-um-arm64/tar.gz/$commit" \
    b58657d80497bbae80277652f66350da9b73b6462146a5d9902bbb8db96e31c3 "$cache/uml.tar.gz"
while read -r sum path; do
    fetch "${DEBIAN_MIRROR:-https://deb.debian.org/debian}/$path" "$sum" "$cache/${path##*/}"
    dpkg-deb -x "$cache/${path##*/}" tools
done <"$here/../uml-arm64/build.sha256"
mkdir linux
tar xzf "$cache/uml.tar.gz" -C linux --strip-components=1
patch --batch --fuzz=0 -d linux -p1 <"$here/android-elf.patch"
sh "$here/../rt9/apply.sh" "$TREE"
export PATH=$PWD/tools/usr/bin:$PATH
export BISON_PKGDATADIR=$PWD/tools/usr/share/bison M4=$PWD/tools/usr/bin/m4
sed 's|HOSTCC=/usr/bin/clang HOSTCXX=/usr/bin/clang++|HOSTCC=/usr/bin/gcc HOSTCXX=/usr/bin/g++|' \
    "$TREE/tools/um-arm64/harness/build-bionic.sh" >build-bionic.sh
# Match the third release link, including Linux's temporary unnumbered version.
mkdir -p "$O"
printf '2\n' >"$O/.version"
bash build-bionic.sh >build.log 2>&1 || { tail -40 build.log; exit 1; }
for option in STATIC_LINK PAGE_SIZE_16KB UML_ARM64 UML_NET_VECTOR USBIP_VHCI_HCD RT2800USB \
        RT2800USB_RT53XX CFG80211 MAC80211 CRYPTO_AES CRYPTO_CCM CRYPTO_GCM CRYPTO_CMAC \
        PROC_FS SYSFS TMPFS DEVTMPFS INET UNIX PACKET FW_LOADER; do
    grep -qx "CONFIG_$option=y" out/.config || { echo "Missing CONFIG_$option" >&2; exit 1; }
done
if grep -Eq '^CONFIG_(HOSTFS|MCONSOLE|BLK_DEV_UBD|USBIP_HOST|MODULES)=y' out/.config; then exit 1; fi
if [[ ${2:-} == --test-radios ]]; then
    grep -qx 'CONFIG_MAC80211_HWSIM=y' out/.config
    grep -qx 'CONFIG_NET_NS=y' out/.config
else
    grep -qx '# CONFIG_MAC80211_HWSIM is not set' out/.config
fi
"$tool/llvm-strip" --strip-debug -o libuml.so out/linux
cp out/arch/um/kernel/skas/stub_exe libstub.so
chmod 755 libuml.so libstub.so
python3 "$here/check-elf.py" libuml.so libstub.so
sha256sum libuml.so libstub.so out/.config
