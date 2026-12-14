package dev.ikihat.mobile;

import java.util.*;
import java.util.concurrent.CountDownLatch;
import static dev.ikihat.mobile.FlowRouter.*;

/** Pure synthetic packets only. No sockets, Android process or network access. */
public class FlowRouterTest {
    private static final int A = 10100, B = 10101, C = 10102;
    private static final int SRC = 0xc0000202, DST = 0xcb0071fe, DNS = 0xc0000235;
    static final class Who implements Owner {
        int value = A, calls, proto, src, sp, dst, dp;
        boolean unavailable;
        public int uid(int p, int a, int b, int c, int d) {
            calls++; proto=p; src=a; sp=b; dst=c; dp=d;
            if (unavailable) throw new SecurityException();
            return value;
        }
    }
    static Map<Integer,Integer> policies(int... modes) {
        Map<Integer,Integer> m = new HashMap<>();
        for (int i=0; i<modes.length; i++) m.put(A+i, modes[i]);
        return m;
    }
    static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    static void eq(long actual, long expected) {
        if (actual!=expected) throw new AssertionError("expected " + expected + ", got " + actual);
    }
    static void put16(byte[] b, int i, int v) {
        b[i]=(byte)(v>>>8); b[i+1]=(byte)v;
    }
    static void put32(byte[] b, int i, int v) {
        put16(b,i,v>>>16); put16(b,i+2,v);
    }
    static byte[] header(int protocol, int len, int port) {
        byte[] b=new byte[len];
        b[0]=0x45; put16(b,2,len); b[6]=0x40; b[8]=64; b[9]=(byte)protocol;
        put32(b,12,SRC); put32(b,16,DST);
        put16(b,20,port); put16(b,22,443);
        return b;
    }
    static byte[] udp(int port) {
        byte[] b=header(17,52,port); put16(b,24,b.length-20); return b;
    }
    static byte[] tcp(int port, int seq, int flags) {
        byte[] b=header(6,40,port); put32(b,24,seq);
        b[32]=0x50; b[33]=(byte)flags; return b;
    }
    static byte[] dns(int port) {
        byte[] b=udp(port); put32(b,16,DNS); put16(b,22,53); return b;
    }
    static int send(FlowRouter r,byte[] pkt,long t,int mask) {
        return r.route(pkt,0,pkt.length,t,mask);
    }
    static void testSticky() {
        Who w=new Who(); Map<Integer,Integer> rules=policies(BOTH,USB);
        FlowRouter r=new FlowRouter(rules,w); rules.clear();
        byte[] p=tcp(60347,0xffeebbcc,2);
        byte[] offset=new byte[44]; System.arraycopy(p,0,offset,2,p.length);
        eq(r.route(offset,2,40,1,BOTH),PHONE);
        eq(w.proto,6); eq(w.src,SRC); eq(w.sp,60347); eq(w.dst,DST); eq(w.dp,443);
        eq(send(r,p,2,BOTH),PHONE); // SYN retry
        eq(r.connections(PHONE),1); eq(r.connections(USB),0);
        p[33]=16;
        for(int i=0;i<100;i++)eq(send(r,p,3+i,BOTH),PHONE);
        eq(w.calls,2); eq(r.sentBytes(PHONE),102*40);
        eq(send(r,p,103,USB),DROP); eq(r.sentBytes(USB),0);
        eq(send(r,p,104,BOTH),PHONE);
        // A new ISN replaces its old binding. With no other competing
        // connection, that new transfer starts on the faster path again.
        eq(send(r,tcp(60347,123,2),105,BOTH),PHONE);
        eq(r.connections(PHONE),2);
        eq(send(r,p,106,BOTH),PHONE);
        w.value=B; eq(send(r,tcp(60347,124,2),107,PHONE),DROP);
        eq(send(r,p,108,BOTH),DROP);
        eq(send(r,tcp(60347,124,2),109,BOTH),USB);
        eq(send(r,tcp(60347,124,4),110,BOTH),USB); eq(r.flowCount(),0);
        eq(send(r,p,111,BOTH),DROP);
        eq(send(r,tcp(60347,300,2),120,BOTH),USB);
        eq(send(r,tcp(60347,302,17),123,BOTH),USB);
        eq(send(r,p,62000,BOTH),DROP);
        System.out.println("PASS TCP tuple, offset, SYN reuse, retransmit, reset, close and outage semantics");
    }
    static void testUdp() {
        Who w=new Who(); FlowRouter r=new FlowRouter(policies(PHONE,USB),w);
        byte[] p=udp(45555);
        for(int i=0;i<1000;i++)eq(send(r,p,i,BOTH),PHONE);
        eq(w.calls,1);
        w.value=B; eq(send(r,p,1000,BOTH),USB); eq(w.calls,2);
        eq(send(r,p,1010,PHONE),DROP); eq(send(r,p,1050,BOTH),USB);
        w.value=A; eq(send(r,p,1300,BOTH),PHONE); eq(w.calls,3);
        eq(r.connections(PHONE),2); eq(r.connections(USB),1);
        w.value=-1;
        for(int i=0;i<1000;i++)eq(send(r,p,1600+i,BOTH),DROP);
        check(w.calls<=10); eq(r.unknownOwners(),w.calls-3);
        w.value=B; eq(send(r,p,3000,BOTH),USB);
        w.value=C; eq(send(r,p,3400,BOTH),DROP);
        w.unavailable=true; eq(send(r,p,3700,BOTH),DROP);
        w.unavailable=false; w.value=B;
        eq(send(r,udp(1),124000,BOTH),USB); eq(r.flowCount(),1);
        // Protocol is part of the key.
        w.value=A; eq(send(r,tcp(1,20,2),124001,BOTH),PHONE); eq(r.flowCount(),2);
        eq(send(r,udp(1),124002,BOTH),USB);
        System.out.println("PASS UDP cache, bounded UID checks, port reuse, denial, expiry and protocol separation");
    }
    static void testDns() {
        Who w=new Who(); w.value=-1;
        FlowRouter mixed=new FlowRouter(policies(PHONE,USB),w);
        byte[] normal=udp(100);
        eq(send(mixed,normal,0,BOTH),DROP);
        put16(normal,22,53); eq(send(mixed,normal,1,BOTH),DROP);
        put32(normal,16,DNS); put16(normal,22,443); eq(send(mixed,normal,2,BOTH),DROP);
        eq(send(mixed,dns(100),3,USB),USB);
        w.value=A;
        eq(send(mixed,dns(100),253,BOTH),PHONE); // no lingering anonymous route
        w.value=1051; eq(send(mixed,dns(101),300,PHONE),PHONE);
        eq(send(mixed,udp(101),301,BOTH),DROP);
        w.value=C; eq(send(mixed,dns(102),302,BOTH),DROP);
        w.value=-1;
        FlowRouter fixed=new FlowRouter(policies(USB,USB),w);
        eq(send(fixed,udp(104),1,PHONE),DROP);
        eq(send(fixed,udp(104),2,BOTH),USB);
        eq(send(fixed,dns(105),3,PHONE),DROP);
        eq(send(fixed,dns(106),4,BOTH),USB);
        eq(send(fixed,tcp(1024,42,2),5,BOTH),USB);
        w.value=C; eq(send(fixed,tcp(1025,42,2),6,BOTH),DROP);
        eq(send(new FlowRouter(policies(),w),dns(123),1,BOTH),DROP);
        FlowRouter onlyDual=new FlowRouter(policies(BOTH),w);
        w.value=A;
        eq(send(onlyDual,dns(999),0,BOTH),PHONE);
        eq(onlyDual.connections(PHONE),0);
        eq(send(onlyDual,tcp(987,1,2),1,BOTH),PHONE);
        eq(send(onlyDual,tcp(988,2,2),2,BOTH),USB);
        check(mixed.unresolvedOwners()>0);
        System.out.println("PASS synthetic DNS only, unmapped UID rejection, common policy and no default fallback");
    }
    static void testWeights() {
        Who w=new Who(); FlowRouter r=new FlowRouter(policies(BOTH,BOTH),w);
        for(int i=0;i<60;i++) {
            w.value=A; int one=send(r,tcp(3000+i,1,2),i,BOTH);
            w.value=B; int two=send(r,tcp(5000+i,1,2),i,BOTH);
            eq(one,two);
        }
        eq(r.connections(PHONE),80); eq(r.connections(USB),40);
        // Each new sample starts a fresh burst after the preceding burst went idle.
        r.setSpeeds(1,3);
        for(int i=0;i<40;i++)send(r,tcp(7000+i,1,2),2061+i,BOTH);
        eq(r.connections(PHONE),90); eq(r.connections(USB),70);
        r.setSpeeds(1,1000000);
        for(int i=0;i<80;i++)send(r,tcp(8000+i,1,2),4110+i,BOTH);
        eq(r.connections(PHONE),106); eq(r.connections(USB),134);
        r.setSpeeds(Double.NaN,Double.POSITIVE_INFINITY);
        check(Double.isFinite(r.speedMBps(PHONE)) && Double.isFinite(r.speedMBps(USB)));
        FlowRouter adaptive=new FlowRouter(policies(BOTH),w);
        w.value=A;
        for(int i=0;i<=100;i++) adaptive.received(PHONE,42,i*15);
        check(adaptive.speedMBps(PHONE)==3.0);
        for(int i=0;i<=10000;i++){
            adaptive.received(PHONE,1000,5000+i);
            adaptive.received(USB,4000,5000+i);
        }
        check(adaptive.speedMBps(PHONE)<2.0 && adaptive.speedMBps(USB)>3.0);
        for(int i=0;i<100;i++)send(adaptive,tcp(9000+i,1,2),15000,BOTH);
        check(adaptive.connections(PHONE)<40 && adaptive.connections(USB)>60);
        eq(send(adaptive,udp(9000),15000,PHONE),PHONE);
        eq(send(adaptive,udp(9000),15001,BOTH),PHONE);
        System.out.println("PASS per-UID 2:1 weighted distribution, manual seeds, bounds and busy-window adaptation");
    }
    static void testWeakLane() {
        Who w=new Who();
        FlowRouter r=new FlowRouter(policies(BOTH,BOTH,USB),w);
        r.setSpeeds(3.4,0.50);
        // No background probing or forced USB rotation for isolated short jobs.
        for (int i=0;i<20;i++) {
            int port=10000+i;
            eq(send(r,tcp(port,i,2),i*50,BOTH),PHONE);
            eq(send(r,tcp(port,i+1,17),i*50+30,BOTH),PHONE);
        }
        eq(r.connections(PHONE),20);eq(r.connections(USB),0);
        // A burst of four concurrent data flows uses both links even at 6.8:1.
        for(int i=0;i<4;i++) {
            eq(send(r,tcp(10100+i,50,2),1010+i,BOTH),i<3?PHONE:USB);
            // Retransmission must not consume another unit of capacity.
            eq(send(r,tcp(10100+i,50,2),1010+i,BOTH),i<3?PHONE:USB);
        }
        // The slow flow is still active. Keep replacing one fast connection
        // without piling short-lived new transfers onto the occupied USB link.
        int port=10100;
        for(int i=0;i<24;i++) {
            long now=1020+i*75;
            eq(send(r,tcp(port,51,17),now,BOTH),PHONE);
            eq(send(r,tcp(10101,52,16),now,BOTH),PHONE);
            eq(send(r,tcp(10102,52,16),now,BOTH),PHONE);
            eq(send(r,tcp(10103,52,16),now,BOTH),USB);
            port=10110+i;
            eq(send(r,tcp(port,55,2),now,BOTH),PHONE);
        }
        eq(r.connections(USB),1);
        // Once the old USB connection ends, immediately refill the free slot.
        eq(send(r,tcp(10103,60,4),2900,BOTH),USB);
        eq(send(r,udp(10999),2901,BOTH),USB);
        w.value=B;
        eq(send(r,tcp(12000,80,2),2910,BOTH),PHONE);
        w.value=C;
        eq(send(r,tcp(13000,90,2),2920,BOTH),USB);
        eq(send(r,tcp(13001,91,2),2930,PHONE),DROP);
        w.value=A;
        // Quiet sockets keep their lane but no longer occupy a scheduler slot.
        eq(send(r,tcp(13002,92,2),5000,BOTH),PHONE);
        eq(send(r,udp(10999),5001,BOTH),USB);
        eq(send(r,udp(10999),5100,PHONE),DROP);
        eq(send(r,tcp(13003,93,2),5101,PHONE),PHONE);
        eq(send(r,udp(10999),5102,BOTH),USB);
        check(r.speedMBps(PHONE)==3.4 && r.speedMBps(USB)==0.50);
        System.out.println("PASS measured 3.4:0.5 profile, 20 isolated phone transfers, four-flow split, busy USB and recovery");
    }
    static void testActivity() {
        FlowRouter r=new FlowRouter(BOTH);
        r.seedUsb(0.45);
        r.seedUsb(Double.NaN);
        check(r.speedMBps(USB)==0.45);
        for (int i=0;i<20;i++) {
            int lane=send(r,udp(20000+i),i,BOTH);
            eq(lane,(i%5)==3?USB:PHONE);
        }
        eq(r.connections(PHONE),16);eq(r.connections(USB),4);
        // A changed seed acts immediately on new choices without moving a live tuple.
        r.seedUsb(4.0);
        eq(send(r,udp(20000),30,BOTH),PHONE);
        eq(send(r,tcp(20100,1,2),31,BOTH),USB);
        eq(send(r,udp(20101),2000,BOTH),USB);
        eq(send(r,udp(20102),2001,BOTH),PHONE);
        eq(send(r,udp(20103),2002,USB),USB);
        eq(send(r,udp(20104),2003,0),DROP);
        // Fresh touches after expiry re-enter the count exactly once.
        eq(send(r,udp(20102),4000,BOTH),PHONE);
        eq(send(r,udp(20102),4000,BOTH),PHONE);
        eq(send(r,udp(20105),4001,BOTH),USB);
        // Long runs with app/port reuse, reordering, expiry, and continued data.
        Who w=new Who();
        FlowRouter churn=new FlowRouter(policies(BOTH,BOTH),w);
        for (int i=0;i<12000;i++) {
            w.value=((i/103)%2)==0?A:B;
            int port=23000+(i%103);
            int lane=send(churn,tcp(port,i,2),i,BOTH);
            eq(send(churn,tcp(port,i+1,16),i,BOTH),lane);
            if(i%3==0)eq(send(churn,tcp(port,i+2,4),i,BOTH),lane);
        }
        w.value=A;
        for(int i=0;i<3;i++)eq(send(churn,udp(26000+i),650000+i,BOTH),i==1?USB:PHONE);
        eq(churn.flowCount(),3);
        System.out.println("PASS bounded ratio in both directions, active QUIC-like UDP, live reseed and 12k port replacements");
    }
    static void testBounds() {
        Who w=new Who(); FlowRouter r=new FlowRouter(policies(PHONE),w);
        for(int i=1;i<=4096;i++) eq(send(r,udp(i),0,BOTH),PHONE);
        eq(send(r,udp(4097),1,BOTH),DROP); eq(r.flowCount(),4096);
        eq(send(r,udp(1),2,BOTH),PHONE);
        eq(send(r,udp(4097),120001,BOTH),PHONE); eq(r.flowCount(),2);
        eq(send(r,udp(4098),122000,BOTH),PHONE); eq(r.flowCount(),2);
        eq(r.dropped(),1);
        System.out.println("PASS full table rejects new flows, retains active ones, recovers after expiry");
    }
    static void testMalformed() {
        Who w=new Who(); FlowRouter r=new FlowRouter(policies(PHONE),w);
        byte[] p=tcp(4321,3,2);
        eq(r.route(null,0,40,0,BOTH),DROP);
        eq(r.route(p,Integer.MAX_VALUE,40,0,BOTH),DROP);
        eq(r.route(p,-1,40,0,BOTH),DROP);
        eq(r.route(p,0,Integer.MAX_VALUE,0,BOTH),DROP);
        for(int i=0;i<40;i++)eq(r.route(p,0,i,0,BOTH),DROP);
        for(int[] pair:new int[][]{{0,0x65},{0,0x44},{0,0x4f},{3,39},{6,0x20},{6,0x80},
                {7,1},{9,1},{9,50},{32,0x40},{32,0x60},{33,3},{33,6},{33,0}}) {
            byte[] bad=p.clone(); bad[pair[0]]=(byte)pair[1]; eq(send(r,bad,0,BOTH),DROP);
        }
        p=udp(3120); put16(p,24,9); eq(send(r,p,0,BOTH),DROP);
        p=udp(0); eq(send(r,p,0,BOTH),DROP);
        eq(w.calls,0);
        Random rnd=new Random(111);
        for(int i=0;i<30000;i++) {
            byte[] b=new byte[rnd.nextInt(100)];
            rnd.nextBytes(b);
            r.route(b,rnd.nextInt(10)-2,rnd.nextInt(110)-3,0,BOTH);
        }
        System.out.println("PASS malformed, fragmented, unsupported and truncated packets; randomized bounds");
    }
    static void testConcurrency() throws Exception {
        Who w=new Who(); FlowRouter r=new FlowRouter(policies(PHONE),w);
        Thread[] readers=new Thread[4]; CountDownLatch go=new CountDownLatch(1);
        for(int i=0;i<readers.length;i++) {
            int lane=(i&1)+1;
            readers[i]=new Thread(()->{
                try {go.await();}catch(InterruptedException ex){throw new AssertionError(ex);}
                for(int j=0;j<25000;j++)r.received(lane,1000,j);
            });
            readers[i].start();
        }
        byte[] p=udp(7000);
        go.countDown();
        for(int i=0;i<25000;i++)eq(send(r,p,i,BOTH),PHONE);
        for(Thread t:readers)t.join();
        eq(r.receivedBytes(PHONE),50000000);eq(r.receivedBytes(USB),50000000);
        eq(r.sentBytes(PHONE),25000*p.length); eq(r.sentBytes(USB),0);
        System.out.println("PASS concurrent byte counters across four receiver threads and the sender");
    }
    public static void main(String[] args) throws Exception {
        for(int mode:new int[]{PHONE,USB,BOTH}){
            FlowRouter global=new FlowRouter(mode);
            int used=0;
            for(int i=0;i<20;i++){
                int lane=send(global,tcp(32000+i,i,2),i,BOTH);
                check(lane==PHONE||lane==USB);used|=lane;
            }
            eq(used,mode);
            eq(send(global,udp(21000),25,PHONE),mode==USB?DROP:PHONE);
            eq(send(global,dns(21001),26,USB),mode==PHONE?DROP:USB);
        }
        System.out.println("PASS global VPN, TCP distribution, UDP and DNS lane isolation");
        testSticky(); testUdp(); testDns(); testWeights(); testWeakLane(); testActivity(); testBounds(); testMalformed(); testConcurrency();
    }
}
