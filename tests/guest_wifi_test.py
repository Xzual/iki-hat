#!/usr/bin/env python3
"""Offline Wi-Fi discovery, WPA2, DHCP, DNS and HTTPS guest integration test.

Uses only synthetic Linux radios, a temporary test certificate, test-only
hostapd + dnsmasq and an in-guest TLS server. No USB or physical Wi-Fi.
The production runtime remains untouched. First run downloads three signed
Alpine test packages, pinned by SHA-256. Run after building Linux guest.
"""
import argparse, gzip, hashlib, io, lzma, os, secrets, shutil, socket
import ssl, stat, subprocess, tarfile, tempfile, time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
PACKAGES = {
    'hostapd-2.11-r4.apk': ('usr/sbin/hostapd', 'bf013ae685d62de9940f6831f8e39b1bccd0eb2f7a1a324c5c96505d3c0fce8a'),
    'dnsmasq-2.91-r1.apk': ('usr/sbin/dnsmasq', '84eec99e29616ec9a3a8e77b0b0728e3bf0fbbf5508735d5cfd161bba563dd2e'),
    'openssl-3.5.10-r0.apk': ('usr/bin/openssl', '530a0ce4932ba46e445912ee4bdc825d296f354f9bf7d62c0caca52259c28960'),
}
PSK = hashlib.pbkdf2_hmac('sha1',b'Synthetic-Lab-Only',b'TestVirtual',4096,32).hex()
PRE = '''
insmod /lib/mac80211_hwsim.ko radios=2 || busybox poweroff -f
ifconfig wlan1 192.168.201.1 netmask 255.255.255.0 up
cat > /tmp/ap.conf <<'AP'
interface=wlan1
driver=nl80211
ssid=TestVirtual
hw_mode=g
channel=6
wpa=2
wpa_key_mgmt=WPA-PSK
rsn_pairwise=CCMP
wpa_psk=__PSK__
AP
hostapd -B /tmp/ap.conf
dnsmasq --no-daemon --no-resolv --no-hosts --address=/test.invalid/192.168.201.1 --interface=wlan1 --bind-interfaces --dhcp-range=192.168.201.50,192.168.201.60,1h --dhcp-option=6,192.168.201.1 --dhcp-leasefile=/tmp/leases --user=root --group=root &
(cd /test && openssl s_server -quiet -WWW -accept 192.168.201.1:443 -cert server.crt -key server.key) &
'''.replace('__PSK__', PSK)

def pack(root, output):
    archive = bytearray()
    def add(name, mode, data=b'', major=0, minor=0):
        n = (name + '\0').encode()
        fields = (len(archive)+1, mode, 0, 0, 1, 0, len(data), 0, 0, major, minor, len(n), 0)
        archive.extend(b'070701' + b''.join(('%08x' % k).encode() for k in fields) + n)
        archive.extend(bytes(-len(archive) % 4))
        archive.extend(data)
        archive.extend(bytes(-len(archive) % 4))
    for p in sorted(root.rglob('*')):
        data = os.readlink(p).encode() if p.is_symlink() else p.read_bytes() if p.is_file() else b''
        add(str(p.relative_to(root)), p.lstat().st_mode, data)
    add('dev/console',stat.S_IFCHR|0o600,b'',5,1)
    add('dev/null',stat.S_IFCHR|0o666,b'',1,3)
    add('TRAILER!!!',0)
    output.write_bytes(gzip.compress(archive,compresslevel=2))

