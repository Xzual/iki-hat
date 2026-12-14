package dev.ikihat.mobile;

import android.app.*;
import android.content.*;
import android.net.*;
import android.os.*;
import android.system.*;
import java.io.*;
import java.net.*;
import java.util.*;
import static dev.ikihat.mobile.FlowRouter.*;

/** Per-app IPv4 VPN. Each route terminates locally in its own transport stack.
 * The phone stack binds by network handle. USB egress stays inside the guest.
 * Only explicitly opted-in UIDs are in the TUN, never our own app's sockets. */
public final class AppVpn extends VpnService implements PacketPipe.Sink {
    static volatile boolean active;
    static volatile int lanes;
    static volatile String status="Yönlendirme kapalı", counters="";
    private static final String ZERO="0,00 MB/sn", TOKEN="vpnRequest";
    static volatile String phoneRate=ZERO, usbRate=ZERO, totalRate=ZERO;
    private static volatile float phoneSpeed,usbSpeed;
    static float phoneMBps(){return phoneSpeed;}
    static float usbMBps(){return usbSpeed;}
    // Start/stop decisions and publications are serialized on the main thread.
    // A queued start may arrive after a user has already cancelled or restarted.
    private static AppVpn current;
    private static long sequence,requested;
    private volatile long session;
    private volatile int usbVersion;
    private long samplePhone,sampleUsb,sampleNanos=1;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Object writeLock=new Object();
    private volatile boolean closed;
    private volatile PacketPipe phone,usb;
    private volatile ParcelFileDescriptor tun;
    private Engine engine;
    private ConnectivityManager cm;
    private Map<String,Integer> rules;
    private FlowRouter router;
    private volatile UsageMeter meter;
    private long lastFlush;
    static void flushUsage(){
        AppVpn s=current;
        if(s!=null)s.drainUsage(false);
    }
    private void drainUsage(boolean stop){
        UsageMeter m=meter;
        if(m==null)return;
        if(stop)meter=null;
        lastFlush=SystemClock.elapsedRealtime();
        Usage.save(this,m.drain(lastFlush,stop));
    }
    private int needed,opening;
    private boolean bound;
    private long lastStats,oldPhone,oldUsb,missingOwners,warningUntil;
    private final long[] retry=new long[3];
    private String summary;
    private static final String RUN="dev.ikihat.mobile.RUN_ROUTES";

