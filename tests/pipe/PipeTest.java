package dev.ikihat.mobile;

import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static dev.ikihat.mobile.FlowRouter.*;

/** Exercises production framing end to end on loopback. The two peers simulate
 *  independent network stacks. Every datagram and reply is synthetic. */
public final class PipeTest {
    static final int MAX = PacketPipe.MTU;
    static final int WIFI = 10000, CABLE = 20000, ADAPTIVE = 30000;
    static void check(boolean b, String why) {
        if (!b) throw new AssertionError(why);
    }
    static long now() { return System.nanoTime()/1000000L; }
    static void put16(byte[] p,int i,int n) {p[i]=(byte)(n>>>8); p[i+1]=(byte)n;}
    static void put32(byte[] p,int i,int n) {put16(p,i,n>>>16); put16(p,i+2,n);}
    static int u16(byte[] p,int i) {return ((p[i]&255)<<8)|(p[i+1]&255);}
    static int checksum(byte[] p,int start,int end,int sum) {
        for(int i=start;i<end;i+=2) sum+=((p[i]&255)<<8)+(i+1<end?p[i+1]&255:0);
        while(sum>65535)sum=(sum>>>16)+(sum&65535);
        return ~sum&65535;
    }
    // Synthetic IPv4 datagrams. TCP flows use a SYN followed by ACK/PSH.
    static byte[] packet(int port,boolean tcp,boolean initial,int serial,int length,boolean reply) {
        byte[] p=new byte[length];
        p[0]=0x45; put16(p,2,length); put16(p,4,serial); p[6]=64;
        p[8]=64; p[9]=(byte)(tcp?6:17);
        put32(p,reply?16:12,0xc0000202); put32(p,reply?12:16,0xcb00712a);
        put16(p,10,checksum(p,0,20,0));
        put16(p,reply?22:20,port); put16(p,reply?20:22,443);
        if(tcp) {
            put32(p,24,serial+123456);
            if(reply || !initial) put32(p,28,serial+123457);
            p[32]=0x50; p[33]=(byte)(initial?(reply?18:2):24);
            put16(p,34,65535);
        } else put16(p,24,length-20);
        for(int i=tcp?40:28;i<length;i++) p[i]=(byte)(i*31+serial*7+(reply?17:0));
        int seed=(length-20)+p[9]+u16(p,12)+u16(p,14)+u16(p,16)+u16(p,18);
        int checksum=checksum(p,20,length,seed);
        put16(p,tcp?36:26,checksum==0?65535:checksum);
        return p;
    }

