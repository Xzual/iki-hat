package dev.ikihat.mobile;
import android.app.Activity;
import android.hardware.usb.*;
import static org.robolectric.util.ReflectionHelpers.*;
import static org.robolectric.shadow.api.Shadow.*;
import static org.junit.Assert.*;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import org.junit.runner.RunWith;
import org.junit.Test;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;
import android.os.Looper;

@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner.class)
@Config(sdk=37,qualifiers="w360dp-h780dp-xhdpi")
public class SmokeTest {
    
    static UsbDevice fakeUSB(int vendor,int product) throws Exception {
        UsbDevice dev=newInstanceOf(UsbDevice.class);
        setField(dev,"mName","/dev/bus/usb/001/"+product);
        setField(dev,"mVendorId",vendor);
        setField(dev,"mProductId",product);
        UsbInterface iface=newInstanceOf(UsbInterface.class);
        UsbEndpoint rx=newInstanceOf(UsbEndpoint.class),tx=newInstanceOf(UsbEndpoint.class);
        setField(rx,"mAddress",0x81);
        setField(tx,"mAddress",2);
        for(UsbEndpoint ep:new UsbEndpoint[]{rx,tx}){
            setField(ep,"mAttributes",2);
            setField(ep,"mMaxPacketSize",512);
        }
        setField(iface,"mEndpoints",new UsbEndpoint[]{rx,tx});
        setField(dev,"mConfigurations",new UsbConfiguration[]{newInstanceOf(UsbConfiguration.class)});
        setField(dev,"mInterfaces",new UsbInterface[]{iface});
        return dev;
    }
    static android.widget.EditText visibleInput(View v) {
        if(v.getVisibility()!=View.VISIBLE) return null;
        if(v instanceof android.widget.EditText) return (android.widget.EditText)v;
        if(v instanceof ViewGroup){
            ViewGroup group=(ViewGroup)v;
            for(int n=0;n<group.getChildCount();n++){
                android.widget.EditText field=visibleInput(group.getChildAt(n));
                if(field!=null) return field;
            }
        }
        return null;
    }
    static void dump(View v){
        if (v instanceof TextView) System.out.println(v.getClass().getSimpleName()+" ["+v.getWidth()+","+v.getHeight()+"] "+((TextView)v).getText());
        if(v instanceof ViewGroup)for (int i=0;i<((ViewGroup)v).getChildCount();i++)dump(((ViewGroup)v).getChildAt(i));
    }
    static void settle(){
        org.robolectric.shadows.ShadowLooper.idleMainLooper(350,java.util.concurrent.TimeUnit.MILLISECONDS);
    }
    static void assertPage(Main main,int page) {
        settle();
        View[] pages=getField(main,"scroll");
        assertEquals("Active page",page,((Integer)getField(main,"tab")).intValue());
        for(int j=0;j<pages.length;j++){
            assertEquals("Visibility of page "+j+" on "+page,j==page,pages[j].isShown());
        }
        boolean secure=(main.getWindow().getAttributes().flags&android.view.WindowManager.LayoutParams.FLAG_SECURE)!=0;
        assertEquals("USB Wi-Fi credentials and saved networks remain private",page==1,secure);
    }
    static void go(Main main,int page) {
        callInstanceMethod(main,"select",ClassParameter.from(int.class,page));
        assertPage(main,page);
    }
    static View action(View node,String label){
        if(!node.isShown())return null;
        if(node instanceof TextView&&node.isClickable()&&label.contentEquals(((TextView)node).getText()))return node;
        if(node instanceof ViewGroup){
            ViewGroup parent=(ViewGroup)node;
            for(int j=0;j<parent.getChildCount();j++){
                View hit=action(parent.getChildAt(j),label);
                if(hit!=null)return hit;
            }
        }
        return null;
    }
    static void tap(Main main,String label,int page){
        View item=action(main.getWindow().getDecorView(),label);
        assertNotNull(label,item);assertTrue(item.isEnabled());assertTrue(item.performClick());
        assertPage(main,page);
    }
    static String visibleText(View node){
        if(node==null||!node.isShown())return "";
        if(node instanceof TextView)return ((TextView)node).getText().toString()+"\n";
        if(!(node instanceof ViewGroup))return "";
        ViewGroup parent=(ViewGroup)node;
        StringBuilder b=new StringBuilder();
        for(int i=0;i<parent.getChildCount();i++)b.append(visibleText(parent.getChildAt(i)));
        return b.toString();
    }
    static void activePreview(Main main,Engine engine,View root,java.util.Map<String,Integer> rules)throws Exception{
        // A simulated session, without a system VPN, data transfer or real speed claim.
        String before=AppVpn.status,stats=AppVpn.counters;
        String phone=AppVpn.phoneRate,usb=AppVpn.usbRate,total=AppVpn.totalRate;
        assertFalse(AppVpn.active);
        assertTrue(engine.online());assertNotNull(engine.wifi);
        try{
            AppVpn.active=true;AppVpn.lanes=3;
            AppVpn.status="VPN açık\n"+RouteRules.summary(rules);
            AppVpn.phoneRate="2,85 MB/sn";
            AppVpn.usbRate="1,31 MB/sn";
            AppVpn.totalRate="4,16 MB/sn";
            AppVpn.counters="Telefon    ↓ 2,85 MB/sn    ·    6 bağlantı\nUSB    ↓ 1,31 MB/sn    ·    3 bağlantı";
            go(main,0);
            String shown=visibleText(root);
            for(String rate:new String[]{"2,85","1,31","4,16"})assertTrue(shown,shown.contains(rate));
            // Feed a deterministic simulated 32-sample trace, ending at the fixture rates.
            Glass.Chart chart=getField(main,"chart");
            chart.sample(false,0,0);
            long now=android.os.SystemClock.elapsedRealtime();
            for(int i=0;i<32;i++){
                float a=i==31?2.85f:(float)(2.25+.43*Math.sin(i*.65)+.4*Math.sin(i*.27));
                float b=i==31?1.31f:(float)(1.12+.28*Math.cos(i*.51)-.17*Math.cos(i*.3));
                chart.sampleAt(true,a,b,now+1000L*i);
            }
            assertEquals(32,(int)getField(chart,"length"));
            screen(root,"active");
            go(main,5);
            assertTrue(((View)getField(main,"vpnAction")).isShown());
            screen(root,"running");
        }finally{
            AppVpn.active=false;AppVpn.lanes=0;AppVpn.status=before;AppVpn.counters=stats;
            AppVpn.phoneRate=phone;AppVpn.usbRate=usb;AppVpn.totalRate=total;
            callInstanceMethod(main,"render");
        }
    }
    @Test public void themeFollowsSystem() throws Exception {
        android.content.Context ctx=org.robolectric.RuntimeEnvironment.getApplication();
        android.content.SharedPreferences pref=ctx.getSharedPreferences("routes",0);
        pref.edit().remove("theme10").commit();
        org.robolectric.android.controller.ServiceController<Engine> service=Robolectric.buildService(Engine.class).create();
        Engine engine=service.get();
        org.robolectric.shadows.ShadowApplication app=extract(ctx);
        app.setComponentNameAndServiceForBindService(new android.content.ComponentName(ctx,Engine.class),engine.onBind(null));
        try(ActivityController<Main> ctrl=Robolectric.buildActivity(Main.class).setup()){
            Main m=ctrl.get();
            boolean night=(m.getResources().getConfiguration().uiMode&48)==32;
            assertEquals(night,(boolean)getField(m,"dark"));
            android.widget.EditText field=getField(m,"url");
            field.setText("https://example.invalid/");
            assertTrue((boolean)callInstanceMethod(m,"editingForm"));
            field.setText("");
            go(m,6);
            assertTrue(visibleText(m.getWindow().getDecorView()).contains("Sistemi izle"));
            android.widget.CheckBox saver=(android.widget.CheckBox)action(m.getWindow().getDecorView(),"Pil tasarrufu");
            assertTrue(saver.isEnabled());saver.performClick();settle();assertTrue(saver.isChecked());
            assertTrue(pref.getBoolean("eco10",false));
            tap(m,"Gelişmiş ayarlar  ▾",6);
            assertNotNull(action(m.getWindow().getDecorView(),"İnterneti test et"));
        }finally{service.destroy();}
    }
    @Test public void browserPolicy() throws Exception {
        String attachment="attachment; filename=\"../../sample.zip\"";
        String src="https://example.invalid/file?token=private-7#fragment";
        WebFile same=new WebFile(src,"TestBrowser/1.0",attachment,"application/zip",1048576L,"https://example.invalid/start");
        assertEquals("sample.zip",same.name);
        assertEquals("example.invalid",same.host);
        assertFalse(same.url.contains("#fragment"));
        assertTrue(same.canUseSession());
        assertFalse(same.withoutSession().canUseSession());
        for(String page:new String[]{"https://other.invalid/","https://example.invalid:8443/","http://example.invalid/"}){
            assertFalse(new WebFile(src,null,attachment,"application/zip",1048576L,page).canUseSession());
        }
        assertThrows(java.io.IOException.class,()->same.withName("../sample.zip"));
        assertThrows(java.io.IOException.class,()->same.withName("sample.apk"));
        for(String bad:new String[]{"file:///sample.zip","content://example.invalid/7","http://example.invalid/","https://user:pass@example.invalid/"}){
            assertThrows(java.io.IOException.class,()->new WebFile(bad,null,attachment,"application/zip",1,null));
        }
    }
    static boolean titleIn(View node){
        if(node instanceof TextView){
            String title=((TextView)node).getText().toString();
            if(title.equals("Dosya indir") || title.equals("İndirme algılandı"))return true;
        }
        if(node instanceof ViewGroup){
            ViewGroup group=(ViewGroup)node;
            for(int n=0;n<group.getChildCount();n++)if(titleIn(group.getChildAt(n)))return true;
        }
        return false;
    }
    static void captureOverlay(View root,View prompt,String name) throws Exception{
        if(prompt.getWidth()<1||prompt.getHeight()<1)return;
        android.graphics.Bitmap bmp=android.graphics.Bitmap.createBitmap(root.getWidth(),root.getHeight(),android.graphics.Bitmap.Config.ARGB_8888);
        try{
            android.graphics.Canvas canvas=new android.graphics.Canvas(bmp);
            root.draw(canvas);
            canvas.drawColor(0x66000000);
            canvas.translate((root.getWidth()-prompt.getWidth())/2f,(root.getHeight()-prompt.getHeight())/2f);
            prompt.draw(canvas);
            try(java.io.FileOutputStream out=new java.io.FileOutputStream(name+".png")){
                bmp.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out);
            }
        }finally{bmp.recycle();}
    }
    static void browser(Main m,Engine e,View root) throws Exception {
        android.webkit.WebView web=getField(m,"web");
        android.widget.EditText address=getField(m,"address");
        assertNotNull("A WebView should exist when opening Tarayıcı",web);
        assertNotNull("Address input",address);
        assertTrue("Address input must be visible",address.isShown());
        android.webkit.WebSettings settings=web.getSettings();
        assertFalse("No file: access",settings.getAllowFileAccess());
        assertFalse("No content: access",settings.getAllowContentAccess());
        assertFalse("No automatic new windows",settings.getJavaScriptCanOpenWindowsAutomatically());
        assertEquals(android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW,settings.getMixedContentMode());
        org.robolectric.shadows.ShadowWebView shadow=extract(web);
        assertNotNull("Navigation guard",shadow.getWebViewClient());
        android.webkit.DownloadListener listener=shadow.getDownloadListener();
        assertNotNull("No WebView download handler",listener);
        for(int i=0;i<Engine.MODES.length;i++)assertFalse("Offline route "+i,e.canUse(i));
        // Inject the callback locally. No page, network, credential or disk transfer is needed.
        // A callback from a hidden page must be ignored.
        listener.onDownloadStart("https://example.invalid/demo.zip", "TestBrowser", null, null, 12);
        assertNull(getField(m,"capture"));
        address.setText("file:///private.txt");
        callInstanceMethod(m,"navigate");
        assertFalse(web.isShown());
        address.setText("example.invalid/private-address");
        callInstanceMethod(m,"navigate");
        assertTrue(web.isShown());
        assertEquals("https://example.invalid/private-address",shadow.getLastLoadedUrl());
        shadow.getWebViewClient().onPageCommitVisible(web,"https://example.invalid/private-address");
        String current=e.transfer;
        assertFalse(e.working);
        assertTrue(e.queue.isEmpty());
        listener.onDownloadStart("https://example.invalid/download/test.zip?token=private-test-4",
            "TestBrowser/1.0", "attachment; filename=\"test.zip\"", "application/zip", 1048576L);
        org.robolectric.shadows.ShadowLooper.idleMainLooper(450,java.util.concurrent.TimeUnit.MILLISECONDS);
        android.app.AlertDialog prompt=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull("Web download needs confirmation",prompt);
        assertTrue("Capture dialog must be visible",prompt.isShowing());
        View panel=prompt.getWindow().getDecorView();
        if(!titleIn(panel)){
            org.robolectric.shadows.ShadowAlertDialog wrapper=extract(prompt);
            String title=String.valueOf(wrapper.getTitle());
            assertTrue("Download prompt title: "+title,title.equals("Dosya indir")||title.equals("İndirme algılandı"));
        }
        assertFalse(e.working);
        assertTrue(e.queue.isEmpty());
        assertEquals("A capture must not initiate a transfer",current,e.transfer);
        captureOverlay(root,panel,"capture");
        prompt.dismiss();
        org.robolectric.shadows.ShadowLooper.idleMainLooper(200,java.util.concurrent.TimeUnit.MILLISECONDS);
        assertFalse(prompt.isShowing());
        assertFalse(e.working);
        assertTrue(e.queue.isEmpty());
        assertEquals(current,e.transfer);
        System.out.println("WebView privacy, offline routes, download capture and dismiss OK");
        // Keep the worker artificially occupied to test the queue only. No network I/O.
        try(Link session=new Link(e,fakeUSB(0xb05,0x17e8),null,null,msg->{})){
            e.wifi=org.robolectric.shadows.ShadowNetwork.newInstance(19);
            e.link=session;
            session.ready=true;
            assertTrue(e.canUse(0));assertTrue(e.canUse(1));assertTrue(e.canUse(3));
            assertFalse(e.canUse(2));assertFalse(e.canUse(4));
            setField(m,"lastFile",null);
            callInstanceMethod(m,"showHome");
            callInstanceMethod(m,"updateBrowser");
            org.robolectric.shadows.ShadowLooper.idleMainLooper(140,java.util.concurrent.TimeUnit.MILLISECONDS);
            screen(root,"ready");
            address.setText("https://example.invalid/");
            callInstanceMethod(m,"navigate");
            shadow.getWebViewClient().onPageCommitVisible(web,"https://example.invalid/");
            listener.onDownloadStart("https://example.invalid/downloads/example.zip",
                "TestBrowser/1.0",null,"application/zip",134217728L);
            org.robolectric.shadows.ShadowLooper.idleMainLooper(350,java.util.concurrent.TimeUnit.MILLISECONDS);
            android.app.AlertDialog download=getField(m,"capture");
            assertTrue(download.isShowing());
            assertEquals("İndir",download.getButton(android.content.DialogInterface.BUTTON_POSITIVE).getText().toString());
            assertFalse(e.working);
            captureOverlay(root,download.getWindow().getDecorView(),"start");
            download.dismiss();
            org.robolectric.shadows.ShadowLooper.idleMainLooper(300,java.util.concurrent.TimeUnit.MILLISECONDS);
            e.working=true;
            listener.onDownloadStart("https://example.invalid/files/music.zip?token=private-test-5",
                "TestBrowser/1.0","attachment; filename=\"music.zip\"","application/zip",67108864L);
            org.robolectric.shadows.ShadowLooper.idleMainLooper(500,java.util.concurrent.TimeUnit.MILLISECONDS);
            android.app.AlertDialog chooser=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            assertNotSame(prompt,chooser);
            assertTrue(chooser.isShowing());
            assertTrue(e.queue.isEmpty());
            android.widget.RadioButton both=chooser.findViewById(100);
            assertNotNull("Dual Wi-Fi option",both);
            assertTrue(both.isEnabled());
            both.performClick();
            org.robolectric.shadows.ShadowLooper.idleMainLooper(200,java.util.concurrent.TimeUnit.MILLISECONDS);
            assertTrue("Dual Wi-Fi must be selected",both.isChecked());
            captureOverlay(root,chooser.getWindow().getDecorView(),"connected");
            android.widget.Button add=chooser.getButton(android.content.DialogInterface.BUTTON_POSITIVE);
            assertNotNull(add);
            assertTrue(add.isEnabled());
            assertEquals("Sıraya ekle",add.getText().toString());
            android.widget.EditText filename=visibleInput(chooser.getWindow().getDecorView());
            assertNotNull(filename);
            filename.setText("music.apk");
            add.performClick();
            assertTrue(chooser.isShowing());
            assertTrue(e.queue.isEmpty());
            filename.setText("music.zip");
            add.performClick();
            org.robolectric.shadows.ShadowLooper.idleMainLooper(300,java.util.concurrent.TimeUnit.MILLISECONDS);
            assertFalse(chooser.isShowing());
            assertEquals(1,e.queue.size());
            Object job=((java.util.List<?>)e.queue).get(0);
            assertEquals(0,((Integer)getField(job,"mode")).intValue());
            WebFile chosen=getField(job,"web");
            assertEquals("music.zip",chosen.name);
            assertFalse(chosen.canUseSession());
            assertTrue((Boolean)getField(job,"autoSingle"));
            assertTrue(e.pending().contains("music.zip"));
            assertTrue(e.pending().contains(Engine.MODES[0]));
            assertFalse(e.pending().contains("private-test-5"));
            assertEquals(current,e.transfer);
            for(int mode:new int[]{1,3}){
                listener.onDownloadStart("https://example.invalid/docs/rapor.pdf",
                    "TestBrowser",null,"application/pdf",2000);
                android.app.AlertDialog single=getField(m,"capture");
                assertTrue(single.isShowing());
                android.widget.RadioButton opt=single.findViewById(100+mode);
                opt.performClick();
                assertTrue(opt.isChecked());
                visibleInput(single.getWindow().getDecorView()).setText("Yaz tatili");
                if(mode==1){
                    session.ready=false;
                    single.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick();
                    assertTrue(single.isShowing());
                    assertEquals(1,e.queue.size());
                    session.ready=true;
                }
                single.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick();
                org.robolectric.shadows.ShadowLooper.idleMainLooper(250,java.util.concurrent.TimeUnit.MILLISECONDS);
                assertFalse(single.isShowing());
                Object one=((java.util.List<?>)e.queue).get(e.queue.size()-1);
                assertEquals(mode,((Integer)getField(one,"mode")).intValue());
                assertEquals("Yaz tatili.pdf",((WebFile)getField(one,"web")).name);
                assertFalse((Boolean)getField(one,"autoSingle"));
            }
            assertEquals(3,e.queue.size());
            System.out.println("Simulated single and dual routing, disconnect, queue and rename OK");
        }finally{
            e.link=null;e.wifi=null;e.working=false;e.queue.clear();
        }
    }
    @Test public void browserSave() throws Exception{
        android.app.Application app=org.robolectric.RuntimeEnvironment.getApplication();
        org.robolectric.shadows.ShadowEnvironment.setExternalStorageState("mounted");
        org.robolectric.shadows.ShadowStatFs.registerStats(app.getCacheDir(),10000,9000,8000);
        org.robolectric.shadows.ShadowStatFs.registerStats(app.getExternalCacheDir(),10000,9000,8000);
        org.robolectric.shadows.ShadowContentResolver db=extract(app.getContentResolver());
        android.net.Uri base=android.provider.MediaStore.Downloads.getContentUri(android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY);
        db.setNextDatabaseIdForInserts(42);
        java.io.ByteArrayOutputStream bytes=new java.io.ByteArrayOutputStream();
        for(int key=42;key<=43;key++)db.registerOutputStream(android.content.ContentUris.withAppendedId(base,key),bytes);
        byte[] payload=new byte[65591];
        new java.util.Random(15).nextBytes(payload);
        WebFile input=new WebFile("https://example.invalid/dl?secret=never-save",null,
            "attachment; filename=album.zip","application/zip",payload.length,null).withoutSession().withName("Müzik");
        Transfer.Route mock=url->new java.net.HttpURLConnection(url){
            public void disconnect(){}
            public void connect(){}
            public boolean usingProxy(){return false;}
            public int getResponseCode(){return 200;}
            public String getHeaderField(String key){return "Content-Type".equals(key)?"application/zip":null;}
            public long getContentLengthLong(){return payload.length;}
            public java.io.InputStream getInputStream(){return new java.io.ByteArrayInputStream(payload);}
        };
        final boolean[] fallback={false};
        final String[] result={""};
        Transfer.Listener listener=new Transfer.Listener(){
            public void progress(long done,long size,long one,long two){}
            public boolean cancelled(){return false;}
            public boolean allowFallback(){return true;}
            public void fallback(){fallback[0]=true;}
        };
        Save.fetch(app,new java.net.URL(input.url),new Transfer.Route[]{input.wrap(mock),input.wrap(mock)},
            listener,s->result[0]=s,input);
        assertTrue(fallback[0]);
        // API 37 has its own Robolectric media provider. Read that provider's
        // published URI when it chose a row ID of its own.
        if(bytes.size()==0){
            android.net.Uri actual=db.getUpdateStatements().get(0).getUri();
            try(java.io.InputStream savedFile=app.getContentResolver().openInputStream(actual)){
                assertNotNull(savedFile);
                savedFile.transferTo(bytes);
            }
        }
        assertArrayEquals(payload,bytes.toByteArray());
        android.content.ContentValues saved=db.getInsertStatements().get(0).getContentValues();
        assertEquals("Müzik.zip",saved.getAsString(android.provider.MediaStore.MediaColumns.DISPLAY_NAME));
        assertEquals("Download/İki Hat/",saved.getAsString(android.provider.MediaStore.MediaColumns.RELATIVE_PATH));
        assertEquals("1",saved.getAsString(android.provider.MediaStore.MediaColumns.IS_PENDING));
        assertEquals(1,db.getUpdateStatements().size());
        assertFalse(result[0].contains("secret"));
        assertTrue(result[0].contains("Müzik.zip"));
        String expected=String.format("%064x",new java.math.BigInteger(1,java.security.MessageDigest.getInstance("SHA-256").digest(payload)));
        assertTrue(result[0].endsWith(expected));
        System.out.println("MediaStore output, name, browser fallback and SHA-256 OK");
    }
    static void fakeApp(android.content.Context ctx,String pkg,int uid){
        android.content.pm.PackageInfo p=new android.content.pm.PackageInfo();
        p.packageName=pkg;
        p.applicationInfo=new android.content.pm.ApplicationInfo();
        p.applicationInfo.packageName=pkg;
        if(pkg.equals("test.phone"))p.applicationInfo.nonLocalizedLabel="Chrome";
        if(pkg.equals("test.usb"))p.applicationInfo.nonLocalizedLabel="Drive";
        if(pkg.equals("test.usb.second"))p.applicationInfo.nonLocalizedLabel="Telegram";
        if(pkg.equals("test.dual"))p.applicationInfo.nonLocalizedLabel="1DM";
        p.applicationInfo.flags=android.content.pm.ApplicationInfo.FLAG_INSTALLED|android.content.pm.ApplicationInfo.FLAG_HAS_CODE;
        p.applicationInfo.uid=uid;
        org.robolectric.shadows.ShadowPackageManager pm=extract(ctx.getPackageManager());pm.installPackage(p);
    }
    @Test public void appPolicy() throws Exception{
        android.app.Application ctx=org.robolectric.RuntimeEnvironment.getApplication();
        final int base=android.os.Process.myUid()+1000;
        String one="test.phone",two="test.usb",both="test.dual";
        fakeApp(ctx,one,base);fakeApp(ctx,two,base+1);fakeApp(ctx,both,base+2);
        java.util.Map<String,Integer> rules=new java.util.HashMap<>();
        rules.put(one,1);rules.put(two,2);rules.put(both,3);
        RouteRules.save(ctx,rules);assertEquals(rules,RouteRules.read(ctx));
        assertEquals(3,RouteRules.needed(rules));
        assertEquals("Telefon 1   ·   USB 1   ·   Çift hat 1",RouteRules.summary(rules));
        java.util.Map<Integer,Integer> byUid=RouteRules.byUid(ctx,rules);
        assertEquals(3,byUid.size());assertEquals((Integer)3,byUid.get(base+2));
        rules.put("test.removed",1);
        rules.put("test.invalid",7);
        RouteRules.save(ctx,rules);assertEquals(3,RouteRules.read(ctx).size());
        rules=RouteRules.read(ctx);
        fakeApp(ctx,"test.shared",base);
        final java.util.Map<String,Integer> duplicate=new java.util.HashMap<>(rules);
        duplicate.put("test.shared",2);
        assertThrows(IllegalArgumentException.class,()->RouteRules.byUid(ctx,duplicate));
        fakeApp(ctx,"test.usb.second",base+3);
        rules.put("test.usb.second",2);
        RouteRules.save(ctx,rules);
        ctx.getSharedPreferences("routes",0).edit().putInt("theme10",android.os.Build.VERSION.SDK_INT==37?2:1).commit();
        org.robolectric.android.controller.ServiceController<Engine> svc=Robolectric.buildService(Engine.class).create();
        Engine e=svc.get();
        org.robolectric.shadows.ShadowApplication app=extract(ctx);
        app.setComponentNameAndServiceForBindService(new android.content.ComponentName(e,Engine.class),e.onBind(null));
        try(ActivityController<Main> c=Robolectric.buildActivity(Main.class).setup()){
            org.robolectric.shadows.ShadowLooper.idleMainLooper(320,java.util.concurrent.TimeUnit.MILLISECONDS);
            Main m=c.get();
            go(m,5);
            android.widget.Button quick=getField(m,"vpnAction");
            assertTrue(quick.isShown());
            assertTrue(quick.performClick());
            android.app.AlertDialog prompt=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            assertEquals("Kaydet",prompt.getButton(-1).getText().toString());
            prompt.getButton(-1).performClick();
            org.robolectric.shadows.ShadowLooper.idleMainLooper(300,java.util.concurrent.TimeUnit.MILLISECONDS);
            assertFalse(AppVpn.active);
            assertEquals(rules,RouteRules.read(m));
            try(Link session=new Link(e,fakeUSB(0xb05,0x17e8),null,null,z->{})){
                e.wifi=org.robolectric.shadows.ShadowNetwork.newInstance(88);
                e.link=session;e.usbName="Türk Telekom";session.ready=true;
                callInstanceMethod(m,"render");
                org.robolectric.shadows.ShadowLooper.idleMainLooper(380,java.util.concurrent.TimeUnit.MILLISECONDS);
                View root=m.getWindow().getDecorView();
                screen(root,"routing");
                assertTrue(quick.performClick());
                prompt=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
                assertEquals("Etkinleştir",prompt.getButton(-1).getText().toString());
                org.robolectric.shadows.ShadowLooper.idleMainLooper(300,java.util.concurrent.TimeUnit.MILLISECONDS);
                captureOverlay(root,prompt.getWindow().getDecorView(),"consent");
                prompt.getButton(-2).performClick();
                org.robolectric.shadows.ShadowLooper.idleMainLooper(300,java.util.concurrent.TimeUnit.MILLISECONDS);
                assertFalse(AppVpn.active);
                activePreview(m,e,root,rules);
                e.wifi=null;e.link=null;e.usbName="";
            }
            // Exercise the actual service startup and cancellation, with both lanes absent.
            while(app.getNextStartedService()!=null){} // drain Activity’s initial Engine binding
            AppVpn.begin(m);
            assertTrue(AppVpn.active);
            android.content.Intent stale=app.getNextStartedService();
            assertNotNull(stale);
            AppVpn.end(m);
            assertFalse(AppVpn.active);
            AppVpn.begin(m);
            android.content.Intent start=app.getNextStartedService();
            assertNotNull(start);
            assertEquals(AppVpn.class.getName(),start.getComponent().getClassName());
            org.robolectric.android.controller.ServiceController<AppVpn> ctl=Robolectric.buildService(AppVpn.class).create();
            try{
                AppVpn vpn=ctl.get();
                vpn.onStartCommand(stale,0,0);
                assertNull("Cancelled startup must not bind",getField(vpn,"router"));
                vpn.onStartCommand(start,0,1);
                org.robolectric.shadows.ShadowLooper.idleMainLooper(700,java.util.concurrent.TimeUnit.MILLISECONDS);
                assertTrue(AppVpn.status,AppVpn.active);
                assertNotNull(getField(vpn,"engine"));
                assertEquals(3,((Integer)getField(vpn,"needed")).intValue());
                assertNull(getField(vpn,"tun"));
                FlowRouter router=getField(vpn,"router");
                assertNotNull(router);
                vpn.onStartCommand(new android.content.Intent(stale).setAction("end"),0,2);
                assertTrue("A stale stop must not affect a newer session",AppVpn.active);
                AppVpn.end(m);
                assertFalse(AppVpn.active);
                assertEquals("Yönlendirme kapalı",AppVpn.status);
                assertEquals("0,00 MB/sn",AppVpn.totalRate);
                assertEquals(AppVpn.totalRate,AppVpn.phoneRate);assertEquals(AppVpn.totalRate,AppVpn.usbRate);
            }finally{ctl.destroy();}
            callInstanceMethod(m,"copyReport");
            String report=m.getSystemService(android.content.ClipboardManager.class).getPrimaryClip().getItemAt(0).getText().toString();
            for(String pkg:rules.keySet())assertFalse(report.contains(pkg));
            RouteRules.save(ctx,java.util.Collections.emptyMap());
            assertTrue(RouteRules.read(ctx).isEmpty());
        }finally{svc.destroy();}
        System.out.println("Per-app policies, UID conflict, offline save, confirmation, service cancel and privacy OK");
    }
    @Test public void homeStartConsent()throws Exception{
        android.app.Application ctx=org.robolectric.RuntimeEnvironment.getApplication();
        int base=android.os.Process.myUid()+1111;
        fakeApp(ctx,"test.phone",base);
        fakeApp(ctx,"test.usb",base+1);
        java.util.Map<String,Integer> rules=new java.util.TreeMap<>();
        rules.put("test.phone",1);rules.put("test.usb",2);
        // Simulate an upgrade with saved v6 rules, but no v7 user confirmation.
        RouteRules.save(ctx,rules);
        android.content.SharedPreferences prefs=ctx.getSharedPreferences("routes",0);
        prefs.edit().remove("approvedRules").commit();
        org.robolectric.android.controller.ServiceController<Engine> svc=Robolectric.buildService(Engine.class).create();
        Engine e=svc.get();
        org.robolectric.shadows.ShadowApplication app=extract(ctx);
        app.setComponentNameAndServiceForBindService(new android.content.ComponentName(e,Engine.class),e.onBind(null));
        UsbDevice device=fakeUSB(0xb05,0x17e8);
        org.robolectric.shadows.ShadowUsbManager manager=extract(e.manager);
        manager.addOrUpdateUsbDevice(device,false);
        try(Link link=new Link(e,device,null,null,x->{});
            ActivityController<Main> c=Robolectric.buildActivity(Main.class).setup()){
            Main m=c.get();
            for(int i=0;i<150&&(e.verifying||!e.vault.loaded);i++){
                Thread.sleep(20);settle();
            }
            e.wifi=org.robolectric.shadows.ShadowNetwork.newInstance(74);
            e.link=link;link.ready=true;e.usbName="Sample";
            go(m,0);
            while(app.getNextStartedService()!=null){}
            org.robolectric.shadows.ShadowVpnService.setPrepareResult(null);
            tap(m,"Başlat",0);
            android.app.AlertDialog initial=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(initial);assertTrue(initial.isShowing());
            assertFalse(AppVpn.active);assertFalse(prefs.contains("approvedRules"));
            assertNull(app.getNextStartedService());
            assertEquals("Etkinleştir",initial.getButton(-1).getText().toString());
            assertTrue(initial.getButton(-1).performClick());settle();
            assertFalse(initial.isShowing());
            assertTrue(AppVpn.active);
            assertEquals(rules.toString(),prefs.getString("approvedRules",null));
            assertEquals(AppVpn.class.getName(),app.getNextStartedService().getComponent().getClassName());
            // Keep mocked lanes ready, stop only the local VPN request.
            AppVpn.end(m);callInstanceMethod(m,"render");settle();
            assertFalse(AppVpn.active);
            tap(m,"Başlat",0);
            assertTrue("One tap after approval should start the VPN",AppVpn.active);
            assertSame(initial,org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog());
            assertFalse(initial.isShowing());
            assertEquals(AppVpn.class.getName(),app.getNextStartedService().getComponent().getClassName());
            AppVpn.end(m);
            rules.put("test.usb",3);
            RouteRules.save(ctx,rules);
            callInstanceMethod(m,"render");settle();
            tap(m,"Başlat",0);
            android.app.AlertDialog changed=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            assertNotSame(initial,changed);assertTrue(changed.isShowing());
            assertFalse(AppVpn.active);
            assertTrue(changed.getButton(-3).performClick());settle();
            assertFalse(AppVpn.active);assertNull(app.getNextStartedService());
            assertNotEquals(rules.toString(),prefs.getString("approvedRules",null));
            tap(m,"Tüm uygulamalar",0);
            assertEquals(RouteRules.global(3),RouteRules.read(ctx));
            assertEquals(rules,RouteRules.selected(ctx));
            android.widget.CheckBox scope=getField(m,"allApps");assertTrue(scope.isChecked());scope.jumpDrawablesToCurrentState();settle();
            screen(m.getWindow().getDecorView(),"allApps");
            tap(m,"Telefon",0);settle();
            assertEquals(RouteRules.global(1),RouteRules.read(ctx));
            tap(m,"Başlat",0);
            android.app.AlertDialog all=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(all.isShowing());assertFalse(AppVpn.active);
            assertTrue(all.getButton(-1).performClick());settle();
            assertTrue(AppVpn.active);
            assertEquals(RouteRules.global(1),RouteRules.read(ctx));
            assertFalse(((View)getField(m,"allApps")).isEnabled());
            tap(m,"USB",0);
            android.app.AlertDialog switchLane=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(switchLane.isShowing());
            switchLane.getButton(-2).performClick();settle();
            assertEquals(RouteRules.global(1),RouteRules.read(ctx));
            assertTrue(AppVpn.active);
            android.content.Intent run=app.getNextStartedService();
            e.wifi=null;
            org.robolectric.android.controller.ServiceController<AppVpn> service=Robolectric.buildService(AppVpn.class).create();
            try{
                service.get().onStartCommand(run,0,1);
                assertEquals((Integer)1,(Integer)getField(service.get(),"needed"));
                assertNotNull(getField(service.get(),"router"));
                AppVpn.end(m);
            }finally{service.destroy();}
            callInstanceMethod(m,"render");settle();
            tap(m,"Tüm uygulamalar",0);
            assertEquals(rules,RouteRules.read(ctx));
            System.out.println("All apps scope, consent, service and restoring individual rules OK");
            // During a scan the action should return to selection without tearing down USB.
            e.opening=true;link.ready=false;link.scanned=true;
            setField(m,"starting",true);
            callInstanceMethod(m,"render");settle();
            tap(m,"Ağ seç",1);
            assertTrue(e.choosing());assertFalse(link.closed);
            System.out.println("Legacy VPN review, one-tap restart, changed-rule confirmation and return to USB selection OK");
        }finally{
            AppVpn.end(ctx);
            e.opening=false;e.link=null;e.wifi=null;
            manager.removeUsbDevice(device);
            RouteRules.save(ctx,java.util.Collections.emptyMap());
            prefs.edit().remove("approvedRules").commit();
            svc.destroy();
        }
    }
    @Test public void stopWhileWaitingForUsb(){
        org.robolectric.android.controller.ServiceController<Engine> svc=Robolectric.buildService(Engine.class).create();
        try{
            Engine e=svc.get();
            e.retry.arm("Sample");
            long oldTicket=e.retry.ticket();
            assertEquals(5,e.retry.lost(false));
            assertTrue(e.waitingUsb());
            e.endUSB();
            assertFalse(e.waitingUsb());
            assertNull(e.retry.target());
            assertFalse(e.retry.valid(oldTicket));
            org.robolectric.shadows.ShadowLooper.idleMainLooper(6,java.util.concurrent.TimeUnit.SECONDS);
            assertFalse(e.waitingUsb());assertFalse(e.opening);assertFalse(e.unlocking);
            System.out.println("USB retry cleared by Stop, no stale connection attempt");
        }finally{svc.destroy();}
    }
    @Test public void boot() throws Exception{
        // Supply the native binary directory when using the ARM64 fixture.
        // This verifies file checks, not execution of the native binary.
        String nativeDir=System.getenv("IKIHAT_NATIVE_TEST_DIR");
        if(nativeDir!=null){
            org.robolectric.shadows.ShadowBuild.setSupportedAbis(new String[]{"arm64-v8a"});
            org.robolectric.RuntimeEnvironment.getApplication().getApplicationInfo().nativeLibraryDir=nativeDir;
        }
        org.robolectric.android.controller.ServiceController<Engine> svc=Robolectric.buildService(Engine.class).create();
        Engine e=svc.get();
        if(nativeDir!=null){
            for(int i=0;i<150&&e.verifying;i++) Thread.sleep(50);
            assertTrue(e.integrity,e.verified);
        }
        org.robolectric.shadows.ShadowApplication app=org.robolectric.shadow.api.Shadow.extract(org.robolectric.RuntimeEnvironment.getApplication());
        app.setComponentNameAndServiceForBindService(new android.content.ComponentName(e,Engine.class),e.onBind(null));
        e.getSharedPreferences("routes",0).edit().putInt("theme10",android.os.Build.VERSION.SDK_INT==37?2:1).commit();
        try(ActivityController<Main> c=Robolectric.buildActivity(Main.class).setup()){
            org.robolectric.shadows.ShadowLooper.idleMainLooper(500,java.util.concurrent.TimeUnit.MILLISECONDS);
            org.robolectric.shadows.ShadowLooper.idleMainLooper();
            View root=c.get().getWindow().getDecorView();
            dump(root);
            screen(root,"page");
            android.widget.Button[] buttons=org.robolectric.util.ReflectionHelpers.getField(c.get(),"tabs");
            assertEquals(3,buttons.length);
            String[] expected={"Ana ekran","Uygulamalar","Dosyalar"};
            int[] destination={0,5,8};
            for(int n=0;n<expected.length;n++)assertEquals(expected[n],buttons[n].getText().toString());
            assertPage(c.get(),0);
            for(int n:new int[]{1,2,0}){
                assertTrue(buttons[n].isShown());
                assertTrue(buttons[n].performClick());
                assertPage(c.get(),destination[n]);
                for(int j=0;j<buttons.length;j++)assertEquals(j==n,buttons[j].isSelected());
                screen(root,"page"+destination[n]);
            }
            tap(c.get(),"Ayarlar",6);screen(root,"page6");
            tap(c.get(),"USB performansı",9);
            assertNotNull(action(root,"USB Wi-Fi’ye bağlan"));
            android.content.SharedPreferences prefs=e.getSharedPreferences("routes",0);
            prefs.edit().putBoolean("parallelUsb",false).apply();
            assertEquals(1,e.usbMode());
            prefs.edit().remove("parallelUsb").apply();
            assertEquals(0,e.usbMode());
            assertEquals(1,e.usbCores());
            assertNull(action(root,"Test ayrıntıları"));
            for(int mode:new int[]{1,2,0}){
                ((View)getField(c.get(),"usbMode")).performClick();settle();
                android.app.AlertDialog choice=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
                choice.getListView().performItemClick(null,mode,mode);settle();
                assertEquals(mode,e.usbMode());
            }
            try(Link sample=new Link(e,fakeUSB(0xb05,0x17e8),null,null,x->{})){
                e.link=sample;sample.ready=true;
                sample.fastRequested=sample.fastActive=true;
                callInstanceMethod(c.get(),"render");settle();
                assertNotNull(action(root,"Testi başlat  ·  6 MB"));
                assertFalse(e.parallelDownloads(sample));
                FlowRouter weighted=new FlowRouter(FlowRouter.BOTH);
                sample.rememberSpeed(sample.radioVersion,android.os.SystemClock.elapsedRealtime(),0.51);
                e.seed(weighted);
                assertEquals(0.51,weighted.speedMBps(FlowRouter.USB),0.001);
                assertEquals(3.0,weighted.speedMBps(FlowRouter.PHONE),0.001);
                sample.learn(sample.radioVersion,4);
                assertTrue(e.parallelDownloads(sample));
                prefs.edit().putInt("usbMode",1).apply();
                assertFalse(e.parallelDownloads(sample));
                sample.learn(sample.radioVersion,1);
                prefs.edit().putInt("usbMode",2).apply();
                assertTrue(e.parallelDownloads(sample));
                prefs.edit().putInt("usbMode",0).apply();
                assertFalse(e.parallelDownloads(sample));
                callInstanceMethod(c.get(),"render");settle();
                screen(root,"performance");
                assertEquals(0,e.usbProfile());
                for(int index:new int[]{1,2,3,0}){
                    ((View)getField(c.get(),"profileMode")).performClick();settle();
                    android.app.AlertDialog profileChoice=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
                    profileChoice.getListView().performItemClick(null,index,index);settle();
                    assertEquals(index,e.usbProfile());
                    assertEquals(0,sample.activeProfile());
                    assertEquals(index>=2?View.GONE:View.VISIBLE,((View)getField(c.get(),"coreCard")).getVisibility());
                    if(index==3){
                        assertTrue(visibleText(root).contains("tekrar bağlan"));
                        sample.profile=3;sample.armActive=sample.batchActive=true;
                        callInstanceMethod(c.get(),"render");settle();
                        assertTrue(visibleText(root).contains("Etkin · ARM64 + toplu alım"));
                        screen(root,"armProfile");
                        sample.armActive=false;sample.startupNote="ARM64 açılamadı (Başlatma).";
                        callInstanceMethod(c.get(),"render");settle();
                        assertTrue(visibleText(root).contains("Etkin · Toplu alım"));
                        sample.startupNote="";sample.profile=0;sample.batchActive=false;
                    }
                }
                assertNotNull(action(root,"Yerel köprüyü ölç"));
                android.widget.CheckBox direct=getField(c.get(),"directBridge");
                assertTrue(e.directBridge()&&direct.isChecked());
                assertTrue(visibleText(root).contains("Etkin köprü · Doğrudan"));
                direct.performClick();settle();
                assertFalse(e.directBridge());
                assertTrue(sample.fastActive&&visibleText(root).contains("tekrar bağlan"));
                prefs.edit().putInt("usbCores",2).apply();
                ((View)getField(c.get(),"compatibleWifi")).performClick();settle();
                ((View)getField(c.get(),"recommended")).performClick();settle();
                assertTrue(e.directBridge()&&direct.isChecked()&&!e.singleHt()&&e.usbCores()==1);
                sample.fastActive=false;callInstanceMethod(c.get(),"render");settle();
                assertTrue(visibleText(root).contains("Klasik (yedek)"));
                sample.fastActive=true;
                for(int index:new int[]{1,0}){
                    ((View)getField(c.get(),"coreMode")).performClick();settle();
                    android.app.AlertDialog choice=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
                    choice.getListView().performItemClick(null,index,index);settle();
                    assertEquals(index+1,e.usbCores());
                    assertEquals(1,sample.cores);
                    if(index==1)assertTrue(visibleText(root).contains("tekrar bağlan"));
                }
                android.widget.CheckBox compat=getField(c.get(),"compatibleWifi");
                assertFalse(e.singleHt());
                compat.performClick();settle();
                assertTrue(e.singleHt()&&!sample.singleHt);
                assertTrue(visibleText(root).contains("tekrar bağlan"));
                sample.singleHt=true;
                callInstanceMethod(c.get(),"render");settle();
                assertTrue(visibleText(root).contains("Etkin mod · Uyumluluk"));
                compat.performClick();settle();
                assertFalse(e.singleHt());
                sample.singleHt=false;
                e.recordTest(0,1,true,true,0.44,0.81);
                assertTrue(e.coreHistory().contains("Uyumluluk · 1 çekirdek · 0,44  /  0,81"));
                e.recordTest(0,1,false,true,0.51,0.63);
                e.recordTest(0,2,false,false,0.9,1.12);
                e.recordTest(0,2,false,false,0,0);
                e.recordTest(0,1,false,true,Double.NaN,0.5);
                assertTrue(e.coreHistory().contains("0,51  /  0,63")&&e.coreHistory().contains("0,90  /  1,12"));
                setField(e,"testedLink",sample);
                setField(e,"testedVersion",sample.radioVersion);
                e.comparison="Test örneği";
                e.usbDetails="Örnek sayaç";
                callInstanceMethod(c.get(),"render");settle();
                tap(c.get(),"Test ayrıntıları",9);
                android.app.AlertDialog more=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
                assertTrue(visibleText(more.getWindow().getDecorView()).contains("Örnek sayaç"));
                more.dismiss();settle();
                sample.radioVersion++;
                callInstanceMethod(c.get(),"render");settle();
                assertNull(action(root,"Test ayrıntıları"));
                e.link=null;setField(e,"testedLink",null);
            }
            c.get().onBackPressed();assertPage(c.get(),6);
            System.out.println("USB performance page, preferences, online/offline and back OK");
            tap(c.get(),"USB Wi-Fi ve kayıtlı ağlar",1);screen(root,"page1");
            android.widget.CheckBox remember=getField(c.get(),"remember");
            assertFalse(remember.isChecked());assertFalse(remember.isSaveEnabled());
            String[] linkLabels={"","","Bağlantıdan indir ve sırayı gör","Dosya yükle","Tarayıcıyı aç","","","Aktarım geçmişi"};
            for(int i:new int[]{7,2,3,4}){
                assertTrue(buttons[2].performClick());assertPage(c.get(),8);
                tap(c.get(),linkLabels[i],i);
                screen(root,"page"+i);
                if(i==2){
                    android.widget.Button[] chips=getField(c.get(),"fileLanes");
                    android.widget.Spinner modes=getField(c.get(),"modes");
                    int[] positions={3,1,0};
                    for(int k=0;k<3;k++){
                        assertTrue(chips[k].performClick());settle();
                        assertEquals(positions[k],modes.getSelectedItemPosition());
                        assertEquals(positions[k],prefs.getInt("down",0));
                        assertTrue(chips[k].isSelected());
                    }
                }
                if(i==4)browser(c.get(),e,root);
                if(i==2 || i==3){
                    android.widget.EditText field=visibleInput(root);
                    assertNotNull("Transfer tab needs a visible input",field);
                    field.setText("https://example.invalid/private-test-"+i);
                }
            }
            org.junit.Assert.assertTrue(buttons[0].performClick());
            org.junit.Assert.assertNull(e.device());
            org.junit.Assert.assertFalse(e.online());
            e.fetch(0,"https://example.invalid/");
            org.junit.Assert.assertFalse(e.working);
            org.junit.Assert.assertTrue(e.transfer.contains("hazır değil"));
            for(int i=0;i<Engine.SEND_MODES.length;i++){
                e.send(i,android.net.Uri.EMPTY,"sample.bin",1,"https://example.invalid/upload",false);
                assertFalse(e.uploading);
                assertTrue(e.upState,e.upState.contains("hazır değil"));
            }
            e.working=true;
            android.widget.Button pause=getField(c.get(),"pause");
            pause.performClick();assertTrue(e.paused);pause.performClick();assertFalse(e.paused);
            assertFalse(AppVpn.active);
            assertEquals("Yönlendirme kapalı",AppVpn.status);
            assertFalse(Engine.valid("http://example.invalid/path"));
            for(int j=0;j<10;j++)e.enqueue(j%2,"https://sample.invalid/file?secret="+j);
            assertEquals(10,e.queue.size());
            e.enqueue(0,"https://example.invalid/eleven");
            assertEquals(10,e.queue.size());
            assertFalse(e.pending().contains("secret="));
            assertTrue(e.pending().contains("sample.invalid"));
            e.working=false;e.queue.clear();
            for(int j=0;j<11;j++)e.record("row-"+j);
            assertEquals(10,e.history.split("\n").length);
            assertEquals(e.history,e.getSharedPreferences("history10",0).getString("entries",""));
            e.clearHistory();
            assertTrue(e.getSharedPreferences("history10",0).getAll().isEmpty());
            System.out.println("Queue capacity and history check OK");
            e.test(false);
            for(int i=0;i<30&&e.testing;i++){
                Thread.sleep(50);
                org.robolectric.shadows.ShadowLooper.idleMainLooper();
            }
            System.out.println("Probe " + e.details);
            org.junit.Assert.assertFalse(e.testing);
            org.junit.Assert.assertTrue(e.details.contains("Bağlı değil"));
            org.robolectric.shadows.ShadowUsbManager mgr=extract(e.manager);
            UsbDevice n14=fakeUSB(0xb05,0x17e8),dock=fakeUSB(0xbda,0x8153);
            mgr.addOrUpdateUsbDevice(dock,false);
            assertNull(e.device());
            assertEquals("RTL8153 algılandı",e.dock());
            mgr.addOrUpdateUsbDevice(n14,false);
            assertEquals(n14,e.device());
            assertTrue(Inventory.summary(e.manager).contains("0b05:17e8"));
            assertTrue(Inventory.describe(e.manager).contains("1 giriş, 1 çıkış"));
            go(c.get(),1);
            org.robolectric.shadows.ShadowLooper.idleMainLooper(800,java.util.concurrent.TimeUnit.MILLISECONDS);
            android.widget.Button join=getField(c.get(),"join");
            assertTrue(join.isEnabled());
            screen(root,"simusb");
            // Populate only display labels in memory. Do not touch Android Keystore.
            e.vault.names=java.util.Arrays.asList("Türk Telekom","Ev 2,4 GHz");
            e.vault.error="";e.vault.loaded=true;
            callInstanceMethod(c.get(),"render");settle();
            assertPage(c.get(),1);
            String savedLabels=visibleText(root);
            assertTrue(savedLabels,savedLabels.contains("Türk Telekom"));
            assertTrue(savedLabels,savedLabels.contains("Ev 2,4 GHz"));
            screen(root,"saved");
            android.widget.LinearLayout savedBox=getField(c.get(),"savedBox");
            assertTrue(savedBox.getChildAt(1).performClick());settle();
            android.app.AlertDialog savedDialog=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
            assertTrue(savedDialog.isShowing());
            assertTrue((savedDialog.getWindow().getAttributes().flags & android.view.WindowManager.LayoutParams.FLAG_SECURE)!=0);
            assertEquals(3,savedDialog.getListView().getCount());
            savedDialog.dismiss();settle();
            Link.AP pick=Link.AP.parse("AP 546573745669727475616c -44 2437 WPA2");
            assertNotNull(pick);
            Link session=new Link(e,n14,null,null,s1->{});
            e.link=session;e.opening=true;session.scanned=true;
            session.networks=java.util.Collections.singletonList(pick);
            e.usbState="1 ağ bulundu. 5 dakika içinde ağ seç, elle gir veya yeniden tara.";
            org.robolectric.shadows.ShadowLooper.idleMainLooper(850,java.util.concurrent.TimeUnit.MILLISECONDS);
            android.widget.LinearLayout box=getField(c.get(),"resultsBox");
            assertTrue(box.getChildCount()>=3);
            box.getChildAt(2).performClick();
            assertEquals("TestVirtual",((android.widget.EditText)getField(c.get(),"ssid")).getText().toString());
            session.close();e.link=null;e.opening=false;e.usbState="Bağlantı kapalı";
            android.widget.EditText pass=getField(c.get(),"pass");
            pass.setText("test-phrase");
            assertFalse(pass.isSaveEnabled());
            android.widget.EditText ssid=getField(c.get(),"ssid");
            ssid.setText("network-ab");
            buttons[0].performClick();
            assertEquals("Password cleared on leaving USB Wi-Fi",0,pass.length());
            callInstanceMethod(c.get(),"copyReport");
            String report=c.get().getSystemService(android.content.ClipboardManager.class).getPrimaryClip().getItemAt(0).getText().toString();
            assertFalse(report.contains("test-phrase"));
            assertFalse(report.contains("network-ab"));
            assertFalse(report.contains("private-test-2"));
            assertFalse(report.contains("private-test-3"));
            assertFalse(report.contains("private-test-4"));
            assertFalse(report.contains("private-test-5"));
            assertFalse(report.contains("private-address"));
            assertFalse(report.contains("Türk Telekom"));
            assertFalse(report.contains("Ev 2,4 GHz"));
            go(c.get(),1);
            assertTrue(join.isEnabled());
            mgr.removeUsbDevice(n14);
            mgr.removeUsbDevice(dock);
            e.sendBroadcast(new android.content.Intent(UsbManager.ACTION_USB_DEVICE_DETACHED)
                .setPackage(e.getPackageName()).putExtra(UsbManager.EXTRA_DEVICE,n14));
            assertNull(e.device());
            org.robolectric.shadows.ShadowLooper.idleMainLooper(800,java.util.concurrent.TimeUnit.MILLISECONDS);
            assertNull(e.attached);
            assertFalse(join.isEnabled());
            System.out.println("Fake USB / dock check, attach/detach, privacy check OK");
            e.stopAll();
        }finally{
            svc.destroy();
        }
    }

    static void screen(View root,String name) throws Exception {
        android.graphics.Bitmap bmp=android.graphics.Bitmap.createBitmap(root.getWidth(),root.getHeight(),android.graphics.Bitmap.Config.ARGB_8888);
        root.draw(new android.graphics.Canvas(bmp));
        try(java.io.FileOutputStream out=new java.io.FileOutputStream(name+".png")){bmp.compress(android.graphics.Bitmap.CompressFormat.PNG,100,out);}
        bmp.recycle();
    }
}