    private static void reset(){
        active=false;requested=0;lanes=0;counters="";
        phoneRate=usbRate=totalRate=ZERO;phoneSpeed=usbSpeed=0;
    }
    static void begin(Context c){
        if(active)return;
        requested=++sequence;active=true;status="Yerel VPN başlatılıyor…";
        try{c.startForegroundService(new Intent(c,AppVpn.class).setAction(RUN).putExtra(TOKEN,requested));QuickWidget.refresh(c);}
        catch(RuntimeException failure){reset();status="Yerel VPN başlatılamadı.";throw failure;}
    }
    static void end(Context c){
        if(current!=null)current.finish("Yönlendirme kapalı");
        else{
            // A foreground start still awaiting delivery must be acknowledged by
            // the service before stopping. Invalidate its token immediately.
            boolean pending=requested!=0;
            reset();status="Yönlendirme kapalı";QuickWidget.refresh(c);
            if(!pending)c.stopService(new Intent(c,AppVpn.class));
        }
    }
    static void measured(Engine e){
        AppVpn s=current;
        if(s!=null&&s.engine==e&&s.router!=null)e.seed(s.router);
    }
    private ServiceConnection connection;
    private ServiceConnection binding(){return new ServiceConnection(){
        public void onServiceConnected(ComponentName name,IBinder b){
            if(closed||connection!=this)return;
            engine=((Engine.Local)b).get();
            engine.seed(router);
            main.removeCallbacks(tick);tick.run();
        }
        public void onServiceDisconnected(ComponentName name){if(connection==this)finish("Bağlantı hizmeti durdu.");}
    };}
    private Notification notice(String detail){
        PendingIntent stop=PendingIntent.getService(this,(int)session,new Intent(this,AppVpn.class).setAction("end").putExtra(TOKEN,session),PendingIntent.FLAG_IMMUTABLE);
        PendingIntent open=PendingIntent.getActivity(this,67,new Intent(this,Main.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this,"work").setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("İki Hat • Yerel VPN").setContentText(detail).setContentIntent(open)
            .setOnlyAlertOnce(true).setOngoing(true)
            .addAction(new Notification.Action.Builder(null,"VPN’i kapat",stop).build()).build();
    }
    private void foreground(){
        NotificationManager nm=getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("work","Bağlantı ve indirme",NotificationManager.IMPORTANCE_LOW));
        startForeground(66,notice(status));
    }
    @Override public int onStartCommand(Intent intent,int flags,int id){
        final long token=intent==null?0:intent.getLongExtra(TOKEN,0);
        if(token==0||token!=requested){
            if(requested==0){
                // Honour Android's foreground-service contract even on a tap
                // cancelled before delivery. Never bind or establish a VPN here.
                if(intent!=null&&RUN.equals(intent.getAction()))try{
                    foreground();stopForeground(STOP_FOREGROUND_REMOVE);
                }catch(RuntimeException ignored){}
                stopSelfResult(id);
            }
            return START_NOT_STICKY;
        }
        if(!RUN.equals(intent.getAction())){end(this);return START_NOT_STICKY;}
        if(current!=null)return START_NOT_STICKY;
        // Android can deliver a new command to the same Service before onDestroy.
        session=token;closed=false;current=this;engine=null;
        announced="";opening=0;Arrays.fill(retry,0);
        lastStats=oldPhone=oldUsb=missingOwners=warningUntil=samplePhone=sampleUsb=0;sampleNanos=1;
        try{
            foreground();
            cm=getSystemService(ConnectivityManager.class);
            rules=RouteRules.read(this);
            needed=RouteRules.needed(rules);
            summary=RouteRules.summary(rules);
            router=RouteRules.all(rules)?new FlowRouter(needed):new FlowRouter(RouteRules.byUid(this,rules),this::owner);
            connection=binding();
            bound=bindService(new Intent(this,Engine.class),connection,BIND_AUTO_CREATE);
            if(!bound)throw new IOException();
            main.postDelayed(()->{if(token==session&&tun==null&&!closed)finish("VPN zaman aşımına uğradı. Hatları kontrol et.");},28000);
        }catch(Exception ex){finish("Yerel VPN başlatılamadı. İzni ve uygulama seçimini kontrol et.");}
        return START_NOT_STICKY;
    }
    private static InetAddress ip(int v)throws UnknownHostException{
        return InetAddress.getByAddress(new byte[]{(byte)(v>>>24),(byte)(v>>>16),(byte)(v>>>8),(byte)v});
    }
    private int owner(int proto,int src,int sp,int dst,int dp){
        try{
            return cm.getConnectionOwnerUid(proto,new InetSocketAddress(ip(src),sp),new InetSocketAddress(ip(dst),dp));
        }catch(Exception unavailable){return -1;}
    }
    private Object source(int lane){
        Engine e=engine;
        if(e==null)return null;
        if(lane==PHONE)return e.wifi;
        Link link=e.link;
        return link!=null&&link.ready&&!link.closed?link:null;
    }
    private boolean usable(PacketPipe p){
        return p!=null && Objects.equals(source(p.lane),p.network)
            && (p.lane!=USB || ((Link)p.network).radioVersion==usbVersion);
    }
    private PacketPipe pipe(int lane){return lane==PHONE?phone:usb;}
    private void assign(int lane,PacketPipe p){
        if(lane==PHONE){phone=p;oldPhone=router.receivedBytes(PHONE);samplePhone=0;}
        else{usb=p;oldUsb=router.receivedBytes(USB);sampleUsb=0;}
        publishRates();
    }
    private static void dispose(Closeable c){if(c!=null)try{c.close();}catch(Exception ignored){}}
    private static void shutdown(ParcelFileDescriptor p){
        try{Os.shutdown(p.getFileDescriptor(),OsConstants.SHUT_RDWR);}catch(Exception ignored){}
        dispose(p);
    }
    private static String dnsFor(LinkProperties props)throws IOException{
        if(props!=null)for(InetAddress address:props.getDnsServers())
            if(address instanceof Inet4Address&&!address.isAnyLocalAddress()&&!address.isLoopbackAddress())
                return address.getHostAddress();
        throw new IOException("Telefon Wi-Fi ağı IPv4 DNS sunucusu vermedi.");
    }
    private PacketPipe openPhone(Network net)throws Exception{
        NetworkCapabilities caps=cm.getNetworkCapabilities(net);
        if(caps==null||!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)||
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN))throw new IOException();
        String dns=dnsFor(cm.getLinkProperties(net));
        long handle=net.getNetworkHandle();
        if(handle==0)throw new IOException();
        ParcelFileDescriptor[] pair=ParcelFileDescriptor.createSocketPair();
        ParcelFileDescriptor local=pair[0],peer=pair[1];
        ParcelFileDescriptor dup=null;
        boolean ok=false;
        try{
            new Thread(()->{
                try{PhoneStack.run(peer.detachFd(),handle,dns);}
                catch(RuntimeException|LinkageError ignored){}
                finally{dispose(peer);}
            },"WiFi-stack").start();
            // Timeout prevents an incompatible native library from wedging startup.
            FileDescriptor fd=local.getFileDescriptor();
            StructPollfd check=new StructPollfd();check.fd=fd;check.events=(short)OsConstants.POLLIN;
            if(Os.poll(new StructPollfd[]{check},8000)<=0)throw new IOException();
            InputStream in=new ParcelFileDescriptor.AutoCloseInputStream(local);
            if(in.read()!='O'||in.read()!='K'||in.read()!=10)throw new IOException();
            dup=ParcelFileDescriptor.dup(fd);
            OutputStream out=new ParcelFileDescriptor.AutoCloseOutputStream(dup);
            PacketPipe p=new PacketPipe(PHONE,net,in,out,()->{shutdown(local);dispose(out);dispose(in);},this);
            ok=true;return p;
        }finally{
            if(!ok){shutdown(local);dispose(dup);}
        }
    }
    private PacketPipe openUsb(Link link)throws Exception{
        Socket s=link.vpnSocket();
        try{
            s.setTcpNoDelay(true);
            return new PacketPipe(USB,link,s.getInputStream(),s.getOutputStream(),()->link.closeVpn(s),this);
        }catch(Exception ex){link.closeVpn(s);throw ex;}
    }
    private void connect(int lane,Object network){
        opening|=lane;
        long token=session;
        int version=lane==USB?((Link)network).radioVersion:0;
        new Thread(()->{
            PacketPipe result=null;
            try{
                result=lane==PHONE?openPhone((Network)network):openUsb((Link)network);
            }catch(Exception|LinkageError ignored){}
            PacketPipe p=result;
            main.post(()->{
                if(closed||token!=session){dispose(p);return;}
                opening&=~lane;
                if(!Objects.equals(source(lane),network)||
                        (lane==USB && version!=((Link)network).radioVersion)){
                    dispose(p);retry[lane]=0;return;
                }
                if(p==null){
                    retry[lane]=SystemClock.elapsedRealtime()+(tun==null?1500:3000);
                    if(tun==null)status=lane==PHONE?"Telefon Wi-Fi bekleniyor. IPv4 ve DNS ayarlarını kontrol et.":
                        "USB yönlendirmesi yeniden deneniyor…";
                    return;
                }
                if(lane==USB)usbVersion=version;
                retry[lane]=0;
                assign(lane,p);p.start();
                if(tun==null&&available()==needed)establishVpn();
                else if(tun!=null){
                    if(lane==PHONE)underlying();
                    update(SystemClock.elapsedRealtime());
                }
            });
        },"Open-lane-"+lane).start();
    }
    private void underlying(){
        try{setUnderlyingNetworks(phone==null?null:new Network[]{(Network)phone.network});}
        catch(RuntimeException ignored){}
    }
    private int available(){return (usable(phone)?PHONE:0)|(usable(usb)?USB:0);}
    private void maintain(int lane,long now){
        if((needed&lane)==0)return;
        Object network=source(lane);
        PacketPipe p=pipe(lane);
        if(p!=null&&!usable(p)){
            assign(lane,null);p.close();retry[lane]=0;
            if(lane==PHONE&&tun!=null)underlying();
        }
        if(network!=null&&pipe(lane)==null&&(opening&lane)==0&&now>=retry[lane])connect(lane,network);
    }
    private void establishVpn(){
        try{
            if(closed||tun!=null||needed==0)return;
            Builder b=new Builder().setSession("İki Hat • Uygulama yönlendirme").setBlocking(true)
                .setMtu(PacketPipe.MTU).addAddress("192.0.2.2",32).addRoute("0.0.0.0",0)
                .addDnsServer("192.0.2.53").setMetered(false);
            if(phone!=null)b.setUnderlyingNetworks(new Network[]{(Network)phone.network});
            if(RouteRules.all(rules))b.addDisallowedApplication(getPackageName());
            else for(String pkg:rules.keySet())b.addAllowedApplication(pkg);
            tun=b.establish();
            if(tun==null)throw new IOException();
            lastStats=SystemClock.elapsedRealtime();
            final long token=session;
            ParcelFileDescriptor endpoint=tun;
            FlowRouter target=router;
            UsageMeter stats=getSharedPreferences("routes",MODE_PRIVATE).getBoolean("meter10",true)
                ?new UsageMeter(RouteRules.all(rules)?this::owner:null):null;
            meter=stats;lastFlush=lastStats;
            new Thread(()->dispatch(token,endpoint,target,stats),"VPN-route").start();
            update(lastStats);
        }catch(Exception failure){finish("VPN kurulamadı. Sistem iznini ve seçili uygulamaları kontrol et.");}
    }
    private void dispatch(long token,ParcelFileDescriptor endpoint,FlowRouter target,UsageMeter stats){
        try{
            FileDescriptor fd=endpoint.getFileDescriptor();
            byte[] buf=new byte[PacketPipe.MTU];
            StructPollfd check=new StructPollfd();check.fd=fd;check.events=(short)OsConstants.POLLIN;
            StructPollfd[] fds={check};
            while(!closed&&session==token){
                if(Os.poll(fds,700)==0)continue;
                if(closed||session!=token)break;
                int n=Os.read(fd,buf,0,buf.length);
                if(n<=0)break;
                PacketPipe p=phone,u=usb;
                if(session!=token)break;
                if(!usable(p))p=null;
                if(!usable(u))u=null;
                long now=SystemClock.elapsedRealtime();
                int lane=target.route(buf,0,n,now,(p==null?0:PHONE)|(u==null?0:USB));
                PacketPipe out=lane==PHONE?p:lane==USB?u:null;
                if(out!=null&&out.send(buf,n)&&stats!=null)stats.sent(buf,n,lane,target.routedUid(),now);
            }
        }catch(Exception ignored){}
        finally{if(!closed)main.post(()->{if(session==token)finish("VPN bağlantısı kesildi. Android varsayılan bağlantıya dönebilir.");});}
    }
    @Override public void receive(PacketPipe src,byte[] b,int n)throws IOException{
        synchronized(writeLock){
            ParcelFileDescriptor endpoint=tun;
            FlowRouter target=router;
            UsageMeter stats=meter;
            if(closed||endpoint==null||pipe(src.lane)!=src||!usable(src))return;
            try{
                int size=Os.write(endpoint.getFileDescriptor(),b,0,n);
                if(size!=n)throw new IOException();
            }catch(ErrnoException failed){throw new IOException(failed);}
            long now=SystemClock.elapsedRealtime();
            target.received(src.lane,n,now);
            if(stats!=null)stats.received(b,0,n,src.lane,now);
        }
    }
    @Override public void lost(PacketPipe p){
        main.post(()->{
            if(closed||pipe(p.lane)!=p)return;
            long now=SystemClock.elapsedRealtime();
            retry[p.lane]=usable(p)?now+1200:0;
            assign(p.lane,null);
            if(p.lane==PHONE&&tun!=null)underlying();
            if(tun!=null)update(now);
        });
    }
    private final Runnable tick=new Runnable(){
        public void run(){
            if(closed)return;
            long now=SystemClock.elapsedRealtime();
            maintain(PHONE,now);maintain(USB,now);
            if(tun!=null)update(now);
            else if(available()==needed)establishVpn();
            if(!closed)main.postDelayed(this,1000);
        }
    };
    private String announced="";
    private void publishRates(){
        phoneSpeed=(float)(samplePhone*1000.0/sampleNanos);
        usbSpeed=(float)(sampleUsb*1000.0/sampleNanos);
        phoneRate=Engine.rate(samplePhone,sampleNanos);
        usbRate=Engine.rate(sampleUsb,sampleNanos);
        totalRate=Engine.rate(samplePhone+sampleUsb,sampleNanos);
    }
    private String line(int lane,String rate){
        String name=lane==PHONE?"Telefon":"USB";
        String speed=usable(pipe(lane))?rate:"Bekliyor";
        return name+"    ↓ "+speed+"    ·    "+router.connections(lane)+" bağlantı";
    }
    private void update(long now){
        if(closed||current!=this)return;
        int mask=available();
        lanes=mask;
        String state=mask==needed?"VPN açık":mask==0?"VPN açık • Hat bekleniyor":
            "VPN açık • "+((mask&PHONE)==0?"Telefon Wi-Fi":"USB Wi-Fi")+" bekleniyor";
        status=state+"\n"+summary;
        if(mask!=needed&&!RouteRules.all(rules))status+="\nTek hat kuralları kendi hattını bekler.";
        long unknown=router.unresolvedOwners();
        if(unknown>missingOwners){warningUntil=now+15000;missingOwners=unknown;}
        if(now<warningUntil)status+="\nAndroid bazı bağlantıların uygulamasını bildirmedi. Sorun yaşarsan yalnızca bir uygulama seç.";
        if(!announced.equals(state)){
            announced=state;QuickWidget.refresh(this);
            try{getSystemService(NotificationManager.class).notify(66,notice(state+" • "+(RouteRules.all(rules)?"Tüm uygulamalar":rules.size()+" uygulama")));}
            catch(Exception ignored){}
        }
        if(meter!=null&&now-lastFlush>=15000)drainUsage(false);
        if(now-lastStats>=800){
            long p=router.receivedBytes(PHONE),u=router.receivedBytes(USB);
            sampleNanos=(now-lastStats)*1000000L;
            samplePhone=(mask&PHONE)==0?0:Math.max(0,p-oldPhone);
            sampleUsb=(mask&USB)==0?0:Math.max(0,u-oldUsb);
            oldPhone=p;oldUsb=u;lastStats=now;
            publishRates();
        }
        String a=(needed&PHONE)==0?"":line(PHONE,phoneRate);
        String b=(needed&USB)==0?"":line(USB,usbRate);
        String sample=a+(a.isEmpty()||b.isEmpty()?"":"\n")+b;
        long busy=(phone==null?0:phone.congested.get())+(usb==null?0:usb.congested.get());
        counters=busy==0?sample:sample+"\nKuyrukta düşen paket   "+busy;
    }
    private void finish(String why){
        if(closed)return;
        if(current==this)status=why;
        closeAll();stopSelf();
    }
    private void closeAll(){
        if(closed)return;
        closed=true;main.removeCallbacks(tick);drainUsage(true);
        if(current==this){current=null;reset();QuickWidget.refresh(this);}
        PacketPipe p=phone,u=usb;phone=usb=null;
        dispose(p);dispose(u);
        ParcelFileDescriptor old=tun;tun=null;dispose(old);
        if(bound){unbindService(connection);bound=false;}
        connection=null;engine=null;
        stopForeground(STOP_FOREGROUND_REMOVE);
    }
    @Override public void onRevoke(){
        long token=session;
        main.post(()->{if(session==token)finish("VPN izni kaldırıldı. Android varsayılan bağlantıya dönebilir.");});
    }
    @Override public void onDestroy(){
        if(!closed&&current==this)status="Yönlendirme kapalı";
        closeAll();super.onDestroy();
    }
}
