# ARM64 UML experiment

This standalone experiment checks whether a native ARM64 build of User-Mode Linux (UML) can load the USB-N14 driver and enumerate a simulated device. It runs outside the app. The APK and its existing guest are unchanged.

## Reproduce

Use Debian 13 amd64 with Android NDK r27c, Bash, GCC and G++, GNU Make, binutils, Python 3, Perl, coreutils, curl, ca-certificates, dpkg, file, tar, gzip and xz-utils. The test also uses the standard shared libraries needed by Debian's QEMU. Allow 4 GB of scratch space. Run as an ordinary user in a trusted build environment. Use a fresh scratch directory and paths without spaces.

```sh
NDK=/opt/android-ndk-r27c bash vm/uml-arm64/experiment.sh /tmp/ikihat-uml
```

The script checks download hashes, unpacks dependencies locally, builds with two jobs and runs the test. It requires no device, root access or KVM. The offline test VM has no network interface connected to the workstation. To reproduce without downloads, put the pinned GitHub archive at `cache/uml.tar.gz` in the scratch directory and all packages from the two manifests in `cache/` by basename. Set `DEBIAN_MIRROR` to a matching archive mirror if the pool rotates.

- [Source and build harness](https://github.com/zalexdev/linux-um-arm64/tree/32e5e10b81d8882bdaf77b71e4106a941840c750/tools/um-arm64) at commit `32e5e10b81d8882bdaf77b71e4106a941840c750`, based on Linux 7.2-rc4. The script changes the workstation compiler selection in a local copy of the harness. The target compiler remains NDK Clang for Android API 30.
- `n14.config` extends the ARM64 UML defaults. It builds in the virtual USB/IP host, cfg80211, mac80211, rt2x00 and rt2800usb with RT53xx support. The selected 16 KiB guest page size is designed for 4 KiB and 16 KiB hosts.
- Debian package checksums come from the signed trixie 13.8 amd64 and arm64 indexes. The build outputs stay in the scratch directory. No downloaded sources or binaries are included here.

## What passes

QEMU boots an ARM64 Debian Linux 6.12.117 kernel with 4 KiB pages. Its temporary initramfs launches the statically linked bionic UML kernel as UID 10001 with no-new-privileges. UML boots a second ARM64 initramfs and runs a loopback USB/IP fixture. All simulated USB writes affect the fixture's RAM. There is no connection to Android USB.

A pass requires both `IKIHAT_UML_INIT_OK` and `IKIHAT_UML_USB_N14_ENUM_OK` in `test/boot.log`, successful exits and no kernel BUG, WARNING or panic. The second marker requires MAC_CSR0 and EEPROM reads plus creation of `wlan0` for USB ID `0b05:17e8`. The test stops there. The fixture contains no radio firmware, regulatory database or credentials. Missing regulatory data and noninteractive console warnings may appear. The test cannot demonstrate scanning, association, physical throughput or Android compatibility.

## Remaining work before a phone trial

1. Build a trusted ARM64 initramfs containing the matching Wi-Fi firmware, wireless tools, DHCP client and link agent. The existing RISC-V executables cannot run on this guest. Test a private vector network transport with an inherited descriptor restricted to the app's authenticated local channel. The fixture currently uses only guest loopback.
2. Keep the experiment opt-in and separate from the current runtime. Retain the current ABI and minimum SDK for the app. Gate the experiment on ARM64 and API 30 or newer. Install the kernel and its matching stub in the package's native library directory. Use private scratch paths, no host filesystem mounts, no externally reachable services and the existing Android USB permission flow. Treat code running under the app UID as trusted. UML alone is insufficient for running untrusted guest software.
3. Run a bounded self-test in the actual app sandbox before sharing USB access or Wi-Fi credentials. Android SELinux, inherited syscall filters, process limits, executable mapping rules and page size can all affect startup. The upstream static kernel currently has a writable and executable ELF load segment. Review that layout and test policy compatibility. Preserve all OS restrictions and use the existing guest on unsupported devices.
4. Verify clean shutdown of child processes, descriptor closure, physical unplug and reconnect, and loss of permissions. Then test the SM-A155F with its actual adapter and compare measured download rates, memory, battery and stability. This ARM64 port is an experimental kernel fork. Review updates and provide the complete corresponding sources and license notices before distributing any kernel or userspace binary.
