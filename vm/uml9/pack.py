"""Build the isolated ARM64 development VM around exact Android runtime artifacts."""
import gzip
import sys
from pathlib import Path

here = Path(__file__).resolve().parent
contents = bytearray()


def add(name, mode, data=b"", major=0, minor=0):
    fields = (len(contents) + 1, mode, 0, 0, 1, 0, len(data), 0, 0, major, minor, len(name) + 1, 0)
    contents.extend(b"070701" + "".join("%08x" % i for i in fields).encode())
    contents.extend(name.encode() + b"\0")
    contents.extend(b"\0" * (-len(contents) % 4))
    contents.extend(data)
    contents.extend(b"\0" * (-len(contents) % 4))


for directory in ("bin", "dev", "proc", "sys", "etc", "tmp"):
    add(directory, 0o040755)
add("dev/console", 0o020600, b"", 5, 1)
add("dev/null", 0o020666, b"", 1, 3)
add("bin/sh", 0o120777, b"busybox")
for target, path in zip(("libuml.so", "libstub.so", "liblaunch.so", "busybox"), sys.argv[1:5]):
    add("bin/" + target, 0o100755, Path(path).read_bytes())
add("bin/host", 0o100755, Path("host").read_bytes())
add("root.gz", 0o100444, Path(sys.argv[5]).read_bytes())
init = (here / "outer").read_text()
for key, value in zip(("@HT@", "@AGG@"), sys.argv[6:8]):
    if value not in {"0", "1"}:
        raise ValueError(key)
    init = init.replace(key, value)
add("init", 0o100755, init.encode())
add("TRAILER!!!", 0)
contents.extend(b"\0" * (-len(contents) % 512))
Path("host.gz").write_bytes(gzip.compress(contents, compresslevel=1, mtime=0))
