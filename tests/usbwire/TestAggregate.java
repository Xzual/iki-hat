import android.hardware.usb.*;
import dev.ikihat.mobile.UsbWire;
import java.io.*;
import java.net.*;
import java.nio.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

/** Synthetic RXINFO/RXWI/RXD layout only. No radio or client traffic. */
public final class TestAggregate extends TestWire {
    static final int CAP = 16384;
    static class Queue extends TestBurst.Bursts {
        boolean delay;
        UsbRequest late;
        public synchronized boolean cancelForTest(UsbRequest r) {
            if (!delay) return super.cancelForTest(r);
            if(late!=null || !held.removeIf(q -> q.r==r))throw new AssertionError("unexpected cancel");
            late=r;
            delay=false;
            return true;
        }
        synchronized void releaseCancel() {
            ready.addLast(late);
            late=null;
            notifyAll();
        }
        synchronized void await(int depth) throws InterruptedException {
            long end=System.nanoTime()+3_000_000_000L;
            while(held.size()<depth && System.nanoTime()<end) wait(10);
            assert held.size()==depth : held.size();
        }
        synchronized void complete(int index, byte[] data) {
            TestBurst.Queued q=held.toArray(new TestBurst.Queued[0])[index];
            held.remove(q);
            q.b.put(data);
            ready.addLast(q.r);
            notifyAll();
        }
    }
    static byte[] record(int len, int mpdu, int flags) {
        ByteBuffer b=ByteBuffer.allocate(len+8).order(ByteOrder.LITTLE_ENDIAN);
        Arrays.fill(b.array(),(byte)0xa5);
        b.putShort(0,(short)len).putShort(6,(short)(0xb000|mpdu)).putShort(4+len,(short)flags);
        return b.array();
    }
    static byte[] concat(byte[]... chunks) throws IOException {
        ByteArrayOutputStream all=new ByteArrayOutputStream();
        for(byte[] part:chunks)all.write(part);
        return all.toByteArray();
    }
    static int post(int cap) throws Exception {
        x(1,1,1,0,cap,0,0,0,0);
        return seq;
    }
    static void verify(int id, byte[] data) throws Exception {
        assert Arrays.equals(reply(3,id,0,data.length,true),data):"changed RX bytes";
    }
    static void mainCases(Queue usb, UsbWire.Meter meter, TestBurst.Measured channel) throws Exception {
        long[] initial=meter.health();
        byte[] single=record(80,56,0x8012);
        byte[] mixed=concat(single,record(88,70,0x4012),record(28,10,0),record(80,56,0x112),new byte[4]);
        seq=Integer.MAX_VALUE-1; // comparisons must not depend on numeric sequence ordering
        int a=post(CAP), b=post(CAP), c=post(CAP);
        usb.await(3);
        usb.complete(1,mixed);
        verify(b,mixed); // do not wait for A
        usb.complete(1,single);
        verify(c,single);
        usb.complete(0,mixed);
        verify(a,mixed);
        long[] counts=meter.health();
        assert counts[5]==5 && counts[6]==308 && counts[7]==3 : Arrays.toString(counts);
        assert counts[8]==2 && counts[9]==2 && counts[10]==8 && counts[11]==0;
        String text=UsbWire.healthReport(initial, counts);
        assert text.contains("sıra farkı 2") && text.contains("Çoklu aktarım 2 (8 kayıt)"):text;
        assert !UsbWire.healthReport(Arrays.copyOf(initial,8),Arrays.copyOf(counts,8)).isEmpty();

        // Drop all descriptor counts for a malformed train but forward its bytes
        // intact. Test truncation, alignment, padding, length and trailing bytes.
        byte[] bad=single.clone();
        bad[0]=79;
        byte[][] many=new byte[128][];
        Arrays.fill(many, single);
        byte[] limit=concat(many);
        byte[][] damaged={concat(single,Arrays.copyOf(single,87)), concat(single,bad),
                concat(single,record(80,64,0x4012)), concat(single,new byte[5]),
                concat(single,record(80,9,0)), concat(single,record(3844,60,0x12)), new byte[4],
                concat(limit,single)};
        for(byte[] bytes:damaged){
            int id=post(CAP);usb.await(1);usb.complete(0,bytes);verify(id,bytes);
        }
        long[] after=meter.health();
        for(int i=5;i<=10;i++)assert counts[i]==after[i];
        assert after[11]==damaged.length;
        assert UsbWire.healthReport(counts,after).contains("Geçersiz aktarım "+damaged.length);
        // A normal URB remains a single-record response.
        int regular=post(3860);
        usb.await(1);usb.complete(0,mixed);verify(regular,mixed);
        assert meter.health()[5]==counts[5]+1 && meter.health()[9]==counts[9];

        // Remove the oldest request logically before native cancellation arrives.
        a=post(CAP);b=post(CAP);c=post(CAP);
        usb.await(3);
        synchronized(usb){usb.delay=true;}
        x(2,0,0,a,0,0,0,0,0);
        reply(4,seq,-104,0,false);
        usb.complete(0,single);
        verify(b,single);
        usb.releaseCancel();
        usb.complete(0,mixed);
        verify(c,mixed);
        assert meter.health()[8]==2 : "cancel counted as a reorder";
        long frames=meter.health()[5];
        int fullLimit=post(CAP);
        usb.await(1);usb.complete(0,limit);verify(fullLimit,limit);
        assert meter.health()[5]==frames+128;

        // A 64-deep aggregate queue is recycled completely, even after a
        // previous transfer size was cached. A header + 16 KiB is one write.
        byte[] block=record(2040,2024,0x12);
        byte[] full=concat(block,block,block,block,block,block,block,block);
        assert full.length==CAP;
        long[] base=meter.health();
        int created=0;
        for(int round=0;round<4;round++){
            int first=seq+1;
            for(int i=0;i<64;i++)post(CAP);
            usb.await(64);
            if(round==0)created=UsbRequest.initializations;
            else assert created==UsbRequest.initializations : "large RX allocation churn";
            synchronized(usb){
                for(int i=0;i<64;i++)usb.complete(0,full);
            }
            for(int i=0;i<64;i++)verify(first+i,full);
        }
        assert channel.maxWrite.get()==CAP+48 : channel.maxWrite;
        after=meter.health();
        assert after[8]==2 && after[9]-base[9]==256 && after[10]-base[10]==2048;
        assert after[5]-base[5]==2048 && after[6]-base[6]==2048L*2024;
        int low=post(CAP), high=post(65536);
        usb.await(2);
        byte[] largest=new byte[65536];Arrays.fill(largest,(byte)0x47);
        synchronized(usb){usb.complete(0,single);usb.complete(0,largest);}
        verify(low,single);verify(high,largest);
        assert channel.maxWrite.get()==65536+48;
        System.out.println("PASS RX aggregate layout, exact bytes, order counters, delayed cancellation and full queue reuse");
    }
    public static void main(String[] args)throws Exception{
        for(boolean overBudget:new boolean[]{false,true}){
            try(ServerSocket ss=new ServerSocket(0,1,InetAddress.getLoopbackAddress());
                Socket peer=new Socket(ss.getInetAddress(),ss.getLocalPort());
                TestBurst.Measured channel=new TestBurst.Measured(ss.accept())){
                peer.setSoTimeout(4000);peer.setTcpNoDelay(true);
                out=peer.getOutputStream();in=new DataInputStream(peer.getInputStream());
                Queue usb=new Queue();
                UsbWire.Meter meter=new UsbWire.Meter();
                AtomicReference<Throwable> problem=new AtomicReference<>();
                Thread worker=new Thread(()->{
                    try {UsbWire.run(usb,new UsbInterface(),channel,meter);}
                    catch(EOFException expected){if(overBudget)problem.set(expected);}
                    catch(IOException e){if(!overBudget || !e.getMessage().contains("sınırı"))problem.set(e);}
                    catch(Throwable t){problem.set(t);}
                });
                worker.start();
                if(overBudget){
                    for(int i=0;i<128;i++)post(65536);
                    usb.await(128);
                    post(65536);
                    assert in.read()==-1;
                }else{
                    mainCases(usb,meter,channel);
                    peer.shutdownOutput();
                }
                worker.join(4000);
                assert !worker.isAlive();
                assert problem.get()==null : problem.get();
                assert usb.held.isEmpty() && usb.ready.isEmpty() && usb.late==null;
                if(overBudget)assert usb.cancels==128 && usb.closed.size()==128;
            }
        }
        System.out.println("PASS 8 MiB bulk limit and pending request cleanup");
    }
}