def build(work, args):
    root = work/'root'
    shutil.copytree(args.root,root,symlinks=True)
    for name,(path,digest) in PACKAGES.items():
        pkg = args.cache/name
        if not pkg.exists():
            args.cache.mkdir(parents=True,exist_ok=True)
            subprocess.run(['curl','-fsSL','https://dl-cdn.alpinelinux.org/alpine/v3.22/main/riscv64/'+name,'-o',str(pkg)],check=True)
        data = pkg.read_bytes()
        if hashlib.sha256(data).hexdigest()!=digest:
            raise ValueError('package verification failed')
        with tarfile.open(fileobj=io.BytesIO(data),mode='r:gz') as bundle:
            target = root/'sbin'/Path(path).name
            target.write_bytes(bundle.extractfile(path).read())
            target.chmod(0o755)
    hwsim = next((args.kernel/'deb/usr/lib/modules').rglob('mac80211_hwsim.ko.xz'))
    (root/'lib/mac80211_hwsim.ko').write_bytes(lzma.decompress(hwsim.read_bytes()))
    (root/'etc/passwd').write_text('root:x:0:0:root:/:/bin/sh\n')
    (root/'etc/group').write_text('root:x:0:\n')
    test = root/'test'
    test.mkdir()
    subprocess.run(['openssl','req','-x509','-newkey','ec','-pkeyopt','ec_paramgen_curve:prime256v1','-nodes','-days','1','-subj','/CN=test.invalid','-addext','subjectAltName=DNS:test.invalid','-keyout','server.key','-out','server.crt'],cwd=test,check=True)
    (test/'binary.dat').write_bytes(os.urandom(256*1024))
    init = root/'init'
    body = init.read_text()
    assert body.count('ifconfig lo up')==1
    pre=PRE
    if os.getenv('TEST_80211N')=='1':
        pre=pre.replace('hw_mode=g','hw_mode=g\nieee80211n=1\nwmm_enabled=1\nctrl_interface=/run/checkap')
    init.write_text(body.replace('ifconfig lo up','ifconfig lo up\n'+pre))
    agent = (ROOT/'vm/linkagent.go').read_text()
    # Only in the HT test fixture. Ask the synthetic AP to verify the
    # capabilities it actually received before declaring the guest ready.
    if os.getenv('TEST_80211N')=='1':
        expected = 'ff000000000000000000' if os.getenv('TEST_SINGLE_HT')=='1' else 'ffff0000000000000000'
        check = r'''
func correctHT() bool {
    local := &net.UnixAddr{Name:"/run/ap-client",Net:"unixgram"}
    ap := &net.UnixAddr{Name:"/run/checkap/wlan1",Net:"unixgram"}
    sock,err := net.DialUnix("unixgram",local,ap)
    if err!=nil{return false}
    defer os.Remove(local.Name)
    defer sock.Close()
    sock.SetDeadline(time.Now().Add(2*time.Second))
    if _,err=sock.Write([]byte("STA-FIRST")); err!=nil{return false}
    b:=make([]byte,16384)
    n,err:=sock.Read(b)
    if err!=nil{return false}
    info:=string(b[:n])
    return strings.Contains(info,"[WMM]") && strings.Contains(info,"[HT]") &&
        field(info,"ht_mcs_bitmask")=="__MASK__"
}
'''
        marker='msg := "READY"'
        assert agent.count(marker)==1
        agent=agent.replace(marker,'if !correctHT() {return "RADIO"}; '+marker)+check.replace('__MASK__',expected)
    assert agent.count('if !attach() {')==1
    probe = 'testUSB := dial("USB"); if testUSB == nil {return}; defer testUSB.Close(); ' if args.java else ''
    (work/'test.go').write_text(agent.replace('if !attach() {',probe+'if false {'))
    shutil.copy(ROOT/"vm/vpn.go",work/"vpn.go")
    subprocess.run([args.go,'build','-trimpath','-ldflags=-s -w','-o',str(root/'linkagent'),str(work/'test.go'),str(work/'vpn.go')],cwd=ROOT/'vm',env=dict(os.environ,GOARCH='riscv64',GOOS='linux',CGO_ENABLED='0'),check=True)
    pack(root,work/'test.gz')

def line(s):
    data = bytearray()
    while len(data)<256:
        b = s.recv(1)
        if not b: raise EOFError('guest disconnected')
        if b==b'\n': return data.decode('ascii')
        data.extend(b)
    raise ValueError('oversize line')

