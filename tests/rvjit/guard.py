"""Run in an isolated, disposable guest. Pass rvvm-executable, fw.bin, Image, root.gz.
Set CLANG to NDK clang if the host lacks a clang installation with RISC-V support.
The production archive and guest are unmodified.
"""
from pathlib import Path
import gzip, os, subprocess, sys, tempfile, threading, time

def archive(data):
    root = bytearray()
    def add(name, body, mode):
        fields = (1, mode, 0, 0, 1, 0, len(body), 0, 0, 0, 0, len(name)+1, 0)
        root.extend(('070701' + ''.join('%08x' % x for x in fields) + name + '\0').encode())
        root.extend(bytes(-len(root) % 4))
        root.extend(body)
        root.extend(bytes(-len(root) % 4))
    add('guard', data, 0o100755)
    add('TRAILER!!!', b'', 0)
    return gzip.compress(root)

def main():
    exe, firmware, kernel, root = sys.argv[1:]
    with tempfile.TemporaryDirectory() as work:
        test = Path(work)/'guard'
        init = Path(work)/'root.gz'
        subprocess.run([os.getenv('CLANG', 'clang'), '--target=riscv64-linux-gnu', '-march=rv64gc',
            '-O2','-ffreestanding','-fno-builtin','-nostdlib','-static','-fuse-ld=lld',
            '-Wl,-e,_start', '-o', test, Path(__file__).with_suffix('.c')], check=True)
        init.write_bytes(Path(root).read_bytes() + archive(test.read_bytes()))
        p = subprocess.Popen([exe, firmware, '-k', kernel, '-initrd', init, '-nogui', '-nonet',
            '-cmdline', 'console=ttyS0 panic=-1 rdinit=/bin/sh'], stdin=subprocess.PIPE,
            stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
        timer = threading.Timer(120, p.kill)
        timer.start()
        try:
            for line in p.stdout:
                if b'unaligned word' in line:
                    print(line.decode().strip(), flush=True)
                if b'Run /bin/sh' in line:
                    time.sleep(.4)
                    p.stdin.write(b'/guard; echo GUARD:$?\n')
                    p.stdin.flush()
                if line.startswith(b'GUARD:'):
                    if line.strip() != b'GUARD:0':
                        raise RuntimeError(line)
                    print('PASS RV64 integer loads and stores, split pages, read/write guard faults')
                    return
            raise RuntimeError('VM exited or timed out')
        finally:
            timer.cancel()
            p.kill()
            p.wait()

if __name__ == '__main__':
    main()
