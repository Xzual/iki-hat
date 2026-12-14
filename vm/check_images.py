#!/usr/bin/env python3
"""Reject stale or mixed test and release initramfs files before signing."""
from pathlib import Path
import gzip, hashlib, sys

def load(path):
    data=gzip.decompress(Path(path).read_bytes())
    files={}
    pos=0
    while True:
        hdr=data[pos:pos+110]
        if hdr[:6]!=b'070701': raise ValueError('invalid newc')
        n=int(hdr[54:62],16)
        namelen=int(hdr[94:102],16)
        pos+=110
        name=data[pos:pos+namelen-1].decode()
        pos=(pos+namelen+3)&~3
        if name=='TRAILER!!!': break
        if name in files or name.startswith(('/','test/')) or '..' in name.split('/') or \
           Path(name).name in ('hostapd','dnsmasq','mac80211_hwsim.ko','probe','test','server.key'):
            raise ValueError('unexpected entry '+name)
        files[name]=data[pos:pos+n]
        pos=(pos+n+3)&~3
    return files

def check(path,arm):
    files=load(path)
    vm=Path(__file__).resolve().parent
    if files['init']!=(vm/('armguest' if arm else 'guest')/'init').read_bytes():
        raise ValueError('incorrect init')
    for f in ['sbin/online','sbin/set-lease']:
        if files[f]!=(vm/'guest'/Path(f).name).read_bytes():
            raise ValueError('incorrect '+f)
    if b'TestVirtual' in files['linkagent'] or b'Synthetic-Lab-Only' in files['linkagent']:
        raise ValueError('simulation agent')
    for name in ('linkagent','sbin/wpa_supplicant','bin/busybox'):
        elf=files[name]
        if elf[:6]!=b'\x7fELF\x02\x01' or int.from_bytes(elf[18:20],'little')!=(183 if arm else 243):
            raise ValueError('wrong architecture '+name)
    if hashlib.sha256(files['lib/firmware/rt2870.bin']).hexdigest()!='251b8918391eac6415d60dca239e415aad0177e885376f2a17782e64fcbbe317':
        raise ValueError('unexpected firmware')
    if not arm:
        if b'n14_rxagg=1' not in files['lib/load-rt9.sh'] or b'rt9/' in files['lib/load-kmod.sh']:
            raise ValueError('guest module selection')
        for line in (vm/'rt9/modules.sha256').read_text().splitlines():
            digest,name=line.split()
            if hashlib.sha256(files['lib/rt9/'+name]).hexdigest()!=digest:
                raise ValueError('wrong rt9 driver '+name)
            if not any(k.startswith('lib/modules/') and k.endswith('/'+name) for k in files):
                raise ValueError('missing 8.0 driver '+name)
    print('ARM64' if arm else 'RISC-V','guest image checked')
if __name__=='__main__':
    check(sys.argv[1],False)
    check(sys.argv[2],True)

