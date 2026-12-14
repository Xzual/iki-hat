#!/usr/bin/env python3
"""Assemble a reproducible newc initramfs without root or device-node creation."""
from pathlib import Path
import sys, hashlib, base64, zlib, json, fnmatch, io, gzip, tarfile, stat, shutil, os, subprocess, re
work, modules, agent = map(lambda p: Path(p).resolve(), sys.argv[1:])
assert agent.is_file() and (modules/'lib/load-kmod.sh').is_file()
tmp = work/'root-new'
tmp.mkdir(parents=True, exist_ok=False)
for name in ('dev','proc','sys','tmp','run','etc','usr/lib','lib/firmware','bin','sbin','var'):
    (tmp/name).mkdir(parents=True)
(tmp/'var/run').symlink_to('/run')
def fetch(folder,url):
    folder.mkdir(exist_ok=True)
    f = folder/url.split('/')[-1]
    if not f.exists():
        subprocess.run(['curl','-fLsS','--retry','3','-o',str(f),url],check=True)
    return f.read_bytes()
def stream(blob):
    reader = zlib.decompressobj(wbits=31)
    data = reader.decompress(blob)
    assert reader.eof
    return data, reader.unused_data
def member(blob,name):
    with tarfile.open(fileobj=io.BytesIO(blob),mode='r:') as t:
        return t.extractfile(name).read()
keep = ['bin/busybox','lib/ld-musl*','lib/libc.musl*','usr/lib/libdbus-1.so.3*',
 'usr/lib/libcrypto.so.3','usr/lib/libssl.so.3','usr/lib/libnl-3.so.200*',
 'usr/lib/libnl-genl-3.so.200*','usr/lib/libpcsclite.so.1','usr/lib/libpcsclite_real.so.1',
 'sbin/wpa_supplicant','lib/firmware/regulatory.db','lib/firmware/regulatory.db.p7s']
for p in json.load(open('index.json')).values():
    url = 'https://dl-cdn.alpinelinux.org/alpine/v3.22/main/riscv64/%s-%s.apk'%(p['P'],p['V'])
    signatures, payload = stream(fetch(work/'pkg',url))
    ctrl,data = stream(payload)
    signed = payload[:-len(data)]
    sig=member(signatures,'.SIGN.RSA.alpine-devel@lists.alpinelinux.org-60ac2099.rsa.pub')
    (work/'signature.bin').write_bytes(sig)
    subprocess.run(['openssl','dgst','-sha1','-verify','signing.pub','-signature',str(work/'signature.bin')],input=signed,check=True,stdout=subprocess.DEVNULL)
    assert p['C']=='Q1'+base64.b64encode(hashlib.sha1(signed).digest()).decode()
    digest=re.search(br'datahash = ([0-9a-f]+)',member(ctrl,'.PKGINFO')).group(1).decode()
    assert hashlib.sha256(data).hexdigest()==digest
    with tarfile.open(fileobj=io.BytesIO(data),mode='r:gz') as t:
        for entry in t:
            if not any(fnmatch.fnmatchcase(entry.name,glob) for glob in keep): continue
            dest = tmp/entry.name
            assert '..' not in dest.parts and dest.is_relative_to(tmp)
            if entry.issym():
                assert '/' not in entry.linkname
                dest.symlink_to(entry.linkname)
            else:
                dest.write_bytes(t.extractfile(entry).read())
                dest.chmod(entry.mode & 0o755)
firmware=fetch(work,'https://raw.githubusercontent.com/wkennington/linux-firmware/master/rt2870.bin')
assert hashlib.sha256(firmware).hexdigest()=='251b8918391eac6415d60dca239e415aad0177e885376f2a17782e64fcbbe317'
(tmp/'lib/firmware/rt2870.bin').write_bytes(firmware)
shutil.copytree('licenses',tmp/'licenses')
shutil.copytree(modules,tmp,dirs_exist_ok=True)
# Keep the original Debian modules for the 8.0 path. Select the optional
# rt2800usb driver only on the explicit ikagg=1 command line.
if os.environ.get("IH_RT9"):
    rt=Path(os.environ["IH_RT9"]).resolve()
    fast=tmp/'lib/rt9'
    fast.mkdir()
    loader=(tmp/'lib/load-kmod.sh').read_text()
    for module in ('rt2x00lib.ko','rt2800usb.ko'):
        shutil.copyfile(rt/module,fast/module)
        lines=[line for line in loader.splitlines() if line.endswith('/'+module)]
        assert len(lines)==1
        arg=' n14_rxagg=1' if module=='rt2800usb.ko' else ''
        loader=loader.replace(lines[0],f'insmod /lib/rt9/{module}{arg} || exit 1')
    (tmp/'lib/load-rt9.sh').write_text(loader)

for name in ('insmod','rm','mv','cat','ip','ifconfig','mount','sh','sleep','udhcpc'):
    (tmp/'bin'/name).symlink_to('busybox')
for src,dest in [(agent,'linkagent'),('init','init'),('online','sbin/online'),('set-lease','sbin/set-lease')]:
    shutil.copyfile(src,tmp/dest)
    (tmp/dest).chmod(0o755)
archives=io.BytesIO()
def aligned(data):
    archives.write(data)
    archives.write(b'\0'*(-archives.tell()%4))
def record(name,mode,body=b'',major=0,minor=0):
    values=[archives.tell()//4+1,mode,0,0,2 if stat.S_ISDIR(mode) else 1,0,len(body),0,1,major,minor,len(name)+1,0]
    aligned(('070701'+''.join('%08x'%x for x in values)+name+'\0').encode('ascii'))
    aligned(body)
for f in sorted(tmp.rglob('*')):
    path=str(f.relative_to(tmp))
    if f.is_dir(): record(path,stat.S_IFDIR|0o755)
    elif f.is_symlink(): record(path,stat.S_IFLNK|0o777,os.readlink(f).encode('ascii'))
    else: record(path,stat.S_IFREG|(0o755 if f.stat().st_mode&0o111 else 0o644),f.read_bytes())
record('dev/console',stat.S_IFCHR|0o600,major=5,minor=1)
record('dev/null',stat.S_IFCHR|0o666,major=1,minor=3)
record('TRAILER!!!',0)
archives.write(b'\0'*(-archives.tell()%512))
(work/'root.gz.new').write_bytes(gzip.compress(archives.getvalue(),compresslevel=4,mtime=0))
if (work/'root').exists(): shutil.rmtree(work/'root')
tmp.rename(work/'root')
(work/'root.gz.new').replace(work/'root.gz')
print('initramfs:',work/'root.gz',(work/'root.gz').stat().st_size,'bytes')
