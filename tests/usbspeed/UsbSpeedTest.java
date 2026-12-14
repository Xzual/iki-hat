package dev.ikihat.mobile;

import java.io.*;
import java.net.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.regex.*;

/** Entirely synthetic responses. No HTTP request or network access. */
public final class UsbSpeedTest {
    static void check(boolean ok, String why) { if (!ok) throw new AssertionError(why); }
    static final class Source implements Transfer.Route {
        final AtomicInteger count = new AtomicInteger(), closed = new AtomicInteger();
        final AtomicInteger delivered = new AtomicInteger(), overlap = new AtomicInteger(), peak = new AtomicInteger();
        volatile long singleStart, singleFirst, singleEnd;
        final AtomicLong began = new AtomicLong(), ended = new AtomicLong();
        final CountDownLatch streaming = new CountDownLatch(4);
        final Semaphore serial = new Semaphore(1);
        final String scenario;
        final AtomicReference<Throwable> problem = new AtomicReference<>();
        Source(String scenario){this.scenario=scenario;}
        public HttpURLConnection open(URL url) {
            int id=count.getAndIncrement();
            boolean many=id!=0;
            if (many) began.compareAndSet(0,System.nanoTime());
            else singleStart=System.nanoTime();
            int bytes=many?1000000:2000000;
            return new HttpURLConnection(url) {
                final AtomicBoolean disconnected=new AtomicBoolean();
                public boolean usingProxy(){ return false; }
                public void connect(){}
                public void disconnect(){
                    if(disconnected.compareAndSet(false,true))closed.incrementAndGet();
                }
                public int getResponseCode() throws IOException {
                    try {
                        check(url.toString().equals("https://speed.cloudflare.com/__down?bytes="+bytes),"unexpected URL");
                        check("GET".equals(getRequestMethod()) && !getUseCaches() && !getInstanceFollowRedirects(),"GET policy");
                        check("identity".equals(getRequestProperty("Accept-Encoding")),"encoding");
                        check(getConnectTimeout()>0 && getReadTimeout()>0,"timeouts");
                        check(!many || closed.get()>0,"single and multi ran together");
                    } catch (AssertionError failure) {problem.set(failure); throw new IOException();}
                    if(scenario.equals("timeout"))throw new SocketTimeoutException("private");
                    if(scenario.equals("redirect"))return 302;
                    return 200;
                }
                public String getHeaderField(String key){
                    if(scenario.equals("html") && key.equals("Content-Type"))return "text/html; charset=utf-8";
                    return null;
                }
                public long getContentLengthLong(){
                    if(scenario.equals("wrong"))return bytes-1;
                    return scenario.equals("extra") || scenario.equals("chunked") ? -1 : bytes;
                }
                public InputStream getInputStream(){
                    return new InputStream(){
                        int left = bytes+(scenario.equals("extra")?1:id==3 && scenario.equals("short")?-1:0);
                        int reads;
                        public void close(){if(many && reads>0 && scenario.equals("sequential"))serial.release();}
                        public int read()throws IOException { byte[] b=new byte[1];return read(b,0,1)==1?0:-1; }
                        public int read(byte[] buf,int off,int n)throws IOException {
                            if(left==0)return -1;
                            try {
                                if(many){
                                    if(reads==0){
                                        if(scenario.equals("sequential"))serial.acquire();
                                        int active=overlap.incrementAndGet();
                                        peak.accumulateAndGet(active,Math::max);
                                    }
                                    if(reads==1){
                                        // All four bodies must have started before any may finish.
                                        streaming.countDown();
                                        if(!scenario.equals("sequential") && !streaming.await(2,TimeUnit.SECONDS))
                                            throw new IOException("no parallel bodies");
                                        if(scenario.equals("stall"))Thread.sleep(6000);
                                        if(scenario.equals("sequential"))Thread.sleep(30);
                                        else if(scenario.equals("slow") || scenario.equals("overhead"))Thread.sleep(480);
                                        else Thread.sleep(id==4?220:20);
                                    }
                                } else if(reads==0){
                                    Thread.sleep(scenario.equals("overhead")?300:40);
                                    singleFirst=System.nanoTime();
                                } else if(reads==1 && !scenario.equals("tooShort"))Thread.sleep(150);
                            }catch(InterruptedException e){throw new InterruptedIOException();}
                            ++reads;
                            int got=Math.min(n,left);
                            left-=got; delivered.addAndGet(got);
                            if(left==0 && !many)singleEnd=System.nanoTime();
                            if(left==0 && many) {
                                ended.accumulateAndGet(System.nanoTime(),Math::max);
                                overlap.decrementAndGet();
                            }
                            return got;
                        }
                    };
                }
            };
        }
        int choice; double speed;
        String test() {
            UsbSpeed.Result result=UsbSpeed.compare(this);
            String text=result.text;choice=result.choice;speed=result.usbMBps;
            if(problem.get()!=null)throw new AssertionError(problem.get());
            check(!text.contains("private"),"private exception text");
            return text;
        }
    }
    static void compare(String scenario,int choice) {
        Source route=new Source(scenario);
        String text=route.test();
        check(route.count.get()==5 && route.closed.get()==5,text);
        check(route.delivered.get()==6000000,text);
        Matcher rate=Pattern.compile("([0-9]+,[0-9]{2}) MB/sn").matcher(text);
        check(route.choice==choice,scenario+" expected choice "+choice+" but got "+route.choice+" "+text);
        check(rate.find(),text);
        double wall=Double.parseDouble(rate.group(1).replace(',','.'));
        Matcher first=Pattern.compile("İlk veri ([0-9]+) ms · Aktarım ").matcher(text);
        check(first.find(),text);
        long firstMs=Long.parseLong(first.group(1));
        long observed=(route.singleFirst-route.singleStart)/1000000;
        check(firstMs>=observed && firstMs<observed+100,text);
        if(!scenario.equals("tooShort")) {
            check(rate.find(),text);
            double body=Double.parseDouble(rate.group(1).replace(',','.'));
            double expected=1999999000.0/(route.singleEnd-route.singleFirst);
            check(body>wall && Math.abs(body-expected)<expected*0.12,text);
        }
        Matcher last=Pattern.compile("4 bağlantı toplamı  ([0-9]+,[0-9]{2}) MB/sn").matcher(text);
        check(last.find(),text);
        double total=Double.parseDouble(last.group(1).replace(',','.'));
        check(Math.abs(route.speed-(choice==1?wall:choice==4?total:0))<0.006,"unexpected VPN sample");
        // The slowest body dominates even though three requests finish much earlier.
        double upper=4000000000.0/(route.ended.get()-route.began.get());
        check(total>0 && total<=upper+0.01 && total>=upper*0.7,"incorrect wall rate "+text);
        boolean serial=scenario.equals("sequential");
        check(route.peak.get()==(serial?1:4),"unexpected peak");
        check(text.contains("sırayla")==serial,text);
        if(!serial)check(text.split("\n").length==3,text);
        System.out.println("PASS "+scenario+" byte counts, overlap, overall wall time");
    }
    static void failure(String scenario,String expected) {
        Source route=new Source(scenario);
        String text=route.test();
        check(route.choice==0 && text.contains(expected) && route.count.get()==1 && route.closed.get()==1,text);
        System.out.println("PASS "+scenario);
    }
    public static void main(String[] args)throws Exception{
        compare("normal",4);compare("chunked",4);compare("sequential",0);
        compare("slow",1);compare("overhead",0);compare("tooShort",0);
        check(UsbSpeed.compare(null).choice==0 && UsbSpeed.test(null).contains("bağlı değil"),"null route");
        failure("timeout","Zaman aşımı");failure("redirect","HTTP 302");failure("html","Beklenmeyen");
        failure("wrong","Beklenmeyen");failure("extra","Beklenmeyen");
        Source shortBody=new Source("short");
        String text=shortBody.test();
        check(shortBody.choice==0 && text.contains("Eksik veri") && !text.split("\n")[2].contains("MB/sn"),text);
        System.out.println("PASS partial multi response never yields an aggregate rate");
        Source blocked=new Source("stall");
        AtomicReference<String> result=new AtomicReference<>();
        Thread caller=new Thread(()->result.set(blocked.test()));
        caller.start();
        check(blocked.streaming.await(2,TimeUnit.SECONDS),"no simultaneous reads");
        caller.interrupt();caller.join(2000);
        check(!caller.isAlive() && result.get().contains("durduruldu") && blocked.closed.get()==5,"cancel and cleanup");
        System.out.println("PASS interrupt while four bodies are blocked");
    }
}
