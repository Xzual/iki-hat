package dev.ikihat.mobile;

import java.util.*;
import java.util.concurrent.*;
import static dev.ikihat.mobile.FlowRouter.*;

public class MeterTest {
    static final int uid=10240;
    static void check(boolean v){if(!v)throw new AssertionError();}
    static void be(byte[] p,int pos,int x){p[pos]=(byte)(x>>8);p[pos+1]=(byte)x;}
    static byte[] packet(boolean reverse,int sport,int length){
        byte[] p=new byte[length];
        p[0]=69;be(p,2,length);p[9]=17;
        p[12]=(byte)(reverse?2:1);p[16]=(byte)(reverse?1:2);
        be(p,20,reverse?443:sport);be(p,22,reverse?sport:443);
        be(p,24,length-20);
        return p;
    }
    static void accepted()throws Exception{
        UsageMeter m=new UsageMeter(null);
        FlowRouter r=new FlowRouter(Collections.singletonMap(uid,BOTH),(p,s,sp,d,dp)->uid);
        byte[] out=packet(false,321,50),in=packet(true,321,1400);
        check(r.route(out,0,50,0,PHONE)==PHONE);
        check(r.routedUid()==uid);
        m.sent(out,50,PHONE,r.routedUid(),1);
        m.received(in,0,1400,PHONE,1);
        m.received(in,0,1400,USB,1);
        byte[] padded=new byte[1402];
        System.arraycopy(in,0,padded,2,1400);
        m.received(padded,2,1400,PHONE,2);
        m.sent(out,50,PHONE,uid+1,2);
        m.received(in,0,1400,PHONE,2);
        m.sent(out,50,USB,uid+1,3);
        Map<Integer,long[]> first=m.drain(3,false);
        check(Arrays.equals(first.get(uid),new long[]{2800,50,0,0}));
        check(Arrays.equals(first.get(uid+1),new long[]{1400,50,0,50}));
        check(Arrays.equals(first.get(-1),new long[]{0,0,1400,0}));
        check(m.drain(4,false).isEmpty());
        m.sent(out,50,USB,uid+1,4);
        check(Arrays.equals(m.drain(5,true).get(uid+1),new long[]{0,0,0,50}));
        m.sent(out,50,USB,uid+1,5);
        check(m.drain(5,true).isEmpty());
    }
    static void global()throws Exception{
        CountDownLatch waiting=new CountDownLatch(1),release=new CountDownLatch(1);
        Thread caller=Thread.currentThread();
        UsageMeter m=new UsageMeter((p,s,sp,d,dp)->{
            check(Thread.currentThread()!=caller);
            waiting.countDown();
            try{release.await();}catch(InterruptedException ignored){}
            return uid;
        });
        for(int i=1;i<=5000;i++)m.sent(packet(false,i,28),28,USB,-1,1);
        check(waiting.await(1000,TimeUnit.MILLISECONDS));
        long[] first=m.drain(2,false).get(-1);
        check(Arrays.equals(first,new long[]{0,0,0,140000}));
        release.countDown();
        byte[] p=packet(false,6342,28);
        // Wait until the asynchronous callback reports a known owner.
        boolean known=false;
        for(int i=0;i<100&&!known;i++){
            m.sent(p,28,USB,-1,3000+i*3000);
            Thread.sleep(10);
            known=m.drain(3010+i*3000,false).containsKey(uid);
        }
        check(known);
        m.drain(400000,true);
    }
    static void parallel()throws Exception{
        UsageMeter m=new UsageMeter(null);
        byte[] request=packet(false,1234,28),reply=packet(true,1234,1400);
        m.sent(request,28,USB,uid,1);
        Thread rx=new Thread(()->{for(int i=0;i<50000;i++)m.received(reply,0,1400,USB,2);});
        rx.start();
        for(int i=0;i<50000;i++)m.sent(request,28,USB,uid,2);
        rx.join();
        check(Arrays.equals(m.drain(3,true).get(uid),new long[]{0,0,70000000,1400028}));
    }
    public static void main(String[] args)throws Exception{
        accepted();global();parallel();
        System.out.println("PASS VPN per-UID attribution, direction, lane, offset, rollover, bounded lookup saturation and concurrency");
    }
}
