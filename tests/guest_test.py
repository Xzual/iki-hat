#!/usr/bin/env python3
"""Host smoke test: run the Linux guest against a synthetic USB-N14.

No hardware is used. The fixture only implements USB enumeration and initial
rt2800usb identification. Never starts an association or sends credentials.
"""
import argparse
import os
import secrets
import socket
import struct
import subprocess
import tempfile
import threading
import time
from pathlib import Path


def receive(sock, size):
    data = bytearray()
    while len(data) < size:
        part = sock.recv(size - len(data))
        if not part:
            raise EOFError("guest closed socket")
        data += part
    return bytes(data)


def readline(sock):
    line = bytearray()
    while len(line) < 256:
        b = receive(sock, 1)
        if b == b'\n':
            return line.decode('ascii')
        line += b
    raise ValueError("invalid guest line")


class UsbFixture:
    def __init__(self):
        # USB 2.0 high-speed, one vendor interface with bulk pipes.
        self.device = bytes.fromhex("12 01 00 02 00 00 00 40 05 0b e8 17 01 01 00 00 00 01")
        self.config = (bytes.fromhex("09 02 43 00 01 01 00 80 fa 09 04 00 00 07 ff ff ff 00")
                       + b''.join(struct.pack('<BBBBHB', 7, 5, ep, 2, 512, 0)
                                  for ep in [0x81, 1, 2, 3, 4, 5, 6]))
        self.eeprom = bytearray(512)
        self.eeprom[:2] = bytes.fromhex('72 53')  # RF5372
        self.eeprom[4:10] = bytes.fromhex('02 01 02 03 04 05')
        self.eeprom[0x34] = 0x22  # two TX and RX paths
        self.reg = bytearray(65536)
        self.reg[0x1000:0x1004] = bytes.fromhex('22 02 92 53')  # MAC_CSR0
        self.probed = False
        self.read_eeprom = False
        self.error = None

    def control(self, setup, out):
        bm, req, value, index, size = struct.unpack('<BBHHH', setup)
        print(f'   ep0 type={bm:02x} req={req:02x} value={value:04x} '
              f'index={index:04x} size={size}', flush=True)
        if bm == 0x80 and req == 6:
            buf = {1: self.device, 2: self.config}.get(value >> 8)
            return buf[:size] if buf else None
        if bm in (0, 1, 2) and req in (1, 5, 9, 11):
            return b''
        if bm == 0x80 and req == 0:
            return bytes(size)
        if bm == 0xc0 and req == 7:
            self.probed |= index == 0x1000
            return self.reg[index:index+size]
        if bm == 0xc0 and req == 9:
            self.read_eeprom = True
            return self.eeprom[index:index+size]
        if bm == 0xc0 and req == 1:
            return bytes(size)  # no firmware auto-run
        if bm == 0x40 and req == 6:
            self.reg[index:index+len(out)] = out
            return b''
        if bm == 0x40 and req == 2:
            struct.pack_into('<H', self.reg, index, value)
            return b''
        return None

    def serve(self, conn):
        try:
            while True:
                hdr = receive(conn, 48)
                op, seq, dev, direction, ep, flags, length = struct.unpack('!7I', hdr[:28])
                if op == 2:  # unlink
                    conn.sendall(struct.pack('!5Ii24x', 4, seq, 0, 0, 0, 0))
                    continue
                if op != 1 or length > 65536 or ep != 0 or dev != 65538:
                    raise ValueError('unexpected USB/IP request: '+hdr.hex())
                out = b'' if direction else receive(conn, length)
                data = self.control(hdr[40:48], out)
                status = -32 if data is None else 0
                data = data or b''
                actual = 0 if status else (len(data) if direction else len(out))
                conn.sendall(struct.pack('!5IiI20x', 3, seq, 0, 0, 0, status, actual) + data)
        except (EOFError, OSError) as exc:
            self.error = str(exc)
        except Exception as exc:
            self.error = repr(exc)
            conn.close()


