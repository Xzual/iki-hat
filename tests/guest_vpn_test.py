#!/usr/bin/env python3
"""Exercise vm/vpn.go repeatedly within an isolated synthetic guest.

No TUN device, external addresses or real USB hardware. The host sends only
length-prefixed fixture records over one loopback connection. The controlled
guest's DHCP server points to an isolated resolver with a single test domain.
"""
import argparse
from pathlib import Path
import secrets
import socket
import struct
import subprocess
import tempfile
import time
from guest_wifi_test import build, line, scan, PSK

CLIENT = socket.inet_aton('192.0.2.2')
DNS = socket.inet_aton('192.0.2.53')
ANSWER = socket.inet_aton('192.168.201.1')
QUERY = bytes.fromhex('01000001000000000000047465737407696e76616c69640000010001')
HALF = struct.Struct('!H')


def checksum(data):
    if len(data) % 2:
        data += b'\0'
    total = sum(struct.unpack(f'!{len(data)//2}H', data))
    while total >> 16:
        total = (total & 65535) + (total >> 16)
    return 65535 - total


def read_n(channel, size):
    buf = bytearray()
    while len(buf) < size:
        part = channel.recv(size-len(buf))
        if not part:
            raise EOFError('tunnel interrupted')
        buf.extend(part)
    return bytes(buf)


def check(con, round_number):
    """Interleave 4 TCP and 8 UDP DNS exchanges. Reuse 5-tuples after restart."""
    # Exercise both the VPN DNS remapping and ordinary private IPv4 routes.
    def destination(port):
        return DNS if port%2 else ANSWER

    def issue(proto, request):
        port = HALF.unpack_from(request)[0]
        header = struct.pack('!BBHHHBBH4s4s', 69, 0, len(request)+20, 1, 0,
                             64, proto, 0, CLIENT, destination(port))
        msg = header[:10] + HALF.pack(checksum(header)) + header[12:] + request
        con.sendall(HALF.pack(len(msg)) + msg)

    def tcp(port, seq, ack=0, flags=2, body=b''):
        data = struct.pack('!HHIIBBHHH',port,53,seq,ack&0xffffffff,80,flags,32768,0,0)+body
        pseudo = CLIENT + destination(port) + struct.pack('!HH',6,len(data))
        issue(6,data[:16]+HALF.pack(checksum(pseudo+data))+data[18:])

    tcp_ports = range(38001,38005)
    udp_ports = range(33001,33009)
    queries = {p:HALF.pack((p+round_number*100)&65535)+QUERY
               for p in (*tcp_ports,*udp_ports)}
    for port in tcp_ports:
        tcp(port,101)
    for port in udp_ports:
        query = queries[port]
        issue(17,struct.pack('!4H',port,53,len(query)+8,0)+query)
    pending = set(queries)
    bases = {}
    payloads = {p:bytearray() for p in tcp_ports}
    deadline = time.monotonic()+20
    while pending:
        if time.monotonic()>=deadline:
            raise TimeoutError(f'missing {sorted(pending)}')
        con.settimeout(max(.1,deadline-time.monotonic()))
        try:
            size = HALF.unpack(read_n(con,2))[0]
        except TimeoutError as e:
            raise TimeoutError(f'missing {sorted(pending)}') from e
        if not 28<=size<=1400:
            raise AssertionError(f'invalid guest frame size {size}')
        ip = read_n(con,size)
        assert ip[0]==69 and checksum(ip[:20])==0
        assert HALF.unpack_from(ip,2)[0]==size
        sp,dp = struct.unpack('!HH',ip[20:24])
        assert sp==53 and dp in queries, (sp,dp)
        assert ip[12:20]==destination(dp)+CLIENT
        if ip[9]==17:
            assert dp in udp_ports
            reply=ip[28:]
        elif ip[9]==6:
            assert dp in tcp_ports
            seq=struct.unpack_from('!I',ip,24)[0]
            assert not ip[33]&4, f'TCP {dp} reset'
            if ip[33]&2:
                assert ip[33]&16
                bases[dp]=(seq+1)&0xffffffff
                tcp(dp,102,seq+1,16)
                q=queries[dp]
                tcp(dp,102,seq+1,24,HALF.pack(len(q))+q)
                continue
            data=ip[20+(ip[32]>>4)*4:]
            if not data:
                continue
            buf=payloads[dp]
            if seq==(bases[dp]+len(buf))&0xffffffff:
                buf.extend(data)
            tcp(dp,104+len(queries[dp]),bases[dp]+len(buf),16)
            if len(buf)<2 or len(buf)<2+HALF.unpack_from(buf)[0]:
                continue
            reply=buf[2:]
        else:
            raise AssertionError(f'Unexpected IPv4 protocol {ip[9]}')
        assert reply[:2]==queries[dp][:2] and reply[2]&128 and ANSWER in reply
        pending.discard(dp)
    # Keep flows live when tearing down to check cancellation and tuple reuse.


