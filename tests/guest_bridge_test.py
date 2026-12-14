"""Check the local VM bridge with an isolated test guest, no radio or Internet.
Run with --compare /path/to/old/rvvm --rounds 3 to alternate old/new builds.
"""
import argparse
import os
from pathlib import Path
import secrets
import shutil
import socket
import statistics
import subprocess
import tempfile
import time
from guest_wifi_test import pack, ROOT

def filled(sock, n):
    out = bytearray()
    while len(out) < n:
        chunk = sock.recv(n - len(out))
        if not chunk:
            raise EOFError('bridge terminated during test')
        out.extend(chunk)
    return out

def build(work, args):
    root = work/'root'
    shutil.copytree(args.root,root,symlinks=True)
    base=(ROOT/'vm/linkagent.go').read_text()
    assert base.count('if !attach() {') == 1
    src=base.replace('if !attach() {','''a:=dial("USB"); b:=dial("DATA")
    mtu,_:=os.ReadFile("/sys/class/net/eth0/mtu")
    file,err:=a.SyscallConn()
    if err!=nil{return}
    mss:=0
    file.Control(func(fd uintptr){mss,_=syscall.GetsockoptInt(int(fd),syscall.IPPROTO_TCP,syscall.TCP_MAXSEG)})
    fmt.Fprintf(c,"%s %d\\n", strings.TrimSpace(string(mtu)),mss)
    io.Copy(b,a)
    return
    if !attach() {''')
    (work/'main.go').write_text(src)
    shutil.copy(ROOT/'vm/vpn.go',work/'vpn.go')
    subprocess.run(['go','build','-trimpath','-ldflags=-s -w','-o',root/'linkagent',work/'main.go',work/'vpn.go'],
        cwd=ROOT/'vm',env=dict(os.environ,GOARCH='riscv64',GOOS='linux',CGO_ENABLED='0'),check=True)
    pack(root,work/'new.gz')
    if args.compare:
        init=root/'init'
        init.write_text(init.read_text().replace('ifconfig eth0 mtu 4000','ifconfig eth0 mtu 1500'))
        pack(root,work/'old.gz')

def run(vm, args, work, label, data):
    token=secrets.token_hex(16)
    with socket.socket() as server:
        server.bind(('127.0.0.1',0));server.listen(4);server.settimeout(75)
        port=str(server.getsockname()[1])
        child=subprocess.Popen([vm,args.firmware,'-k',args.kernel,'-m','256M','-nogui','-initrd',
            work/(label+'.gz'),'-hostport',port,'-cmdline',f'console=ttyS0 panic=-1 ikport={port} ikkey={token}'],
            stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
        def get(kind):
            s=server.accept()[0];s.settimeout(35);s.setsockopt(socket.IPPROTO_TCP,socket.TCP_NODELAY,1)
            line=(token+' '+kind+'\n').encode()
            if filled(s,len(line))!=line: raise ValueError('guest handshake')
            return s
        try:
            with get('CTL') as ctl, get('USB') as a, get('DATA') as b:
                config=ctl.makefile('rb').readline(80).decode().strip()
                print(label, 'MTU and MSS', config, flush=True)
                if config!=('1500 1460' if label=='old' else '4000 3960'):
                    raise ValueError('unexpected guest network configuration')
                def trial(block):
                    start=time.monotonic()
                    for i in range(0,len(data),block):
                        part=data[i:i+block]
                        a.sendall(part)
                        if filled(b,len(part))!=part:
                            raise ValueError('corrupt payload')
                    return len(data)/1e6/(time.monotonic()-start)
                trial(16384) # warm both VMs equally
                for size in (1536, 12288, 16384, 49152, 16384, 12288, 1536):
                    yield size,trial(size)
        finally:
            child.kill();child.wait()

if __name__=='__main__':
    cli=argparse.ArgumentParser(description=__doc__)
    cli.add_argument('vm',nargs='?',default='/tmp/vm/rvvm')
    cli.add_argument('--root',type=Path,default=Path('/tmp/guestfs/root'))
    cli.add_argument('--kernel',default='/tmp/guestkernel/Image')
    cli.add_argument('--firmware',default='/tmp/vm/fw.bin')
    cli.add_argument('--compare')
    cli.add_argument('--rounds',type=int,default=1,choices=range(1,11))
    args=cli.parse_args()
    data=os.urandom(1536*1024)
    with tempfile.TemporaryDirectory() as t:
        work=Path(t)
        build(work,args)
        versions=[('new',args.vm)]
        if args.compare: versions.insert(0,('old',args.compare))
        results={}
        for _ in range(args.rounds):
            for label,vm in versions:
                for size,speed in run(vm,args,work,label,data):
                    results.setdefault((size,label),[]).append(speed)
                    print(label,size,round(speed,3),'MB/s',flush=True)
            versions.reverse()
        for key in sorted(results):
            print('median',*key,round(statistics.median(results[key]),3),'MB/s')
