#!/usr/bin/env python3
"""Build a gzip newc initramfs from pinned, signed Alpine ARM64 packages."""

import base64
import fnmatch
import gzip
import hashlib
import io
import json
import os
from pathlib import Path
import re
import shutil
import stat
import struct
import subprocess
import sys
import tarfile
import tempfile
import zlib


HERE = Path(__file__).resolve().parent
SHARED = HERE.parent / 'guest'
ALPINE = 'https://dl-cdn.alpinelinux.org/alpine/v3.22/main/aarch64/'
SIGNER = 'alpine-devel@lists.alpinelinux.org-616ae350.rsa.pub'
FIRMWARE = 'https://raw.githubusercontent.com/wkennington/linux-firmware/master/rt2870.bin'
FIRMWARE_HASH = '251b8918391eac6415d60dca239e415aad0177e885376f2a17782e64fcbbe317'
KEEP = (
    'bin/busybox', 'lib/ld-musl-aarch64.so.1', 'lib/libc.musl-aarch64.so.1',
    'usr/lib/libdbus-1.so.3*', 'usr/lib/libcrypto.so.3', 'usr/lib/libssl.so.3',
    'usr/lib/libnl-3.so.200*', 'usr/lib/libnl-genl-3.so.200*',
    'usr/lib/libpcsclite.so.1', 'usr/lib/libpcsclite_real.so.1',
    'sbin/wpa_supplicant', 'lib/firmware/regulatory.db', 'lib/firmware/regulatory.db.p7s',
)


def fetch(folder, url, expected):
    folder.mkdir(exist_ok=True)
    path = folder / url.split('/')[-1]
    if path.exists():
        data = path.read_bytes()
    else:
        data = subprocess.check_output(['curl', '-fsSL', '--retry', '3', url])
    if hashlib.sha256(data).hexdigest() != expected:
        raise ValueError(f'Wrong SHA-256 for {path.name}')
    if not path.exists():
        path.write_bytes(data)
    return data


def stream(blob):
    """Split one APK v2 gzip member from the remaining compressed data."""
    reader = zlib.decompressobj(wbits=31)
    data = reader.decompress(blob)
    if not reader.eof:
        raise ValueError('Truncated APK')
    return data, reader.unused_data


def member(blob, name):
    with tarfile.open(fileobj=io.BytesIO(blob), mode='r:') as archive:
        return archive.extractfile(name).read()


def verified_payload(work, package):
    name = package['P'] + '-' + package['V'] + '.apk'
    blob = fetch(work / 'pkg', ALPINE + name, package['sha256'])
    signatures, payload = stream(blob)
    control, data = stream(payload)
    signed = payload[:-len(data)]
    sig = member(signatures, '.SIGN.RSA.' + SIGNER)
    with tempfile.NamedTemporaryFile(dir=work) as signature:
        signature.write(sig)
        signature.flush()
        subprocess.run(['openssl', 'dgst', '-sha1', '-verify', HERE / 'signing.pub',
                        '-signature', signature.name], input=signed, check=True,
                       stdout=subprocess.DEVNULL)
    checksum = 'Q1' + base64.b64encode(hashlib.sha1(signed).digest()).decode()
    info = member(control, '.PKGINFO')
    digest = re.search(br'^datahash = ([0-9a-f]{64})$', info, re.MULTILINE)
    if (package['C'] != checksum or digest is None
            or hashlib.sha256(data).hexdigest() != digest.group(1).decode()):
        raise ValueError(f'Invalid control or data section in {name}')
    return data


def extract(root, data):
    with tarfile.open(fileobj=io.BytesIO(data), mode='r:gz') as bundle:
        for entry in bundle:
            if not any(fnmatch.fnmatchcase(entry.name, pattern) for pattern in KEEP):
                continue
            dest = root / entry.name
            if '..' in dest.parts or not dest.is_relative_to(root) or dest.is_symlink():
                raise ValueError(entry.name)
            if entry.issym() and '/' not in entry.linkname and entry.linkname not in ('.', '..'):
                dest.symlink_to(entry.linkname)
            elif entry.isreg():
                dest.write_bytes(bundle.extractfile(entry).read())
                dest.chmod(entry.mode & 0o755)
            else:
                raise ValueError(entry.name)


