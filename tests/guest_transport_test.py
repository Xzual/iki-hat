#!/usr/bin/env python3
"""Offline guest transport A/B test, one vCPU, identical kernel and initramfs.

  python3 tests/guest_transport_test.py --mode tcp --cache /path/to/test-apks
  python3 tests/guest_transport_test.py --mode both --vm /path/to/new/rvvm \
      --cache /path/to/test-apks --boots 2

Requires the guest_wifi_test.py hostapd and dnsmasq APKs in a local cache,
a built guest root and the matching extracted kernel tree. No downloads,
physical USB hardware, real Wi-Fi or TUN device. Throughput is decimal MB/s
of verified payload. Echo and stream reproduce the in-app 16 x 16 KiB
round trip and 1 MiB receive tests. Download and upload time the proxy
after its TCP handshake. VPN download starts after the simulated client's
handshake and includes any remaining tunnel setup. All three Wi-Fi flows
must increase wlan0 byte counters by at least the payload size. The AP
runs inside the same VM on its own hwsim radio in a separate network
namespace. Software radio, plaintext TCP and host CPU costs differ from
an Android phone. Each boot excludes one warmup pass from the medians.
"""
import argparse
import hashlib
import io
import lzma
import os
from pathlib import Path
import secrets
import shutil
import socket
from statistics import median
import struct
import subprocess
import tarfile
import tempfile
import time

from guest_wifi_test import PACKAGES, PRE, PSK, ROOT, line, pack
from guest_vpn_test import ANSWER, CLIENT, HALF, checksum, read_n

MIB = 1 << 20


def build(work, args, payload):
    root = work / 'root'
    shutil.copytree(args.root, root, symlinks=True)
    for name, (path, digest) in PACKAGES.items():
        if Path(path).name not in ('hostapd', 'dnsmasq'):
            continue
        data = (args.cache / name).read_bytes()
        if hashlib.sha256(data).hexdigest() != digest:
            raise ValueError('fixture checksum mismatch for ' + name)
        with tarfile.open(fileobj=io.BytesIO(data), mode='r:gz') as archive:
            target = root / 'sbin' / Path(path).name
            target.write_bytes(archive.extractfile(path).read())
            target.chmod(0o755)

    hwsim = next((args.kernel / 'deb/usr/lib/modules').rglob('mac80211_hwsim.ko.xz'))
    (root / 'lib/mac80211_hwsim.ko').write_bytes(lzma.decompress(hwsim.read_bytes()))
    (root / 'etc/passwd').write_text('root:x:0:0:root:/:/bin/sh\n')
    (root / 'etc/group').write_text('root:x:0:\n')
    init = root / 'init'
    boot = init.read_text()
    radios, ap = PRE.split('ifconfig wlan1', 1)
    if boot.count('ifconfig lo up') != 1:
        raise ValueError('guest init changed')
    init.write_text(boot.replace('ifconfig lo up', 'ifconfig lo up\n' + radios))
    script = 'set -e\nwhile [ ! -f /tmp/radio-ready ]; do sleep 0.05; done\n'
    script += 'ifconfig lo up\nifconfig wlan1' + ap.split('(cd /test', 1)[0]
    script = script.replace('hw_mode=g', 'hw_mode=g\nieee80211n=1\nwmm_enabled=1\nht_capab=[SHORT-GI-20]')
    (root / 'test').mkdir()
    (root / 'test/ap').write_text(script + '\nexec /linkagent fixture-ap\n')
    (root / 'test/payload').write_bytes(payload)

    src = (ROOT / 'vm/linkagent.go').read_text()
    if src.count('if !attach() {') != 1:
        raise ValueError('guest attach hook changed')
    (work / 'linkagent.go').write_text(src.replace('if !attach() {', 'if !fixtureAttach() {'))
    shutil.copy(ROOT / 'vm/vpn.go', work)
    shutil.copy(Path(__file__).with_name('guest_transport_fixture.go'), work)
    subprocess.run([args.go, 'build', '-mod=vendor', '-trimpath', '-ldflags=-s -w',
                    '-o', root / 'linkagent', *sorted(work.glob('*.go'))],
                   cwd=ROOT / 'vm', check=True, env=dict(os.environ, GOARCH='riscv64',
                   GOOS='linux', CGO_ENABLED='0', GOTOOLCHAIN='local', GOPROXY='off'))
    pack(root, work / 'test.gz')


def expect(got, expected, label):
    if got != expected:
        raise AssertionError(label)