def run(work,args):
    token=secrets.token_hex(16)
    with socket.socket() as server, (work/'log').open('wb') as log:
        server.bind(('127.0.0.1',0))
        server.listen(4)
        server.settimeout(60)
        port=str(server.getsockname()[1])
        cmd=[args.vm,args.firmware,'-k',str(args.kernel/'Image'),'-m','256M','-nogui',
             '-initrd',str(work/'test.gz'),'-hostport',port,'-cmdline',
             f'console=ttyS0 panic=-1 ikport={port} ikkey={token}']
        if args.vsock:
            cmd[-1]+=' ikvsock=1'
            cmd.append('-ihvsock')
        proc=subprocess.Popen(cmd,stdout=log,stderr=log,stdin=subprocess.DEVNULL)
        try:
            with server.accept()[0] as ctl:
                ctl.settimeout(95)
                for expected in (token+(' VCTL' if args.vsock else ' CTL'),'DRIVER','WLAN'):
                    assert line(ctl)==expected
                scan(ctl)
                ctl.sendall((b'TestVirtual'.hex()+' '+PSK+'\n').encode())
                state=line(ctl)
                assert state=='READY',state
                server.settimeout(10)
                print('Guest associated once',flush=True)

                def request():
                    ctl.sendall(b'V\n')
                    con=server.accept()[0]
                    con.settimeout(15)
                    assert line(con)==token+' DATA'
                    return con,line(con)

                delayed=0
                for i in range(args.rounds):
                    start=time.monotonic()
                    retries=0
                    while True:
                        con,status=request()
                        if status=='OK':
                            break
                        con.close()
                        if status!='BUSY' or time.monotonic()-start>5:
                            raise AssertionError(f'session {i+1} reopen: {status}')
                        retries+=1
                        time.sleep(.1)
                    if retries:
                        delayed+=1
                    with con:
                        if i==0:
                            extra,status=request()
                            extra.close()
                            assert status=='BUSY',status
                            print('Concurrent second VPN request rejected as busy',flush=True)
                        check(con,i)
                    print(f'{i+1}: 4 TCP + 8 UDP, {retries} busy retries, '
                          f'{time.monotonic()-start:.3f}s',flush=True)
                print(f'PASS: {args.rounds} sessions, {delayed} delayed reopen(s)',flush=True)
        except Exception:
            print((work/'log').read_text(errors='replace')[-1800:].replace(token,'<redacted>'))
            raise
        finally:
            proc.kill()
            proc.wait()


if __name__=='__main__':
    cli=argparse.ArgumentParser(description=__doc__)
    cli.add_argument('--kernel',type=Path,default=Path('/tmp/guestkernel'))
    cli.add_argument('--root',type=Path,default=Path('/tmp/guestfs/root'))
    cli.add_argument('--cache',type=Path,default=Path('/tmp/ikihat-test-packages'))
    cli.add_argument('--vm',default='/tmp/vm/rvvm')
    cli.add_argument('--firmware',default='/tmp/vm/fw.bin')
    cli.add_argument('--go',default='go')
    cli.add_argument('--vsock',action='store_true')
    cli.add_argument('--rounds',type=int,default=8)
    args=cli.parse_args()
    args.java=False
    if not __debug__:
        cli.error('test assertions must be enabled')
    if not 2<=args.rounds<=32:
        cli.error('use 2 to 32 rounds')
    with tempfile.TemporaryDirectory() as td:
        work=Path(td)
        # dnsmasq --no-daemon uses a single-threaded debug mode which
        # serializes TCP clients. Use normal per-request workers instead.
        import guest_wifi_test
        guest_wifi_test.PRE = guest_wifi_test.PRE.replace('--no-daemon','--keep-in-foreground')
        build(work,args)
        run(work,args)
