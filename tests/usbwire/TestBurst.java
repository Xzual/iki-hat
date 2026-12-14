import android.hardware.usb.*;
import dev.ikihat.mobile.UsbWire;
import java.io.*;
import java.net.*;
import java.nio.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Host-only synthetic USB completion bursts; no real hardware/network traffic.
 * Mirror rt2800usb's 128 outstanding RX requests. Hold until each burst is
 * ready, then release all at once. Timestamp to first/last full USB/IP frame
 * at the guest end of a TCP loopback pair. Exclude data generation and refill
 * from latency figures. Throughput includes the socket round trip and refill.
 */
public final class TestBurst {
    static final int DEPTH=128, CAP=8192;
    static final class Queued {
        final UsbRequest r; final ByteBuffer b; final int id;
        Queued(UsbRequest r,ByteBuffer b,int id){this.r=r;this.b=b;this.id=id;}
    }
    static class Bursts extends UsbDeviceConnection {
        final ArrayDeque<Queued> held=new ArrayDeque<>();
        final ArrayDeque<UsbRequest> ready=new ArrayDeque<>();
        final Set<UsbRequest> closed=Collections.newSetFromMap(new IdentityHashMap<>());
        int posted, polls, missed, blocked, cancels;
        boolean pauseDequeue, paused;
        public synchronized boolean submitForTest(UsbRequest r, ByteBuffer b){
            if(closed.contains(r)||!b.isDirect()||b.position()!=0)throw new AssertionError("invalid reuse");
            held.addLast(new Queued(r,b,++posted)); notifyAll(); return true;
        }
        public synchronized boolean cancelForTest(UsbRequest r){
            Iterator<Queued> it=held.iterator();
            while(it.hasNext()){
                if(it.next().r==r){
                    it.remove();cancels++;ready.addLast(r);notifyAll();return true;
                }
            }
            return false;
        }
        public synchronized void closeForTest(UsbRequest r){
            assert closed.add(r):"double close";
            for(Queued q:held)assert q.r!=r:"closed before cancellation";
            assert !ready.contains(r):"closed before dequeue";
        }
        public synchronized UsbRequest requestWait(long timeout)throws TimeoutException{
            if(timeout==0)polls++;
            else{assert timeout==200;blocked++;}
            if(ready.isEmpty()&&timeout!=0){
                try{wait(timeout);}catch(InterruptedException e){return null;}
            }
            UsbRequest r=ready.pollFirst();
            if(r==null){
                if(timeout==0&&++missed%2==0)return null; // Some USB stacks signal an empty poll with null.
                throw new TimeoutException();
            }
            // Test-only barrier: interleave UNLINK with a native completion
            // already removed from the USB queue but not yet dispatched.
            if(timeout==0 && pauseDequeue) {
                paused=true;notifyAll();
                long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
                while(pauseDequeue && System.nanoTime()<until) {
                    try {wait(10);} catch(InterruptedException ex){throw new AssertionError(ex);}
                }
                assert !pauseDequeue;
            }
            return r;
        }
        synchronized long release(int count,int n)throws Exception{
            long limit=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
            while(held.size()!=DEPTH){
                if(System.nanoTime()>limit)throw new AssertionError("queue depth "+held.size());
                wait(5);
            }
            assert ready.isEmpty();
            for(int i=0;i<count;i++){
                Queued q=held.removeFirst();
                for(int j=0;j<n/4;j++)q.b.putInt(q.id+j);
                ready.addLast(q.r);
            }
            long stamp=System.nanoTime();
            notifyAll();
            return stamp;
        }
    }
    static final class Measured extends Socket {
        final Socket host;
        final OutputStream raw;
        final AtomicLong maxWrite=new AtomicLong();
        final AtomicLong writes=new AtomicLong(),flushes=new AtomicLong();
        final OutputStream counter=new OutputStream(){
            public void write(int b)throws IOException{writes.incrementAndGet();raw.write(b);}
            public void write(byte[] b,int i,int n)throws IOException{maxWrite.accumulateAndGet(n,Math::max);writes.incrementAndGet();raw.write(b,i,n);}
            public void flush()throws IOException{flushes.incrementAndGet();raw.flush();}
        };
        Measured(Socket s)throws IOException{host=s;raw=s.getOutputStream();}
        public InetAddress getInetAddress(){return host.getInetAddress();}
        public void setTcpNoDelay(boolean on)throws SocketException{host.setTcpNoDelay(on);}
        public InputStream getInputStream()throws IOException{return host.getInputStream();}
        public OutputStream getOutputStream(){return counter;}
        public void close()throws IOException{host.close();}
    }
    static long pct(long[] a,int p){return a[Math.min(a.length-1,a.length*p/100)]/1000;}
    static int send(OutputStream out,int first,int count)throws IOException{
        return send(out,first,count,CAP);
    }
    static int send(OutputStream out,int first,int count,int capacity)throws IOException{
        ByteBuffer hdr=ByteBuffer.allocate(48*count);
        for(int i=0;i<count;i++){
            hdr.position(48*i);hdr.putInt(1).putInt(++first).putInt(65538).putInt(1).putInt(1).putInt(0).putInt(capacity);
        }
        out.write(hdr.array());
        return first;
    }
    static void test(int count,int n,int rounds)throws Exception{
        test(count,n,rounds,CAP,800);
    }
    static void test(int count,int n,int rounds,int capacity,int warmup)throws Exception{
        try(ServerSocket ss=new ServerSocket(0,1,InetAddress.getLoopbackAddress());
            Socket peer=new Socket(ss.getInetAddress(),ss.getLocalPort());
            Measured host=new Measured(ss.accept())){
            peer.setSoTimeout(5000);peer.setTcpNoDelay(true);
            Bursts usb=new Bursts();
            AtomicReference<Throwable> failure=new AtomicReference<>();
            Thread worker=new Thread(()->{
                try{UsbWire.run(usb,new UsbInterface(),host);}
                catch(EOFException expected){}
                catch(Throwable t){failure.set(t);}
            });
            worker.start();
            DataInputStream in=new DataInputStream(new BufferedInputStream(peer.getInputStream(),32768));
            OutputStream out=peer.getOutputStream();
            int seq=send(out,0,DEPTH,capacity);
            int expected=0, pollBase=0, missBase=0;
            long[] first=new long[rounds],last=new long[rounds]; long start=0,flushBase=0,writeBase=0;
            byte[] message=new byte[48+n];
            ByteBuffer view=ByteBuffer.wrap(message);
            for(int i=-warmup;i<rounds;i++){
                if(i==0){
                    synchronized(usb){
                        long limit=System.nanoTime()+TimeUnit.SECONDS.toNanos(3);
                        while(usb.held.size()!=DEPTH&&System.nanoTime()<limit)usb.wait(20);
                        assert usb.held.size()==DEPTH;
                        pollBase=usb.polls;missBase=usb.missed;
                    }
                    Thread.sleep(1); // counters complete before timed phase
                    start=System.nanoTime();flushBase=host.flushes.get();writeBase=host.writes.get();
                }
                long kick=usb.release(count,n);
                for(int j=0;j<count;j++){
                    in.readFully(message);
                    if(i>=0&&j==0)first[i]=System.nanoTime()-kick;
                    if(i>=0&&j==count-1)last[i]=System.nanoTime()-kick;
                    expected++;
                    assert view.getInt(0)==3&&view.getInt(4)==expected&&view.getInt(20)==0&&view.getInt(24)==n;
                    for(int k=0;k<n/4;k++)assert view.getInt(48+k*4)==expected+k;
                }
                seq=send(out,seq,count,capacity);
            }
            long elapsed=System.nanoTime()-start;
            Thread.sleep(1); // let the sender account for its last flush
            long flushes=host.flushes.get()-flushBase,writes=host.writes.get()-writeBase;
            Arrays.sort(first);Arrays.sort(last);
            System.out.printf(Locale.US,"%d x %d B   frames=%d polls=%d missed=%d flushes=%d writes=%d   %.1f MB/s   first p50=%d p95=%d us  last p50=%d p95=%d us%n",
                count,n,count*rounds,usb.polls-pollBase,usb.missed-missBase,flushes,writes,count*(long)rounds*n*1000.0/elapsed,
                pct(first,50),pct(first,95),pct(last,50),pct(last,95));
            synchronized(usb){
                long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);
                while(usb.held.size()!=DEPTH&&System.nanoTime()<until)usb.wait(10);
                assert usb.held.size()==DEPTH;
                int polls=usb.polls;
                usb.wait(20);
                assert usb.polls==polls:"poll spin during idle";
                assert usb.polls<=expected:"unexpected zero-timeout loop";
            }
            peer.shutdownOutput();worker.join(3000);
            assert !worker.isAlive();
            if(failure.get()!=null)throw new AssertionError(failure.get());
            assert usb.held.isEmpty()&&usb.ready.isEmpty()&&usb.cancels==DEPTH;
            if(count==DEPTH){
                // All requests complete before the guest submits any more.
                // Include the final cancellation of the refilled queue.
                int expectedClosed=DEPTH+(rounds+warmup)*(capacity<=4096?0:DEPTH-64);
                assert usb.closed.size()==expectedClosed:"unexpected request count "+usb.closed.size();
            }
        }
    }
    private static void fullQueueReuse()throws Exception{
        test(DEPTH,1536,8,3860,2);
        test(DEPTH,1536,8,4096,2);
        test(DEPTH,1536,8,4097,2);
        System.out.println("PASS full N14 queue reuse, larger buffer cap and release");
    }
    private static void sparseToBurst()throws Exception{
        try(ServerSocket ss=new ServerSocket(0,1,InetAddress.getLoopbackAddress());
            Socket peer=new Socket(ss.getInetAddress(),ss.getLocalPort());
            Measured host=new Measured(ss.accept())){
            peer.setSoTimeout(4000);peer.setTcpNoDelay(true);
            Bursts usb=new Bursts();
            AtomicReference<Throwable> failure=new AtomicReference<>();
            Thread worker=new Thread(()->{
                try{UsbWire.run(usb,new UsbInterface(),host);}
                catch(EOFException expected){}
                catch(Throwable t){failure.set(t);}
            });
            worker.start();
            DataInputStream in=new DataInputStream(peer.getInputStream());
            OutputStream out=peer.getOutputStream();
            int seq=send(out,0,DEPTH), seen=0;
            byte[] message=new byte[48+1536];
            for(int i=0;i<128;i++){
                usb.release(1,1536);
                in.readFully(message);seen++;assert ByteBuffer.wrap(message).getInt(4)==seen;
                seq=send(out,seq,1);
            }
            int misses;
            synchronized(usb){
                misses=usb.missed;
                assert misses>=3&&misses<=24&&misses==usb.polls:"sparse polls "+misses;
            }
            for(int i=0;i<32;i++){
                usb.release(4,1536);
                for(int j=0;j<4;j++){
                    in.readFully(message);seen++;assert ByteBuffer.wrap(message).getInt(4)==seen;
                }
                seq=send(out,seq,4);
            }
            synchronized(usb){assert usb.missed-misses<=6:"extra probe on every group of four";}
            long base=host.writes.get();
            for(int n:new int[]{1536,4096}){
                message=new byte[48+n];
                usb.release(64,n);
                for(int j=0;j<64;j++){
                    in.readFully(message);
                    seen++;assert ByteBuffer.wrap(message).getInt(4)==seen;
                }
                long writes=host.writes.get();
                if(n==1536)assert writes-base<=15:"slow recovery "+(writes-base);
                assert host.maxWrite.get()<=16384:"batch too large";
                seq=send(out,seq,64);
            }
            peer.shutdownOutput();worker.join(3000);
            assert !worker.isAlive();
            if(failure.get()!=null)throw new AssertionError(failure.get());
            System.out.println("PASS sparse misses "+misses+"/128, burst recovery and 16 KiB cap");
        }
    }
    private static void race()throws Exception{
        try(ServerSocket ss=new ServerSocket(0,1,InetAddress.getLoopbackAddress());
            Socket peer=new Socket(ss.getInetAddress(),ss.getLocalPort());
            Measured host=new Measured(ss.accept())){
            peer.setSoTimeout(4000);peer.setTcpNoDelay(true);
            Bursts usb=new Bursts();
            usb.pauseDequeue=true;
            AtomicReference<Throwable> failure=new AtomicReference<>();
            Thread worker=new Thread(()->{
                try{UsbWire.run(usb,new UsbInterface(),host);}
                catch(EOFException expected){}
                catch(Throwable t){failure.set(t);}
            });
            worker.start();
            DataInputStream in=new DataInputStream(peer.getInputStream());
            OutputStream out=peer.getOutputStream();
            send(out,0,DEPTH);
            usb.release(2,1536);
            synchronized(usb){
                long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(2);
                while(!usb.paused && System.nanoTime()<deadline)usb.wait(5);
                assert usb.paused;
            }
            try{
                // UNLINK must flush frame 1 then its own response, even with the
                // second completed transfer suspended in requestWait.
                ByteBuffer b=ByteBuffer.allocate(48);
                b.putInt(2).putInt(1000).putInt(65538).putInt(0).putInt(0).putInt(2);
                out.write(b.array());
                byte[] frame=new byte[48+1536];
                in.readFully(frame);
                assert ByteBuffer.wrap(frame).getInt(4)==1;
                in.readFully(b.array());
                assert b.getInt(0)==4&&b.getInt(4)==1000&&b.getInt(20)==-104;
            }finally{
                synchronized(usb){usb.pauseDequeue=false;usb.notifyAll();}
            }
            // Transfer 2 was already dequeued but marked cancelled. No second
            // RET_SUBMIT is legal. Check an independent control reply next.
            ByteBuffer ctrl=ByteBuffer.allocate(48);
            ctrl.putInt(1).putInt(1001).putInt(65538).putInt(1).putInt(0).putInt(0).putInt(1);
            ctrl.put(40,(byte)128).put(41,(byte)8).put(46,(byte)1);
            out.write(ctrl.array());
            in.readFully(ctrl.array());
            assert ctrl.getInt(0)==3&&ctrl.getInt(4)==1001&&ctrl.getInt(24)==1;
            assert in.readByte()==1;
            peer.shutdownOutput();worker.join(3000);
            assert !worker.isAlive();
            if(failure.get()!=null)throw new AssertionError(failure.get());
            assert usb.held.isEmpty()&&usb.ready.isEmpty()&&usb.cancels==DEPTH-2;
            System.out.println("PASS concurrent unlink, staged RX and immediate control reply");
        }
    }
    public static void main(String[] args)throws Exception{
        if(args.length!=0 && args[0].equals("--race")){race();sparseToBurst();fullQueueReuse();return;}
        test(1,1536,4000);
        test(4,1536,1800);
        test(8,1536,3000);
        test(16,1536,1200);
        test(8,4096,1000);
        System.out.println("PASS ordered payloads, bounded polls and shutdown cancellation");
    }
}
