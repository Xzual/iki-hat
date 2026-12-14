"""Create two gzip newc initramfs archives entirely in the scratch directory."""

import gzip
from pathlib import Path

HERE = Path(__file__).resolve().parent


def archive(init, files):
    out = bytearray()

    def entry(name, mode, content=b"", major=0, minor=0):
        fields = (len(out) + 1, mode, 0, 0, 1, 0, len(content), 0, 0,
                  major, minor, len(name) + 1, 0)
        out.extend(b"070701" + "".join("%08x" % x for x in fields).encode())
        out.extend(name.encode() + b"\x00")
        out.extend(b"\x00" * (-len(out) % 4))
        out.extend(content)
        out.extend(b"\x00" * (-len(out) % 4))

    for directory in ("bin", "dev", "proc", "sys", "tmp", "etc", "run", "root"):
        entry(directory, 0o040755)
    entry("dev/console", 0o020600, b"", 5, 1)
    entry("dev/null", 0o020666, b"", 1, 3)
    entry("bin/busybox", 0o100755, Path("arm/usr/bin/busybox").read_bytes())
    entry("bin/sh", 0o120777, b"busybox")
    entry("init", 0o100755, (HERE / init).read_bytes())
    for name, source in files.items():
        entry(name, 0o100755, Path(source).read_bytes())
    entry("TRAILER!!!", 0)
    out.extend(b"\x00" * (-len(out) % 512))
    return gzip.compress(out, compresslevel=1, mtime=0)


Path("guest.gz").write_bytes(archive("inner", {"bin/probe": "probe"}))
Path("outer.gz").write_bytes(archive("outer", {
    "guest.gz": "guest.gz",
    "bin/stub": "../artifacts/stub_exe_bionic",
    "bin/uml": "../artifacts/linux-bionic",
}))