def check_elf(name, body):
    # PT_LOAD virtual addresses must match file offsets modulo the guest page.
    if body[:6] != b'\x7fELF\x02\x01' or struct.unpack_from('<H', body, 18)[0] != 183:
        raise ValueError(f'{name} is not AArch64 ELF64')
    start, = struct.unpack_from('<Q', body, 32)
    size, count = struct.unpack_from('<HH', body, 54)
    loads = 0
    for i in range(count):
        kind, _, offset, address, _, _, _, align = struct.unpack_from(
            '<IIQQQQQQ', body, start + i * size)
        if kind == 1:
            loads += 1
            if align < 16384 or (address - offset) % 16384:
                raise ValueError(f'{name} lacks 16 KiB page alignment')
    if not loads:
        raise ValueError(f'{name} has no loadable segments')


def pack(root):
    archive = bytearray()

    def aligned(data):
        archive.extend(data)
        archive.extend(bytes(-len(archive) % 4))

    def record(name, mode, data=b'', major=0, minor=0):
        fields = [len(archive) // 4 + 1, mode, 0, 0, 2 if stat.S_ISDIR(mode) else 1,
                  0, len(data), 0, 1, major, minor, len(name) + 1, 0]
        aligned(('070701' + ''.join('%08x' % x for x in fields) + name + '\0').encode('ascii'))
        aligned(data)

    for f in sorted(root.rglob('*')):
        name = str(f.relative_to(root))
        if f.is_symlink():
            record(name, stat.S_IFLNK | 0o777, os.readlink(f).encode('ascii'))
        elif f.is_dir():
            record(name, stat.S_IFDIR | 0o755)
        else:
            body = f.read_bytes()
            if name == 'linkagent' or body.startswith(b'\x7fELF'):
                check_elf(name, body)
            record(name, stat.S_IFREG | (0o755 if f.stat().st_mode & 0o111 else 0o644), body)
    record('dev/console', stat.S_IFCHR | 0o600, major=5, minor=1)
    record('dev/null', stat.S_IFCHR | 0o666, major=1, minor=3)
    record('TRAILER!!!', 0)
    archive.extend(bytes(-len(archive) % 512))
    return gzip.compress(bytes(archive), compresslevel=4, mtime=0)


def assemble(work, agent):
    work.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=work) as directory:
        root = Path(directory) / 'root'
        for name in ('dev', 'proc', 'sys', 'tmp', 'run', 'etc', 'usr/lib',
                     'lib/firmware', 'bin', 'sbin', 'var'):
            (root / name).mkdir(parents=True)
        (root / 'var/run').symlink_to('/run')
        for package in json.loads((HERE / 'index.json').read_text()).values():
            extract(root, verified_payload(work, package))
        for pattern in KEEP:
            if not any(f.is_file() for f in root.glob(pattern)):
                raise ValueError(f'Missing {pattern}')
        (root / 'lib/firmware/rt2870.bin').write_bytes(fetch(work, FIRMWARE, FIRMWARE_HASH))
        shutil.copytree(SHARED / 'licenses', root / 'licenses')
        for name in ('rm', 'mv', 'cat', 'ip', 'ifconfig', 'mount', 'sh', 'sleep', 'udhcpc'):
            (root / 'bin' / name).symlink_to('busybox')
        for src, dest in [(agent, 'linkagent'), (HERE / 'init', 'init'),
                          (SHARED / 'online', 'sbin/online'), (SHARED / 'set-lease', 'sbin/set-lease')]:
            shutil.copyfile(src, root / dest)
            (root / dest).chmod(0o755)
        image = Path(directory) / 'root.gz'
        image.write_bytes(pack(root))
        if (work / 'root').exists():
            shutil.rmtree(work / 'root')
        root.rename(work / 'root')
        image.replace(work / 'root.gz')
    output = work / 'root.gz'
    print(output, output.stat().st_size, 'bytes', hashlib.sha256(output.read_bytes()).hexdigest())


if __name__ == '__main__':
    assemble(*(Path(p).resolve() for p in sys.argv[1:]))
