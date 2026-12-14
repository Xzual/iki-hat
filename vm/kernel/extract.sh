#!/usr/bin/env bash
# Linux guest only. Run in an empty directory on Debian trixie with kmod.
set -euo pipefail
version=6.12.117+deb13-riscv64
package=linux-image-${version}_6.12.117-1_riscv64.deb
if [ ! -f linux.deb ]; then
    curl -fSL "https://deb.debian.org/debian/pool/main/l/linux/$package" -o linux.deb
fi
echo 'f5d9424b6f6a4518197202effc7e8eeaa90f8d73466c2dba2470f6ea7fb4f55c  linux.deb' | sha256sum -c -
dpkg-deb -x linux.deb deb
ln -sfn usr/lib deb/lib
depmod -b "$PWD/deb" "$version"
cp deb/boot/vmlinux-"$version" Image
dir=lib/modules/$version
mkdir -p "root/$dir"
echo '#!/bin/sh' > root/lib/load-kmod.sh
# Include realtek PHY, common WPA2 ciphers, virtual USB/IP host, Ralink RT53xx driver.
for name in realtek r8169 ccm ghash_generic gcm cmac michael_mic vhci_hcd rt2800usb; do
    modprobe -C /dev/null -d "$PWD/deb" -S "$version" --show-depends "$name"
done | awk '$1=="insmod" && !seen[$2]++ {print $2}' | while read -r src; do
    target="$dir/$(basename "$src" .xz)"
    xz -dc "$src" > "root/$target"
    echo "insmod /$target" >> root/lib/load-kmod.sh
done
chmod 755 root/lib/load-kmod.sh
# Optional, private VM transport. The guest loads these four unmodified
# modules only if the host explicitly sets ikvsock=1 on the command line.
echo '#!/bin/sh' > root/lib/load-vsock.sh
for name in virtio_mmio vmw_vsock_virtio_transport; do
    modprobe -C /dev/null -d "$PWD/deb" -S "$version" --show-depends "$name"
done | awk '$1=="insmod" && !seen[$2]++ {print $2}' | while read -r src; do
    target="$dir/$(basename "$src" .xz)"
    xz -dc "$src" > "root/$target"
    echo "insmod /$target" >> root/lib/load-vsock.sh
done
chmod 755 root/lib/load-vsock.sh