def test(args):
    fixture = UsbFixture()
    token = secrets.token_hex(16)
    shim = None
    with socket.socket() as server, tempfile.TemporaryFile() as log:
        server.bind(('127.0.0.1', 0))
        port = str(server.getsockname()[1])
        server.listen(4)
        cmd = [args.vm, args.firmware, '-k', args.kernel, '-initrd', args.initrd,
               '-m', '256M', '-nogui', '-cmdline',
               f'console=ttyS0,115200 panic=-1 ikport={port} ikkey={token}',
               '-hostport', port]
        if args.aggregate:
            cmd[10]+=' ikagg=1'
        if args.vsock:
            cmd[10] += ' ikvsock=1'
            cmd.append('-ihvsock')
        for filename in cmd[0], cmd[1], cmd[3], cmd[5]:
            if not Path(filename).is_file():
                raise FileNotFoundError(filename)
        start = time.monotonic()
        guest = subprocess.Popen(cmd, stdin=subprocess.DEVNULL, stdout=log, stderr=log)
        sockets = {}
        success = False
        try:
            deadline = start + args.timeout
            while len(sockets) < 2:
                if guest.poll() is not None:
                    raise RuntimeError('RVVM exited before boot')
                if time.monotonic() > deadline:
                    raise TimeoutError('guest did not connect')
                server.settimeout(1)
                try:
                    conn, _ = server.accept()
                except socket.timeout:
                    continue
                conn.settimeout(40)
                conn.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
                fields = readline(conn).split()
                if len(fields) != 2 or fields[0] != token or fields[1] not in ('USB', 'CTL', 'VCTL'):
                    conn.close()
                    continue
                kind = fields[1]
                print('Guest connected', kind, flush=True)
                if kind!='USB':
                    assert (kind=='VCTL') == args.vsock, 'unexpected bridge negotiation'
                    kind = 'CTL'
                sockets[kind] = conn
                if kind == 'USB' and args.java_bridge:
                    conn.setblocking(True)
                    shim = subprocess.Popen(['java', '-cp', args.java_bridge, 'GuestWire'],
                                            stdin=conn, stdout=conn)
                elif kind == 'USB':
                    threading.Thread(target=fixture.serve, args=(conn,), daemon=True).start()
            while True:
                status = readline(sockets['CTL'])
                print('Guest:', status, flush=True)
                if status == 'WLAN':
                    break
                if status != 'DRIVER':
                    raise RuntimeError('guest failed: ' + status)
            if not args.java_bridge and not (fixture.probed and fixture.read_eeprom):
                raise RuntimeError('missing hardware probe')
            success = True
            print(f'PASS in {time.monotonic()-start:.1f}s: simulated USB enumeration, '
                  'MAC_CSR0 and EEPROM reads, wlan0. No radio/association test.')
        finally:
            if fixture.error:
                print('Fixture:', fixture.error)
            guest.kill()
            guest.wait()
            if shim is not None:
                shim.kill()
                shim.wait()
            for conn in sockets.values():
                conn.close()
            log.seek(0)
            text = log.read().decode('utf-8', errors='replace').replace(token, '<redacted>')
            if args.log:
                Path(args.log).write_text(text)
            if success and args.aggregate:
                assert 'IH:RXAGG' in text, 'aggregate module not loaded'
                assert 'Kernel panic' not in text and 'BUG:' not in text
                print('PASS opted-in N14 aggregation module loaded')
            if not success:
                print(text[-3000:])
            else:
                for line in text.splitlines():
                    if any(x in line for x in ('17e8', 'rt2x00', 'rt2800', 'wlan0')):
                        print(line)


if __name__ == '__main__':
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('--vm', default='/tmp/vm/rvvm')
    cli.add_argument('--firmware', default='/tmp/vm/fw.bin')
    cli.add_argument('--kernel', default='/tmp/guestkernel/Image')
    cli.add_argument('--initrd', default='/tmp/guestfs/root.gz')
    cli.add_argument('--java-bridge', metavar='CLASSDIR',
                     help='pass USB/IP through compiled GuestWire and actual UsbWire class')
    cli.add_argument('--aggregate', action='store_true')
    cli.add_argument('--vsock', action='store_true', help='require direct transport')
    cli.add_argument('--log')
    cli.add_argument('--timeout', type=int, default=90)
    test(cli.parse_args())