    static final class Pair implements Closeable {
        final Socket client, peer;
        Pair() throws IOException {
            InetAddress local=InetAddress.getByName("127.0.0.1");
            try(ServerSocket server=new ServerSocket(0,1,local)) {
                client=new Socket(local,server.getLocalPort());
                peer=server.accept();
                peer.setTcpNoDelay(true); client.setTcpNoDelay(true);
            }
        }
        public void close() throws IOException {
            try { client.close(); } finally { peer.close(); }
        }
    }
    static final class Fixture implements AutoCloseable, PacketPipe.Sink {
        final AtomicReference<Throwable> failure=new AtomicReference<>();
        final FlowRouter router;
        final Path phone,usb;
        final AtomicInteger mask=new AtomicInteger(BOTH);
        final AtomicInteger returned=new AtomicInteger();
        final Object tun=new Object();
        final class Path {
            final Pair pair;
            final int lane;
            final AtomicInteger lost=new AtomicInteger();
            final PacketPipe pipe;
            final CountDownLatch ended=new CountDownLatch(1);
            final CountDownLatch stuck=new CountDownLatch(1);
            final Semaphore window=new Semaphore(64);
            final Queue<byte[]> requests=new ConcurrentLinkedQueue<>();
            final Queue<byte[]> replies=new ConcurrentLinkedQueue<>();
            final Thread echo;
            long sent;
            Path(int id,boolean block) throws IOException {
                lane=id;
                pair=new Pair();
                OutputStream out=pair.client.getOutputStream();
                // Deterministic backpressure at the transport boundary. Only the
                // affected output thread blocks, and close must interrupt it.
                if(block) out=new OutputStream() {
                    public void write(int b) throws IOException { throw new IOException(); }
                    public void write(byte[] b,int off,int n) throws IOException {
                        stuck.countDown();
                        try { new CountDownLatch(1).await(); }
                        catch (InterruptedException expected) {throw new InterruptedIOException();}
                    }
                };
                pipe=new PacketPipe(lane,pair,pair.client.getInputStream(),out,pair.client,Fixture.this);
                echo=new Thread(this::peerLoop,"loopback-peer-"+lane);
                pipe.start();
                echo.start();
            }
            void peerLoop() {
                try(DataInputStream in=new DataInputStream(new BufferedInputStream(pair.peer.getInputStream()));
                    DataOutputStream out=new DataOutputStream(pair.peer.getOutputStream())) {
                    while(true) {
                        int len;
                        try { len=in.readUnsignedShort(); } catch(EOFException closed) { return; }
                        check(len>=28 && len<=MAX,"wire length");
                        byte[] p=new byte[len]; in.readFully(p);
                        check(Arrays.equals(requests.poll(),p),"wrong outgoing lane, data, or order");
                        int port=u16(p,20);
                        check((port/10000)==lane || port/10000==3,"fixed UID escaped its route");
                        int serial=u16(p,4);
                        byte[] reply=packet(port,p[9]==6,p[9]==6 && (p[33]&2)!=0,serial,len,true);
                        replies.add(reply);
                        // Split the two-byte frame prefix and occasionally split the payload.
                        out.write(len>>>8); out.write(len);
                        int cut=serial%11;
                        if(cut>0)out.write(reply,0,cut);
                        out.write(reply,cut,len-cut);
                    }
                } catch(SocketException e) {
                    if(!pair.peer.isClosed() && !pair.client.isClosed())failure.compareAndSet(null,e);
                } catch(Throwable t) {failure.compareAndSet(null,t);}
            }
            void disconnect() throws Exception {
                pair.peer.close();
                check(ended.await(3,TimeUnit.SECONDS),"missing path loss");
                check(lost.get()==1,"lost callback called twice");
            }
        }
        Fixture(boolean stalledUsb)throws IOException {
            Map<Integer,Integer> modes=new HashMap<>();
            modes.put(11001,PHONE); modes.put(11002,USB); modes.put(11003,BOTH);
            router=new FlowRouter(modes,(proto,src,sp,dst,dp)->11000+sp/10000);
            phone=new Path(PHONE,false); usb=new Path(USB,stalledUsb);
        }
        Path path(int lane) { return lane==PHONE?phone:usb; }
        public void lost(PacketPipe source) {
            Path p=path(source.lane);
            p.lost.incrementAndGet();
            mask.getAndUpdate(m->m&~source.lane);
            p.ended.countDown();
        }
        public void receive(PacketPipe source,byte[] data,int n) {
            Path p=path(source.lane);
            try {
                // Mirror serialization into a single TUN output shared by both paths.
                synchronized(tun) {
                    check(Arrays.equals(p.replies.poll(),Arrays.copyOf(data,n)),"bad return length, order, or bytes");
                }
                router.received(source.lane,n,now());
                returned.incrementAndGet();
                p.window.release();
            } catch(Throwable t) { failure.compareAndSet(null,t); }
        }
        int route(byte[] packet) { return router.route(packet,0,packet.length,now(),mask.get()); }
        int send(byte[] packet)throws Exception {
            int lane=route(packet);
            check(lane==PHONE || lane==USB,"unexpected drop");
            Path p=path(lane);
            if(!p.window.tryAcquire(3,TimeUnit.SECONDS)) {
                healthy();
                throw new AssertionError("other lane stalled");
            }
            p.requests.add(packet.clone());
            check(p.pipe.send(packet,packet.length),"queue rejected bounded traffic");
            p.sent+=packet.length;
            Arrays.fill(packet,(byte)0x55); // caller immediately reuses its TUN buffer
            return lane;
        }
        void healthy() {
            if (failure.get()!=null)throw new AssertionError(failure.get());
        }
        void await(int expected)throws Exception {
            long until=now()+4000;
            while (returned.get()<expected && now()<until) {healthy();Thread.sleep(1);}
            healthy();
            check(returned.get()==expected,"missing or duplicated responses");
            for(Path p:new Path[]{phone,usb}) {
                check(p.requests.isEmpty() && p.replies.isEmpty(),"unconsumed frame");
                check(router.receivedBytes(p.lane)==p.sent,"incorrect received byte accounting");
            }
        }
        public void close() throws Exception {
            phone.pipe.close();usb.pipe.close();
            phone.pair.close();usb.pair.close();
            for(Path p:new Path[]{phone,usb}) {
                p.echo.join(1500);
                check(!p.echo.isAlive(),"stuck echo thread");
                check(!p.pipe.send(new byte[40],40),"accepted send after close");
            }
            healthy();
        }
    }

