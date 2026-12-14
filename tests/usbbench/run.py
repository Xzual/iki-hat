#!/usr/bin/env python3
"""Boot a disposable VM with a single bulk-IN usbfs test interface. Local only."""
import sys, tempfile, secrets, struct, os, shutil, subprocess, socket, argparse, statistics, time
from pathlib import Path
sys.dont_write_bytecode=True
sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
from guest_wifi_test import pack
HERE=Path(__file__).resolve().parent
p=argparse.ArgumentParser(description=__doc__)
p.add_argument('--vm',default='/tmp/vm/rvvm')
p.add_argument('--fw',default='/tmp/vm/fw.bin')
p.add_argument('--kernel',default='/tmp/guestkernel/Image')
p.add_argument('--root',type=Path,default=Path('/tmp/guestfs/root'))
p.add_argument('--module',type=Path,help='vhci-hcd.ko override')
p.add_argument('--core',type=Path,help='usbip-core.ko override')
p.add_argument('--depth',type=int,default=128)
p.add_argument('--frames',type=int,default=2048)
p.add_argument('--rounds',type=int,default=3)
p.add_argument('--size',type=int,default=1536)
p.add_argument('--limit',type=int,default=4096)
p.add_argument('--bundle',type=int,default=1)
p.add_argument('--mtu',type=int,choices=[1500,4000],default=4000)
p.add_argument('--vsock',action='store_true',
    help='require VSOCK for USB/IP and control, with a VSOCK-enabled --vm and --root')
p.add_argument('--log',type=Path)
p.add_argument('--timeout',type=int,default=60)
args=p.parse_args()
assert 1<=args.bundle<=args.depth<=256 and args.frames>=args.depth and args.rounds>0
assert args.depth%args.bundle==0 and args.frames%args.bundle==0 and 4<=args.size<=args.limit<=32768
device=bytes.fromhex('12 01 00 02 00 00 00 40 0d f0 be ba 01 01 00 00 00 01')
config=bytes.fromhex('09 02 19 00 01 01 00 80 32 09 04 00 00 01 ff ff ff 00 07 05 81 02 00 02 00')
def control(h):
    typ,req,val,idx,n=struct.unpack('<BBHHH',h[40:])
    if typ==128 and req==6:
        data={1:device,2:config}.get(val>>8)
        if data is not None: return data[:n]
    if typ in (0,1,2) and req in (1,5,9,11):return b''
    if typ==128 and req==0:return bytes(n)
    return None

def receive(s,n):
    buf=s.read(n)
    if len(buf)!=n:raise EOFError('short read')
    return buf

def test(ctl,usb):
    u=usb.makefile('rb',32768)
    c=ctl.makefile('rb')
    # Process all enumeration controls synchronously. The first bulk request
    # confirms successful SET_CONFIGURATION, claim and submission in the guest.
    def next_seq():
        while True:
            h=receive(u,48)
            op,seq,dev,d,ep,flags,n=struct.unpack_from('!7I',h)
            if op!=1 or dev!=65538 or n>65536:raise ValueError(h.hex())
            if ep==1 and d==1 and n==args.limit:return seq
            if ep!=0:raise ValueError(h.hex())
            if d==0:receive(u,n)
            data=control(h)
            status=-32 if data is None else 0
            actual=(len(data or b'') if d else n)
            usb.sendall(struct.pack('!5IiI20x',3,seq,0,0,0,status,actual)+(data or b''))
    total=0
    results=[]
    suffix=bytes((j*17+23)&255 for j in range(4,args.size))
    bulk=struct.Struct('!5IiI20x')
    for r in range(args.rounds+1):
        n=args.frames if r else 4*args.depth
        # Fill the entire depth before sending the first response.
        seqs=[next_seq() for i in range(args.depth)]
        if not r:
            first=c.readline(512).strip()
            print(first.decode(),flush=True)
            expected=b'BEGIN vsock' if args.vsock else f'BEGIN {args.mtu}'.encode()
            if first!=expected:raise ValueError(first)
        started=time.monotonic()
        for i in range(0,n,args.bundle):
            if i>=args.depth:seqs=[next_seq() for j in range(args.bundle)]
            batch=seqs[i:i+args.bundle] if i<args.depth else seqs
            usb.sendall(b''.join(bulk.pack(3,seq,0,0,0,0,args.size)+struct.pack('<I',total+j)+suffix for j,seq in enumerate(batch)))
            total+=len(batch)
        done=c.readline(512).strip()
        elapsed=time.monotonic()-started
        if done!=f'DONE {r} {total}'.encode():raise ValueError(done)
        speed=n*args.size/1e6/elapsed
        print('warmup' if r==0 else f'run {r}',n,'URBs',round(speed,3),'MB/s',round(n/elapsed),'URBs/s',flush=True)
        if r:results.append(speed)
    print('PASS',total,'ordered bulk completions',total*args.size,'verified bytes; median',round(statistics.median(results),3),'MB/s',flush=True)

