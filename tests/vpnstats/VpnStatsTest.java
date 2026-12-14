package dev.ikihat.mobile;

import android.app.Application;
import android.content.*;
import android.content.pm.*;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.*;
import static org.junit.Assert.*;
import static org.robolectric.util.ReflectionHelpers.*;
import static org.robolectric.shadow.api.Shadow.extract;
import static dev.ikihat.mobile.FlowRouter.*;

/** Service lifecycle, counters and radio replacement. The Android TUN is a local
 * descriptor, and the USB radio is simulated by a loopback Link protocol peer. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=37)
public class VpnStatsTest {
    Application app;
    ShadowApplication shadow;
    ServiceController<AppVpn> vpnController;
    ServiceController<Engine> engineController;
    AppVpn vpn;
    Engine e;
    static void idle(){ShadowLooper.idleMainLooper(10,TimeUnit.MILLISECONDS);}
    static void rates(String p,String u,String t){
        assertEquals(p+" MB/sn",AppVpn.phoneRate);
        assertEquals(u+" MB/sn",AppVpn.usbRate);
        assertEquals(t+" MB/sn",AppVpn.totalRate);
    }
    @Before public void setUp(){
        app=RuntimeEnvironment.getApplication();
        PackageInfo p=new PackageInfo();
        p.packageName="com.example.dummy";
        p.applicationInfo=new ApplicationInfo();
        p.applicationInfo.packageName=p.packageName;
        p.applicationInfo.flags=ApplicationInfo.FLAG_INSTALLED|ApplicationInfo.FLAG_HAS_CODE;
        p.applicationInfo.uid=android.os.Process.myUid()+1000;
        ShadowPackageManager manager=extract(app.getPackageManager());manager.installPackage(p);
        RouteRules.save(app,Collections.singletonMap(p.packageName,BOTH));
        engineController=Robolectric.buildService(Engine.class).create();e=engineController.get();
        shadow=extract(app);
        shadow.setComponentNameAndServiceForBindService(new ComponentName(e,Engine.class),e.onBind(null));
        vpnController=Robolectric.buildService(AppVpn.class).create();vpn=vpnController.get();
    }
    @After public void tearDown(){
        AppVpn.end(app);vpnController.destroy();engineController.destroy();
    }
    Intent start(){
        while(shadow.getNextStartedService()!=null){}
        AppVpn.begin(app);Intent command=shadow.getNextStartedService();
        assertNotNull(command);assertTrue(AppVpn.active);return command;
    }
    void boot(Intent command,int id){
        vpn.onStartCommand(command,0,id);idle();
        assertTrue(AppVpn.status,AppVpn.active);
        assertSame(e,getField(vpn,"engine"));
    }
    @Test public void staleCommandsAndCallbacks(){
        Intent canceled=start();
        AppVpn.end(app);
        assertFalse(AppVpn.active);
        Intent real=start();
        vpn.onStartCommand(canceled,0,1);
        assertNull(getField(vpn,"router"));
        boot(real,2);
        FlowRouter first=getField(vpn,"router");
        ServiceConnection stale=getField(vpn,"connection");
        vpn.onRevoke(); // posted; belongs to the session being stopped
        AppVpn.end(app);assertFalse(AppVpn.active);
        Intent replacement=start();
        vpn.onStartCommand(replacement,0,3);
        stale.onServiceDisconnected(new ComponentName(e,Engine.class));
        vpn.onStartCommand(new Intent(real).setAction("end"),0,4);
        idle();
        assertTrue(AppVpn.status,AppVpn.active);
        assertNotSame(first,getField(vpn,"router"));
        assertSame(e,getField(vpn,"engine"));
        AppVpn.end(app);assertFalse(AppVpn.active);
        vpn.onStartCommand(real,0,5);
        assertFalse(AppVpn.active);
        rates("0,00","0,00","0,00");
    }
    void update(long now){callInstanceMethod(vpn,"update",ClassParameter.from(long.class,now));}
    void maintain(long now){callInstanceMethod(vpn,"maintain",ClassParameter.from(int.class,USB),ClassParameter.from(long.class,now));}
    int mask(){return callInstanceMethod(vpn,"available");}
    Socket acceptVpn(Link link,BufferedReader ctl)throws Exception {
        assertEquals("V",ctl.readLine());
        ServerSocket bridge=getField(link,"bridge");
        String token=getField(link,"token");
        Socket s=new Socket("127.0.0.1",bridge.getLocalPort());
        s.getOutputStream().write((token+" DATA\nOK\n").getBytes("US-ASCII"));
        for(int i=0;i<60&&mask()!=BOTH;i++){Thread.sleep(5);idle();}
        assertEquals(BOTH,mask());return s;
    }
    @Test public void countersAndTransientRadio()throws Exception{
        boot(start(),1);
        e.wifi=ShadowNetwork.newInstance(42);
        FlowRouter r=getField(vpn,"router");
        PacketPipe phone=new PacketPipe(PHONE,e.wifi,new ByteArrayInputStream(new byte[0]),
                new ByteArrayOutputStream(),()->{},vpn);
        setField(vpn,"phone",phone);
        ParcelFileDescriptor[] ends=ParcelFileDescriptor.createPipe();
        setField(vpn,"tun",ends[1]);
        try(ServerSocket listen=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"));
            Socket ctl=new Socket("127.0.0.1",listen.getLocalPort());Socket appSide=listen.accept();
            Link l=new Link(e,null,"IEEE","password",s->{})){
            e.link=l;
            setField(l,"control",appSide);
            callInstanceMethod(l,"firstReady");
            ctl.setSoTimeout(4000);
            BufferedReader commands=new BufferedReader(new InputStreamReader(ctl.getInputStream(),"US-ASCII"));
            long time=SystemClock.elapsedRealtime();
            maintain(time);
            try(Socket first=acceptVpn(l,commands)){
                PacketPipe old=getField(vpn,"usb");
                setField(vpn,"lastStats",time);
                r.received(PHONE,3000000,time+500);r.received(USB,1500000,time+500);
                update(time+1000); rates("3,00","1,50","4,50");
                // Both transitions occur before a single UI maintenance tick.
                callInstanceMethod(l,"radio",ClassParameter.from(boolean.class,false));
                callInstanceMethod(l,"radio",ClassParameter.from(boolean.class,true));
                assertEquals(PHONE,mask());
                maintain(time+1001);
                rates("3,00","0,00","3,00");
                try(Socket next=acceptVpn(l,commands)){
                    assertNotSame(old,getField(vpn,"usb"));
                    assertSame(phone,getField(vpn,"phone"));
                    vpn.lost(old);idle();assertEquals(BOTH,mask());
                    r.received(USB,500000,time+1500);update(time+2000);
                    rates("0,00","0,50","0,50");
                    update(time+3000);rates("0,00","0,00","0,00");
                    r.received(PHONE,1100000,time+3500);update(time+4000);
                    rates("1,10","0,00","1,10");
                    AppVpn.end(app);
                    update(time+5000);
                    rates("0,00","0,00","0,00");
                    assertEquals("",AppVpn.counters);
                }
            }
        }finally{e.link=null;e.wifi=null;ends[0].close();}
    }
}
