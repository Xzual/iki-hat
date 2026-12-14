package dev.ikihat.mobile;

import android.content.Context;
import android.hardware.usb.UsbDevice;
import java.io.*;
import java.net.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.SSLException;

public class TestLink {
    // IEEE 802.11i public test vector for SSID "IEEE" and passphrase "password".
    static final String VECTOR = "49454545 f42c6fc52df0ebef9ebb4b90b38a5f902e83fe1b135a70e23aed762e9710a12e";
    static final String REJECTED = "49454545 0000000000000000000000000000000000000000000000000000000000000000";
    static void require(boolean ok) { if (!ok) throw new AssertionError(); }
    static HttpURLConnection get(Link l, String host, String path) throws Exception {
        HttpURLConnection c = l.open(new URL("https://" + host + path));
        c.setConnectTimeout(5000);
        c.setReadTimeout(8000);
        c.setUseCaches(false);
        return c;
    }
    static void testGet(Link l) throws Exception {
        HttpURLConnection c = get(l, "guest.test", "/file");
        try {
            require(c.getResponseCode() == 200);
            try (DataInputStream in = new DataInputStream(c.getInputStream())) {
                byte[] bytes = new byte[5];
                in.readFully(bytes);
                require("hello".equals(new String(bytes, "US-ASCII")));
            }
        } finally { c.disconnect(); }
    }
    private static void await(java.util.function.BooleanSupplier cond,Link link)throws Exception{
        long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
        while(!cond.getAsBoolean()){
            if(link.closed||System.nanoTime()>end)throw new AssertionError("state timeout");
            Thread.sleep(10);
        }
    }
    private static void requireCleared(Link l)throws Exception{
        java.lang.reflect.Field pending=Link.class.getDeclaredField("credentials");
        pending.setAccessible(true);
        require(pending.get(l)==null&&l.onReady==null);
    }
    private static void credentialValidation()throws Exception{
        for(String name:new String[]{null,"","IEEE\n","I\u0000EEE","IE\u202eEE","IE\u2028EE",
                "IE\ud800EE","ĞĞĞĞĞĞĞĞĞĞĞĞĞĞĞĞĞ"}){
            try {Link.derive(name,"password");throw new AssertionError();}
            catch(IOException expected){}
        }
        require(Link.derive(" IEEE ","password").startsWith("204945454520 "));
        Context ctx=new Context();
        for(String name:new String[]{"ieee","IEEE "," IEEE","DIFFERENT",null}){
            try(Link wrong=Link.saved(ctx,new UsbDevice(),name,VECTOR,n->{})){throw new AssertionError();}
            catch(IOException expected){}
        }
        for(String derived:new String[]{null,"",VECTOR.substring(0,VECTOR.length()-1),
                VECTOR.toUpperCase(java.util.Locale.ROOT),VECTOR+"\n",VECTOR.substring(0,VECTOR.length()-1)+"g"}){
            try(Link wrong=Link.saved(ctx,new UsbDevice(),"IEEE",derived,n->{})){throw new AssertionError();}
            catch(IOException expected){}
        }
        try(Link rejected=Link.saved(ctx,new UsbDevice(),"IEEE",REJECTED,n->{})){
            rejected.onReady=key->{throw new AssertionError();};
            try{rejected.run();throw new AssertionError();}
            catch(IOException expected){require(!expected.getMessage().contains(REJECTED));}
            require(rejected.closed&&rejected.badKey&&!rejected.everReady&&!rejected.ready);
            requireCleared(rejected);
        }
        System.out.println("PASS strict saved SSID/key validation, manual SSID safety, BADKEY before READY");
    }
    private static void armSession(int profile,boolean unsupported)throws Exception{
        Context ctx=new Context();
        File marker=new File(ctx.nativeLibraryDir,"armUnsupported");
        if(unsupported)require(marker.createNewFile());
        AtomicReference<Throwable> failure=new AtomicReference<>();
        try(Link link=Link.saved(ctx,new UsbDevice(),"IEEE",VECTOR,n->{})){
            link.profile=profile;link.fastRequested=true;link.cores=2;link.singleHt=true;
            Thread worker=new Thread(()->{try{link.run();}catch(Throwable e){failure.set(e);}});
            worker.start();
            await(()->link.ready,link);
            require(link.armActive!=unsupported);
            require(link.activeProfile()==(unsupported?1:profile));
            require(link.cores==(unsupported?2:1));
            require(link.startupNote.isEmpty()!=unsupported);
            require(link.fastActive==unsupported);
            require(link.bridgeSpeed().contains("Kesintisiz"));
            requireCleared(link);
            link.close();worker.join(4000);
            require(!worker.isAlive()&&failure.get()==null);
        }finally{if(unsupported)require(marker.delete());}
        System.out.println("PASS ARM handshake, profile "+profile+", pre-USB fallback="+unsupported);
    }
    private static void recovery()throws Exception{
        Context ctx=new Context();
        AtomicReference<Throwable> failure=new AtomicReference<>();
        AtomicInteger callbacks=new AtomicInteger();
        try(Link l=Link.saved(ctx,new UsbDevice(),"IEEE",VECTOR,n->{})){
            l.onReady=key->{require(VECTOR.equals(key));callbacks.incrementAndGet();};
            Thread worker=new Thread(()->{try{l.run();}catch(Throwable e){failure.set(e);}});
            worker.start();
            await(()->l.ready&&callbacks.get()==1,l);
            require(l.everReady&&!l.badKey&&!l.recovering&&l.radioVersion==0);
            requireCleared(l);
            testGet(l);
            for(int version=1;version<=2;version++){
                HttpURLConnection wait=get(l,"guest.test","/wait");
                InputStream delayed=wait.getInputStream();
                require(delayed.read()=='!');
                Socket vpn=l.vpnSocket();
                if(version==1)FakeGuest.send(vpn,"DOWN\n");
                else {
                    FakeGuest.send(vpn,"STALL\n");
                    long start=System.nanoTime();
                    try{l.vpnSocket();throw new AssertionError();}
                    catch(IOException expected){require(System.nanoTime()-start<2000000000L);}
                }
                await(()->l.recovering&&vpn.isClosed(),l);
                require(!l.ready&&!l.closed&&l.everReady&&l.radioVersion==version&&ctx.manager.connection.claimed);
                try{l.vpnSocket();throw new AssertionError();}catch(IOException expected){}
                try{get(l,"guest.test","/file");throw new AssertionError();}catch(IOException expected){}
                try{require(delayed.read()==-1);}
                catch(IOException expected){if(expected instanceof SocketTimeoutException)throw expected;}
                finally{wait.disconnect();l.closeVpn(vpn);}
                await(()->l.ready,l);
                require(!l.recovering&&!l.badKey&&l.radioVersion==version&&callbacks.get()==1);
                testGet(l);
            }
            Socket vpn=l.vpnSocket();
            FakeGuest.send(vpn,"BADKEY\n");
            worker.join(3000);
            require(!worker.isAlive()&&failure.get() instanceof IOException&&vpn.isClosed());
            require(l.badKey&&l.everReady&&l.closed&&!l.ready&&!l.recovering&&callbacks.get()==1);
            requireCleared(l);
        }
        System.out.println("PASS saved auth, DOWN cancels TLS, VPN and pending V, repeated RESTORED, terminal BADKEY");
    }
    private static void scanning(boolean cancel,boolean saved)throws Exception {
        Context ctx=new Context();
        AtomicReference<Throwable> failure=new AtomicReference<>();
        AtomicReference<String> result=new AtomicReference<>();
        try(Link l=new Link(ctx,new UsbDevice(),null,null,n->{})){
            require(!l.login("IEEE","password")&&!l.loginSaved("IEEE",VECTOR)&&!l.scanAgain());
            l.cores=saved?1:2;
            l.fastRequested=true;
            l.onReady=result::set;
            Thread worker=new Thread(()->{try{l.run();}catch(Throwable e){failure.set(e);}});
            worker.start();
            await(()->l.scanned,l);
            require(l.networks.size()==3);
            require(l.cores==(saved||cancel?1:2)&&l.fallback==cancel);
            require(l.fastActive==(!saved&&!cancel));
            require(l.bridgeName().equals(l.fastActive?"Doğrudan":"Klasik (yedek)"));
            Link.AP first=l.networks.get(0);
            require(" Ğ ".equals(first.name)&&"WPA3".equals(first.security)&&first.rssi==-42&&first.mhz==2412);
            require("IEEE".equals(l.networks.get(1).name));
            require("OPEN".equals(l.networks.get(2).security));
            if(!cancel){
                try { l.login("IEEE","short"); throw new AssertionError(); }
                catch(IOException expected){require(l.scanned);}
                try { l.loginSaved("IEEE ",VECTOR); throw new AssertionError(); }
                catch(IOException expected){require(l.scanned);}
                require(l.scanAgain());
                await(()->l.scanned,l);
                require(l.networks.isEmpty());
                require(saved?l.loginSaved("IEEE",VECTOR):l.login("IEEE","password"));
                require(!l.scanned&&!l.scanAgain()&&!l.login("IEEE","password"));
                await(()->l.ready&&VECTOR.equals(result.get()),l);
                Link.Stats before=Link.Stats.parse("STATS 65 60 20 40 3 1 50000 12000 100 900");
                Link.Stats after=l.snapshot(l.radioVersion);
                require(after!=null&&before!=null);
                String screen=after.describe(before);
                require(screen.contains("802.11n")&&screen.contains("72,2 Mb/sn")&&screen.contains("20 MHz")&&screen.contains("Tekrar 3")&&
                    screen.contains("Başarısız 2")&&screen.contains("Alımda atılan 1")&&screen.contains("%50")&&screen.contains("6,00 MB"));
                require(!before.describe(after).contains("Tekrar"));
                require(Link.Stats.parse("STATS invalid") == null);
                require(Link.Stats.parse("STATS -1 -1 -1 -1 -1 -1 -1 -1 -1 -1").describe(before).isEmpty());
                Link.Stats firstStats=Link.Stats.parse("STATS 65 60 20 40 3 1 50000 12000 100 900 X 1 0 2 1 2 7 600 700 5 3 1 2 4 2 10 450 90 450");
                Link.Stats lastStats=Link.Stats.parse("STATS 722 650 20 43 5 2 6050000 16000 600 1900 HT X 2 0 2 1 3 10 700 900 6 5 1 12 64 2 410 950 190 950");
                require(firstStats!=null&&lastStats!=null&&lastStats.count()==2);
                String extra=lastStats.technical(firstStats);
                require(extra.contains("%80 · %20")&&extra.contains("%1 / %6")&&extra.contains("TCP gelen / giden  100 / 200"));
                require(firstStats.technical(lastStats).contains("– / –")&&before.technical(firstStats).isEmpty());
                require(Link.Stats.parse("STATS 1 2 3 4 5 6 7 8 9 10 HT X 0 0 0 0 0 0 0 0 0 0 0 0 0 2 4 4")==null);
                require(Link.Stats.parse("STATS 1 2 3 4 5 6 7 8 9 10 unknown")==null);
                require(Link.Stats.wireDetails(new long[5],new long[]{1,2,3,4,5000000}).contains("5,00 MB"));
                String surveyBase="STATS 722 650 20 43 5 2 6050000 16000 600 1900 HT X 2 0 2 1 3 10 700 900 6 5 1 12 64 2 410 950 190 950 Y ";
                Link.Stats prior=Link.Stats.parse(surveyBase+"2412 12000 3100");
                Link.Stats current=Link.Stats.parse(surveyBase+"2412 20000 5100");
                require(current.count()==2&&current.channel(prior,7900).contains("%25"));
                require(prior.channel(current,8000).isEmpty()&&current.channel(null,8000).isEmpty());
                require(current.channel(prior,2000).isEmpty()&&current.channel(prior,16000).isEmpty());
                require(Link.Stats.parse(surveyBase+"2437 20000 5100").channel(prior,8000).isEmpty());
                require(Link.Stats.parse(surveyBase+"2412 20000 11800").channel(prior,8000).isEmpty());
                require(Link.Stats.parse(surveyBase+"2412 20000 20001")==null);
                require(Link.Stats.parse(surveyBase+"2412 20000 invalid")==null);
                require(Link.Stats.parse(surveyBase+"2413 20000 0")==null);
                require(l.streams()==0);
                l.learn(l.radioVersion-1,4);require(l.streams()==0);
                l.learn(l.radioVersion,4);require(l.streams()==4);
                l.learn(l.radioVersion,1);require(l.streams()==1);
                l.rememberSpeed(l.radioVersion,1000,0.51);
                require(l.freshSpeed(2000,0)==0.51&&l.freshSpeed(2000,1100)==0&&l.freshSpeed(901000,0)==0);
                l.rememberSpeed(l.radioVersion-1,1500,8.5);
                require(l.freshSpeed(3000,0)==0.51);
                System.out.println("PASS station snapshot, counter deltas, reset and stream choice");
                require(l.bridgeSpeed(3,l.radioVersion-1).contains("ölçülemedi"));
                require(l.bridgeSpeed(3,l.radioVersion).contains("Kesintisiz alım"));
                require(l.streams()==1);
                String stats=l.bridgeSpeed();
                require(stats.contains("-61 dBm  ·  2437 MHz") && stats.contains("Kesintisiz alım"));
                java.lang.reflect.Method request=Link.class.getDeclaredMethod("request",String.class,int.class);
                request.setAccessible(true);
                ExecutorService pool=Executors.newFixedThreadPool(4);
                try{
                    java.util.List<Future<Socket>> sockets=new java.util.ArrayList<>();
                    for(int n=0;n<4;n++)sockets.add(pool.submit(()->(Socket)request.invoke(l,"parallel.test",l.radioVersion)));
                    for(Future<Socket> f:sockets)l.closeVpn(f.get(5,TimeUnit.SECONDS));
                }finally{pool.shutdownNow();}
                System.out.println("PASS simultaneous destination setup, echo and stream");
                requireCleared(l);
                testGet(l);
            }
            l.close(); worker.join(2000);
            require(!worker.isAlive()&&!l.ready&&!l.scanned&&l.networks.isEmpty());
            requireCleared(l);
            if(cancel)require(result.get()==null);
            if(failure.get()!=null)throw new AssertionError(failure.get());
            System.out.println(cancel?"PASS cancel during selection":"PASS scan, UTF-8, signal sort, rescan failure, "+(saved?"saved":"manual")+" login, TLS");
        }
    }
    public static void main(String[] args) throws Exception {
        require(VECTOR.equals(Link.derive("IEEE", "password")));
        try { Link.derive("IEEE", "x"); throw new AssertionError(); }
        catch (IOException expected) { }
        System.out.println("PASS public WPA2 derivation vector and short passphrase rejection");
        credentialValidation();
        Context ctx = new Context();
        ctx.manager.allowed = false;
        try (Link denied = new Link(ctx, new UsbDevice(), "IEEE", "password", x -> { })) {
            denied.onReady=key->{throw new AssertionError();};
            try { denied.run(); throw new AssertionError(); } catch (IOException expected) { }
            requireCleared(denied);
        }
        ctx.manager.allowed = true;
        CountDownLatch ready = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        try (Link l = new Link(ctx, new UsbDevice(), "IEEE", "password", x -> {
            if (x.contains("IP alındı")) ready.countDown();
        })) {
            AtomicReference<String> result=new AtomicReference<>();
            l.onReady=result::set;
            Thread t = new Thread(() -> {
                try { l.run(); }
                catch (Throwable e) { failure.set(e); ready.countDown(); }
            });
            t.start();
            require(ready.await(8, TimeUnit.SECONDS));
            if (failure.get() != null) throw new AssertionError(failure.get());
            require(l.ready && ctx.manager.connection.claimed);
            require(VECTOR.equals(result.get()));
            requireCleared(l);
            System.out.println("PASS permission denial, invalid token rejected, CTL/USB handshake, READY");
            for (String target : new String[]{"http://guest.test/", "https://guest.test:8443/", "https://x@guest.test/"}) {
                try { l.open(new URL(target)); throw new AssertionError(); }
                catch (IOException expected) { }
            }
            testGet(l);
            HttpURLConnection mismatch = get(l, "wrong.test", "/file");
            try { mismatch.getResponseCode(); throw new AssertionError(); }
            catch (SSLException expected) { }
            finally { mismatch.disconnect(); }
            testGet(l);
            System.out.println("PASS CONNECT, encrypted GET, TLS hostname rejection, new connection");
            TestUploadTls.run(ctx, l);
            HttpURLConnection wait = get(l, "guest.test", "/wait");
            InputStream delayed = wait.getInputStream();
            require(delayed.read() == '!');
            long start = System.nanoTime();
            l.close();
            try { require(delayed.read() == -1); }
            catch (IOException expected) { if (expected instanceof SocketTimeoutException) throw expected; }
            finally { wait.disconnect(); }
            t.join(2000);
            require(!t.isAlive() && !l.ready && l.closed && !ctx.manager.connection.claimed && ctx.manager.connection.closed);
            require(System.nanoTime() - start < 3000000000L);
            if (failure.get() != null) throw new AssertionError(failure.get());
            System.out.println("PASS cancellation with active TLS response and USB cleanup");
        }
        armSession(2,false);
        armSession(3,false);
        armSession(3,true);
        scanning(false,false);
        scanning(false,true);
        recovery();
        require(new java.io.File(System.getenv("TESTROOT"),"simulateBootFailure").createNewFile());
        scanning(true,false);
        System.out.println("PASS explicit single core and clean single-core retry before USB startup");
    }
}
