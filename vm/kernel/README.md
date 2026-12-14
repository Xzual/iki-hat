# Linux guest, RISC-V 64

The phone boots no modified kernel. An emulated guest runs the Debian trixie
Linux 6.12.117-1 kernel with unmodified binary modules from the same build.
See COPYRIGHT and GPL-2.txt for licensing. The original Debian package is
[linux-image-6.12.117+deb13-riscv64](https://deb.debian.org/debian/pool/main/l/linux/linux-image-6.12.117+deb13-riscv64_6.12.117-1_riscv64.deb).
Its SHA-256 was checked against Debian's signed trixie index. The relevant
kernel build options are in config-6.12.117+deb13-riscv64.

Run `bash /path/to/extract.sh` in an empty directory with trixie curl, dpkg,
xz-utils and kmod installed. It creates `Image` and a `root/` directory for
the guest initramfs. Verify by running `sha256sum -c /path/to/SHA256SUMS` in
the same directory. The script keeps the module signatures intact, expands
the .xz files and writes the module load order to /lib/load-kmod.sh. The
system needs insmod in PATH, devtmpfs, sysfs and proc mounted during boot.

Corresponding source is supplied as the following Debian source package.
Extract it with `dpkg-source -x linux_6.12.117-1.dsc` in a directory with
both tarballs. Debian packaging and kernel configuration files are included.
The archive is also available from [Debian](https://deb.debian.org/debian/pool/main/l/linux/).

* linux_6.12.117-1.dsc
* linux_6.12.117.orig.tar.xz (SHA-256 77cf7a48a73aeaa7cf4f94cb6d17f8fe545bf33a5dd8a56d6428db3a54645c74)
* linux_6.12.117-1.debian.tar.xz (SHA-256 e3f3bec0723f780d9ef2a2b3215aea25d34c61cd884f1f858c9708a846c4f8f9)

The rt2800usb USB alias table includes vendor 0b05 and product 17e8.
The guest driver uses rt2870.bin firmware. The 26-module load list includes
the virtual USB host, USB/IP core, Ralink and 802.11 subsystems, encryption
modules, and the Realtek NIC and PHY used for the emulated control link.

A separate test-only Linux guest can use mac80211_hwsim to simulate two
Wi-Fi radios in isolation. See tests/guest_wifi_test.py. This test cannot
measure real USB or Wi-Fi compatibility, speed or battery use.

## Offline Wi-Fi test

With the kernel, guest root tree and desktop-compatible RVVM built, make
Go 1.24, OpenSSL and JDK 17 available on PATH. From the source root run

```
python3 tests/guest_wifi_test.py
python3 tests/guest_wifi_test.py --java
```

Use --help to set alternate work paths. Test-only Alpine riscv64 utilities
are downloaded and hash-checked at setup. The test inserts mac80211_hwsim
and creates two synthetic radios inside the isolated guest. It runs an
access point, a DHCP and DNS service, and an OpenSSL TLS server within that
guest. The guest agent uses the synthetic radio in place of USB attachment.
The TLS endpoint serves a random file of 262144 bytes over the guest proxy.
A fresh certificate is trusted only by the test client. The Python variant
communicates directly with the guest. The Java variant reuses the Android
and USB stubs under tests/link while calling the production Link and
Transfer classes on the desktop JVM. Neither test uses an actual access
point or a WAN connection.

## Optional guest-to-host VSOCK

The Debian kernel has VirtIO MMIO and VM sockets available as loadable
modules. `extract.sh` expands four additional modules from the same checked
package into `root/lib/modules/6.12.117+deb13-riscv64`. Their load order is
written to `root/lib/load-vsock.sh`. The original 26 modules and their checksums
stay unchanged. To verify the optional files, run in the extraction directory:

```sh
sha256sum -c <<'SUMS'
875ebfd4b82b7d25abecbbfbb748455fc3c2534e7cf17facc0a01e1bfd61acaa  root/lib/load-vsock.sh
dd42300ace595fe3ec752ec9b2d3cae9a5e183da60cfd6b02e4db948b01316e8  root/lib/modules/6.12.117+deb13-riscv64/virtio_mmio.ko
8309d57aebb9b2b887ecac4421b35d5acbd8c1d08b69d3050c2e1deabd54f79f  root/lib/modules/6.12.117+deb13-riscv64/vsock.ko
af10752be5f04ca33d594482fb30e5ea2d73c0ed15d0817bdec6611dfaa482c2  root/lib/modules/6.12.117+deb13-riscv64/vmw_vsock_virtio_transport_common.ko
7170915e096909ba3716c30a2e51a1e90081f4282c94eb204029eb995b59bbc8  root/lib/modules/6.12.117+deb13-riscv64/vmw_vsock_virtio_transport.ko
SUMS
```

Only the guest processes these modules. With `ikvsock=1` in the guest
kernel command line, init loads them before starting the link agent.
The VM must provide a VirtIO MMIO socket device in the device tree.
The guest attempts a local stream to host CID 2 on the ephemeral port
specified by `ikport`. If the transport is unavailable or connect times out,
the agent uses the virtual Ethernet route for the entire session. The
existing TCP path is also the default when the flag is absent.

The host identifies the selected transport from the authenticated
`VCTL` or `CTL` greeting. All subsequent `USB` and `DATA` channels
use that same transport. Established sessions never switch on failure.
Control and data sockets use nonblocking I/O with Go deadlines. For
USB/IP, the agent hands a blocking stream descriptor to Debian's
`vhci_hcd`, which takes a reference to the socket during attachment.
