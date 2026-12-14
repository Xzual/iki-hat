#!/usr/bin/env python3
"""Offline radio drop, rejoin, fresh DHCP and wrong-key tests.

Two mac80211_hwsim radios in an isolated RVVM guest. Only the fixture AP
changes state. Nothing is transmitted via physical radio or external network.
Default expects virtual Ethernet. --vsock requires the direct transport.
--fallback requests VSOCK without its host device and requires TCP fallback.
"""
import argparse
from pathlib import Path
import secrets
import socket
import subprocess
import tempfile

import guest_wifi_test as fixture
import guest_vpn_test as vpn

NORMAL = fixture.PRE.replace("hostapd -B ", "hostapd -B -P /run/ap.pid ").replace(
    "--no-daemon", "--keep-in-foreground --log-facility=-")
OFF_ON = """
(
    while [ ! -s /tmp/bound ]; do sleep 1; done
    sleep 5
    kill "$(cat /run/ap.pid)" || exit 1
    echo LAB_OFF
    sleep 9
    ifconfig wlan1 192.168.201.1 netmask 255.255.255.0 up
    echo LAB_ON
    hostapd -B /tmp/ap.conf
) &
"""


def run(args, work, wrong):
    token = secrets.token_hex(16)
    with socket.socket() as server, (work/'log').open('wb') as log:
        server.bind(('127.0.0.1', 0))
        server.listen(4)
        server.settimeout(55)
        port = str(server.getsockname()[1])
        cmd = [args.vm, args.firmware, '-k', str(args.kernel/'Image'), '-m', '256M', '-nogui',
               '-initrd', str(work/'test.gz'), '-hostport', port, '-cmdline',
               f'console=ttyS0 panic=-1 ikport={port} ikkey={token}']
        if args.vsock or args.fallback:
            cmd[-1] += ' ikvsock=1'
        if args.vsock:
            cmd += ['-ihvsock']
        guest = subprocess.Popen(cmd, stdout=log, stderr=log, stdin=subprocess.DEVNULL)
        try:
            with server.accept()[0] as ctl:
                ctl.settimeout(100)
                def expect(s):
                    actual = fixture.line(ctl)
                    assert actual == s, (s.replace(token, '<key>'), actual.replace(token, '<key>'))
                    print(s.removeprefix(token+' '),flush=True)
                expect(token+(' VCTL' if args.vsock else ' CTL'))
                expect('DRIVER')
                expect('WLAN')
                key = ('0'*64) if wrong else fixture.PSK
                ctl.sendall((b'TestVirtual'.hex()+' '+key+'\n').encode())
                if wrong:
                    expect('BADKEY')
                    ctl.settimeout(8)
                    assert ctl.recv(1)==b''
                    print('PASS wrong-key terminal state')
                    return
                expect('READY')
                ctl.sendall(b'B\n')
                with server.accept()[0] as diagnostic:
                    diagnostic.settimeout(12)
                    assert fixture.line(diagnostic)==token+' DATA'
                    assert fixture.line(diagnostic).startswith("LOCAL ")
                    for _ in range(16):
                        sample=secrets.token_bytes(16384)
                        diagnostic.sendall(sample)
                        received=bytearray()
                        while len(received)<len(sample):
                            chunk=diagnostic.recv(len(sample)-len(received))
                            assert chunk
                            received.extend(chunk)
                        assert received==sample
                    diagnostic.sendall(b'S')
                    expected=b''.join(bytes([i])+sample[1:] for i in range(64))
                    stream=bytearray()
                    while len(stream)<len(expected):
                        chunk=diagnostic.recv(65536)
                        assert chunk
                        stream.extend(chunk)
                    assert stream==expected
                    print("PASS 16 echo blocks and 1 MiB continuous local receive",flush=True)
                def data():
                    ctl.sendall(b'V\n')
                    channel = server.accept()[0]
                    channel.settimeout(15)
                    assert fixture.line(channel)==token+' DATA'
                    return channel
                with data() as old:
                    assert fixture.line(old)=='OK'
                    expect('DOWN')
                    assert old.recv(1)==b'', 'old data channel remained open'
                with data() as unavailable:
                    assert fixture.line(unavailable)=='ERROR'
                expect('RESTORED')
                transcript = (work/'log').read_text(errors='replace')
                assert 'LAB_OFF' in transcript and 'LAB_ON' in transcript
                assert 'DHCPACK(wlan1)' in transcript.split('LAB_ON')[-1], 'no new DHCP lease'
                with data() as restored:
                    assert fixture.line(restored)=='OK'
                    vpn.check(restored, 1)
                print('PASS AP powered off/on, stale tunnel closed, new DHCP ACK + VPN DNS verified')
        except Exception:
            print((work/'log').read_text(errors='replace')[-2500:].replace(token,'<redacted>'))
            raise
        finally:
            guest.kill()
            guest.wait()


if __name__ == '__main__':
    cli=argparse.ArgumentParser(description=__doc__)
    cli.add_argument('--kernel',type=Path,default=Path('/tmp/guestkernel'))
    cli.add_argument('--root',type=Path,default=Path('/tmp/guestfs/root'))
    cli.add_argument('--cache',type=Path,default=Path('/tmp/ikihat-test-packages'))
    cli.add_argument('--vm',default='/tmp/vm/rvvm')
    cli.add_argument('--firmware',default='/tmp/vm/fw.bin')
    cli.add_argument('--go',default='go')
    cli.add_argument('--only',choices=('reconnect','badkey'))
    mode=cli.add_mutually_exclusive_group()
    mode.add_argument('--vsock',action='store_true',help='require VSOCK on compatible RVVM')
    mode.add_argument('--fallback',action='store_true',help='require CTL fallback with no host VSOCK device')
    args=cli.parse_args()
    if not __debug__:
        cli.error('assertions required')
    args.java=False
    with tempfile.TemporaryDirectory() as td:
        work=Path(td)
        fixture.PRE=NORMAL+OFF_ON
        fixture.build(work,args)
        if args.only!='badkey': run(args,work,False)
        if args.only!='reconnect': run(args,work,True)
