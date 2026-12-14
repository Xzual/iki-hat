"""Offline single-vCPU guest timer A/B. Usage:

    CLANG=/path/to/ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/clang \
        python3 timer_test.py /path/to/rvvm fw.bin Image root.gz

One run with -timer60 and one with the default headless timer. Each guest
requests 48 one-millisecond sleeps while idle, then 48 with CPU load.
Timing is host-dependent. This is a scheduling test, not a Wi-Fi benchmark.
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
    add('timer_probe', data, 0o100755)
    add('TRAILER!!!', b'', 0)
    return gzip.compress(root)

def run(exe, firmware, kernel, init, legacy):
    mode = '60 Hz' if legacy else 'default'
    cmd = [exe, firmware, '-k', kernel, '-initrd', init, '-smp', '1', '-nogui', '-nonet',
           '-cmdline', 'console=ttyS0 panic=-1 rdinit=/bin/sh']
    if legacy:
        cmd.append('-timer60')
    p = subprocess.Popen(cmd, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    timer = threading.Timer(120, p.kill)
    timer.start()
    samples = {}
    try:
        for line in p.stdout:
            if b'Run /bin/sh' in line:
                time.sleep(.4)
                p.stdin.write(b'/timer_probe; echo DONE:$?\n')
                p.stdin.flush()
            if line.startswith(b'TIMER '):
                _, state, median, p95 = line.decode().split()
                samples[state] = int(median), int(p95)
            if line.startswith(b'DONE:'):
                if line.strip() != b'DONE:0' or set(samples) != {'idle', 'busy'}:
                    raise RuntimeError((line, samples))
                for state in ('idle', 'busy'):
                    m, hi = samples[state]
                    print(f'{mode:7s} {state} median {m/1000:.3f} ms, p95 {hi/1000:.3f} ms', flush=True)
                return
        raise RuntimeError('VM exited or timed out')
    finally:
        timer.cancel()
        p.kill()
        p.wait()

def main():
    exe, firmware, kernel, root = sys.argv[1:]
    with tempfile.TemporaryDirectory() as work:
        test = Path(work)/'timer_probe'
        init = Path(work)/'root.gz'
        subprocess.run([os.getenv('CLANG', 'clang'), '--target=riscv64-linux-gnu', '-march=rv64gc',
            '-O2','-ffreestanding','-fno-builtin','-nostdlib','-static','-fuse-ld=lld',
            '-Wl,-e,_start', '-o', test, Path(__file__).with_suffix('.c')], check=True)
        init.write_bytes(Path(root).read_bytes() + archive(test.read_bytes()))
        for legacy in (True, False):
            run(exe, firmware, kernel, init, legacy)

if __name__ == '__main__':
    main()
