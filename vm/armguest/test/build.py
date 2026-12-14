#!/usr/bin/env python3
"""Test-only UML guest with two built-in mac80211_hwsim radios and no USB channel."""

import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tarfile
import tempfile

HERE = Path(__file__).resolve().parent
VM = HERE.parent.parent
sys.dont_write_bytecode = True
sys.path.insert(0, str(HERE.parent))
from assemble import pack, verified_payload

SSID = b'TestVirtual'
KEY = hashlib.pbkdf2_hmac('sha1', b'Synthetic-Lab-Only', SSID, 4096, 32).hex()

# Both interfaces must be virtual. Never put the fixture AP on a USB radio.
SETUP = '''
for n in 0 1; do
    radio=$(/bin/busybox readlink -f /sys/class/net/wlan$n/device)
    case "$radio" in
        /sys/devices/virtual/mac80211_hwsim/hwsim*) ;;
        *) echo "TEST_RADIO_MISSING $n"; busybox poweroff -f; exit 1 ;;
    esac
done
ifconfig wlan1 192.168.201.1 netmask 255.255.255.0 up || exit 1
cat > /tmp/ap.conf <<'AP'
interface=wlan1
driver=nl80211
ssid=__SSID__
hw_mode=g
channel=6
wpa=2
wpa_key_mgmt=WPA-PSK
rsn_pairwise=CCMP
wpa_psk=__PSK__
AP
hostapd -B /tmp/ap.conf || exit 1
dnsmasq --keep-in-foreground --log-facility=- --no-resolv --no-hosts \\
    --address=/test.invalid/192.168.201.1 --interface=wlan1 --bind-interfaces \\
    --dhcp-range=192.168.201.50,192.168.201.60,1h --dhcp-option=6,192.168.201.1 \\
    --dhcp-leasefile=/tmp/leases --user=root --group=root &
'''.replace('__SSID__', SSID.decode()).replace('__PSK__', KEY)


def build(source, work, go):
    source, work = source.resolve(), work.resolve()
    if source.is_relative_to(work) or work.is_relative_to(source):
        raise ValueError('Use a dedicated test output directory separate from the release tree')
    work.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=work) as temp:
        tmp = Path(temp)
        root = tmp / 'root'
        shutil.copytree(source, root, symlinks=True)
        packages = json.loads((HERE / 'index.json').read_text())
        for program in ('hostapd', 'dnsmasq'):
            data = verified_payload(work, packages[program])
            with tarfile.open(fileobj=io.BytesIO(data), mode='r:gz') as archive:
                dest = root / 'sbin' / program
                dest.write_bytes(archive.extractfile('usr/sbin/' + program).read())
                dest.chmod(0o755)
        (root / 'etc/passwd').write_text('root:x:0:0:root:/:/bin/sh\n')
        (root / 'etc/group').write_text('root:x:0:\n')
        init = root / 'init'
        body = init.read_text()
        agent = (VM / 'linkagent.go').read_text()
        if body.count('ifconfig lo up') != 1 or agent.count('if !attach() {') != 1:
            raise ValueError('Unexpected fixture source')
        init.write_text(body.replace('ifconfig lo up', 'ifconfig lo up\n' + SETUP))
        (tmp / 'agent.go').write_text(agent.replace('if !attach() {', 'if false {'))
        shutil.copyfile(VM / 'vpn.go', tmp / 'vpn.go')
        subprocess.run([go, 'build', '-mod=vendor', '-trimpath', '-ldflags=-s -w -R 65536',
                        '-o', root / 'linkagent', tmp / 'agent.go', tmp / 'vpn.go'],
                       cwd=VM, check=True, env=dict(os.environ, GOOS='linux', GOARCH='arm64',
                                                   CGO_ENABLED='0', GOPROXY='off'))
        output = tmp / 'root.gz'
        output.write_bytes(pack(root))
        output.replace(work / 'root.gz')
        print('Test-only hwsim image', work / 'root.gz')


if __name__ == '__main__':
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('--root', type=Path, default=Path('/tmp/armfs9/root'))
    cli.add_argument('--work', type=Path, default=Path('/tmp/armfs9/test'))
    cli.add_argument('--go', default='go')
    args = cli.parse_args()
    build(args.root, args.work, args.go)
