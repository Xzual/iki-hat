import java.io.*;
import java.net.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import android.hardware.usb.*;
import dev.ikihat.mobile.UsbWire;

// Mock real blocking EP0 reads. No clocks are used to decide who won the race.
class TestStatus extends TestWire {
    static final class Delayed extends UsbDeviceConnection {
        final CountDownLatch started=new CountDownLatch(1), release=new CountDownLatch(1);
        int calls;
        public int controlTransfer(int type,int req,int value,int index,byte[] data,int len,int timeout) {
            if(index!=0x1718)return super.controlTransfer(type,req,value,index,data,len,timeout);
            assert type==192 && req==7 && value==0 && len==4;
            int order=++calls;
            started.countDown();
            try {
                if(!release.await(4,TimeUnit.SECONDS))throw new IllegalStateException("status blocked bulk");
            }catch(InterruptedException e){throw new IllegalStateException(e);}
            data[0]=(byte)order;
            return order==2 ? 1 : order==3 ? -1 : 4;
        }
    }
    public static void main(String[] args)throws Exception{
        for(boolean disconnect:new boolean[]{false,true}){
            Delayed device=new Delayed();
            AtomicReference<Throwable> error=new AtomicReference<>();
            try(ServerSocket socket=new ServerSocket(0,1,InetAddress.getLoopbackAddress());
                Socket peer=new Socket(InetAddress.getLoopbackAddress(),socket.getLocalPort());
                Socket channel=socket.accept()){
                peer.setTcpNoDelay(true);
                peer.setSoTimeout(2500);
                in=new DataInputStream(peer.getInputStream());
                out=peer.getOutputStream();
                Thread session=new Thread(()->{
                    try{UsbWire.run(device,new UsbInterface(),channel);}
                    catch(IOException normal){if(!channel.isClosed())error.set(normal);}
                    catch(Throwable t){error.set(t);}
                });
                session.start();
                try {
                    x(1,0,1,0,4,192,7,0,0x1718);
                    int first=seq;
                    assert device.started.await(2,TimeUnit.SECONDS);
                    x(1,1,1,0,4096,0,0,0,0);
                    assert reply(3,seq,0,1536,true)[2]==2;
                    x(1,2,0,0,90,0,0,0,0);
                    reply(3,seq,0,90,false);
                    x(2,0,0,first,0,0,0,0,0);
                    if(!disconnect) {
                        device.release.countDown();
                        assert reply(3,first,0,4,true)[0]==1;
                        reply(4,seq,0,0,false);
                        x(1,0,1,1,4,192,7,0,0x1718);
                        x(1,0,1,0,4,192,7,0,0x1718);
                        x(1,0,1,0,4,192,7,0,4096);
                        assert reply(3,seq-2,-121,1,true)[0]==2;
                        reply(3,seq-1,-32,0,true);
                        assert reply(3,seq,0,4,true)[3]==0x53;
                        for(int i=0;i<512;i++)x(1,0,1,0,4,192,7,0,0x1718);
                        for(int i=0;i<512;i++)assert reply(3,seq-511+i,0,4,true)[0]==(byte)(4+i);
                    }
                }finally{
                    peer.close();
                    device.release.countDown();
                    session.join(3000);
                }
                assert !session.isAlive() && error.get()==null : error.get();
                assert device.calls==(disconnect?1:515);
            }
        }
        System.out.println("PASS bulk IN/OUT during a blocked FIFO read, ordered controls, unlink, short/error and shutdown");
    }
}
