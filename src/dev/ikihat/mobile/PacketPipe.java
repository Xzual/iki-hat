package dev.ikihat.mobile;

import java.io.*;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/** Independent, bounded pump for each path. One congested path may drop packets
 * but must not block the TUN reader or the other path. Only IPv4 is configured. */
final class PacketPipe implements Closeable {
    static final int MTU=1400;
    private static final int DEPTH=128;
    interface Sink {
        void receive(PacketPipe source,byte[] b,int count) throws IOException;
        void lost(PacketPipe source);
    }
    final int lane;
    final Object network;
    private final InputStream from;
    private final OutputStream to;
    private final Closeable wire;
    private final Sink sink;
    private final AtomicBoolean done=new AtomicBoolean();
    private final ArrayBlockingQueue<byte[]> free=new ArrayBlockingQueue<>(DEPTH);
    private final ArrayBlockingQueue<byte[]> pending=new ArrayBlockingQueue<>(DEPTH);
    private final Thread output, input;
    final AtomicLong congested=new AtomicLong();
    PacketPipe(int lane,Object network,InputStream from,OutputStream to,Closeable wire,Sink sink){
        this.lane=lane;this.network=network;this.from=from;this.to=to;this.wire=wire;this.sink=sink;
        for(int i=0;i<DEPTH;i++)free.add(new byte[MTU+2]);
        output=new Thread(this::writeLoop,"VPN-send-"+lane);
        input=new Thread(this::readLoop,"VPN-receive-"+lane);
    }
    void start(){if(!done.get()){output.start();input.start();}}
    boolean send(byte[] packet,int n){
        if(done.get()||n<20||n>MTU||n>packet.length)return false;
        byte[] frame=free.poll();
        if(frame==null){congested.incrementAndGet();return false;}
        frame[0]=(byte)(n>>>8);frame[1]=(byte)n;
        System.arraycopy(packet,0,frame,2,n);
        pending.add(frame);
        return true;
    }
    private void writeLoop(){
        try{
            BufferedOutputStream b=new BufferedOutputStream(to,16384);
            while(!done.get()){
                byte[] packet=pending.take();
                for(int i=0;;i++){
                    int n=((packet[0]&255)<<8)|(packet[1]&255);
                    b.write(packet,0,n+2);free.add(packet);
                    if(i>=15||done.get()||(packet=pending.poll())==null)break;
                }
                b.flush();
            }
        }catch(IOException|InterruptedException|RuntimeException ignored){}
        finally{broken();}
    }
    private void readLoop(){
        try{
            DataInputStream in=new DataInputStream(new BufferedInputStream(from,32768));
            byte[] buf=new byte[MTU];
            while(!done.get()){
                int n=in.readUnsignedShort();
                if(n<20||n>MTU)break;
                in.readFully(buf,0,n);
                if((buf[0]&0xf0)!=0x40||(buf[0]&15)<5||((buf[0]&15)<<2)>n||(((buf[2]&255)<<8)|(buf[3]&255))!=n)continue;
                if(!done.get())sink.receive(this,buf,n);
            }
        }catch(IOException|RuntimeException ignored){}
        finally{broken();}
    }
    private void broken(){if(!done.get())shutdown(true);}
    public void close(){shutdown(false);}
    private void shutdown(boolean notify){
        if(!done.compareAndSet(false,true))return;
        output.interrupt();
        try{wire.close();}catch(Exception ignored){}
        if(notify)sink.lost(this);
    }
}
