package android.hardware.usb;
import java.util.concurrent.*;
public class UsbDeviceConnection {
    byte[] desc={18,1,0,2,0,0,0,64,5,11,(byte)0xE8,23,0,0,1,2,3,1,
            9,2,32,0,1,1,0,(byte)0x80,100,9,4,0,0,2,(byte)255,(byte)255,(byte)255,0,
            7,5,(byte)129,2,0,2,0,7,5,2,2,0,2,0};
    public byte[] getRawDescriptors(){ return desc; }
    final BlockingQueue<UsbRequest> done=new LinkedBlockingQueue<>();
    int count;
    public boolean submitForTest(UsbRequest r,java.nio.ByteBuffer b){return false;}
    public boolean cancelForTest(UsbRequest r){return done.offer(r);}
    public void closeForTest(UsbRequest r){}
    public UsbRequest requestWait(long timeout) throws TimeoutException {
        try{ UsbRequest r=done.poll(timeout,TimeUnit.MILLISECONDS);
          if(r==null)throw new TimeoutException();return r;
        }catch(InterruptedException ex){return null;}
    }
    public int controlTransfer(int type,int req,int value,int index,byte[] data,int len,int timeout) {
        ++count;
        if(type==192&&req==7&&index==4096&&len==4){data[3]=0x53;return 4;}
        if(type==64&&req==6&&len==64&&index==8192&&data[63]==63)return 64;
        if(type==64&&req==1&&len==0&&value==8)return 0;
        throw new AssertionError();
    }
}
