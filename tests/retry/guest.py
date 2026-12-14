#!/usr/bin/env python3
"""Loopback-only stand-in for the guest. No USB hardware or credentials file."""
import sys
import time
from pathlib import Path
import socket

args = sys.argv[sys.argv.index('-cmdline') + 1].split()
opts = dict(t.split('=', 1) for t in args)
port = int(opts['ikport'])

def peer(kind):
    s = socket.create_connection(('127.0.0.1', port), timeout=20)
    s.sendall((opts['ikkey'] + ' ' + kind + '\n').encode('ascii'))
    return s

with peer('CTL') as ctl, peer('USB') as usb:
    ctl.sendall(b'DRIVER\nWLAN\n')
    line = ctl.makefile('rb').readline()
    # Public IEEE 802.11i test vector, SSID IEEE and password "password".
    if line != b'49454545 f42c6fc52df0ebef9ebb4b90b38a5f902e83fe1b135a70e23aed762e9710a12e\n':
        ctl.sendall(b'BADKEY\n')
    else:
        # Optional synchronization marker only. It contains no user data.
        fixture = Path(__file__).parent
        if (fixture / 'hold-ready').exists():
            (fixture / 'login-received').touch()
            deadline = time.monotonic() + 10
            while (fixture / 'hold-ready').exists():
                if time.monotonic() >= deadline:
                    raise TimeoutError('READY not released')
                time.sleep(.01)
        ctl.sendall(b'READY\n')
    ctl.recv(1)
