import socket,subprocess,threading,sys,struct
s=socket.socket()
s.bind(('127.0.0.1',0))
port=str(s.getsockname()[1])
s.listen(2)
token='cafe'*8
p=subprocess.Popen([sys.argv[1],sys.argv[2],'-k',sys.argv[3],'-initrd',sys.argv[4],'-nogui','-hostport',port,'-cmdline','console=ttyS0,115200 panic=-1 ikport='+port+' ikkey='+token],stdin=subprocess.DEVNULL)
try:
 s.settimeout(30)
 ctl,_=s.accept()
 ctl.settimeout(5)
 r=ctl.makefile('rb')
 assert r.readline()==(token+' CTL\n').encode()
 usb,_=s.accept()
 usb.settimeout(8)
 u=usb.makefile('rb')
 assert u.readline()==(token+' USB\n').encode()
 assert r.readline()==b'DRIVER\n'
 print('USB channel established',flush=True)
 h=u.read(48)
 print('USBIP first request', h.hex())
 assert len(h)==48 and h[:4]==bytes.fromhex('00000001')
 assert h[40:44]==b'\x80\x06\x00\x01'
 print('USBIP READ DEVICE DESCRIPTOR ok')
finally:
 p.terminate()
 p.wait()