def bridge(connect, payload):
    # Exactly the in-app local bridge protocol, including its initial echo.
    block = 16384
    with connect(b'B') as sock:
        if not line(sock).startswith('LOCAL '):
            raise AssertionError('bridge unavailable')
        start = time.perf_counter()
        for i in range(16):
            buf = payload[i*block:(i+1)*block]
            sock.sendall(buf)
            expect(read_n(sock, block), buf, 'echo mismatch')
        elapsed = time.perf_counter() - start
        expected = b''.join(bytes([i]) + buf[1:] for i in range(64))
        begin = time.perf_counter()
        sock.sendall(b'S')
        data = read_n(sock, MIB)
        duration = time.perf_counter() - begin
        expect(data, expected, 'bridge stream mismatch')
        return {'echo': block * 16 / elapsed / 1e6, 'stream': MIB / duration / 1e6}


def counters(connect):
    with connect(b'S') as sock:
        with sock.makefile('rb') as reader:
            stats = reader.readline(2048).split()
        if len(stats) < 11 or stats[0] != b'STATS':
            raise AssertionError('missing guest statistics')
        return int(stats[7]), int(stats[8])


def transfer(connect, payload, upload):
    before = counters(connect)
    with connect(b'P') as sock:
        sock.sendall(b'192.168.201.1\n')
        expect(line(sock), 'OK', 'proxy connection failed')
        start = time.perf_counter()
        if upload:
            sock.sendall(b'P')
            sock.sendall(payload)
            expect(line(sock), 'OK', 'AP upload mismatch')
        else:
            sock.sendall(b'G')
            data = read_n(sock, len(payload))
        elapsed = time.perf_counter() - start
        if not upload:
            expect(data, payload, 'download mismatch')
    after = counters(connect)
    lane = 1 if upload else 0
    change = after[lane] - before[lane]
    if before[lane] < 0 or change < len(payload):
        raise AssertionError(f'payload bypassed wlan0, delta {change}')
    return len(payload) / elapsed / 1e6


def vpn_download(sock, payload, port):
    """Read the same AP fixture via one simulated VPN client, without a host TUN."""
    def send(seq, ack, flags, body=b''):
        # Advertise the guest tunnel's MTU minus IPv4 and TCP headers.
        opt = struct.pack('!BBH', 2, 4, 1360) if flags == 2 else b''
        header = struct.pack('!HHIIBBHHH', port, 443, seq, ack & 0xffffffff,
                             (20 + len(opt)) * 4, flags, 65535, 0, 0)
        tcp = header + opt + body
        pseudo = CLIENT + ANSWER + struct.pack('!HH', 6, len(tcp))
        tcp = tcp[:16] + HALF.pack(checksum(pseudo + tcp)) + tcp[18:]
        ip = struct.pack('!BBHHHBBH4s4s', 69, 0, 20 + len(tcp), 1, 0, 64, 6, 0,
                         CLIENT, ANSWER)
        msg = ip[:10] + HALF.pack(checksum(ip)) + ip[12:] + tcp
        sock.sendall(HALF.pack(len(msg)) + msg)

    send(101, 0, 2)
    initial = None
    elapsed = None
    buf = bytearray()
    deadline = time.perf_counter() + 45
    while time.perf_counter() < deadline:
        size = HALF.unpack(read_n(sock, 2))[0]
        if not 40 <= size <= 1400:
            raise AssertionError('invalid tunnel size')
        ip = read_n(sock, size)
        if (ip[0] != 69 or ip[9] != 6 or ip[12:20] != ANSWER + CLIENT or
                HALF.unpack_from(ip, 2)[0] != size or checksum(ip[:20])):
            raise AssertionError('invalid VPN response')
        src, dst, seq = struct.unpack_from('!HHI', ip, 20)
        if dst != port:
            continue  # final ACK from a completed flow
        flags = ip[33]
        if src != 443 or flags & 4:
            raise AssertionError('unexpected VPN flow or reset')
        if initial is None:
            expect(flags & 18, 18, 'missing SYN ACK')
            initial = (seq + 1) & 0xffffffff
            send(102, initial, 16)
            start = time.perf_counter()
            send(102, initial, 24, b'G')
            continue
        offset = 20 + (ip[32] >> 4) * 4
        if not 40 <= offset <= size:
            raise AssertionError('invalid TCP header')
        if offset == size and not flags & 1:
            continue
        in_order = seq == (initial + len(buf)) & 0xffffffff
        if in_order:
            buf.extend(ip[offset:])
            if flags & 1 and len(buf) != len(payload):
                raise EOFError('VPN peer closed early')
        ack = initial + len(buf)
        if elapsed is None and len(buf) >= len(payload):
            elapsed = time.perf_counter() - start
            expect(buf, payload, 'VPN payload mismatch')
        # The AP closes after the fixed payload. Complete the TCP teardown
        # outside the timer to avoid FIN retries during subsequent trials.
        if in_order and flags & 1:
            expect(buf, payload, 'unexpected extra VPN data')
            send(103, ack + 1, 17)
            return len(buf) / elapsed / 1e6
        send(103, ack, 16)
    raise TimeoutError('VPN download deadline')


