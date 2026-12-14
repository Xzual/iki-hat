package android.hardware.usb;
import java.nio.*;
public class UsbRequest {
    public static int initializations;
    UsbDeviceConnection c; int address; Object data;
    public boolean initialize(UsbDeviceConnection c, UsbEndpoint ep) { initializations++;this.c=c;address=ep.getAddress();return true;}
    public void setClientData(Object d){data=d;}
    public Object getClientData(){return data;}
    public boolean queue(ByteBuffer b) {
        if(c.submitForTest(this,b))return true;
        if(address==129 && b.capacity()==512)return true;
        if(address==129 && b.capacity()==302)return c.done.offer(this); // zero-length IN
        if(address==129 && b.capacity()==303)return false; // native submit rejected
        if(address==129){
            assert b.isDirect() && b.position()==0;
            if(b.capacity()>=400 && b.capacity()<410){
                // RT5392 RXINFO + 16-byte RXWI + 64-byte frame area + RXD.
                int i=b.capacity()-400;
                int flags=new int[]{0x12,0x8012,0x2,0x10,0x16,0x112,0x212,0x12,0x12,0x12}[i];
                ByteBuffer meta=b.duplicate().order(ByteOrder.LITTLE_ENDIAN);
                meta.putShort(0,(short)(i==7?84:i==8?79:80));
                meta.putShort(6,(short)(0xb000|(i==9?65:i==0?56:64)));
                meta.putShort(84,(short)flags);
                b.position(88);
            } else if(b.capacity()==4096){for(int i=0;i<1536;i++)b.put((byte)i);}
            else b.put((byte)5);
        }
        else {
            assert b.isDirect()&&b.position()==0;
            try {
                java.lang.reflect.Field f=data.getClass().getDeclaredField("seq");
                f.setAccessible(true);
                int seq=f.getInt(data);
                for(int j=0;j<b.limit();j++)assert b.get(j)==(byte)(j+seq);
            }catch(Exception e){throw new AssertionError(e);}
            b.position(b.limit());
        }
        return c.done.offer(this);
    }
    public boolean cancel(){return c.cancelForTest(this);}
    public void close(){if(c!=null)c.closeForTest(this);}
}
