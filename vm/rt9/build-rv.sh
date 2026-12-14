#!/bin/sh
# SPDX-License-Identifier: GPL-2.0-or-later
# Offline cross-build for the exact Debian guest, never for the Android kernel.
set -eu
here=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
cache=$(CDPATH= cd -- "${1:?pass the directory of verified Debian inputs}" && pwd)
mkdir -p "${2:?pass output directory}"
out=$(CDPATH= cd -- "$2" && pwd)
(cd "$cache" && sha256sum -c "$here/inputs.sha256")
work=$(mktemp -d "$out/work.XXXXXXXX")
trap 'rm -rf "$work"' EXIT
cd "$work"
while read -r hash name; do
    case "$name" in
        *.deb) dpkg-deb -x "$cache/$name" tools ;;
    esac
done < "$here/inputs.sha256"
rel=drivers/net/wireless/ralink/rt2x00
tar -xf "$cache/linux_6.12.117.orig.tar.xz" "linux-6.12.117/$rel"
sh "$here/apply.sh" "$work/linux-6.12.117"
mv "linux-6.12.117/$rel" module
# Preserve upstream composition of the library, build only the two modified modules.
sed -i '/^obj-.*RT2X00_LIB)\|^obj-.*RT2800USB)/b; /^obj-/d' module/Makefile
hdr="$work/tools/usr/src/linux-headers-6.12.117+deb13-riscv64"
printf 'include %s/tools/usr/src/linux-headers-6.12.117+deb13-common/Makefile\n' "$work" > "$hdr/Makefile"
export PATH="$work/tools/usr/bin:$PATH" TMPDIR="$work"
export LD_LIBRARY_PATH="$work/tools/usr/lib/x86_64-linux-gnu"
make -j"${JOBS:-2}" -C "$hdr" M="$work/module" ARCH=riscv \
    CROSS_COMPILE=riscv64-linux-gnu- CC=riscv64-linux-gnu-gcc-14 CONFIG_DEBUG_INFO_BTF_MODULES= \
    KCFLAGS="-ffile-prefix-map=$work=/build/ikihat-n14" modules
# The other rt2x00 modules are unmodified Debian binaries. Check every
# exported ABI version they could expect, plus the new private entry point.
awk '
NR==FNR { if ($3 ~ /\/rt2x00lib$/) { expected[$2]=$1; n++ } next }
$2 in expected { if ($1 != expected[$2]) bad=1; delete expected[$2] }
$2 == "rt2x00lib_n14_rx_init" { extra=1 }
END {
  for (symbol in expected) bad=1
  if (!n || bad || !extra) exit 1
  print n, "stock rt2x00lib symbol versions match"
}' "$hdr/Module.symvers" module/Module.symvers
for name in rt2x00lib.ko rt2800usb.ko; do
    riscv64-linux-gnu-strip --strip-debug "module/$name"
    install -m 0644 "module/$name" "$out/$name"
done
(cd "$out" && sha256sum rt2x00lib.ko rt2800usb.ko)
