package dev.ikihat.mobile;
import android.content.Context;
import android.hardware.usb.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import javax.crypto.*;
import javax.crypto.spec.SecretKeySpec;

/** One private, short-lived Linux guest per authorized USB station session. */
final class Link implements Closeable, Transfer.Route {
    private static final String LOCAL="127.0.0.1";
    private final Consumer<String> note;
    private final Context ctx;
    private String token;
    private final UsbWire.Meter meter=new UsbWire.Meter();
    volatile int cores=1;
    volatile boolean singleHt;
    volatile boolean fallback,fastRequested,fastActive;
    // Bit 0 requests hardware RX aggregation. Bit 1 requests the ARM64 guest.
    volatile int profile;
    volatile boolean armActive,batchActive;
    volatile String startupNote="";
    private boolean directBoot;
    private volatile boolean armBoot,negotiating;
    int activeProfile(){return (armActive?2:0)|(batchActive?1:0);}
    String bridgeName(){return armActive?"ARM64 · vec0":fastActive?"Doğrudan":fastRequested?"Klasik (yedek)":"Klasik";}
    long[] usbCounters(){return meter.snap();}
    long[] usbHealth(){return meter.health();}
    private final ServerSocket bridge;
    private volatile Socket control, usb;
    private volatile Process guest;
    // Only one request at a time can be matched to a guest DATA channel.
    // The control and USB channels are not part of this data-only set.
    private Socket incoming;
    private boolean waitingData;
    volatile boolean recovering, badKey, everReady;
    volatile int radioVersion;
    volatile Consumer<String> onReady;
    private final Set<Closeable> open=ConcurrentHashMap.newKeySet();
    private volatile String error;
    volatile boolean closed, ready, scanned;
    volatile List<AP> networks=Collections.emptyList();
    private boolean scanning;
    private int selection;
    private final List<AP> found=new ArrayList<>();
    static final class AP {
        final String name,security;
        final int rssi,mhz;
        private AP(String name,String security,int rssi,int mhz) {
            this.name=name;this.security=security;this.rssi=rssi;this.mhz=mhz;
        }
        // Accept only printable, round-tripping UTF-8 SSIDs. Keep meaningful spaces.
        static AP parse(String row) {
            String[] fields=row.split(" ",-1);
            if(fields.length!=5||!"AP".equals(fields[0])||
               !fields[1].matches("(?:[0-9a-fA-F]{2}){1,32}")||
               !fields[4].matches("WPA2|WPA3|OPEN|OTHER"))return null;
            byte[] bytes=new byte[fields[1].length()/2];
            for(int i=0;i<bytes.length;i++)bytes[i]=(byte) Integer.parseInt(fields[1].substring(i*2,i*2+2),16);
            String name=new String(bytes,StandardCharsets.UTF_8);
            if(!safeName(name)||!Arrays.equals(bytes,name.getBytes(StandardCharsets.UTF_8)))return null;
            try {
                int signal=Integer.parseInt(fields[2]),freq=Integer.parseInt(fields[3]);
                if(signal < -127||signal>0||freq<2400||freq>2500)return null;
                return new AP(name,fields[4],signal,freq);
            }catch(NumberFormatException invalid){return null;}
        }
    }
    private volatile String bootInfo="Başlatma";
    private String credentials;
    private final UsbDevice device;
    Link(Context context, UsbDevice d, String ssid,String pass,Consumer<String> log)throws Exception {
        this(context,d,manual(ssid,pass),log);
    }
    private Link(Context context,UsbDevice d,String login,Consumer<String> log)throws IOException {
        ctx=context;device=d;note=log;
        byte[] bytes=new byte[16];new SecureRandom().nextBytes(bytes);token=hex(bytes);
        bridge=localServer();
        credentials=login;
    }
    static Link saved(Context ctx,UsbDevice d,String ssid,String derived,Consumer<String> log)throws IOException {
        return new Link(ctx,d,checkedLogin(ssid,derived),log);
    }
    private static String manual(String name,String pass)throws Exception {
        if(name==null&&pass==null)return null;
        return derive(name,pass);
    }
    private static ServerSocket localServer()throws IOException{
        return new ServerSocket(0,8,InetAddress.getByName(LOCAL));
    }
    private static String hex(byte[] data){
        final String digits="0123456789abcdef";
        char[] out=new char[2*data.length];
        for(int i=0;i<data.length;i++){
            out[2*i]=digits.charAt((data[i]&255)>>>4);out[2*i+1]=digits.charAt(data[i]&15);
        }
        String result=new String(out);
        Arrays.fill(out,'\0');
        return result;
    }
    private static boolean safeName(String name){
        if(name==null||name.isEmpty()||name.length()>32||!StandardCharsets.UTF_8.newEncoder().canEncode(name))return false;
        for(int i=0;i<name.length();){
            int cp=name.codePointAt(i);
            if(Character.isISOControl(cp)||Character.getType(cp)==Character.FORMAT||cp==0x2028||cp==0x2029)return false;
            i+=Character.charCount(cp);
        }
        return name.getBytes(StandardCharsets.UTF_8).length<=32;
    }
    private static byte[] ssidBytes(String name)throws IOException{
        if(!safeName(name))throw new IOException("Ağ adı 1–32 UTF-8 bayt olmalı ve denetim karakteri içermemeli.");
        return name.getBytes(StandardCharsets.UTF_8);
    }
    // The exact SSID octets are the salt. Do not trim, case-fold or normalize.
    private static String checkedLogin(String name,String derived)throws IOException{
        String prefix=hex(ssidBytes(name))+" ";
        if(derived==null||derived.length()!=prefix.length()+64||!derived.startsWith(prefix)
                ||!derived.matches("[0-9a-f]+ [0-9a-f]{64}"))
            throw new IOException("Kayıt bu ağla eşleşmiyor. Parolayı yeniden gir.");
        return derived;
    }
    // WPA2 PSK = PBKDF2-HMAC-SHA1, UTF-8 octets; hex only over the bridge.
    static String derive(String name,String password)throws Exception{
        byte[] ssid=ssidBytes(name);
        if(password==null||password.length()>63||!StandardCharsets.UTF_8.newEncoder().canEncode(password))
            throw new IOException("WPA2 parolası 8–63 UTF-8 bayt olmalı.");
        byte[] key=password.getBytes(StandardCharsets.UTF_8),result=new byte[32];
        try{
            if(key.length<8||key.length>63)throw new IOException("WPA2 parolası 8–63 UTF-8 bayt olmalı.");
            Mac mac=Mac.getInstance("HmacSHA1");mac.init(new SecretKeySpec(key,"HmacSHA1"));
            for(int block=1;block<=2;block++){
                byte[] current=Arrays.copyOf(ssid,ssid.length+4);current[current.length-1]=(byte)block;
                try{
                    for(int iter=0;iter<4096;iter++){
                        byte[] next=mac.doFinal(current);
                        Arrays.fill(current,(byte)0);current=next;
                        for(int i=0;i<Math.min(20,32-(block-1)*20);i++)result[(block-1)*20+i]^=current[i];
                    }
                }finally{Arrays.fill(current,(byte)0);}
            }
            return hex(ssid)+" "+hex(result);
        }finally{Arrays.fill(key,(byte)0);Arrays.fill(result,(byte)0);}
    }
    private static void drop(Closeable c){if(c!=null)try{c.close();}catch(Exception ignored){}}
    public synchronized void close(){
        closed=true;ready=false;recovering=false;credentials=null;onReady=null;
        scanned=false;networks=Collections.emptyList();scanning=false;found.clear();notifyAll();
        drop(bridge);drop(control);drop(usb);
        clearData();
        if(guest!=null){
            Process child=guest;
            guest=null;
            if(armBoot){
                // Give the native supervisor time to reap the UML process group.
                new Thread(()->{
                    try{stopNative(child);}
                    catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
                },"ARM-close").start();
            }else child.destroyForcibly();
        }
    }
    private synchronized void fail(String why){
        if(!closed){error=why;close();}
    }
    private File asset(String name)throws Exception{
        File f=new File(ctx.getCacheDir(),"vm-"+name);
        try(InputStream in=ctx.getAssets().open(name);OutputStream out=new FileOutputStream(f)){
            byte[] buf=new byte[131072];int n;
            while((n=in.read(buf))!=-1)out.write(buf,0,n);
        }
        return f;
    }
    private static void stopNative(Process child)throws InterruptedException{
        drop(child.getOutputStream());
        if(child.waitFor(3,TimeUnit.SECONDS))return;
        child.destroy();
        if(!child.waitFor(2,TimeUnit.SECONDS))child.destroyForcibly();
    }
    private void resetBoot(boolean nativeGuest)throws Exception{
        Process previous;
        synchronized(this){
            if(closed||bridge.isClosed())throw new IOException("Başlatma durduruldu.");
            previous=guest;guest=null;
            drop(control);drop(usb);control=null;usb=null;
            armBoot=directBoot=fastActive=armActive=batchActive=false;
        }
        if(previous!=null){
            if(nativeGuest)stopNative(previous);else previous.destroyForcibly();
            if(!previous.waitFor(3,TimeUnit.SECONDS))throw new IOException("Önceki işlem kapanmadı.");
        }
        byte[] fresh=new byte[16];new SecureRandom().nextBytes(fresh);
        token=hex(fresh);bootInfo="Başlatma";
    }
    private void launchArm()throws Exception{
        String dir=ctx.getApplicationInfo().nativeLibraryDir;
        String exe=dir+"/liblaunch.so",kernel=dir+"/libuml.so",stub=dir+"/libstub.so";
        for(String path:new String[]{exe,kernel,stub})
            if(!new File(path).canExecute())throw new IOException("ARM64 bileşeni çalıştırılamadı.");
        File work=new File(ctx.getCacheDir(),"arm9");
        if((!work.isDirectory()&&!work.mkdir())||java.nio.file.Files.isSymbolicLink(work.toPath()))
            throw new IOException("ARM64 çalışma alanı açılamadı.");
        java.nio.file.Files.setPosixFilePermissions(work.toPath(),
            java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        File image=asset("arm.gz");
        java.nio.file.Files.setPosixFilePermissions(image.toPath(),
            java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        java.security.MessageDigest hash=java.security.MessageDigest.getInstance("SHA-256");
        try(InputStream in=new FileInputStream(image)){
            byte[] b=new byte[65536];int n;
            while((n=in.read(b))!=-1)hash.update(b,0,n);
        }
        try(BufferedReader br=new BufferedReader(new InputStreamReader(ctx.getAssets().open("arm.sha256"),StandardCharsets.US_ASCII))){
            if(!hex(hash.digest()).equals(br.readLine()))throw new IOException("ARM64 doğrulaması başarısız.");
        }
        ProcessBuilder pb=new ProcessBuilder(exe,kernel,stub,image.getAbsolutePath(),
            String.valueOf(bridge.getLocalPort()),token,singleHt?"1":"0",batchActive?"1":"0");
        armBoot=true;directBoot=false;
        pb.directory(work);pb.environment().put("HOME",work.getAbsolutePath());
        pb.environment().put("TMPDIR",work.getAbsolutePath());
        startGuest(pb);
    }
    // Only fall back before USB forwarding or submission of any credentials.
    // Each attempt has a different token. A bad password never triggers this path.
    private void boot()throws Exception{
        negotiating=true;
        try{
            if((profile&2)!=0){
                note.accept("ARM64 başlatılıyor…");
                batchActive=(profile&1)!=0;
                try{
                    launchArm();
                    control=accept("CTL",30);
                    usb=accept("USB",10);
                    control.setSoTimeout(6000);
                    if(!"DRIVER".equals(line(control)))throw new IOException("USB sürücüsü hazır değil.");
                    armActive=true;cores=1;
                    return;
                }catch(IOException|SecurityException|UnsupportedOperationException failed){
                    startupNote="ARM64 açılamadı ("+bootInfo+").";
                    resetBoot(true);
                    note.accept(startupNote+" Yedek sistem başlatılıyor…");
                }
            }
            batchActive=(profile&1)!=0;
            try{
                launch(fastRequested);
                control=accept("CTL",120);
            }catch(IOException failed){
                if(closed||(!batchActive&&!fastRequested&&cores!=2)||control!=null)throw failed;
                resetBoot(false);fallback=cores==2;cores=1;
                startupNote=(startupNote+" 8.0 yedeğine geçildi.").trim();
                note.accept("Klasik köprüyle tekrar deneniyor…");
                launch(false);
                control=accept("CTL",120);
            }
        }finally{negotiating=false;}
    }
    private void launch(boolean direct)throws Exception{
        String exe=ctx.getApplicationInfo().nativeLibraryDir+"/libguest.so";
        if(!new File(exe).canExecute())throw new IOException("ARM64 çekirdeği çalıştırılamadı.");
        String port=String.valueOf(bridge.getLocalPort());
        ProcessBuilder pb=new ProcessBuilder(exe,asset("fw.bin").getPath(),"-k",asset("Image").getPath(),
                "-initrd",asset("root.gz").getPath(),"-m","256M","-smp",cores==2?"2":"1","-nogui","-cmdline",
                "console=ttyS0,115200 panic=-1 ikport="+port+" ikkey="+token+(singleHt?" ikht=1":"")+
                (direct?" ikvsock=1":"")+(batchActive?" ikagg=1":""),"-hostport",port);
        directBoot=direct;
        if(direct)pb.command().add("-ihvsock");
        pb.directory(ctx.getCacheDir());
        startGuest(pb);
    }
    private void startGuest(ProcessBuilder pb)throws IOException{
        pb.redirectErrorStream(true);
        final Process child;
        synchronized(this){
            if(closed)throw new IOException("Bağlantı kapalı.");
            guest=child=pb.start();
        }
        new Thread(()->{
            try(BufferedReader lines=new BufferedReader(new InputStreamReader(child.getInputStream()))){
                String s;
                while((s=lines.readLine())!=null&&child==guest){
                    if(s.contains("Linux version"))bootInfo="Linux";
                    if(s.contains("IH:INIT"))bootInfo="Başlangıç sistemi";
                    if(s.contains("IH:VEC"))bootInfo="ARM64 köprüsü";
                    if(s.contains("IH:VEC_ERROR"))bootInfo="ARM64 ağ arayüzü";
                    if(s.contains("Permission denied")||s.contains("Operation not permitted"))bootInfo="İşlem izni";
                    if(s.contains("Run /init"))bootInfo="Sürücü yükleme";
                    if(s.contains("Kernel panic"))bootInfo="Çekirdek hatası";
                    if(s.contains("IK: "))bootInfo="Yerel köprü";
                    if(s.contains("firmware")&&s.contains("failed")&&s.contains("rt2870"))bootInfo="rt2870.bin";
                }
            }catch(Exception ignored){}
            synchronized(this){
                if(child==guest&&control!=null&&!negotiating)fail("Konuk kapandı • "+bootInfo);
            }
        },"Guest-watch").start();
    }
    private static String line(Socket s)throws IOException{
        InputStream in=s.getInputStream();StringBuilder b=new StringBuilder();
        for(int i=0;i<1024;i++){
            int c=in.read();if(c<0)throw new EOFException();
            if(c==10)return b.toString(); if(c!=13)b.append((char)c);
        }
        throw new IOException("Geçersiz yerel yanıt.");
    }
    private static void send(Socket s,String msg)throws IOException{
        s.getOutputStream().write((msg+"\n").getBytes(StandardCharsets.US_ASCII));
    }
    private void submit(String login)throws IOException{
        scanned=false;networks=Collections.emptyList();found.clear();
        scanning=login==null;
        credentials=login; // cleared by first READY, terminal error, or close

        try {
            send(control,scanning?"SCAN":login);
        } catch(IOException lost) {
            fail("USB Wi-Fi bağlantısı kesildi.");
            throw new IOException("USB Wi-Fi bağlantısı kesildi.");
        }
        notifyAll();
        note.accept(scanning?"rt2800usb etkin. 2,4 GHz ağları aranıyor…":
                             "rt2800usb etkin. WPA2 ve IP adresi bekleniyor…");
    }
    synchronized boolean scanAgain()throws IOException{
        if(closed||!scanned)return false;
        submit(null);return true;
    }
    boolean login(String name,String pass)throws Exception{
        return login(name,pass,false);
    }
    boolean loginSaved(String name,String derived)throws Exception{
        return login(name,derived,true);
    }
    private boolean login(String name,String value,boolean saved)throws Exception{
        final int round;
        synchronized(this){if(closed||!scanned)return false;round=selection;}
        String psk=saved?checkedLogin(name,value):derive(name,value);
        synchronized(this){
            if(closed||!scanned||selection!=round)return false;
            submit(psk);return true;
        }
    }
    private synchronized void scanResult(String row)throws IOException{
        if(closed)return;
        if(!scanning)throw new IOException("Beklenmeyen tarama yanıtı.");
        if(found.size()<256){
            AP ap=AP.parse(row);
            if(ap!=null)found.add(ap);
        }
    }
    private synchronized void select(boolean ok)throws Exception{
        if(closed)return;
        if(!scanning)throw new IOException("Beklenmeyen tarama sonu.");
        scanning=false;
        if(!ok)found.clear();
        found.sort((a,b)->Integer.compare(b.rssi,a.rssi));
        networks=Collections.unmodifiableList(new ArrayList<>(found));
        found.clear();selection++;
        long end=System.nanoTime()+TimeUnit.MINUTES.toNanos(5);
        scanned=true;
        note.accept((!ok?"Tarama başarısız.":networks.isEmpty()?"Görünür ağ bulunamadı.":
            networks.size()+" ağ bulundu.")+" 5 dakika içinde ağ seç, elle gir veya yeniden tara.");
        // Do not reuse the guest's 125 s association timeout for a user's decision.
        while(scanned&&!closed){
            long remaining=end-System.nanoTime();
            if(remaining<=0) {
                scanned=false;
                throw new IOException("5 dakika içinde ağ seçilmedi. USB Wi-Fi oturumu kapatıldı.");
            }
            TimeUnit.NANOSECONDS.timedWait(this,remaining);
        }
    }
    private Socket accept(String kind,int seconds)throws IOException{
        long end=System.nanoTime()+seconds*1000000000L;
        while(!closed){
            long left=(end-System.nanoTime())/1000000;
            if(seconds!=0&&left<=0)break;
            boolean booting="CTL".equals(kind);
            boolean launching=booting||"USB".equals(kind);
            Process child=guest;
            if(launching&&(child==null||!child.isAlive()))throw new IOException("Konuk kapandı • "+bootInfo);
            bridge.setSoTimeout(launching?(int)Math.min(left,500):seconds==0?0:(int)left);
            Socket s;
            try{s=bridge.accept();}
            catch(SocketTimeoutException timeout){if(launching)continue;throw timeout;}
            try{
                s.setTcpNoDelay(true);s.setSoTimeout(3000);
                String greeting=line(s);
                boolean direct=booting&&directBoot&&(token+" VCTL").equals(greeting);
                if(direct||(token+" "+kind).equals(greeting)){
                    s.setSoTimeout(0);
                    synchronized(this){
                        if(closed){drop(s);break;}
                        if(booting){control=s;fastActive=direct;}
                        if(kind.equals("USB"))usb=s;
                    }
                    return s;
                }
            }catch(IOException ignored){}
            drop(s);
        }
        throw new IOException("Köprü zaman aşımı • "+bootInfo);
    }
    // Called with the Link monitor held. CTL and USB must survive loss of DHCP.
    private void clearData(){
        waitingData=false;incoming=null;notifyAll();
        for(Closeable c:open)drop(c);
        open.clear();
    }
    private synchronized void track(Closeable c,int version)throws IOException{
        if(closed||!ready||version!=radioVersion){
            drop(c);
            throw new IOException("USB Wi-Fi bağlı değil.");
        }
        open.add(c);
    }
    private void dataLoop(){
        try{
            while(!closed){
                Socket s=accept("DATA",0);
                synchronized(this){
                    if(closed||!ready||!waitingData||incoming!=null){drop(s);continue;}
                    open.add(s);incoming=s;notifyAll();
                }
            }
        }catch(IOException e){fail("Yerel veri bağlantısı kesildi.");}
    }
    private void firstReady()throws IOException{
        Consumer<String> callback;
        String login;
        synchronized(this){
            if(closed)return;
            if(everReady||credentials==null)throw new IOException("Beklenmeyen bağlantı yanıtı.");
            control.setSoTimeout(0);
            login=credentials;credentials=null;callback=onReady;onReady=null;
            new Thread(this::dataLoop,"Guest-data").start();
            everReady=true;ready=true;
        }
        if(callback!=null)try{callback.accept(login);}catch(RuntimeException ignored){
            // Storage failure must not interrupt a working radio session.
        }
        note.accept("USB Wi-Fi bağlı • IP alındı. İnterneti test et.");
    }
    private synchronized void radio(boolean up)throws IOException{
        if(closed)return;
        if(!everReady)throw new IOException("Beklenmeyen bağlantı durumu.");
        if(up){
            if(!recovering)return;
            recovering=false;ready=true;
            note.accept("USB Wi-Fi yeniden bağlandı • IP alındı.");
        }else{
            if(recovering)return;
            ready=false;measuredStreams=0;sampledAt=0;radioVersion++;recovering=true;
            clearData();
            note.accept("USB Wi-Fi kesildi. Yeniden bağlanılıyor…");
        }
    }
    void run()throws Exception{
        // Cover permission denials and early failures before the USB claim.
        try{if(!closed)runSession();}finally{close();}
    }
    private void runSession()throws Exception{
        UsbManager m=ctx.getSystemService(UsbManager.class);
        if(device.getVendorId()!=0xb05||device.getProductId()!=0x17e8||!m.hasPermission(device))
            throw new IOException("USB-N14 izni gerekli.");
        UsbDeviceConnection conn=m.openDevice(device);
        if(conn==null)throw new IOException("USB-N14 açılamadı.");
        UsbInterface iface=device.getInterface(0);
        boolean claimed=false;
        Thread wire=null;
        try{
            if(!(claimed=conn.claimInterface(iface,false)))throw new IOException("USB-N14 başka bir sürücüde kullanımda.");
            note.accept("Linux ve RT5372 sürücüsü başlatılıyor…");
            boot();
            control.setSoTimeout(125000);
            note.accept("Linux çalışıyor. USB-N14 bağlanıyor…");
            if(usb==null)usb=accept("USB",20);
            wire=new Thread(()->{
                try{UsbWire.run(conn,iface,usb,meter);}
                catch(Exception ignored){}
                fail("USB veri kanalı kapandı. Adaptörü yeniden takıp dene.");
            },"USB-N14");
            wire.start();
            for(;;){
                if(closed){if(error!=null)throw new IOException(error);return;}
                String state=line(control);
                if(state.startsWith("AP ")){scanResult(state);continue;}
                switch(state){
                case "DRIVER": note.accept("USB bağlı. Kablosuz arayüz bekleniyor…");break;
                case "WLAN":
                    synchronized(this){
                        if(!closed)submit(credentials);
                    }
                    break;
                case "SCANNED": select(true);break;
                case "SCANFAIL": select(false);break;
                case "READY": firstReady();break;
                case "DOWN": radio(false);break;
                case "RESTORED": radio(true);break;
                case "BADKEY":
                    badKey=true;
                    throw new IOException("Modem WPA2 parolasını reddetti. Parolayı kontrol et.");
                case "NOWLAN": throw new IOException("Sürücü wlan0 oluşturamadı. USB-N14’ü çıkarıp tak.");
                case "RADIO": throw new IOException("Sürücü adaptörü açamadı. USB-N14’ü çıkarıp tak. Varsa dock’a güç bağla.");
                case "SUPPLICANT": throw new IOException("WPA2 istemcisi başlatılamadı.");
                case "NOIP": throw new IOException("Modem geçerli bir IPv4 adresi, ağ geçidi veya DNS vermedi.");
                case "ASSOC": throw new IOException("Bağlanamadı. Ağ adını, WPA2-AES parolasını ve 2,4 GHz sinyalini kontrol et.");
                case "ATTACH": throw new IOException("Linux USB aygıtını devralamadı.");
                default: throw new IOException("Konuk ağ ayarı başarısız.");
                }
            }
        }catch(Exception e){
            if(badKey)throw e;
            if(error!=null)throw new IOException(error);
            if(!closed && e instanceof EOFException)throw new IOException("Linux bağlantısı sonlandı • "+bootInfo);
            if(!closed){
                if(e instanceof SocketTimeoutException)throw new IOException("Yanıt süresi doldu • "+bootInfo);
                throw e;
            }
        }finally{
            close();if(wire!=null)wire.join(3000);
            if(claimed)conn.releaseInterface(iface);conn.close();
        }
    }
    private final Object requestLock=new Object();
    private synchronized Socket nextSocket(String kind,int version)throws Exception{
        if(!ready||closed||radioVersion!=version)throw new IOException("USB Wi-Fi bağlı değil.");
        waitingData=true;
        try{
            send(control,kind);
            long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(6);
            while(incoming==null&&ready&&!closed&&version==radioVersion){
                long left=end-System.nanoTime();
                if(left<=0)throw new IOException("USB bekleme süresi doldu.");
                TimeUnit.NANOSECONDS.timedWait(this,left);
            }
            if(incoming==null)throw new IOException("USB Wi-Fi bağlantısı kesildi.");
            Socket s=incoming;incoming=null;return s;
        }finally{
            waitingData=false;
            if(incoming!=null){drop(incoming);open.remove(incoming);incoming=null;}
        }
    }
    private Socket request(String host,int version)throws Exception{
        // Only matching a CTL request to its DATA channel is serialized.
        // Each channel then owns its destination, connect wait and reply.
        Socket s;
        synchronized(requestLock){s=nextSocket(host==null?"V":"P",version);}
        try{
            s.setSoTimeout(18000);if(host!=null)send(s,host);
            if(!"OK".equals(line(s)))throw new IOException("USB Wi-Fi sunucuya ulaşamadı.");
            s.setSoTimeout(host==null?0:45000);return s;
        }catch(Exception e){drop(s);open.remove(s);throw e;}
    }
    // Session-scoped. A reconnect clears this sample even on the same AP.
    private volatile int measuredStreams;
    private long sampledAt;
    private double sampleRate;
    synchronized void rememberSpeed(int version,long now,double speed){
        if(ready&&!closed&&radioVersion==version&&speed>0&&Double.isFinite(speed)){
            sampledAt=now;sampleRate=speed;
        }
    }
    synchronized double freshSpeed(long now,long previous){
        return ready&&!closed&&sampledAt>previous&&now>=sampledAt&&now-sampledAt<900000?sampleRate:0;
    }
    synchronized void learn(int version,int streams){
        if(ready&&!closed&&radioVersion==version&&(streams==1||streams==4))
            measuredStreams=streams;
    }
    int streams(){return ready&&!closed?measuredStreams:0;}

    // Never copy an unvalidated guest string into the UI or diagnosis report.
    static final class Stats {
        private final long[] a;
        private final boolean ht;
        private final long frequency,activeMs,busyMs;
        private final int rxRequested,rxActive;
        private Stats(long[] data,boolean ht,long freq,long active,long busy,int requested,int actual){
            a=data;this.ht=ht;frequency=freq;activeMs=active;busyMs=busy;
            rxRequested=requested;rxActive=actual;
        }
        private static int flag(String value){
            return "1".equals(value)?1:"0".equals(value)?0:"-1".equals(value)?-1:-2;
        }
        static Stats parse(String raw){
            if(raw==null||raw.length()>1024)return null;
            String[] parts=raw.split(" ",-1);
            if(parts.length<11||!"STATS".equals(parts[0]))return null;
            boolean ht=parts.length>=12&&"HT".equals(parts[11]);
            int marker=ht?12:11;
            int end=parts.length,requested=-1,actual=-1;
            if(end-3>marker&&"A".equals(parts[end-3])){
                requested=flag(parts[end-2]);actual=flag(parts[end-1]);
                if(requested< -1||actual< -1||(requested==-1&&actual==-1))return null;
                end-=3;
            }
            int suffix=end-4;
            boolean survey=suffix>marker&&"Y".equals(parts[suffix]);
            int more=(survey?suffix:end)-marker;
            long freq=0,active=0,busy=0;
            if(more!=0&&(more<15||more>31||!"X".equals(parts[marker])))return null;
            long[] values=new long[more==0?10:10+more-1];
            try{
                for(int i=0;i<values.length;i++){
                    values[i]=Long.parseLong(parts[i<10?i+1:marker+1+i-10]);
                    if(values[i]<-1)return null;
                }
                if(survey){
                    freq=Long.parseLong(parts[suffix+1]);
                    active=Long.parseLong(parts[suffix+2]);
                    busy=Long.parseLong(parts[suffix+3]);
                    if((freq!=2484&&(freq<2412||freq>2472||(freq-2412)%5!=0))||
                       active<=0||busy<0||busy>active)return null;
                }
            }catch(NumberFormatException invalid){return null;}
            if(more!=0){
                long count=values[23];
                if(count==0||count>8||values.length!=24+Math.max(count,0)*2)return null;
            }
            return new Stats(values,ht,freq,active,busy,requested,actual);
        }
        String channel(Stats prev,long wallMs){
            // A channel change, counter reset or stale sample invalidates the ratio.
            if(prev==null||frequency==0||frequency!=prev.frequency||wallMs<500||wallMs>180000)return "";
            long active=activeMs-prev.activeMs,busy=busyMs-prev.busyMs;
            if(active<500||busy<0||busy>active||active<wallMs*0.7-250||active>wallMs*1.3+250)return "";
            return "Kanal doluluğu  "+percent(busy,active)+" · "+frequency+" MHz (bu test dahil)";
        }
        long delta(Stats prev,int index){
            if(prev==null||index<0||index>=a.length||index>=prev.a.length)return -1;
            return prev.a[index]<0||prev.a[index]>a[index]?-1:a[index]-prev.a[index];
        }
        int count(){return a.length>23?(int)a[23]:-1;}
        private static String display(long n){return n<0?"–":Long.toString(n);}
        private static String percent(long busy,long total){
            return busy<0||busy>total||total<20?"–":"%"+Math.round(100.0*busy/total);
        }
        private String pair(Stats prev,int index){
            return display(delta(prev,index))+" / "+display(delta(prev,index+1));
        }
        // Guest-wide Linux counters. TCPOFOQueue is not a count of lost TCP
        // segments. GRO and simultaneous connections also affect these totals.
        static String tcpSegments(Stats before,Stats middle,Stats after){
            if(before==null||middle==null||after==null)return "";
            long single=middle.delta(before,16),multi=after.delta(middle,16);
            if(single<0||multi<0||middle.delta(before,19)<0||after.delta(middle,19)<0)return "";
            return "Konuk TCP · OFO kuyruğu / OFO düşen / gelen\n"+
                   "Tek bağlantı  "+middle.pair(before,19)+" / "+single+"\n"+
                   "4 bağlantı  "+after.pair(middle,19)+" / "+multi;
        }
        private static String setting(int n){return n==1?"Açık":n==0?"Kapalı":"–";}
        String technical(Stats prev){
            if(prev==null||prev.a.length<24||a.length<24)return "";
            List<String> lines=new ArrayList<>();
            if(count()>0&&count()==prev.count()){
                List<String> cpu=new ArrayList<>();
                for(int i=0;i<count();i++)cpu.add(percent(delta(prev,24+2*i),delta(prev,25+2*i)));
                lines.add("Çekirdek yükü  "+String.join(" · ",cpu));
            }
            lines.add("Kesme / yazılım kesmesi  "+percent(delta(prev,21),delta(prev,9))+
                " / "+percent(delta(prev,22),delta(prev,9)));
            lines.add("Wi-Fi düşen / hata  "+pair(prev,10));
            lines.add("Sanal Ethernet düşen / hata  "+pair(prev,12));
            lines.add("Ağ kuyruğu düşen / ertelenen tur  "+pair(prev,14));
            lines.add("TCP gelen / giden  "+pair(prev,16));
            lines.add("TCP tekrar gönderim  "+display(delta(prev,18)));
            lines.add("Sıra dışı TCP kuyruk / düşen  "+pair(prev,19));
            if(rxRequested>=0||rxActive>=0)
                lines.add("USB alım birleştirme · istenen / donanım ayarı  "+
                    setting(rxRequested)+" / "+setting(rxActive));
            return String.join("\n",lines);
        }
        static String wireDetails(long[] start,long[] end){
            if(start==null||end==null||start.length!=5||end.length!=5)return "";
            long[] d=new long[5];
            for(int i=0;i<5;i++){
                if(start[i]<0||end[i]<start[i])return "";
                d[i]=end[i]-start[i];
            }
            return String.format(Locale.forLanguageTag("tr"),
                "USB alım / gönderim  %d / %d\nUSB alınan  %.2f MB\nUSB hata  %d · Boşalan alım kuyruğu  %d",
                d[0],d[1],d[4]/1e6,d[2],d[3]);
        }
        String describe(Stats prev){
            List<String> lines=new ArrayList<>();
            List<String> rate=new ArrayList<>();
            for(int i=0;i<=1;i++)if(a[i]>0&&a[i]<=3000)
                rate.add((i==0?"Alım ":"Gönderim ")+String.format(Locale.forLanguageTag("tr"),"%.1f",a[i]/10.0)+" Mb/sn");
            if(a[2]==20||a[2]==40)lines.add((ht?"802.11n · ":"")+"Kanal genişliği "+a[2]+" MHz");
            else if(ht)lines.add("802.11n");
            if(!rate.isEmpty())lines.add(String.join(" · ",rate));
            List<String> errors=new ArrayList<>();
            String[] label={"Tekrar ","Başarısız ","Alımda atılan "};
            for(int i=0;i<3;i++){
                long n=delta(prev,i+3);
                if(n>=0)errors.add(label[i]+n);
            }
            if(!errors.isEmpty())lines.add(String.join(" · ",errors));
            long cpu=delta(prev,8),total=delta(prev,9),rx=delta(prev,6);
            List<String> usage=new ArrayList<>();
            if(cpu>=0&&total>=20&&cpu<=total)usage.add((count()>0?count()+" çekirdek":"Sanal işlemci")+" · "+percent(cpu,total));
            if(rx>=0)usage.add(String.format(Locale.forLanguageTag("tr"),"Alınan %.2f MB",rx/1e6));
            if(!usage.isEmpty())lines.add(String.join(" · ",usage));
            return String.join("\n",lines);
        }
    }
    Stats snapshot(int version){
        Socket s=null;
        try{
            synchronized(requestLock){s=nextSocket("S",version);}
            s.setSoTimeout(3000);
            return Stats.parse(line(s));
        }catch(InterruptedException cancelled){Thread.currentThread().interrupt();return null;}
        catch(Exception unavailable){return null;}
        finally{if(s!=null)closeVpn(s);}
    }

    // Same local transport as USB/IP, without the Wi-Fi radio or ISP.
    // Run only after a user-requested speed check. Never export SSIDs.
    String bridgeSpeed(){return bridgeSpeed(1,radioVersion);}
    // Use a fresh channel per trial. Reject interrupted or mixed-session results.
    String bridgeSpeed(int trials,int version){
        if(trials!=1&&trials!=3)throw new IllegalArgumentException();
        long[] echo=new long[trials],stream=new long[trials];
        String radio="";
        try{
            for(int i=0;i<trials;i++){
                if(!ready||closed||version!=radioVersion||Thread.currentThread().isInterrupted())throw new IOException();
                radio=bridgeTrial(version,i,echo,stream);
            }
            if(!ready||closed||version!=radioVersion)throw new IOException();
            Arrays.sort(echo);Arrays.sort(stream);
            return String.format(Locale.forLanguageTag("tr"),"Yerel köprü  ·  gidiş dönüş %.2f MB/sn\nKesintisiz alım  %.2f MB/sn",
                262144000.0/Math.max(1,echo[trials/2]),1048576000.0/Math.max(1,stream[trials/2]))+radio;
        }catch(Exception error){return "Yerel köprü ölçülemedi.";}
    }
    private String bridgeTrial(int version,int sample,long[] echoes,long[] streams)throws Exception{
        Socket s=null;
        try{
            synchronized(requestLock){s=nextSocket("B",version);}
            s.setSoTimeout(4000);
            String[] info=line(s).split(" ");
            if(info.length!=3||!"LOCAL".equals(info[0]))throw new IOException();
            int db=Integer.parseInt(info[1]),freq=Integer.parseInt(info[2]);
            String radio=(db<0&&db>=-127?"\nUSB sinyali  "+db+" dBm":"")+
                (freq>=2400&&freq<=2500?"  ·  "+freq+" MHz":"");
            byte[] block=new byte[16384],echo=new byte[16384];
            new Random(72).nextBytes(block);
            DataInputStream input=new DataInputStream(s.getInputStream());
            OutputStream output=s.getOutputStream();
            long start=System.nanoTime();
            for(int i=0;i<16;i++){
                block[0]=(byte)i;
                output.write(block);input.readFully(echo);
                if(Thread.currentThread().isInterrupted()||!Arrays.equals(block,echo)||System.nanoTime()-start>12000000000L)throw new IOException();
            }
            long echoTime=System.nanoTime()-start;
            long streamStart=System.nanoTime();
            output.write(0x53);
            for(int i=0;i<64;i++){
                block[0]=(byte)i;
                input.readFully(echo);
                if(Thread.currentThread().isInterrupted()||!Arrays.equals(block,echo)||System.nanoTime()-streamStart>12000000000L)throw new IOException();
            }
            streams[sample]=System.nanoTime()-streamStart;
            echoes[sample]=echoTime;
            return radio;
        }
        finally{if(s!=null)closeVpn(s);}
    }
    Socket vpnSocket()throws Exception{return request(null,radioVersion);}
    void closeVpn(Socket s){drop(s);open.remove(s);}
    // Single-use, loopback-only CONNECT for exactly this destination.
    // Android performs TLS, certificate and host-name checks end to end.
    public HttpURLConnection open(URL url)throws IOException{
        String host=IDN.toASCII(url.getHost());
        if(!"https".equals(url.getProtocol())||url.getUserInfo()!=null||url.getDefaultPort()!=443||
                (url.getPort()!=-1&&url.getPort()!=443)||!host.matches("[A-Za-z0-9.-]{1,253}"))
            throw new IOException("USB için HTTPS 443 bağlantısı gerekiyor.");
        int version=radioVersion;
        ServerSocket local=localServer();track(local,version);
        Proxy p=new Proxy(Proxy.Type.HTTP,new InetSocketAddress(LOCAL,local.getLocalPort()));
        new Thread(()->{
            Socket client=null,peer=null;
            try{
                local.setSoTimeout(18000);client=local.accept();track(client,version);local.close();
                client.setTcpNoDelay(true);client.setSoTimeout(5000);
                if(!line(client).equalsIgnoreCase("CONNECT "+host+":443 HTTP/1.1"))return;
                for(int i=0;!line(client).isEmpty();i++)if(i>40)return;
                peer=request(host,version);
                send(client,"HTTP/1.1 200 Connection Established\r\n\r");
                client.setSoTimeout(45000);
                final Socket a=client,b=peer;
                new Thread(()->pipe(a,b),"TLS-out").start();
                pipe(b,a);
            }catch(Exception ignored){}
            finally{
                for(Closeable c:new Closeable[]{client,peer,local})if(c!=null){drop(c);open.remove(c);}
            }
        },"TLS-in").start();
        HttpURLConnection c=(HttpURLConnection)url.openConnection(p);
        c.setRequestProperty("Connection","close");return c;
    }
    private static void pipe(Socket a,Socket b){
        try{
            InputStream in=a.getInputStream();OutputStream out=b.getOutputStream();
            byte[] data=new byte[32768];int len;
            while((len=in.read(data))!=-1)out.write(data,0,len);
            b.shutdownOutput();
        }catch(IOException e){drop(a);drop(b);}
    }
}
