package dev.ikihat.mobile;

import java.util.*;
import java.util.concurrent.*;
import static dev.ikihat.mobile.FlowRouter.*;

/** Session-local byte counters on the IPv4 side of the TUN. No payload retention.
 * Per-app routing already knows the UID. In global mode only a bounded worker
 * may call Android for attribution. A missing/late UID never blocks a flow.
 */
final class UsageMeter {
    private final Owner lookup;
    private final ThreadPoolExecutor worker;
    private final LinkedHashMap<Key,Entry> table=new LinkedHashMap<>(128,.75f,true);
    private final Key key=new Key();
    private boolean closed;
    private Map<Integer,long[]> pending=new HashMap<>();
    private final long[] other=new long[4];

    UsageMeter(Owner lookup){
        this.lookup=lookup;
        worker=lookup==null?null:new ThreadPoolExecutor(0,1,10,TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(64),r->new Thread(r,"VPN-attribution"),new ThreadPoolExecutor.DiscardPolicy());
    }
    private static class Key {
        int src,dst,sport,dport,proto,lane;
        @Override public int hashCode(){
            int h=((((src*31+dst)*31+sport)*31+dport)*31+proto)*31+lane;
            return h^(h>>>16);
        }
        @Override public boolean equals(Object obj){
            if(!(obj instanceof Key))return false;
            Key k=(Key)obj;
            return src==k.src&&dst==k.dst&&sport==k.sport&&dport==k.dport&&proto==k.proto&&lane==k.lane;
        }
    }
    private static final class Entry extends Key {
        long up,down,last,checked;
        volatile int uid;
        Entry(Key k,int uid,long now){
            src=k.src;dst=k.dst;sport=k.sport;dport=k.dport;proto=k.proto;lane=k.lane;
            this.uid=uid;last=checked=now;
        }
    }
    private static int port(byte[] b,int i){return ((b[i]&255)<<8)|(b[i+1]&255);}
    private static int address(byte[] b,int i){return port(b,i)<<16|port(b,i+2);}
    private boolean tuple(byte[] b,int off,int n,boolean reverse,int lane){
        if(n<28||off<0||off>b.length-n)return false;
        int hl=(b[off]&15)*4;
        key.proto=b[off+9]&255;
        if((b[off]&240)!=0x40||hl<20||hl+8>n||(port(b,off+6)&0x3fff)!=0||
                (key.proto!=6&&key.proto!=17))return false;
        key.src=address(b,off+(reverse?16:12));
        key.dst=address(b,off+(reverse?12:16));
        key.sport=port(b,off+hl+(reverse?2:0));
        key.dport=port(b,off+hl+(reverse?0:2));
        key.lane=lane;
        return true;
    }
    private void collect(Entry e){
        if(e.up==0&&e.down==0)return;
        int uid=e.uid;
        long[] values=uid<0?other:pending.computeIfAbsent(uid,k->new long[4]);
        int i=e.lane==USB?2:0;
        values[i]+=e.down;values[i+1]+=e.up;
        e.up=e.down=0;
    }
    private void resolve(Entry e){
        // Android can deny owner lookup. The queue also deliberately drops
        // lookups if the OS is slow; the traffic still counts toward totals.
        worker.execute(()->{
            try{e.uid=lookup.uid(e.proto,e.src,e.sport,e.dst,e.dport);}
            catch(RuntimeException ignored){}
        });
    }
    synchronized void sent(byte[] b,int n,int lane,int uid,long now){
        if(closed)return;
        if(!tuple(b,0,n,false,lane)){other[lane==USB?3:1]+=n;return;}
        Entry e=table.get(key);
        boolean syn=key.proto==6&&n>13+4*(b[0]&15)&&(b[13+4*(b[0]&15)]&18)==2;
        // Never reuse a stale attribution on a new SYN or after UDP port reuse.
        if(e==null||syn||(lookup==null&&uid!=e.uid)||
                (lookup!=null&&key.proto==17&&(now-e.last>=1000||now-e.checked>=15000))||
                (lookup!=null&&e.uid<0&&now-e.checked>=2000)){
            if(e!=null){table.remove(e);collect(e);}
            if(table.size()>=4096){
                Iterator<Entry> it=table.values().iterator();collect(it.next());it.remove();
            }
            e=new Entry(key,uid,now);
            table.put(e,e);
            if(lookup!=null)resolve(e);
        }
        e.last=now;e.up+=n;
    }
    synchronized void received(byte[] b,int off,int n,int lane,long now){
        if(closed)return;
        Entry e=tuple(b,off,n,true,lane)?table.get(key):null;
        if(e!=null){e.last=now;e.down+=n;}
        else other[lane==USB?2:0]+=n;
    }
    // Indexed by UID, then phone down/up and USB down/up. Only this aggregate
    // crosses into storage. The packet headers stay in the session's RAM.
    synchronized Map<Integer,long[]> drain(long now,boolean stop){
        if(stop){closed=true;if(worker!=null)worker.shutdownNow();}
        for(Iterator<Entry> it=table.values().iterator();it.hasNext();){
            Entry e=it.next();
            collect(e);
            if(stop||now-e.last>(e.proto==6?600000:120000))it.remove();
        }
        if((other[0]|other[1]|other[2]|other[3])!=0){
            pending.put(-1,other.clone());Arrays.fill(other,0);
        }
        Map<Integer,long[]> result=pending;
        pending=new HashMap<>();
        return result;
    }
}
