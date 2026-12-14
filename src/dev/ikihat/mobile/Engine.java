package dev.ikihat.mobile;
import android.app.*;
import android.content.pm.PackageManager;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.hardware.usb.*;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkRequest;
import android.net.wifi.WifiManager;
import android.os.*;
import java.net.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static android.net.NetworkCapabilities.*;

public class Engine extends Service {
    public class Local extends Binder {Engine get(){return Engine.this;}}
    public IBinder onBind(Intent i){return new Local();}
    private final Handler main=new Handler(Looper.getMainLooper());
    private final List<ConnectivityManager.NetworkCallback> callbacks=new ArrayList<>();
    private ConnectivityManager cm;
    UsbManager manager;
    volatile Network wifi,lan;
    volatile Link link;
    volatile boolean working,stopping,opening,inspecting;
    volatile String details="Henüz bir test yapılmadı.", usbState="Bağlantı kapalı",chip="",support="Bilinmiyor";
    volatile String transfer="İndirme başlamadı.",measure="";
    volatile int percent=0;
    volatile long first,second;
    int generation;
    private PowerManager.WakeLock lock;
    private boolean promoted,terminated;
    volatile boolean paused;
    volatile String rates="↓ 0,00 MB/sn    ↑ 0,00 MB/sn";
    private String failover="";
    private long oldIn,oldOut,when;
    private volatile long reused;
    private Notification.Builder liveNote;
    private final Runnable pulse=new Runnable(){
        public void run(){
            if(!promoted||terminated||(!working&&!uploading))return;
            long now=System.nanoTime(),dt=now-when,in=first+second-reused,out=upBytes;
            rates="↓ "+(paused&&working?"Bekliyor":rate(working?Math.max(0,in-oldIn):0,dt))+
                  "    ↑ "+rate(uploading?Math.max(0,out-oldOut):0,dt);
            when=now;oldIn=in;oldOut=out;
            if(liveNote!=null&&(working||uploading))try{
                getSystemService(NotificationManager.class).notify(52,liveNote.setContentText(rates).build());
            }catch(Exception ignored){}
            main.postDelayed(this,1000);
        }
    };
    static final String[] MODES={"Wi-Fi + USB Wi-Fi","Yalnız USB Wi-Fi","Wi-Fi + Ethernet","Yalnız Wi-Fi","Yalnız Ethernet","Varsayılan dışındaki hat"};
    public void onCreate(){
        super.onCreate();
        cm=getSystemService(ConnectivityManager.class);manager=getSystemService(UsbManager.class);
        lock=getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"ikihat:transfer");
        NotificationChannel channel=new NotificationChannel("work","Bağlantı ve indirme",NotificationManager.IMPORTANCE_LOW);
        getSystemService(NotificationManager.class).createNotificationChannel(channel);
        try{
            if(Build.VERSION.SDK_INT>=33)support=getSystemService(WifiManager.class).isStaConcurrencyForMultiInternetSupported()
                ?"Donanım desteği bildiriliyor. İkinci ağın açılması sisteme bağlı."
                :"Sistem çift Wi-Fi internet desteği bildirmiyor.";
        }catch(Exception ignored){}
        history=getSharedPreferences("history10",MODE_PRIVATE).getString("entries","");
        vault=new WifiVault(this);vault.load();
        IntentFilter devices=new IntentFilter(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        devices.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if(Build.VERSION.SDK_INT>=33)registerReceiver(usbChanges,devices,RECEIVER_NOT_EXPORTED);
        else registerReceiver(usbChanges,devices);
        refreshUsb();
        verifyAssets();watch(TRANSPORT_WIFI);watch(TRANSPORT_ETHERNET);
        File[] parts=getCacheDir().listFiles((dir,n)->n.startsWith("ikihat-")&&n.endsWith(".part"));
        if(parts!=null)for(File f:parts)f.delete();
    }
    private void watch(int type){
        boolean w=type==TRANSPORT_WIFI;
        ConnectivityManager.NetworkCallback cb=new ConnectivityManager.NetworkCallback(){
            public void onAvailable(Network n){if(w)wifi=n;else lan=n;invalidate();}
            public void onLost(Network n){if(w&&n.equals(wifi))wifi=null;if(!w&&n.equals(lan))lan=null;invalidate();}
        };
        try{
            cm.requestNetwork(new NetworkRequest.Builder().addTransportType(type).addCapability(NET_CAPABILITY_INTERNET)
                .build(),cb,main);callbacks.add(cb);
        }catch(Exception ignored){details="Android ağ isteğini kabul etmedi.";}
    }
    void invalidate(){generation++;measuredAt=0;details="Hatlar değişti. Yeniden test edebilirsin.";}
    String state(Network n){return n==null?"Yok":n.equals(cm.getActiveNetwork())?"Varsayılan":"Ağ var";}
    UsbDevice device(){
        if(manager!=null)try{
            for(UsbDevice d:manager.getDeviceList().values())if(d.getVendorId()==0xb05&&d.getProductId()==0x17e8&&d.getInterfaceCount()>0)return d;
        }catch(Exception ignored){}
        return null;
    }
    String dock(){
        if(manager!=null)try{
            for(UsbDevice d:manager.getDeviceList().values())if(d.getVendorId()==0x0bda&&d.getProductId()==0x8153)return "RTL8153 algılandı";
        }catch(Exception ignored){}
        return "RTL8153 bulunamadı";
    }
    private void promote(){
        if(terminated){
            if(working&&stopping||uploading&&stopUp||opening&&disconnect)throw new IllegalStateException("Hizmet kapatıldı.");
            terminated=false;
        }
        if(opening||working||uploading||retry.waiting()){
            if(!promoted)startService(new Intent(this,Engine.class));
            PendingIntent back=PendingIntent.getActivity(this,0,new Intent(this,Main.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_IMMUTABLE);
            PendingIntent stop=PendingIntent.getService(this,1,new Intent(this,Engine.class).setAction("stop"),PendingIntent.FLAG_IMMUTABLE);
            liveNote=new Notification.Builder(this,"work").setOnlyAlertOnce(true).setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(working&&uploading?"İki Hat • İndirme ve yükleme":uploading?"İki Hat • Yükleniyor":working?"İki Hat • İndiriliyor":"İki Hat • USB Wi-Fi oturumu")
                .setContentText("Ayrıntılar için dokun").setContentIntent(back).setOngoing(true)
                .addAction(new Notification.Action.Builder(null,"Tümünü durdur",stop).build());
            Notification n=liveNote.build();
            startForeground(52,n,((working||uploading)?ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC:0)|
                ((opening||retry.waiting())?ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE:0));promoted=true;
            main.removeCallbacks(pulse);when=System.nanoTime();oldIn=first+second-reused;oldOut=upBytes;
            rates="↓ 0,00 MB/sn    ↑ 0,00 MB/sn";
            main.postDelayed(pulse,1000);
            if(opening||working||uploading){
                if(!lock.isHeld())lock.acquire(6*3600000L);
            }else if(lock.isHeld())lock.release();
        }else{
            main.removeCallbacks(pulse);rates="↓ 0,00 MB/sn    ↑ 0,00 MB/sn";
            if(lock.isHeld())lock.release();
            stopForeground(STOP_FOREGROUND_REMOVE);promoted=false;stopSelf();
        }
    }
    public int onStartCommand(Intent i,int f,int id){
        if(i!=null&&"stop".equals(i.getAction())){if(AppVpn.active)AppVpn.end(this);stopAll();if(!working&&!uploading&&!opening)stopSelf();}
        return START_NOT_STICKY;
    }
    private void refreshService(){
        if(terminated){
            if(!working&&!opening&&!uploading&&lock.isHeld())lock.release();
            return;
        }
        try { promote(); } catch(RuntimeException x){
            stopAll();stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();
        }
    }
    WifiVault vault;
    final UsbRetry retry=new UsbRetry();
    UsbDevice attached;
    boolean pendingAttach;
    boolean unlocking,awaitingPermission;
    private String activeDevice,unlockName;
    private long profileRevision;
    private boolean destroyed;
    private final BroadcastReceiver usbChanges=new BroadcastReceiver(){
        public void onReceive(Context c,Intent i){
            String action=i.getAction();
            if(UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action)){
                UsbDevice removed=i.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                if(removed!=null&&removed.getVendorId()==0xb05&&removed.getProductId()==0x17e8
                        &&removed.getDeviceName().equals(activeDevice)){
                    Link l=link;
                    if(l!=null)l.close();
                }
            }
            refreshUsb();
        }
    };
    void refreshUsb(){
        UsbDevice current=device();
        boolean seenNow=current!=null&&(attached==null||!current.equals(attached));
        if(current==null)pendingAttach=false;
        else if(seenNow)pendingAttach=getSharedPreferences("routes",MODE_PRIVATE).getBoolean("attach10",false);
        attached=current;
        if(retry.waiting()&&!unlocking&&!opening&&current!=null&&
                (seenNow||awaitingPermission&&manager.hasPermission(current))){
            main.removeCallbacks(reconnect);main.post(reconnect);
        }
    }
    boolean waitingUsb(){return retry.waiting();}
    private void cancelRecovery(){
        retry.stop();main.removeCallbacks(reconnect);
        unlocking=false;unlockName=null;awaitingPermission=false;
    }
    void forget(String name){
        // A READY posted by an older session must never recreate a forgotten entry.
        if(name==null||name.equals(usbName)||name.equals(unlockName)||name.equals(retry.target())){
            profileRevision++;
            cancelRecovery();
        }
        if(name==null)vault.clear();else vault.forget(name);
        refreshService();
    }
    private void waitForUsb(String message,long delay){
        usbState=message;
        main.removeCallbacks(reconnect);
        if(!destroyed&&retry.waiting()){
            main.postDelayed(reconnect,delay);
            if(liveNote!=null&&!working&&!uploading)try{
                getSystemService(NotificationManager.class).notify(52,liveNote.setContentText(message).build());
            }catch(Exception ignored){}
        }
    }
    private final Runnable reconnect=new Runnable(){
        public void run(){
            if(destroyed||!retry.waiting()||opening||unlocking)return;
            attached=device();
            if(attached==null){awaitingPermission=false;waitForUsb("USB adaptörü bekleniyor.",60000);return;}
            if(!manager.hasPermission(attached)){
                awaitingPermission=true;waitForUsb("USB izni gerekli. Bağlanmak için dokun.",60000);return;
            }
            awaitingPermission=false;
            if(inspecting||verifying){waitForUsb("Adaptör kontrol ediliyor…",5000);return;}
            if(!verified){cancelRecovery();usbState=integrity;refreshService();return;}
            useSaved(attached,retry.target(),true);
        }
    };
    void useSaved(UsbDevice d,String name,boolean automatic){
        if(unlocking||inspecting||opening&&!choosing()||destroyed||name==null)return;
        pendingAttach=false;
        if(!automatic)cancelRecovery();
        else main.removeCallbacks(reconnect);
        if(!verified){usbState=integrity;return;}
        final long ticket=retry.ticket();
        final Link scan=link;
        unlocking=true;unlockName=name;
        usbState="Kayıtlı ağa bağlanılıyor…";
        vault.get(name,derived->{
            if(!retry.valid(ticket)||destroyed)return;
            unlocking=false;unlockName=null;
            if(derived==null){
                cancelRecovery();usbState="Kayıt açılamadı. Parolayı yeniden gir.";refreshService();return;
            }
            UsbDevice now=device();attached=now;
            if(now==null||!now.equals(d)||!manager.hasPermission(now)){
                usbState="Adaptörü ve USB iznini kontrol et.";
                if(automatic)main.post(reconnect);
                return;
            }
            if(scan!=null){
                if(scan==link&&choosing())submit(name,derived,true,true);
                else usbState="Ağ seçimini tekrar aç.";
            }else if(!opening){
                begin(now,name,derived,true,true,automatic);
            }
        });
    }
    void endUSB(){
        pendingAttach=false;
        cancelUsbTest();testedLink=null;
        profileRevision++;cancelRecovery();
        if(opening){disconnect=true;usbState="Kapatılıyor…";Link l=link;if(l!=null)l.close();}
        else{usbState="Bağlantı kapalı";if(!terminated&&!working&&!uploading)refreshService();}
    }
    boolean online(){Link l=link;return l!=null&&l.ready&&!l.closed;}
    private volatile boolean disconnect;
    void stopAll(){queue.clear();stopping=true;stopUp=true;endUSB();}
    public void onTimeout(int id,int type){terminated=true;promoted=false;stopAll();stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();}
    public void onDestroy(){
        destroyed=true;unregisterReceiver(usbChanges);terminated=true;stopAll();for(ConnectivityManager.NetworkCallback c:callbacks)try{cm.unregisterNetworkCallback(c);}catch(Exception ignored){}
        if(lock!=null&&lock.isHeld())lock.release();super.onDestroy();
    }
    static final String[] SEND_MODES={"Telefon Wi-Fi","USB Wi-Fi","Ethernet"};
    volatile String usbName="", integrity="Sürücü paketi kontrol ediliyor…",upState="Henüz dosya gönderilmedi.",upMeasure="";
    volatile boolean verifying,verified,uploading,stopUp,busyCommand;
    volatile int upPercent=0;
    volatile long upBytes=0;
    String history="",downloadResult="";
    final ArrayList<Job> queue=new ArrayList<>();
    private static final class Job {
        final int mode;final String url;
        final WebFile web;
        final boolean autoSingle;
        Job(int mode,String url){this(mode,url,null,false);}
        Job(int mode,String url,WebFile web,boolean autoSingle){
            this.mode=mode;this.url=url;this.web=web;this.autoSingle=autoSingle;
        }
    }
    private static String stamp(){
        return new java.text.SimpleDateFormat("dd.MM  HH:mm",TR).format(new Date());
    }
    void clearHistory(){
        history="";getSharedPreferences("history10",MODE_PRIVATE).edit().clear().apply();
    }
    void record(String entry){
        history=stamp()+"   "+entry+(history.isEmpty()?"":"\n"+history);
        String[] lines=history.split("\n");
        if(lines.length>10) history=String.join("\n",Arrays.copyOf(lines,10));
        getSharedPreferences("history10",MODE_PRIVATE).edit().putString("entries",history).apply();
    }
    void verifyAssets(){
        if(verifying||opening)return;
        verifying=true;verified=false;integrity="Sürücü paketi kontrol ediliyor…";
        new Thread(()->{
            try{
                integrity=Inventory.verify(this);
                verified=Inventory.verified(integrity);
            }catch(Exception error){integrity="Bileşen doğrulaması başarısız. APK dosyasını kontrol et.";}
            finally{verifying=false;}
        },"Driver-validation").start();
    }
    String phoneSSID(){
        if(wifi==null||checkSelfPermission("android.permission.ACCESS_FINE_LOCATION")!=PackageManager.PERMISSION_GRANTED)return "";
        try{
            android.net.wifi.WifiInfo info=getSystemService(WifiManager.class).getConnectionInfo();
            if(info==null)return "";
            String s=info.getSSID();if(s==null||s.equals("<unknown ssid>"))return "";
            if(s.startsWith("\"")&&s.endsWith("\"")&&s.length()>=2)s=s.substring(1,s.length()-1);
            return s.replaceAll("[\\p{Cntrl}\\p{Cf}]","")+"  ·  "+info.getRssi()+" dBm";
        }catch(Exception denied){return "";}
    }
    boolean choosing(){Link l=link;return opening&&!busyCommand&&l!=null&&l.scanned&&!l.closed&&!l.ready;}
    void command(String ssid,String pass){submit(ssid,pass,false,false);}
    void join(UsbDevice device,String name,String pass,boolean remember){
        if(choosing())submit(name,pass,false,remember);
        else begin(device,name,pass,false,remember,false);
    }
    private void rememberAfterReady(Link l,String name,boolean remember,long revision){
        if(!remember||name==null)return;
        l.onReady=key->main.post(()->{
            if(destroyed||disconnect||link!=l||profileRevision!=revision)return;
            retry.arm(name);
            long ticket=retry.ticket();
            vault.save(name,key,ok->{
                // The vault queues reads behind the write. Cancel before a queued
                // retry can use a previous password if this write failed.
                if(!ok&&!destroyed&&retry.valid(ticket)&&profileRevision==revision){
                    cancelRecovery();
                    if(!opening){
                        usbState="Ağ kaydedilemedi. Parolayı tekrar gir.";
                        refreshService();
                    }
                }
            });
        });
    }
    private void submit(String name,String secret,boolean saved,boolean remember){
        if(!choosing()||unlocking)return;
        Link l=link;
        if(l==null)return;
        busyCommand=true;
        if(name!=null){
            usbName=name;
            l.onReady=null;
            rememberAfterReady(l,name,remember,++profileRevision);
        }
        new Thread(()->{
            try{
                if(name==null){
                    if(!l.scanAgain())usbState="Tarama için oturumu tekrar aç.";
                }else if(!(saved?l.loginSaved(name,secret):l.login(name,secret))){
                    usbState="Ağ seçimi süresi doldu. Tekrar tara.";
                }
            }catch(Exception error){if(!disconnect&&link==l)usbState=message(error);}
            finally{if(link==l)busyCommand=false;}
        },"USB-control").start();
    }
    String hardwareCheck(UsbDevice d)throws Exception{
        UsbDeviceConnection c=manager.openDevice(d);
        if(c==null)throw new IOException("USB aygıtı açılamadı.");
        try{
            UsbInterface i=d.getInterface(0);
            if(!c.claimInterface(i,false))throw new IOException("Arayüz kullanımda.");
            try{return Ralink.inspect(c);}finally{c.releaseInterface(i);}
        }finally{c.close();}
    }
    void inspect(UsbDevice d){
        if(opening||inspecting||unlocking||retry.waiting())return;
        inspecting=true;chip="Çip okunuyor…";
        new Thread(()->{
            try{chip=hardwareCheck(d);}catch(Exception ex){chip=message(ex);}
            finally{inspecting=false;}
        },"USB-diagnosis").start();
    }
    static String message(Exception e){return e.getMessage()==null?e.getClass().getSimpleName():e.getMessage();}
    void connect(UsbDevice d,String ssid,String pass){
        begin(d,ssid,pass,false,false,false);
    }
    private void begin(UsbDevice d,String ssid,String secret,boolean saved,boolean remember,boolean automatic){
        if(opening||inspecting||unlocking||destroyed)return;
        if(!verified){usbState=integrity;return;}
        pendingAttach=false;
        if(automatic)retry.starting();else cancelRecovery();
        long version=++profileRevision;
        activeDevice=d.getDeviceName();
        opening=true;disconnect=false;usbName=ssid==null?"":ssid;usbState="Oturum hazırlanıyor…";invalidate();
        try{promote();}catch(Exception e){
            opening=false;cancelRecovery();usbState="Arka plan hizmeti başlatılamadı.";refreshService();return;
        }
        final String[] login={secret};
        new Thread(()->{
            Link attempt=null;
            String message="Bağlantı kapalı";
            try{
                chip=hardwareCheck(d);
                if(disconnect)return;
                java.util.function.Consumer<String> note=s->usbState=s;
                attempt=saved?Link.saved(this,d,ssid,login[0],note):new Link(this,d,ssid,login[0],note);
                attempt.profile=usbProfile();
                attempt.cores=usbCores();
                attempt.fastRequested=directBridge();
                attempt.singleHt=singleHt();
                login[0]=null;
                rememberAfterReady(attempt,ssid,remember,version);
                link=attempt;
                if(disconnect)attempt.close();else attempt.run();
            }catch(Exception e){message="USB • "+message(e);}
            finally{
                login[0]=null;
                if(attempt!=null)attempt.close();
                final boolean bad=attempt!=null&&attempt.badKey;
                final String error=message;
                main.post(()->{
                    cancelUsbTest();testedLink=null;
                    link=null;activeDevice=null;usbName="";opening=false;busyCommand=false;invalidate();
                    if(destroyed)return;
                    int delay=retry.lost(bad||disconnect);
                    usbState=disconnect?"Bağlantı kapalı":bad?"Parola kabul edilmedi. Parolayı değiştir.":error;
                    refreshService();
                    if(delay>0)waitForUsb("USB kesildi. "+delay+" sn sonra tekrar denenecek.",delay*1000L);
                });
            }
        },"Guest-session").start();
    }
    private static Transfer.Route route(Network n){return n==null?null:u->(HttpURLConnection)n.openConnection(u);}
    volatile boolean testing;
    // Optional measurements from the user-initiated test. Never probe sites in the background.
    private long measuredAt;
    private double measuredPhone,measuredUsb;
    void seed(FlowRouter router){
        long now=SystemClock.elapsedRealtime();
        if(measuredAt>0&&now-measuredAt<15*60*1000L)
            router.setSpeeds(measuredPhone,measuredUsb);
        Link current=link;
        if(current!=null){
            double fresh=current.freshSpeed(now,measuredAt);
            if(fresh>0)router.seedUsb(fresh);
        }
    }
    // The USB comparison never uses a phone or default route, even if the
    // adapter disappears. Only a clean, conclusive internet measurement
    // may initialize the USB weight on a subsequent VPN start.
    Thread usbTest;
    String comparison="",usbDetails="";
    private Link testedLink;
    private int testedVersion;
    private boolean cancellingTest;
    boolean cancellingUsbTest(){return cancellingTest;}
    String comparisonResult(){
        return usbTest!=null||testedLink==link&&testedLink!=null&&testedLink.radioVersion==testedVersion
            ?comparison:"";
    }
    static final String[] PROFILES={"8.0 uyumlu","Toplu alım","ARM64","ARM64 + toplu alım"};
    int usbProfile(){
        int n=getSharedPreferences("routes",MODE_PRIVATE).getInt("usbProfile9",0);
        return n<0||n>=PROFILES.length?0:Build.VERSION.SDK_INT<30?n&1:n;
    }
    boolean directBridge(){
        return getSharedPreferences("routes",MODE_PRIVATE).getBoolean("directBridge",true);
    }
    int usbCores(){
        return getSharedPreferences("routes",MODE_PRIVATE).getInt("usbCores",1)==2?2:1;
    }
    boolean singleHt(){
        return getSharedPreferences("routes",MODE_PRIVATE).getBoolean("singleHt",false);
    }
    static String radioName(boolean limited){return limited?"Uyumluluk":"Standart";}
    // Local comparison only. Never use old results from a different
    // USB session for the adaptive download or VPN decisions.
    void recordTest(int profile,int cores,boolean limited,boolean direct,double single,double multi){
        if(profile<0||profile>=PROFILES.length)return;
        if((cores!=1&&cores!=2)||!(single>0&&multi>0)||!Double.isFinite(single)||!Double.isFinite(multi))return;
        String summary=String.format(Locale.forLanguageTag("tr"),"%s · %d çekirdek · %.2f  /  %.2f",radioName(limited),cores,single,multi);
        String name=PROFILES[profile]+(profile>=2?"":direct?" · Doğrudan":" · Klasik");
        String key="lastTest90_"+profile+(profile>=2?"":direct?"d":"c");
        getSharedPreferences("routes",MODE_PRIVATE).edit().putString(key,name+"\n"+summary).apply();
    }
    String coreHistory(){
        SharedPreferences p=getSharedPreferences("routes",MODE_PRIVATE);
        ArrayList<String> rows=new ArrayList<>();
        for(String mode:new String[]{"3","2","1d","1c","0d","0c"}){
            String s=p.getString("lastTest90_"+mode,"");
            if(!s.isEmpty())rows.add(s);
        }
        return String.join("\n\n",rows);
    }
    String comparisonDetails(){
        return usbTest==null&&!comparisonResult().isEmpty()?usbDetails:"";
    }
    void cancelUsbTest(){
        if(usbTest!=null){
            cancellingTest=true;
            comparison="Test durduruluyor…";
            usbTest.interrupt();
        }
    }
    static final String[] USB_MODES={"Otomatik","Tek bağlantı","Paralel"};
    int usbMode(){
        // An explicit "off" in 7.3 stays off. Allowing parallelism now
        // means auto unless the user chooses the manual parallel mode.
        SharedPreferences prefs=getSharedPreferences("routes",MODE_PRIVATE);
        int value=prefs.getInt("usbMode",prefs.getBoolean("parallelUsb",true)?0:1);
        return value>=0&&value<USB_MODES.length?value:0;
    }
    boolean parallelDownloads(Link current){
        int mode=usbMode();
        return current!=null&&current.ready&&(mode==2||mode==0&&current.streams()==4);
    }
    boolean localOnly;
    void compareUsb(){compareUsb(false);}
    void compareUsb(boolean local){
        final Link target=link;
        if(testing||target==null||!target.ready||target.closed)return;
        final int version=target.radioVersion;
        final boolean quiet=!AppVpn.active&&!working&&!uploading;
        testedLink=target;testedVersion=version;testing=true;cancellingTest=false;
        usbDetails="";
        localOnly=local;
        comparison=local?"Yerel köprü üç kez ölçülüyor…":"Tek bağlantı ve dört bağlantı ölçülüyor…";
        usbTest=new Thread(()->{
            String result,diagnosis="";
            int choice=0;
            double speed=0,single=0,multi=0;
            int observed=0;
            try{
                diagnosis="Etkin profil · "+PROFILES[target.activeProfile()]+"\n"+
                    (target.startupNote.isEmpty()?"":target.startupNote+"\n")+
                    "Köprü · "+target.bridgeName()+"\nUSB Wi-Fi modu · "+radioName(target.singleHt)+"\n";
                if(local){
                    result=target.bridgeSpeed(3,version);
                    diagnosis+=target.cores+" çekirdek · 3 yerel ölçümün ortanca değeri";
                }else{
                    Link.Stats before=target.snapshot(version);
                    final Link.Stats[] middle=new Link.Stats[1];
                    long[] start=target.usbCounters(),healthStart=target.usbHealth();
                    long started=SystemClock.elapsedRealtime();
                    UsbSpeed.Result trial=UsbSpeed.compare(url->{
                        if(!target.ready||target.radioVersion!=version)
                            throw new IOException("USB Wi-Fi kesildi.");
                        return target.open(url);
                    },()->{
                        if(!Thread.currentThread().isInterrupted()&&target.ready&&target.radioVersion==version)
                            middle[0]=target.snapshot(version);
                    });
                    result=trial.text;
                    choice=trial.choice;speed=trial.usbMBps;
                    single=trial.singleRate;multi=trial.multiRate;
                    if(!Thread.currentThread().isInterrupted()&&target.ready&&target.radioVersion==version){
                        long elapsed=SystemClock.elapsedRealtime()-started;
                        long[] end=target.usbCounters(),healthEnd=target.usbHealth();
                        Link.Stats after=target.snapshot(version);
                        if(before!=null&&after!=null&&before.count()==after.count())observed=after.count();
                        String radio=after==null?"":after.describe(before);
                        if(!radio.isEmpty())diagnosis+=radio+"\n";
                        diagnosis+=Link.Stats.wireDetails(start,end);
                        String health=UsbWire.healthReport(healthStart,healthEnd);
                        if(!health.isEmpty())diagnosis+="\n"+health;
                        if(after!=null){
                            String channel=after.channel(before,elapsed);
                            if(!channel.isEmpty())diagnosis+="\n"+channel;
                            String segments=Link.Stats.tcpSegments(before,middle[0],after);
                            if(!segments.isEmpty())diagnosis+="\n"+segments;
                            String more=after.technical(before);
                            if(!more.isEmpty())diagnosis+="\n\n"+more;
                        }
                        if(!Thread.currentThread().isInterrupted()&&target.ready&&target.radioVersion==version)
                            diagnosis+="\n\n"+target.bridgeSpeed();
                    }
                }
            }catch(RuntimeException failed){result="USB testi tamamlanamadı.";choice=0;}
            final String answer=result;
            final String counters=diagnosis;
            final int streams=choice;
            final double rate=speed,one=single,four=multi;
            final int cores=observed;
            main.post(()->{
                if(!local&&!cancellingTest&&target==link&&target.radioVersion==version&&target.ready){
                    target.learn(version,streams);
                    if(quiet&&!AppVpn.active&&!working&&!uploading){
                        if(streams!=0)target.rememberSpeed(version,SystemClock.elapsedRealtime(),rate);
                        recordTest(target.activeProfile(),cores,target.singleHt,target.fastActive,one,four);
                    }
                }
                testing=false;usbTest=null;
                usbDetails=cancellingTest?"":counters;
                comparison=cancellingTest?"Ölçüm durduruldu.":answer;
                cancellingTest=false;
            });
        },"USB-comparison");
        usbTest.start();
    }
    void test(boolean speed){probeAll(speed?1:0);}
    void probeAll(int testKind){
        if(testing)return;
        Transfer.Route[] routes={route(wifi),online()?link:null,route(lan)};
        String[] names={"Wi-Fi","USB Wi-Fi","Ethernet"};
        String[] results=new String[3];double[] speeds=new double[3];
        int gen=++generation;testing=true;details=testKind==2?"Yükleme hızı ölçülüyor…":testKind==1?"İndirme hızı ölçülüyor…":"Bağlantılar sınanıyor…";
        AtomicInteger left=new AtomicInteger(3);
        for(int j=0;j<3;j++){
            final int i=j;
            new Thread(()->{
                results[i]=names[i]+"  •  "+(routes[i]==null?"Bağlı değil":probe(routes[i],testKind,speeds,i));
                if(left.decrementAndGet()!=0)return;
                if(testKind==1&&routes[1] instanceof Link){
                    results[1]+="\n"+((Link)routes[1]).bridgeSpeed();
                }
                main.post(()->{
                    if(gen==generation&&testKind==1&&speeds[0]>0&&speeds[1]>0){
                        measuredPhone=speeds[0];measuredUsb=speeds[1];measuredAt=SystemClock.elapsedRealtime();
                        AppVpn.measured(this);
                    }
                    if(gen==generation)details=(testKind==2?"Yükleme\n":testKind==1?"İndirme\n":"")+String.join("\n",results);testing=false;
                });
            }).start();
        }
    }
    private static String probe(Transfer.Route r,int type,double[] speeds,int idx){
        boolean speed=type==1;
        HttpURLConnection c=null;
        try{
            long begin=System.nanoTime();
            if(type==2){
                c=r.open(new URL("https://speed.cloudflare.com/__up"));
                c.setInstanceFollowRedirects(false);c.setUseCaches(false);
                c.setConnectTimeout(15000);c.setReadTimeout(25000);
                c.setRequestMethod("POST");c.setDoOutput(true);
                c.setRequestProperty("Content-Type","application/octet-stream");
                c.setFixedLengthStreamingMode(1000000);
                final HttpURLConnection test=c;
                java.util.concurrent.CountDownLatch finished=new java.util.concurrent.CountDownLatch(1);
                new Thread(()->{
                    try{if(!finished.await(55,java.util.concurrent.TimeUnit.SECONDS))test.disconnect();}
                    catch(Exception ignored){}
                },"Probe-deadline").start();
                try{
                    byte[] data=new byte[25000];
                    try(OutputStream out=c.getOutputStream()){for(int j=0;j<40;j++)out.write(data);}
                    int code=c.getResponseCode();
                    return code>=200&&code<300?rate(1000000,System.nanoTime()-begin):"HTTP "+code;
                }finally{finished.countDown();}
            }
            c=r.open(new URL(speed?"https://speed.cloudflare.com/__down?bytes=2000000":"https://connectivitycheck.gstatic.com/generate_204"));
            c.setConnectTimeout(15000);c.setReadTimeout(24000);c.setInstanceFollowRedirects(false);c.setUseCaches(false);
            c.setRequestProperty("Accept-Encoding","identity");
            int code=c.getResponseCode();
            if(!speed&&code==204)return "İnternet var • "+(System.nanoTime()-begin)/1000000+" ms";
            if(!speed||code!=200)return "HTTP "+code;
            try(InputStream in=c.getInputStream()){
                byte[] buf=new byte[32768];int n=0,k;
                long firstByte=0;
                while(n<2000000&&(k=in.read(buf,0,Math.min(buf.length,2000000-n)))!=-1){
                    if(firstByte==0&&k>0)firstByte=System.nanoTime();
                    n+=k;
                }
                if(n!=2000000)return "Ölçüm eksik";
                long elapsed=System.nanoTime()-begin;
                speeds[idx]=n*1000.0/Math.max(1,elapsed);
                long wait=firstByte-begin;
                return rate(n,elapsed)+" ort.\nİlk veri "+(wait/1000000)+" ms  ·  Aktarım "+rate(n,elapsed-wait);
            }
        }catch(Exception e){return "Yanıt yok ("+e.getClass().getSimpleName()+")";}
        finally{if(c!=null)c.disconnect();}
    }
    private static final Locale TR=new Locale("tr","TR");
    static String bytes(long n){return String.format(TR,"%.2f MB",n/1e6);}
    static String rate(long n,long nanos){return String.format(TR,"%.2f MB/sn",n*1000.0/Math.max(1,nanos));}
    static boolean valid(String text){
        try{
            URL u=new URL(text.trim());
            return "https".equalsIgnoreCase(u.getProtocol())&&!u.getHost().isEmpty()&&u.getUserInfo()==null;
        }catch(Exception e){return false;}
    }
    String enqueue(int mode,String text){
        if(!valid(text))return "Doğrudan HTTPS bağlantısı gir.";
        if(!working){fetch(mode,text);return working?"İndirme başlatıldı.":transfer;}
        if(queue.size()>=10)return "Sırada en fazla 10 dosya bekleyebilir.";
        queue.add(new Job(mode,text.trim()));
        return "Sıraya eklendi • "+MODES[mode];
    }
    boolean canUse(int mode){
        switch(mode){
            case 0:return wifi!=null&&online();
            case 1:return online();
            case 2:return wifi!=null&&lan!=null;
            case 3:return wifi!=null;
            case 4:return lan!=null;
            default:return false;
        }
    }
    // No persisted link or cookie database for the queue. Resolve live networks
    // again when the job starts, using only the selected route(s).
    String enqueueWeb(int mode,WebFile file,boolean autoSingle){
        if(!canUse(mode))return "Seçilen bağlantı artık hazır değil. Hatları kontrol et.";
        if(queue.size()>=10)return "İndirme sırası dolu. Bir dosyanın tamamlanmasını bekle.";
        Job request=new Job(mode,file.url,file,autoSingle);
        if(working)queue.add(request);
        else {
            fetch(request);
            if(!working)return transfer;
        }
        return null;
    }
    void next(){
        while(!working&&!queue.isEmpty()){
            Job j=queue.remove(0);
            fetch(j);
            if(!working){downloadResult="İndirme atlandı";record("İndirme atlandı • "+MODES[j.mode]+" • Hat hazır değil");}
        }
        refreshService();
    }
    String pending(){
        StringBuilder b=new StringBuilder();
        for(int i=0;i<queue.size();i++){
            Job job=queue.get(i);
            String host;
            try{host=new URL(job.url).getHost();}catch(Exception e){host="Dosya";}
            if(job.web!=null)host=job.web.name;
            if(i>0)b.append('\n');
            b.append(i+1).append("   ").append(host).append("  ·  ").append(MODES[job.mode]);
        }
        return b.toString();
    }
    private static String describe(long done,long total,long start){return describe(done,total,start,0);}
    private static String describe(long done,long total,long start,long cached){
        long moved=Math.max(0,done-cached);
        long elapsed=System.nanoTime()-start;
        long sec=total>done&&moved>0?(long)((total-done)*(elapsed/1e9)/moved):0;
        String eta=sec>=1?"  ·  "+(sec>60?sec/60+" dk ":sec+" sn ")+"kaldı":"";
        return bytes(done)+(total>0?" / "+bytes(total):"")+"  ·  "+rate(moved,elapsed)+eta;
    }
    void send(int mode,android.net.Uri file,String name,long size,String destination,boolean multi){
        if(uploading)return;
        upPercent=0;upMeasure="";
        if(!valid(destination)){upState="HTTPS yükleme adresini kontrol et.";return;}
        Transfer.Route use=mode==0?route(wifi):mode==1?(online()?link:null):route(lan);
        if(use==null){upState="Seçilen yükleme hattı hazır değil.";return;}
        String label=SEND_MODES[mode];
        stopUp=false;uploading=true;upBytes=0;upPercent=-1;upState="Yükleme başlıyor…";
        try{promote();}catch(Exception error){uploading=false;upState="Gönderim hizmeti açılamadı.";refreshService();return;}
        new Thread(()->{
            String action;
            try{
                Upload.send(this,file,name,size,new URL(destination.trim()),multi,use,new Transfer.Listener(){
                    long start=System.nanoTime();
                    public boolean cancelled(){return stopUp;}
                    public void progress(long done,long total,long one,long two){
                        upBytes=done;upPercent=total<=0?-1:(int)(100.0*done/total);
                        upMeasure=label+"\n"+describe(done,total,start);
                        upState=upPercent<0?"Gönderiliyor…":"%"+upPercent+" gönderildi";
                    }
                },s->upState=s);
                upPercent=100;action="Yüklendi";
            }catch(Exception error){
                action=stopUp?"Gönderim iptal edildi":"Yükleme başarısız";
                upState=stopUp?"Gönderim durduruldu. Sunucu kısmi veri almış olabilir.":message(error);upPercent=0;
            }
            final String summary=action+" • "+label+" • "+bytes(upBytes);
            main.post(()->{uploading=false;record(summary);refreshService();});
        },"Upload").start();
    }
    void fetch(int mode,String text){fetch(new Job(mode,text));}
    private void fetch(Job j){
        int mode=j.mode;
        String text=j.url;
        if(working)return;
        measure="";percent=0;
        Transfer.Route a=route(wifi),b=online()?link:null,c=route(lan);
        Network def=cm.getActiveNetwork();
        Transfer.Route other=b!=null?b:def!=null&&def.equals(wifi)?c:def!=null&&def.equals(lan)?a:null;
        Transfer.Route[][] options={{a,b},{b},{a,c},{a},{c},{other}};
        Transfer.Route[] use=options[mode];
        for(Transfer.Route r:use)if(r==null){transfer="Seçilen hat hazır değil. Bağlantıları kontrol et.";return;}
        if(j.web!=null)for(int idx=0;idx<use.length;idx++)use[idx]=j.web.wrap(use[idx]);
        URL url;
        try{url=new URL(text.trim());}catch(Exception e){transfer="Geçerli bir HTTPS dosya adresi gir.";return;}
        downloadResult="";paused=false;failover="";stopping=false;working=true;transfer="Sunucuya bağlanılıyor…";percent=-1;measure="";first=second=reused=0;
        try{promote();}catch(Exception e){working=false;transfer="Arka plan hizmeti açılamadı.";refreshService();return;}
        boolean useParallel=use.length==1&&b!=null&&(mode==1||mode==5&&other==b)
            &&url.getQuery()==null&&(j.web==null||!j.web.canUseSession())
            &&parallelDownloads((Link)b);
        String label=mode==5?(other==b?"USB Wi-Fi":other==a?"Wi-Fi":"Ethernet"):MODES[mode];
        new Thread(()->{
            String action;
            try{
                final long downloadStart=System.nanoTime();
                Save.fetch(this,url,use,new Transfer.Listener(){
                    long start=System.nanoTime();
                    public boolean cancelled(){return stopping;}
                    private volatile boolean parallel;
                    public void resumed(long n){reused=n;failover="\nDevam edildi • "+bytes(n);}
                    public boolean parallelUsb(){return useParallel;}
                    public void parallelStarted(){parallel=true;}
                    public void parallelStopped(){parallel=false;}
                    private boolean downgraded;
                    public boolean allowFallback(){return j.autoSingle;}
                    public void fallback(){
                        downgraded=true;
                        failover="\nParçalı indirme yok • Telefon Wi-Fi";
                    }
                    public boolean paused(){return paused;}
                    public void switched(int lane){failover="\nHat değişti • "+(lane==0?"Wi-Fi":mode==0?"USB Wi-Fi":"Ethernet");}
                    public void progress(long done,long size,long one,long two){
                        first=one;second=two;percent=size<=0?-1:(int)(100.0*done/size);
                        measure=(j.web==null?"":j.web.name+"\n")+(downgraded?"Tek hat":label)+(parallel?"  ·  Paralel":"")+failover+"\n"+describe(done,size,start,reused)
                          +(!downgraded&&use.length==2?"\nWi-Fi "+bytes(one)+"  ·  "+(mode==0?"USB ":"LAN ")+bytes(two):"");
                        transfer=percent<0?"İndiriliyor…":"%"+percent+" indirildi";
                    }
                },s->transfer=s,j.web);
                measure+="\nKayıt dahil ortalama  "+rate(Math.max(0,first+second-reused),System.nanoTime()-downloadStart);
                percent=100;action="İndirildi";
            }catch(Exception e){
                transfer=stopping?"İndirme durduruldu.":message(e);percent=0;
                action=stopping?"İptal edildi":"İndirme başarısız";
            }
            final String summary=action+" • "+(use.length==2&&second==0&&first>0?"Wi-Fi":label)+" • "+bytes(first+second);
            final String outcome=action;
            main.post(()->{working=false;paused=false;downloadResult=outcome;record(summary);next();});
        },"Download").start();
    }
}