def run(work, args, mode, payload):
    direct = mode == 'vsock'
    token = secrets.token_hex(16)
    with socket.socket() as server, (work / 'serial').open('wb') as log:
        server.bind(('127.0.0.1', 0))
        server.listen(4)
        server.settimeout(60)
        port = str(server.getsockname()[1])
        cmd = [args.vm, args.firmware, '-k', args.kernel / 'Image', '-m', '256M',
               '-nogui', '-initrd', work / 'test.gz', '-hostport', port]
        boot = f'console=ttyS0 panic=-1 ikport={port} ikkey={token}'
        if direct:
            cmd += ['-ihvsock']
            boot += ' ikvsock=1'
        proc = subprocess.Popen(cmd + ['-cmdline', boot], stdout=log, stderr=log,
                                stdin=subprocess.DEVNULL)
        try:
            with server.accept()[0] as ctl:
                ctl.settimeout(90)
                greeting = token + (' VCTL' if direct else ' CTL')
                expect(line(ctl), greeting, 'wrong transport or unexpected fallback')
                for stage in ('DRIVER', 'WLAN'):
                    expect(line(ctl), stage, 'missing ' + stage)
                ctl.sendall((b'TestVirtual'.hex() + ' ' + PSK + '\n').encode())
                expect(line(ctl), 'READY', 'WPA2 association failed')
                print(mode, 'WPA2 and DHCP ready', flush=True)
                server.settimeout(20)

                def connect(command):
                    ctl.sendall(command + b'\n')
                    sock = server.accept()[0]
                    try:
                        sock.settimeout(30)
                        sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
                        expect(line(sock), token + ' DATA', 'wrong stream greeting')
                        return sock
                    except Exception:
                        sock.close()
                        raise

                with connect(b'V') as vpn:
                    expect(line(vpn), 'OK', 'VPN unavailable')
                    for i in range(args.trials + 1):
                        result = bridge(connect, payload)
                        result['download'] = transfer(connect, payload, False)
                        result['upload'] = transfer(connect, payload, True)
                        before = counters(connect)
                        result['vpn_down'] = vpn_download(vpn, payload, 38001 + i)
                        if before[0] < 0 or counters(connect)[0] - before[0] < len(payload):
                            raise AssertionError('VPN payload bypassed wlan0')
                        print(mode, i or 'warmup', report(result), flush=True)
                        if i:
                            yield result
        except Exception:
            print((work / 'serial').read_text(errors='replace')[-1800:].replace(token, '<redacted>'))
            raise
        finally:
            proc.kill()
            proc.wait()


def report(values):
    return ' '.join(f'{name}={rate:.3f}' for name, rate in values.items()) + ' MB/s'


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('--mode', choices=['tcp', 'vsock', 'both'], default='both')
    cli.add_argument('--kernel', type=Path, default=Path('/tmp/guestkernel'))
    cli.add_argument('--root', type=Path, default=Path('/tmp/guestfs/root'))
    cli.add_argument('--cache', type=Path, default=Path('/tmp/ikihat-test-packages'))
    cli.add_argument('--vm', default='/tmp/vm/rvvm')
    cli.add_argument('--firmware', default='/tmp/vm/fw.bin')
    cli.add_argument('--go', default='go')
    cli.add_argument('--boots', type=int, default=1, choices=range(1, 6))
    cli.add_argument('--trials', type=int, default=3, choices=range(1, 21))
    cli.add_argument('--mib', type=int, default=1, choices=range(1, 9),
                     help='MiB per WLAN download, upload and VPN trial')
    args = cli.parse_args()
    modes = ['tcp', 'vsock'] if args.mode == 'both' else [args.mode]
    payload = hashlib.shake_256(b'guest-transport-test').digest(args.mib * MIB)
    samples = {mode: [] for mode in modes}
    with tempfile.TemporaryDirectory() as directory:
        work = Path(directory).resolve()
        build(work, args, payload)
        for _ in range(args.boots):
            for mode in modes:
                samples[mode].extend(run(work, args, mode, payload))
            modes.reverse()
    for mode, rows in samples.items():
        print(mode, 'median', report({k: median(r[k] for r in rows) for k in rows[0]}))


if __name__ == '__main__':
    main()