def scan(ctl):
    """Require discovery on the USB-side guest before sending any credentials."""
    deadline = time.monotonic()+45
    ctl.sendall(b'SCAN\n')
    found = False
    for _ in range(65):
        if time.monotonic() >= deadline:
            raise TimeoutError("scan timeout")
        ctl.settimeout(max(1,deadline-time.monotonic()))
        reply = line(ctl)
        if reply=='SCANNED':
            if not found:
                raise AssertionError('TestVirtual missing from scan')
            ctl.settimeout(100)
            return
        fields = reply.split()
        if len(fields)!=5 or fields[0]!='AP':
            raise AssertionError('unexpected scan status: '+reply)
        _, name, rssi, frequency, security = fields
        if bytes.fromhex(name)==b'TestVirtual':
            assert -120<=int(rssi)<=0 and int(frequency)==2437 and security=='WPA2', reply
            found = True
            print(f'Discovered TestVirtual at {rssi} dBm, {frequency} MHz, {security}',flush=True)
    raise AssertionError('too many scan replies')

def test(work,args):
    token = secrets.token_hex(16)
    with socket.socket() as server, (work/'log').open('wb') as log:
        server.bind(('127.0.0.1',0))
        server.listen(2)
        server.settimeout(90)
        port = str(server.getsockname()[1])
        cmd = [args.vm,args.firmware,'-k',str(args.kernel/'Image'),'-m','256M','-nogui',
               '-initrd',str(work/'test.gz'),'-hostport',port,'-cmdline',
               f'console=ttyS0 panic=-1 ikport={port} ikkey={token}']
        guest = subprocess.Popen(cmd,stdout=log,stderr=log,stdin=subprocess.DEVNULL)
        try:
            with server.accept()[0] as ctl:
                ctl.settimeout(100)
                for expected in (token+' CTL','DRIVER','WLAN'):
                    assert line(ctl)==expected
                scan(ctl)
                ctl.sendall((b'TestVirtual'.hex()+' '+PSK+'\n').encode())
                state = line(ctl)
                assert state=='READY', state
                print('Virtual WPA2 + DHCP ready', flush=True)
                ctl.sendall(b'V\n')
                with server.accept()[0] as tun:
                    import struct
                    tun.settimeout(20)
                    assert line(tun)==token+' DATA' and line(tun)=='OK'
                    dns=bytes.fromhex('100101000001000000000000047465737407696e76616c69640000010001')
                    udp=struct.pack('!4H',32887,53,len(dns)+8,0)+dns
                    ip=struct.pack('!BBHHHBBH4s4s',69,0,len(udp)+20,7,0,64,17,0,socket.inet_aton('192.0.2.2'),socket.inet_aton('192.0.2.53'))
                    sm=sum(struct.unpack('!10H',ip))
                    while sm>>16:sm=(sm&65535)+(sm>>16)
                    raw=ip[:10]+struct.pack('!H',65535-sm)+ip[12:]+udp
                    tun.sendall(struct.pack('!H',len(raw))+raw)
                    size=struct.unpack('!H',tun.recv(2,socket.MSG_WAITALL))[0]
                    result=tun.recv(size,socket.MSG_WAITALL)
                    assert result[28:30]==dns[:2] and socket.inet_aton('192.168.201.1') in result
                    print('PASS local VPN packet path to isolated DNS')
                    def checksum(s):
                        if len(s)%2:s+=bytes(1)
                        sm=sum(struct.unpack('!%dH'%(len(s)//2),s))
                        while sm>>16:sm=(sm&65535)+(sm>>16)
                        return 65535-sm
                    def tcp(seq,ack,flags,body=b''):
                        h=struct.pack('!HHIIBBHHH',38001,53,seq,ack,80,flags,32768,0,0)+body
                        pseudo=ip[12:]+struct.pack('!HH',6,len(h))
                        h=h[:16]+struct.pack('!H',checksum(pseudo+h))+h[18:]
                        v=ip[:2]+struct.pack('!H',20+len(h))+ip[4:9]+bytes([6,0,0])+ip[12:]
                        frame=v[:10]+struct.pack('!H',checksum(v))+v[12:]+h
                        tun.sendall(struct.pack('!H',len(frame))+frame)
                    def packet():
                        n=struct.unpack('!H',tun.recv(2,socket.MSG_WAITALL))[0]
                        return tun.recv(n,socket.MSG_WAITALL)
                    tcp(101,0,2)
                    syn=packet()
                    assert syn[33]&18==18
                    ack=(struct.unpack('!I',syn[24:28])[0]+1)%2**32
                    tcp(102,ack,16)
                    tcp(102,ack,24,struct.pack('!H',len(dns))+dns)
                    for n in range(6):
                        response=packet()
                        if socket.inet_aton('192.168.201.1') in response[40:]:break
                    else:raise AssertionError('TCP forwarding failed')
                    print('PASS TCP handshake and data through guest VPN')
                ctl.sendall(b'P\n')
                with server.accept()[0] as data:
                    data.settimeout(30)
                    assert line(data)==token+' DATA'
                    data.sendall(b'test.invalid\n')
                    state = line(data)
                    assert state=='OK',state
                    fixture = work/'root/test'
                    ctx = ssl.create_default_context(cafile=str(fixture/'server.crt'))
                    with ctx.wrap_socket(data,server_hostname='test.invalid') as tls:
                        tls.sendall(b'GET /binary.dat HTTP/1.0\r\nHost: test.invalid\r\n\r\n')
                        buf = bytearray()
                        while len(buf)<300000:
                            chunk = tls.recv(16384)
                            if not chunk: break
                            buf.extend(chunk)
                        header,body = buf.split(b'\r\n\r\n',1)
                        assert b' 200 ' in header and body==(fixture/'binary.dat').read_bytes(),(header,len(body))
                        print(f'PASS: virtual scan, WPA2, DHCP, guest DNS, authenticated TLS, {len(body)} bytes matched')
        except Exception:
            print((work/'log').read_text(errors='replace')[-2500:].replace(token,'<token>'))
            raise
        finally:
            guest.kill()
            guest.wait()

def java_test(work, args):
    mock = ROOT/'tests/link'
    context = (mock/'android/content/Context.java').read_text()
    (work/'Context.java').write_text(context)
    (work/'libguest.so').symlink_to(Path(args.vm).resolve())
    (work/'fw.bin').symlink_to(Path(args.firmware).resolve())
    (work/'Image').symlink_to((args.kernel/'Image').resolve())
    (work/'root.gz').symlink_to('test.gz')
    src = ROOT/'src/dev/ikihat/mobile'
    subprocess.run(['javac','--release','8','-encoding','UTF-8','-d',str(work),work/'Context.java',
        *(mock/'android/net').glob('*.java'),*(mock/'android/hardware/usb').glob('*.java'),mock/'UsbWire.java',ROOT/'tests/GuestWifi.java',
        src/'Link.java', src/'Transfer.java'], check=True)
    subprocess.run(['keytool','-importcert','-alias','fixture','-file',work/'root/test/server.crt',
        '-keystore',work/'test.p12','-storepass','fixture','-noprompt'],check=True)
    subprocess.run(['java','-Djavax.net.ssl.trustStore='+str(work/'test.p12'),
        '-Djavax.net.ssl.trustStorePassword=fixture','-cp',work,'dev.ikihat.mobile.GuestWifi'],
        env=dict(os.environ,TESTROOT=str(work)),check=True,timeout=225)

if __name__=='__main__':
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('--kernel',type=Path,default=Path('/tmp/guestkernel'))
    cli.add_argument('--root',type=Path,default=Path('/tmp/guestfs/root'))
    cli.add_argument('--cache',type=Path,default=Path('/tmp/ikihat-test-packages'))
    cli.add_argument('--vm',default='/tmp/vm/rvvm')
    cli.add_argument('--firmware',default='/tmp/vm/fw.bin')
    cli.add_argument('--go',default='go')
    cli.add_argument('--java',action='store_true',help='Run with desktop Java 17 and production Link + Transfer')
    args = cli.parse_args()
    with tempfile.TemporaryDirectory() as td:
        work = Path(td)
        build(work,args)
        (java_test if args.java else test)(work,args)
