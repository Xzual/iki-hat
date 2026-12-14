package dev.ikihat.mobile;

import java.io.*;
import java.net.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/** Plain JVM, deterministic mock connections. No network access or Android required. */
public final class TransferTest {
    static final String BASE = "https://example.invalid/";
    static byte[] payload;
    static final String ETAG = "\"file-1\"";
    static class Mock extends HttpURLConnection {
        final int route;
        final String mode;
        final AtomicInteger retries;
        final Map<String,String> headers = new HashMap<>();
        int start, length;
        Mock(URL url, int route, String mode, AtomicInteger retries) {
            super(url);
            this.route = route;
            this.mode = mode;
            this.retries = retries;
        }
        public void connect() { }
        public void disconnect() { }
        public boolean usingProxy() { return false; }
        public String getHeaderField(String name) { return headers.get(name); }
        public long getContentLengthLong() { return mode.equals("unknown") ? -1 : length; }
        public int getResponseCode() throws IOException {
            if (responseCode != -1) return responseCode;
            if(mode.equals("fallback")&&route==1)throw new IOException("offline");
            require("https".equals(url.getProtocol()) && !getInstanceFollowRedirects());
            if (url.getPath().equals("/")) {
                headers.put("Location", mode.equals("downgrade") ? "http://example.invalid/a" : "/a");
                return responseCode = 302;
            }
            require("identity".equals(getRequestProperty("Accept-Encoding")));
            String range = getRequestProperty("Range");
            if (range == null || mode.equals("no-ranges")) {
                if(mode.equals("resume"))headers.put("ETag",ETAG);
                length = payload.length;
                return responseCode = 200;
            }
            String[] parts = range.substring(6).split("-");
            start = Integer.parseInt(parts[0]);
            int end = Integer.parseInt(parts[1]);
            length = end - start + 1;
            if (getRequestProperty("If-Range") != null)
                require(ETAG.equals(getRequestProperty("If-Range")));
            else require(start == 0 && end == 0 && route == 0);
            headers.put("Content-Range", "bytes " + start + "-" + end + "/" + payload.length);
            headers.put("ETag", ETAG);
            if (mode.equals("weak")) headers.put("ETag", "W/" + ETAG);
            if (route == 1 && mode.equals("mismatch")) headers.put("ETag", "\"file-2\"");
            if (route == 1 && mode.equals("bad-range")) headers.put("Content-Range", "bytes 1-1/100");
            if (route == 1 && mode.equals("redirect-part")) return responseCode = 307;
            return responseCode = 206;
        }
        public InputStream getInputStream() {
            int n = length;
            if(mode.equals("resume")&&responseCode==200)n/=2;
            if (mode.equals("truncated")) n /= 2;
            if (route == 1 && mode.equals("retry") && retries.getAndIncrement() == 0) n /= 2;
            if(mode.equals("short"))return new ByteArrayInputStream(payload, start, n){
                public int read(byte[] b,int off,int len){return super.read(b,off,Math.min(len,987));}
            };
            return new ByteArrayInputStream(payload, start, n);
        }
    }
    static void require(boolean b) { if (!b) throw new IllegalStateException("Assertion failed"); }
    static class Events implements Transfer.Listener {
        long done, first, second, total;
        volatile boolean cancel;
        public void progress(long d,long t,long f,long s) {
            require(d >= done && f >= first && s >= second && f+s == d);
            done=d; first=f; second=s; total=t;
        }
        public boolean cancelled() { return cancel; }
    }
    static void run(String mode, int n, int size, boolean ok) throws Exception {
        payload = new byte[size];
        new Random(77).nextBytes(payload);
        File f = File.createTempFile("iki", ".bin");
        Events e = new Events();
        e.cancel = mode.equals("cancel");
        AtomicInteger retries = new AtomicInteger();
        Transfer.Route[] routes = new Transfer.Route[n];
        for (int i=0; i<n; i++) {
            final int id=i;
            routes[i] = u -> new Mock(u, id, mode, retries);
        }
        try {
            Transfer.download(new URL(BASE), f, routes, e);
            require(ok && Arrays.equals(payload, Files.readAllBytes(f.toPath())));
            require(e.done == size && (n == 1 || mode.equals("fallback") || (e.first > 0 && e.second > 0)));
            require(e.total == (mode.equals("unknown") ? -1 : size));
            if (mode.equals("retry")) require(retries.get() >= 2);
        } catch (IOException expected) {
            if (ok) throw expected;
            require(!f.exists());
        } finally { f.delete(); }
        System.out.println("PASS " + mode + " (" + n + " routes, " + size + " bytes)");
    }
    /** Validate single-route acceleration without live servers or a second network. */
    static final class Usb extends Events implements Transfer.Route {
        final String scenario;
        final int size;
        final CountDownLatch overlap=new CountDownLatch(4);
        final AtomicInteger opened=new AtomicInteger(),closed=new AtomicInteger(),whole=new AtomicInteger();
        final AtomicInteger starts=new AtomicInteger(),stops=new AtomicInteger(),pauseChecks=new AtomicInteger();
        final AtomicInteger primaryBytes=new AtomicInteger(),wrongResume=new AtomicInteger();
        final AtomicReference<Throwable> failure=new AtomicReference<>();
        volatile boolean pause;
        Usb(String scenario){
            this.scenario=scenario;
            size=scenario.equals("small")?8192:payload.length;
        }
        boolean is(String name){return scenario.equals(name);}
        public boolean parallelUsb(){return !is("off");}
        public boolean browserFile(){return true;}
        public void parallelStarted(){starts.incrementAndGet();}
        public void parallelStopped(){stops.incrementAndGet();}
        public void switched(int id){failure.set(new AssertionError("switched routes"));}
        public boolean paused(){
            if(!pause)return false;
            pauseChecks.incrementAndGet();return true;
        }
        public HttpURLConnection open(URL url) {
            opened.incrementAndGet();
            return new HttpURLConnection(url){
                final Map<String,String> headers=new HashMap<>();
                final AtomicBoolean disposed=new AtomicBoolean();
                boolean primary,resumed;
                int start,end;
                public void connect(){}
                public boolean usingProxy(){return false;}
                public void disconnect(){if(disposed.compareAndSet(false,true))closed.incrementAndGet();}
                public String getHeaderField(String key){return headers.get(key);}
                public long getContentLengthLong(){
                    if(is("unknown")||(!primary&&is("extra")))return -1;
                    return end-start+1+(!primary&&is("bad-length")?1:0);
                }
                public int getResponseCode() throws IOException {
                    if(responseCode>=0)return responseCode;
                    try {
                        require(url.getPath().equals("/file")&&!getInstanceFollowRedirects());
                        if(is("signed")&&url.getQuery()==null){
                            headers.put("Location","/file?token=mock");
                            return responseCode=302;
                        }
                        require("identity".equals(getRequestProperty("Accept-Encoding")));
                        headers.put("ETag",is("weak")?"W/"+ETAG:ETAG);
                        if(!is("not-advertised"))headers.put("Accept-Ranges","bytes");
                        String range=getRequestProperty("Range");
                        primary=range==null;
                        if(primary){
                            require(whole.incrementAndGet()==1);
                            end=size-1;
                            return responseCode=200;
                        }
                        require(ETAG.equals(getRequestProperty("If-Range")));
                        String[] pair=range.substring(6).split("-");
                        start=Integer.parseInt(pair[0]);end=Integer.parseInt(pair[1]);
                        resumed=start<size/4;
                        if(resumed){
                            if(!is("resume-usb")||start!=65536||end!=size-1)wrongResume.incrementAndGet();
                        }
                        if(is("one-use"))return responseCode=403;
                        if(is("ignore"))return responseCode=200;
                        if(is("redirect"))return responseCode=307;
                        if(is("bad-tag"))headers.put("ETag","\"next\"");
                        if(is("login"))headers.put("Content-Type","text/html");
                        headers.put("Content-Range",is("bad-offset")?"bytes 0-4/5":"bytes "+start+"-"+end+"/"+size);
                        return responseCode=206;
                    }catch(RuntimeException ex){failure.set(ex);throw new IOException(ex);}
                }
                public InputStream getInputStream(){
                    return new InputStream(){
                        int pos=start,reads;
                        public int read()throws IOException {
                            if(pos>end&&is("extra")&&!primary)return 42;
                            return pos>end?-1:payload[pos++]&255;
                        }
                        public int read(byte[] b,int off,int len)throws IOException{
                            if(pos>end)return -1;
                            if(!resumed&&reads++==(primary?1:0)&&
                                (is("overlap")||is("pause")||is("stop")||is("resume-usb"))){
                                overlap.countDown();
                                try{
                                    if(!overlap.await(4,TimeUnit.SECONDS))throw new IOException("no overlap");
                                    if(is("stop")){
                                        cancel=true;
                                        for(int i=0;i<300&&!disposed.get();i++)Thread.sleep(10);
                                        if(!disposed.get())failure.set(new AssertionError("blocked read on cancel"));
                                        throw new IOException("closed");
                                    }
                                    if(is("pause")&&primary)pause=true;
                                }catch(InterruptedException e){throw new InterruptedIOException();}
                                if(is("resume-usb")&&primary)throw new EOFException();
                            }
                            if(!primary&&is("truncated")&&pos>start)return -1;
                            int n=Math.min(len,end-pos+1);
                            if(primary)primaryBytes.addAndGet(n);
                            if(!primary&&(is("truncated")||is("extra")))Arrays.fill(b,off,off+n,(byte)19);
                            else System.arraycopy(payload,pos,b,off,n);
                            pos+=n;
                            return n;
                        }
                    };
                }
            };
        }
    }
    static void usb(String scenario,int requests,int starts)throws Exception{
        Usb usb=new Usb(scenario);
        File f=File.createTempFile("usb-test", ".part");
        Thread unpause=null;
        if(usb.is("pause")){
            unpause=new Thread(()->{
                for(int i=0;i<500&&usb.pauseChecks.get()==0;i++)try{Thread.sleep(10);}catch(InterruptedException stop){break;}
                usb.pause=false;
            });
            unpause.start();
        }
        try {
            Transfer.download(new URL(BASE+"file"+(usb.is("query")?"?token=mock":"")),f,new Transfer.Route[]{usb},usb);
            require(!usb.is("stop"));
            require(usb.done==usb.size&&usb.first==usb.size&&usb.second==0);
            require(Arrays.equals(usb.size==payload.length?payload:Arrays.copyOf(payload,usb.size),Files.readAllBytes(f.toPath())));
        }catch(InterruptedIOException stopped){
            require(usb.is("stop")&&!f.exists());
        }finally{
            if(unpause!=null)unpause.join();
            f.delete();
        }
        if(usb.failure.get()!=null)throw new AssertionError(usb.failure.get());
        require(usb.whole.get()==1&&usb.opened.get()==usb.closed.get());
        require(usb.starts.get()==starts&&usb.stops.get()==starts);
        require(usb.wrongResume.get()==0);
        if(requests>0)require(usb.opened.get()==requests);
        if(usb.is("pause"))require(usb.pauseChecks.get()>0);
        if(usb.is("pause")||usb.is("overlap"))require(usb.primaryBytes.get()==usb.size/4&&usb.overlap.getCount()==0);
        else if(!usb.is("stop")&&!usb.is("resume-usb"))require(usb.primaryBytes.get()==usb.size);
        System.out.println("PASS USB " + scenario + " ("+usb.opened.get()+" requests)");
    }
    public static void main(String[] args) throws Exception {
        require(Transfer.chunkSize(100L*1024*1024)==8L*1024*1024);
        run("normal",2,22000001,true);
        run("short",1,123457,true);
        run("short",2,3000001,true);
        run("resume",1,234567,true);
        run("fallback",2,2600000,true);
        run("normal",1,123456,true);
        run("unknown",1,123456,true);
        run("normal",1,0,true);
        run("normal",2,2,true);
        run("normal",2,3,true);
        run("normal",2,5000001,true);
        run("retry",2,2100000,true);
        run("truncated",1,9000,false);
        run("truncated",2,9000,false);
        run("normal",2,1,false);
        for (String s : new String[]{"cancel","weak","no-ranges","mismatch","bad-range","downgrade","redirect-part"})
            run(s,2,123456,false);
        payload=new byte[8*1024*1024+37];new Random(91).nextBytes(payload);
        for(String s:new String[]{"off","small","unknown","weak","not-advertised","query"})usb(s,1,0);
        usb("signed",2,0);
        for(String s:new String[]{"ignore","bad-tag","one-use","bad-length","redirect","bad-offset","login"})usb(s,2,0);
        for(String s:new String[]{"extra","truncated"})usb(s,0,1);
        for(String s:new String[]{"overlap","pause","stop"})usb(s,4,1);
        usb("resume-usb",5,1);
    }
}