    static void exchange() throws Exception {
        try(Fixture f=new Fixture(false)) {
            int[] lanes=new int[96]; int frames=8192;
            long start=System.nanoTime();
            for(int i=0;i<frames;i++) {
                int slot=i%lanes.length;
                int port=(slot%3+1)*10000+slot;
                boolean tcp=(slot&1)==0, first=i<96;
                int len=tcp && first ? 40 : (i%2==0?MAX:43+i%1357);
                int lane=f.send(packet(port,tcp,first,i,len,false));
                if(first)lanes[slot]=lane;
                check(lane==lanes[slot],"flow changed path");
            }
            f.await(frames);
            long duration=System.nanoTime()-start;
            for(Fixture.Path p:new Fixture.Path[]{f.phone,f.usb}) {
                check(p.sent>0 && p.sent==f.router.sentBytes(p.lane),"outbound counters");
                check(p.pipe.congested.get()==0 && p.lost.get()==0,"unexpected queue loss");
            }
            long bytes=f.phone.sent+f.usb.sent;
            System.out.printf(Locale.ROOT,"PASS %d framed loopback requests and replies, %d bytes each direction, %.2f MB/s local JVM payload (one direction)%n",
                              frames,bytes,bytes*1000.0/duration);
        }
    }

    static void disconnect()throws Exception {
        try(Fixture f=new Fixture(false)) {
            int one=f.send(packet(ADAPTIVE,true,true,1,40,false));
            int two=f.send(packet(ADAPTIVE+1,true,true,2,40,false));
            check(one==PHONE && two==USB,"initial weighting");
            f.await(2);
            f.usb.disconnect();
            check(f.route(packet(ADAPTIVE+1,true,false,3,80,false))==DROP,"established flow silently rerouted");
            check(f.route(packet(CABLE,false,false,4,90,false))==DROP,"fixed USB escaped after disconnect");
            check(f.send(packet(ADAPTIVE+2,true,true,5,40,false))==PHONE,"new adaptive connection unavailable");
            for(int n=0;n<256;n++)check(f.send(packet(WIFI,false,false,n,MAX,false))==PHONE,"phone unavailable");
            f.await(259);
            check(f.usb.lost.get()==1 && f.phone.lost.get()==0,"wrong path notified");
            System.out.println("PASS disconnect notification, fixed path isolation, live lane and new adaptive flow");
        }
    }

