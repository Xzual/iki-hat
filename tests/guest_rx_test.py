#!/usr/bin/env python3
"""Offline USB-N14 fixture. Use a real Linux guest and synthetic register file.
No device access, no real radio or external connections.
"""
import argparse, os, secrets, socket, struct, subprocess, tempfile, threading
from pathlib import Path
from guest_test import UsbFixture, receive, readline

class Adapter(UsbFixture):
    def __init__(self,aggregate):
        self.depth=64 if aggregate else 128
        super().__init__()
        self.transfers=[]
        self.values=[]
        self.done=threading.Event()
        self.error=None
        self.count=0

    def control(self, setup, out):
        bm,req,value,index,n=struct.unpack('<BBHHH',setup)
        self.count+=1
        if bm==0x40 and req==1: return b''
        if bm==0xc0 and req==7 and n==4:
            if index==0x400: return struct.pack('<I',128)
            if index==0x101c: return struct.pack('<I',1)
            if index in (0x500,0x7010,0x1200): return bytes(4)
        result=super().control(setup,out)
        if bm==0x40 and index==0x2a0 and req==6 and n==4:
            self.values.append(struct.unpack('<I',out)[0])
            if len(self.transfers)>=self.depth and self.values[-1] & 0x400000: self.done.set()
        if result is None: print('unknown',setup.hex())
        return result

    def serve(self,conn):
        try:
            while True:
                h=receive(conn,48)
                op,seq,dev,d,ep,flags,n=struct.unpack('!7I',h[:28])
                if op==2:
                    conn.sendall(struct.pack('!5Ii24x',4,seq,0,0,0,0))
                    continue
                assert op==1 and n<=65536 and dev==65538
                out=b'' if d else receive(conn,n)
                if ep and d:
                    assert ep==1
                    self.transfers.append(n)
                    if len(self.transfers)>=self.depth and any(v&0x400000 for v in self.values):
                        self.done.set()
                    continue
                data=self.control(h[40:48],out) if not ep else b''
                rc=-32 if data is None else 0
                data=data or b''
                actual=0 if rc else (len(data) if d else len(out))
                conn.sendall(struct.pack('!5IiI20x',3,seq,0,0,0,rc,actual)+data)
        except Exception as exc:
            self.error=exc
            self.done.set()

def run(args):
    dev=Adapter(args.aggregate)
    key=secrets.token_hex(16)
    with socket.socket() as s, tempfile.TemporaryFile() as log:
        s.bind(('127.0.0.1',0))
        port=str(s.getsockname()[1])
        s.listen(2)
        s.settimeout(50)
        extra=' ikagg=1' if args.aggregate else ''
        cmd=[args.vm,args.fw,'-k',args.kernel,'-initrd',args.initrd,'-m','256M','-nogui',
             '-cmdline',f'console=ttyS0 panic=-1 ikport={port} ikkey={key} ikvsock=1'+extra,
             '-hostport',port,'-ihvsock']
        proc=subprocess.Popen(cmd,stdin=subprocess.DEVNULL,stdout=log,stderr=log)
        try:
            with s.accept()[0] as ctl,s.accept()[0] as usb:
                ctl.settimeout(35)
                usb.settimeout(35)
                assert readline(ctl)==key+' VCTL' and readline(usb)==key+' USB'
                threading.Thread(target=dev.serve,args=(usb,),daemon=True).start()
                assert readline(ctl)=='DRIVER' and readline(ctl)=='WLAN'
                ctl.sendall(b'SCAN\n')
                assert dev.done.wait(24)
                if dev.error: raise dev.error
                print('cfg',list(map(hex,dev.values)),'lengths',set(dev.transfers),'reads',len(dev.transfers),'controls',dev.count)
                assert len(dev.transfers)>=dev.depth and set(dev.transfers)=={16384 if args.aggregate else 3860}
                assert any(bool(v&0x200000)==args.aggregate and v&0x400000 for v in dev.values)
                print('PASS expected receive length, depth and simulated DMA setting')
        finally:
            proc.kill()
            proc.wait()
            log.seek(0)
            print(log.read().decode(errors='replace').replace(key,'[REDACTED]')[-1600:])
if __name__=='__main__':
    cli=argparse.ArgumentParser(description=__doc__)
    cli.add_argument('--vm',default='/tmp/vm/rvvm')
    cli.add_argument('--fw',default='/tmp/vm/fw.bin')
    cli.add_argument('--kernel',default='/tmp/guestkernel/Image')
    cli.add_argument('--initrd',default='/tmp/guestfs/root.gz')
    cli.add_argument('--aggregate',action='store_true')
    run(cli.parse_args())

