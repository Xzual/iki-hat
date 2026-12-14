import java.net.*;
import java.io.*;
import java.nio.*;
import android.hardware.usb.*;
import dev.ikihat.mobile.UsbWire;
class TestWire {
 static final class MeasuredUsb extends UsbDeviceConnection {
   final UsbWire.Meter meter;
   volatile long[] first, last;
   MeasuredUsb(UsbWire.Meter m){meter=m;}
   public int controlTransfer(int type,int req,int value,int index,byte[] data,int len,int timeout){
     if(type==192&&req==7&&value==0&&index==0x1718&&len==4){
       first=meter.health();
       try{Thread.sleep(7);}catch(InterruptedException e){throw new AssertionError(e);}
       last=meter.health();
       data[0]=1;
       return 4;
     }
     return super.controlTransfer(type,req,value,index,data,len,timeout);
   }
 }
 static OutputStream out;
 static DataInputStream in;
 static int seq;
 static void x(int cmd,int ep,int dir,int flags,int len,int type,int request,int value,int index)throws Exception{
   ByteBuffer b=ByteBuffer.allocate(48);
   b.putInt(cmd).putInt(++seq).putInt(65538).putInt(dir).putInt(ep).putInt(flags).putInt(len);
   if(cmd==1&&ep==0){
     b.position(40);b.order(ByteOrder.LITTLE_ENDIAN).put((byte)type).put((byte)request).putShort((short)value).putShort((short)index).putShort((short)len);
   }
   out.write(b.array());
   if(dir==0&&len>0){
     byte[] data=new byte[len];
     for(int i=0;i<len;i++)data[i]=(byte)(i+(ep==0?0:seq));
     out.write(data);
   }
   out.flush();
 }
 static byte[] reply(int cmd,int expected,int status,int n,boolean read)throws Exception{
   byte[] h=new byte[48];in.readFully(h);
   ByteBuffer b=ByteBuffer.wrap(h);
   assert b.getInt(0)==cmd && b.getInt(4)==expected && b.getInt(20)==status && b.getInt(24)==n : java.util.Arrays.toString(h);
   byte[] data=new byte[read?n:0];in.readFully(data);return data;
 }
 static void check(UsbWire.Meter meter,long... expected){
   long[] copy=meter.snap();
   assert java.util.Arrays.equals(copy,expected):java.util.Arrays.toString(copy);
   copy[0]=-1;
   assert java.util.Arrays.equals(meter.snap(),expected):"snapshot exposes mutable counters";
 }
 public static void main(String[] args)throws Exception{
   ServerSocket ss=new ServerSocket(0,1,InetAddress.getLoopbackAddress());
   Socket client=new Socket(InetAddress.getLoopbackAddress(),ss.getLocalPort()),server=ss.accept();
   client.setSoTimeout(5000);client.setTcpNoDelay(true);
   UsbWire.Meter meter=new UsbWire.Meter();
   MeasuredUsb usb=new MeasuredUsb(meter);
   Thread t=new Thread(()->{try{UsbWire.run(usb,new UsbInterface(),server,meter);}
          catch(IOException e){assert e.getMessage().contains("USB/IP");} catch(Exception e){throw new AssertionError(e);}});t.start();
   in=new DataInputStream(client.getInputStream());out=client.getOutputStream();
   x(1,0,1,0,64,128,6,256,0);assert reply(3,seq,0,18,true)[15]==0;
   x(1,0,1,0,9,128,6,512,0);assert reply(3,seq,0,9,true)[2]==32;
   x(1,0,1,0,32,128,6,512,0);assert reply(3,seq,0,32,true)[2]==32;
   x(1,0,0,0,0,0,9,1,0);reply(3,seq,0,0,false);
   x(1,0,1,0,4,192,7,0,4096);assert reply(3,seq,0,4,true)[3]==0x53;
   x(1,0,0,0,64,64,6,0,8192);reply(3,seq,0,64,false);
   x(1,0,0,0,0,64,1,8,0);reply(3,seq,0,0,false);
   x(1,0,0,0,4,64,8,0,0);reply(3,seq,-32,0,false);
   check(meter,0,0,0,0,0);
   long[] initial=meter.health();
   assert java.util.Arrays.equals(initial,new long[]{512,0,0,0,0,0,0,0,0,0,0,0});
   for(int i=0;i<128;i++)x(1,1,1,0,512,0,0,0,0);
   int first=seq-127;
   x(1,1,1,0,1500,0,0,0,0);assert reply(3,seq,0,1,true)[0]==5;
   x(1,2,0,0,1500,0,0,0,0);reply(3,seq,0,1500,false);
   x(2,0,0,seq,0,0,0,0,0);reply(4,seq,0,0,false);
   for(int i=0;i<127;i++){x(2,0,0,first+i,0,0,0,0,0);reply(4,seq,-104,0,false);}
   int start=UsbRequest.initializations;
   for(int i=0;i<1024;i++){
     x(1,1,1,i%2,4096,0,0,0,0);
     byte[] buf=reply(3,seq,i%2==0?0:-121,1536,true);
     for(int j=0;j<buf.length;j++)assert buf[j]==(byte)j;
   }
   assert UsbRequest.initializations==start+1;
   System.out.println("PASS 1024 RX transfers, one initialized request, data and flags verified");
   start=UsbRequest.initializations;
   for(int i=0;i<512;i++){
     int length=(i%3==0)?90:(i%3==1)?1536:76;
     x(1,2,0,0,length,0,0,0,0);reply(3,seq,0,length,false);
   }
   assert UsbRequest.initializations-start<=1;
   System.out.println("PASS TX ACK/data reuse and exact lengths");
   long bytes=1+512L*1536;
   check(meter,513,513,512,0,bytes);
   // Cancel the last held RX. The mock completion FIFO delivers this
   // cancellation before the following successful zero-length response.
   x(2,0,0,first+127,0,0,0,0,0);reply(4,seq,-104,0,false);
   x(1,1,1,0,302,0,0,0,0);reply(3,seq,0,0,true);
   check(meter,513,513,512,1,bytes);
   x(1,1,1,0,303,0,0,0,0);reply(3,seq,-5,0,true);
   check(meter,513,513,513,1,bytes);
   x(1,1,1,0,4096,0,0,0,0);reply(3,seq,0,1536,true);
   x(1,1,1,1,4096,0,0,0,0);reply(3,seq,-121,1536,true);
   check(meter,514,513,514,3,bytes+1536);
   System.out.println("PASS meter snapshots, queue drains, cancellation, failed submit and short transfers");
   long[] a=meter.health();
   assert a[0]==512 && a[2]==1 && a[3]==0 && a[4]==0;
   x(1,0,1,0,4,192,7,0,0x1718);assert reply(3,seq,0,4,true)[0]==1;
   long[] b=meter.health();
   // Both timers span two health snapshots while the FIFO read is active.
   for(int field:new int[]{1,4}){
     assert usb.first[field]>=a[field] && b[field]>=usb.last[field];
     assert usb.last[field]-usb.first[field]>=4_000_000L;
   }
   assert b[3]==1;
   for(int i=0;i<10;i++){
     x(1,1,1,0,400+i,0,0,0,0);reply(3,seq,0,88,true);
   }
   long[] c=meter.health();
   assert c[4]==b[4] && c[5]-b[5]==2 && c[6]-b[6]==120 && c[7]-b[7]==1;
   String report=UsbWire.healthReport(initial,c);
   assert report.split("\n").length==4 && report.contains("512 B") &&
          report.contains("1 okuma") && report.contains("2 kare") &&
          report.contains("60 B") && report.contains("A-MPDU 1 (%50)"):report;
   assert UsbWire.healthReport(c,initial).isEmpty();
   assert UsbWire.healthReport(null,c).isEmpty();
   assert UsbWire.healthReport(initial,b).split("\n").length==3;
   c[0]=0;
   assert meter.health()[0]==512;
   x(1,1,1,0,512,0,0,0,0);
   x(1,0,1,0,4,192,7,0,4096);reply(3,seq,0,4,true);
   long[] held=meter.health();
   Thread.sleep(5);
   assert held[1]==meter.health()[1]:"empty timer running after refill";
   System.out.println("PASS max packet, FIFO time, queue refill, RXD data and A-MPDU counters");
   x(1,1,1,0,100000000,0,0,0,0);assert in.read()==-1;
   t.join(3000);assert !t.isAlive();ss.close();client.close();System.out.println("OK");
 }
}
