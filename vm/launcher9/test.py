#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Linux host test. Substitute a synthetic Ethernet client for the UML executable."""
import os
from pathlib import Path
import select
import shutil
import socket
import struct
import subprocess as sp
import sys
import tempfile
import time

KEY = "0123456789abcdef" * 2
MAC = bytes.fromhex("020000000002")
GW = bytes.fromhex("000897dec0de")
SRC = socket.inet_aton("10.245.77.2")
DST = socket.inet_aton("10.245.77.1")
DATA = bytes(range(251)) * 30


def arg(k):
    return next(s.split("=", 1)[1] for s in sys.argv[1:] if s.startswith(k + "="))


def fake_uml():
    assert os.getcwd() == os.environ["HOME"] == os.environ["TMPDIR"]
    assert arg("ikkey") == KEY
    assert arg("ikht") == "1" and arg("rt2800usb.n14_rxagg") == "1"
    print("do not leak ikkey=" + KEY)
    print("do not leak " + KEY, file=sys.stderr)
    print("READY", os.getpid(), flush=True)

    port = int(arg("ikport"))
    vec = dict(kv.split("=") for kv in arg("vec0:transport").split(",")[1:])
    assert vec["mac"] == MAC.hex(":") and vec["mtu"] == "1500"
    nic = socket.socket(fileno=int(vec["fd"]))
    nic.settimeout(3)
    arp = bytes.fromhex("000108000604")
    nic.send(b"\xff" * 6 + MAC + b"\x08\x06" + arp + b"\0\1" + MAC + SRC + bytes(6) + DST)
    assert nic.recv(1600) == MAC + GW + b"\x08\x06" + arp + b"\0\2" + GW + DST + MAC + SRC

    def send(flags, seq, ack=0, payload=b"", ip=DST, dport=port, proto=6):
        tcp = struct.pack("!HHIIBBHHH", 42001, dport, seq, ack, 0x50, flags, 65535, 0, 0)
        hdr = struct.pack("!BBHHHBBH", 0x45, 0, 40 + len(payload), 0, 0x4000, 64, proto, 0)
        nic.send(GW + MAC + b"\x08\0" + hdr + SRC + ip + tcp + payload)

    send(2, 500, dport=int(os.environ["WRONG_PORT"]))
    send(2, 500, ip=socket.inet_aton("127.0.0.1"))
    send(2, 500, proto=17)
    assert not select.select([nic], [], [], 0.2)[0]
    send(2, 500)
    pkt = nic.recv(1600)
    src, dest, seq, ack, _, flags = struct.unpack_from("!HHIIBB", pkt, 34)
    assert pkt[:12] == MAC + GW and (src, dest, ack, flags) == (port, 42001, 501, 18)
    ack = (seq + 1) & 0xffffffff
    send(16, 501, ack)
    send(24, 501, ack, b"hello")
    got = bytearray()
    while len(got) < len(DATA):
        pkt = nic.recv(1600)
        assert 54 <= len(pkt) <= 1514
        body = pkt[34 + (pkt[46] >> 4) * 4:]
        if body and struct.unpack_from("!I", pkt, 38)[0] == ack:
            got += body
            ack = (ack + len(body)) & 0xffffffff
            send(16, 506, ack)
    assert got == DATA
    print("PASS", flush=True)
    time.sleep(20)


def line(proc):
    assert select.select([proc.stdout], [], [], 5)[0], "launcher timed out"
    text = proc.stdout.readline().decode().strip()
    assert KEY not in text and "do not leak" not in text, "launcher exposed key"
    return text


def listener():
    sock = socket.socket()
    sock.bind(("127.0.0.1", 0))
    sock.listen(2)
    sock.settimeout(4)
    return sock


def run():
    src = Path(__file__).resolve()
    with tempfile.TemporaryDirectory() as d, listener() as good, listener() as bad:
        work = Path(d)
        exe = work / "launch"
        sp.run(["sh", str(src.parent / "build.sh"), str(exe)],
               check=True, env=dict(os.environ, HOST="1"))
        fake = work / ("libuml_" + "A" * 121 + ".so")
        shutil.copyfile(src, fake)
        fake.chmod(0o700)
        cmd = [str(exe), str(fake), str(fake), str(fake),
               str(good.getsockname()[1]), KEY, "1", "1"]
        env = dict(os.environ, WRONG_PORT=str(bad.getsockname()[1]))
        for index, value in [(4, "42"), (4, "65536"), (5, "a" * 33), (6, "2"),
                             (7, "1 a=1"), (2, "../stub")]:
            invalid = cmd.copy()
            invalid[index] = value
            proc = sp.run(invalid, cwd=d, capture_output=True, timeout=3)
            assert proc.returncode != 0 and KEY.encode() not in proc.stdout + proc.stderr
        for terminate in [False, True]:
            with sp.Popen(cmd, stdin=sp.PIPE, stdout=sp.PIPE, stderr=sp.STDOUT, bufsize=0,
                          cwd=d, env=env) as proc:
                try:
                    status = line(proc).split()
                    assert status[0] == "READY", status
                    pid = int(status[1])
                    conn, _ = good.accept()
                    with conn:
                        conn.settimeout(3)
                        assert conn.recv(5, socket.MSG_WAITALL) == b"hello"
                        conn.sendall(DATA)
                        assert line(proc) == "PASS"
                        assert not select.select([bad], [], [], 0)[0]
                        if terminate:
                            proc.terminate()
                        else:
                            proc.stdin.close()
                        proc.wait(timeout=3)
                        assert not Path(f"/proc/{pid}").exists(), "guest still alive"
                        assert KEY.encode() not in proc.stdout.read()
                finally:
                    if proc.poll() is None:
                        proc.kill()
    print("PASS launcher ARP, TCP segments, endpoint restriction, log redaction, stdin EOF, SIGTERM")


if __name__ == "__main__":
    if len(sys.argv) > 1 and sys.argv[1].startswith("mem="):
        fake_uml()
    else:
        run()