    static void saturation()throws Exception {
        try(Fixture f=new Fixture(true)) {
            byte[] pkt=packet(CABLE,false,false,1,MAX,false);
            check(f.route(pkt)==USB && f.usb.pipe.send(pkt,MAX),"prime stalled path");
            check(f.usb.stuck.await(2,TimeUnit.SECONDS),"failed to block path");
            int rejected=0;
            for(int i=0;i<1024;i++) {
                check(f.route(pkt)==USB,"blocked route changed");
                if(!f.usb.pipe.send(pkt,pkt.length))rejected++;
            }
            check(rejected>850 && f.usb.pipe.congested.get()==rejected,"unbounded or uncounted congestion");
            for(int i=0;i<256;i++)f.send(packet(WIFI,false,false,i,MAX,false));
            f.await(256);
            check(f.phone.pipe.congested.get()==0,"cross-lane congestion");
            CountDownLatch start=new CountDownLatch(1);
            Thread[] closers=new Thread[8];
            for(int i=0;i<closers.length;i++){
                final int k=i;
                closers[i]=new Thread(()->{
                    try{start.await();}catch(InterruptedException ex){return;}
                    if((k&1)==0){f.phone.pipe.close();f.usb.pipe.close();}
                    else{f.usb.pipe.close();f.phone.pipe.close();}
                });
                closers[i].start();
            }
            start.countDown();
            for(Thread closer:closers) {closer.join(1500);check(!closer.isAlive(),"deadlock on concurrent close");}
            check(f.phone.lost.get()==0 && f.usb.lost.get()==0,"explicit close reported as fault");
            System.out.println("PASS bounded saturation, independent healthy lane, concurrent shutdown");
        }
    }
    static void ensureShutdown() throws Exception {
        for(Thread t:Thread.getAllStackTraces().keySet()) {
            if(t.getName().startsWith("VPN-send-")||t.getName().startsWith("VPN-receive-")) {
                t.join(1500); check(!t.isAlive(),"worker leaked: "+t.getName());
            }
        }
    }
    // Deterministic stream boundaries, malformed IPv4, malformed frame sizes and
    // truncation. Never deliver an incomplete frame or skip past a bad length.
    static final class ReadCheck extends ByteArrayInputStream implements PacketPipe.Sink {
        private final CountDownLatch ended=new CountDownLatch(1);
        private final int limit;
        private final List<byte[]> received=new ArrayList<>();
        ReadCheck(byte[] frames,int limit) {super(frames);this.limit=limit;}
        @Override public int read(byte[] b,int off,int n){return super.read(b,off,Math.min(limit,n));}
        public void receive(PacketPipe src,byte[] b,int n){
            received.add(Arrays.copyOf(b,n));
        }
        public void lost(PacketPipe src){ended.countDown();}
        void verify(List<byte[]> expected)throws Exception{
            new PacketPipe(USB,null,this,new ByteArrayOutputStream(),this,this).start();
            check(ended.await(3,TimeUnit.SECONDS),"framing timeout");
            check(received.size()==expected.size(),"frame count mismatch");
            for(int i=0;i<received.size();i++)check(Arrays.equals(received.get(i),expected.get(i)),"frame "+i+" mismatch");
        }
    }
    static void readBoundaries()throws Exception {
        List<byte[]> expected=new ArrayList<>();
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        DataOutputStream out=new DataOutputStream(bytes);
        for(int i=0;i<180;i++){
            byte[] p=packet(CABLE,false,false,i,i%2==0?MAX:28+i,true);
            switch(i%13){
                case 1: p[0]=0x65;break; // IPv6
                case 2: p[0]=0x44;break; // invalid IHL
                case 3: p[3]++;break; // mismatched IP length
                default:expected.add(p);
            }
            out.writeShort(p.length);out.write(p);
        }
        byte[] good=bytes.toByteArray();
        for(int chunk:new int[]{1,2,3,43,1399,1402,4096,32767,32768}){
            new ReadCheck(good,chunk).verify(expected);
        }
        for(int bad:new int[]{0,19,MAX+1,65535}){
            bytes.reset();out.write(good);out.writeShort(bad);out.write(good);
            new ReadCheck(bytes.toByteArray(),32768).verify(expected);
        }
        bytes.reset();out.write(good);out.writeShort(MAX);out.write(new byte[MAX-1]);
        new ReadCheck(bytes.toByteArray(),4096).verify(expected);
        new ReadCheck(Arrays.copyOf(good,good.length+1),32768).verify(expected);
        System.out.println("PASS split, joined, truncated, malformed and max-size VPN frames");
    }

    public static void main(String[] args)throws Exception {
        readBoundaries(); ensureShutdown();
        exchange(); ensureShutdown();
        disconnect(); ensureShutdown();
        saturation(); ensureShutdown();
    }
}
