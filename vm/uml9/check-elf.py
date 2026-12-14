#!/usr/bin/env python3
"""Validate the two ARM64 executables before copying into nativeLibraryDir."""
import struct
import sys
from pathlib import Path


def check(path):
    data = path.read_bytes()

    def require(valid, reason):
        if not valid:
            raise SystemExit(f"{path} failed validation ({reason})")

    require(data[:6] == b"\x7fELF\x02\x01", "ELF64 little endian")
    kind, arch, _, entry, start = struct.unpack_from("<HHIQQ", data, 16)
    require((kind, arch) == (2, 183), "ARM64 executable")
    step, count = struct.unpack_from("<HH", data, 54)
    executable = []
    regions = []
    for i in range(count):
        tag, flags, offset, va, _, size, memory, align = struct.unpack_from(
            "<IIQQQQQQ", data, start + step * i)
        require(tag != 3, "dynamic interpreter")
        if tag == 0x6474e551:
            require(not flags & 1, "executable stack")
        if tag != 1:
            continue
        require(align >= 16384 and (va - offset) % 16384 == 0, "16 KiB load alignment")
        require(size <= memory and offset + size <= len(data), "load size")
        require(flags & 3 != 3, "writable executable load")
        if flags & 1:
            executable.append((va, va + size))
        regions.append((va // 16384, (va + memory + 16383) // 16384))
    require(any(lo <= entry < hi for lo, hi in executable), "entry point")
    regions.sort()
    require(all(a[1] <= b[0] for a, b in zip(regions, regions[1:])), "overlapping pages")
    # Bionic places exit() in .text.exit. Placing it on writable pages would
    # allow startup and then crash on shutdown. Check all code, not just entry.
    shoff = struct.unpack_from("<Q", data, 40)[0]
    shstep, shcount = struct.unpack_from("<HH", data, 58)
    for i in range(shcount):
        flags, va, _, size = struct.unpack_from("<QQQQ", data, shoff + shstep * i + 8)
        if size and flags & 6 == 6:
            require(any(lo <= va and va + size <= hi for lo, hi in executable), "code outside RX")
    print(f"Verified ARM64 loads, entry, stack and code sections for {path}")


for name in sys.argv[1:]:
    check(Path(name))
