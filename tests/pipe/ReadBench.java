package dev.ikihat.mobile;
import java.io.*;
import java.lang.management.*;
import java.util.*;
import java.util.concurrent.*;

/** JVM microbenchmark of production PacketPipe framing only. No device/network traffic. */
public final class ReadBench extends InputStream implements PacketPipe.Sink {
    private static final int FRAMES = 4096;
    private final byte[] framed;
    private final int maxRead, reps;
    private int pos, left, count;
    private long cpu, cost;
    private final CountDownLatch end = new CountDownLatch(1);
    private final ThreadMXBean meter = ManagementFactory.getThreadMXBean();
    ReadBench(int length, int maxRead, int reps) {
        this.maxRead=maxRead;
        this.reps=left=reps;
        framed=new byte[FRAMES*(length+2)];
        for(int i=0;i<FRAMES;i++) {
            int start=i*(length+2);
            framed[start]=framed[start+4]=(byte)(length>>8);
            framed[start+1]=framed[start+5]=(byte)length;
            framed[start+2]=0x45;
            framed[start+6]=(byte)(i>>8); framed[start+length+1]=(byte)i;
        }
    }
    @Override public int read(){ throw new AssertionError(); }
    @Override public int read(byte[] b,int off,int len){
        if(cpu==0)cpu=meter.getCurrentThreadCpuTime();
        if(left<=0){ cost=meter.getCurrentThreadCpuTime()-cpu;return -1; }
        int size=Math.min(maxRead, Math.min(len,framed.length-pos));
        if(size==0)throw new AssertionError();
        System.arraycopy(framed,pos,b,off,size);
        pos+=size;
        if(pos==framed.length){pos=0;left--;}
        return size;
    }
    public void receive(PacketPipe src,byte[] b,int n){
        int stamp=((b[4]&255)<<8)|(b[n-1]&255);
        if(stamp!=count%FRAMES)throw new AssertionError();
        count++;
    }
    public void lost(PacketPipe src){end.countDown();}
    double run()throws Exception {
        new PacketPipe(1,null,this,new ByteArrayOutputStream(),this,this).start();
        if(!end.await(10,TimeUnit.SECONDS)||count!=reps*FRAMES)throw new AssertionError();
        return (double)cost/count;
    }
    public static void main(String[] args)throws Exception {
        for(int size:new int[]{52,1400}) {
            for(int burst:new int[]{size+2,4096,16384}) {
                double[] samples=new double[7];
                for(int k=-3;k<samples.length;k++) {
                    double ns=new ReadBench(size,burst,64).run();
                    if(k>=0)samples[k]=ns;
                }
                Arrays.sort(samples);
                System.out.printf(Locale.ROOT,"frame %d, read %d, median %.1f ns/frame%n",size,burst,samples[samples.length/2]);
            }
        }
    }
}