def run(tmp):
    temp=tmp/'root'
    if args.vsock and not (args.root/'lib/load-vsock.sh').is_file():
        p.error('--vsock requires a guest --root with lib/load-vsock.sh')
    shutil.copytree(args.root,temp,symlinks=True)
    subprocess.run(['go','build','-mod=vendor','-trimpath','-ldflags=-s -w','-o',temp/'linkagent',HERE/'bench.go'],
        cwd=HERE.parents[1]/'vm',
        env=dict(os.environ,GOOS='linux',GOARCH='riscv64',CGO_ENABLED='0',GOPROXY='off'),check=True)
    for fn,src in [('vhci-hcd.ko',args.module),('usbip-core.ko',args.core)]:
        if src:shutil.copy2(src,next(temp.rglob(fn)))
    init=temp/'init'
    init.write_text(init.read_text().replace('ifconfig eth0 mtu 4000',f'ifconfig eth0 mtu {args.mtu}'))
    pack(temp,tmp/'bench.gz')
    key=secrets.token_hex(16)
    with socket.socket() as sock,open(tmp/'log','w+b') as log:
        sock.bind(('127.0.0.1',0));sock.listen(2);sock.settimeout(args.timeout)
        port=str(sock.getsockname()[1])
        cmd=f'console=ttyS0 panic=-1 ikport={port} ikkey={key} depth={args.depth} frames={args.frames} rounds={args.rounds} size={args.size} limit={args.limit}'
        extra=[]
        if args.vsock:
            cmd+=' ikvsock=1'
            extra=['-ihvsock']
        vm=subprocess.Popen([args.vm,args.fw,'-k',args.kernel,'-m','256M','-nogui','-initrd',tmp/'bench.gz','-hostport',port,*extra,'-cmdline',cmd],stdout=log,stderr=log,stdin=subprocess.DEVNULL)
        success=False
        def get(kind):
            s,_=sock.accept()
            s.setsockopt(socket.IPPROTO_TCP,socket.TCP_NODELAY,1);s.settimeout(args.timeout)
            h=(key+' '+kind+'\n').encode()
            try:
                # Transport writes can arrive in fragments. Never consume any
                # bytes of the first USB/IP request with the greeting.
                data=bytearray()
                while len(data)<len(h):
                    fragment=s.recv(len(h)-len(data))
                    if not fragment:raise EOFError('short greeting')
                    data.extend(fragment)
                if data!=h:raise ValueError('wrong peer')
            except Exception:
                s.close()
                raise
            return s
        try:
            with get('VCTL' if args.vsock else 'CTL') as ctl,get('USB') as usb:
                try:test(ctl,usb)
                except Exception:
                    ctl.settimeout(.25)
                    try:print('control status',ctl.recv(512))
                    except OSError:pass
                    raise
            success=True
        finally:
            vm.kill();vm.wait();log.seek(0)
            output=log.read().decode('utf-8','ignore').replace(key,'[redacted]')
            if args.log:args.log.write_text(output)
            if not success:print(output[-2600:])

print('vm',args.vm,'transport','vsock' if args.vsock else 'tcp','module',args.module or 'root stock','depth',args.depth,'bundle',args.bundle,'size',args.size,'limit',args.limit,flush=True)
with tempfile.TemporaryDirectory() as work:run(Path(work))
