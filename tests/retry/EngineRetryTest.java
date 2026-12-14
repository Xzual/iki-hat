package dev.ikihat.mobile;

import android.content.*;
import android.content.pm.ApplicationInfo;
import android.hardware.usb.*;
import android.os.PowerManager;
import java.io.*;
import java.security.GeneralSecurityException;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import javax.crypto.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.*;
import org.robolectric.shadows.*;
import static org.junit.Assert.*;
import static org.robolectric.util.ReflectionHelpers.*;
import static org.robolectric.shadow.api.Shadow.*;

/** Real Engine, Link and WifiVault, with a shadow USB connection and a local
 * guest protocol peer. A temporary JCE key replaces AndroidKeyStore in tests. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=37, shadows=EngineRetryTest.FakeConnection.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class EngineRetryTest {
    static final String SSID = "IEEE", PASS = "password";
    @Implements(UsbDeviceConnection.class)
    public static class FakeConnection {
        @Implementation protected boolean claimInterface(UsbInterface i, boolean force) {return !force;}
        @Implementation protected boolean releaseInterface(UsbInterface i) {return true;}
        @Implementation protected void close() {}
        @Implementation protected byte[] getRawDescriptors() {
            return new byte[]{18,1,0,2,0,0,0,64,5,11,(byte)232,23,1,1,0,0,0,1,
                9,2,32,0,1,1,0,(byte)128,50, 9,4,0,0,2,(byte)255,(byte)255,(byte)255,0,
                7,5,(byte)129,2,0,2,0, 7,5,2,2,0,2,0};
        }
    }

    public static class TestEngine extends Engine {
        final AtomicInteger starts=new AtomicInteger();
        volatile boolean failCheck;
        @Override void verifyAssets(){verified=true;verifying=false;}
        @Override String hardwareCheck(UsbDevice d) throws Exception {
            starts.incrementAndGet();
            if(failCheck) throw new IOException("synthetic disconnect");
            return "Synthetic N14";
        }
        @Override public ApplicationInfo getApplicationInfo() {
            ApplicationInfo info=new ApplicationInfo(super.getApplicationInfo());
            info.nativeLibraryDir=System.getProperty("retry.fixture");
            return info;
        }
    }
    static class Keys implements WifiVault.Keys {
        private SecretKey key;
        final AtomicInteger writes=new AtomicInteger();
        volatile boolean failWrite;
        volatile CountDownLatch gate;
        final CountDownLatch started=new CountDownLatch(1);
        public SecretKey open(boolean create) throws Exception {
            CountDownLatch block=gate;
            if(block!=null) {
                started.countDown();
                if(!block.await(8,TimeUnit.SECONDS)) throw new IOException("test barrier");
            }
            if(create){
                writes.incrementAndGet();
                if(failWrite)throw new GeneralSecurityException();
                if(key==null)key=KeyGenerator.getInstance("AES").generateKey();
            }
            if(key==null)throw new GeneralSecurityException();
            return key;
        }
        public void destroy(){key=null;}
        void block(){gate=new CountDownLatch(1);}
        void release(){if(gate!=null)gate.countDown();}
    }
    private ServiceController<TestEngine> service;
    private TestEngine e;
    private UsbDevice first;
    private ShadowUsbManager manager;
    private Keys keys;
    private static UsbDevice adapter(int number) {
        UsbDevice d=newInstanceOf(UsbDevice.class);
        setField(d,"mName","/dev/bus/usb/001/0"+number);
        setField(d,"mVendorId",0xb05);
        setField(d,"mProductId",0x17e8);
        UsbInterface iface=newInstanceOf(UsbInterface.class);
        UsbEndpoint rx=newInstanceOf(UsbEndpoint.class),tx=newInstanceOf(UsbEndpoint.class);
        setField(rx,"mAddress",0x81);setField(tx,"mAddress",2);
        for(UsbEndpoint ep:new UsbEndpoint[]{rx,tx}){
            setField(ep,"mAttributes",2);
            setField(ep,"mMaxPacketSize",512);
        }
        setField(iface,"mEndpoints",new UsbEndpoint[]{rx,tx});
        setField(d,"mConfigurations",new UsbConfiguration[]{newInstanceOf(UsbConfiguration.class)});
        setField(d,"mInterfaces",new UsbInterface[]{iface});
        return d;
    }
    private static void idle(){ShadowLooper.idleMainLooper();}
    private static void advance(long millis){ShadowLooper.idleMainLooper(millis,TimeUnit.MILLISECONDS);}
    private void until(BooleanSupplier condition) throws Exception {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);
        do{
            idle();
            if(condition.getAsBoolean())return;
            Thread.sleep(5);
        }while(System.nanoTime()<deadline);
        fail("Timed out, "+e.usbState+", vault="+e.vault.error+", starts="+e.starts.get());
    }
    private void event(UsbDevice d, boolean attach,boolean permission) {
        if(attach)manager.addOrUpdateUsbDevice(d,permission);else manager.removeUsbDevice(d);
        e.sendBroadcast(new Intent(attach?UsbManager.ACTION_USB_DEVICE_ATTACHED:
                UsbManager.ACTION_USB_DEVICE_DETACHED).setPackage(e.getPackageName())
                .putExtra(UsbManager.EXTRA_DEVICE,d));
        idle();
    }
    @Before public void setup()throws Exception{
        service=Robolectric.buildService(TestEngine.class).create();
        e=service.get();
        manager=extract(e.manager);
        keys=new Keys();
        e.vault=new WifiVault(e,keys);
        e.vault.clear();e.vault.load();
        until(()->e.vault.loaded);
        first=adapter(25);event(first,true,true);
        assertEquals(first,e.device());
        assertTrue(e.manager.hasPermission(first));
    }
    @After public void clean()throws Exception{
        keys.release();
        e.endUSB();
        until(()->!e.opening);
        e.vault.clear(); e.vault.load();
        until(()->e.vault.loaded);
        service.destroy();
    }
    private void join()throws Exception{
        e.join(first,SSID,PASS,true);
        until(()->e.online() && SSID.equals(e.retry.target()) && e.vault.names.contains(SSID));
    }

    @Test public void autoJoinOptInAndManualStop()throws Exception{
        assertFalse(e.pendingAttach);
        join();e.endUSB();until(()->!e.opening);
        event(first,false,false);
        e.getSharedPreferences("routes",0).edit().putBoolean("attach10",true).commit();
        UsbDevice next=adapter(33);
        event(next,true,true);
        assertTrue(e.pendingAttach);
        assertEquals(SSID,e.vault.names.get(0));
        e.useSaved(next,e.vault.names.get(0),false);
        until(()->e.online());
        assertFalse(e.pendingAttach);
        assertEquals(2,e.starts.get());
        e.endUSB();until(()->!e.opening);
        e.refreshUsb();
        assertFalse(e.pendingAttach);
        assertFalse(e.waitingUsb());
        assertEquals(2,e.starts.get());
    }
    @Test public void detachedAndReattachedWithNewId()throws Exception{
        join();
        Link old=e.link;
        event(first,false,false);
        until(()->!e.opening && e.waitingUsb());
        assertTrue(old.closed);
        advance(5000);
        assertTrue(e.usbState,e.usbState.contains("bekleniyor"));
        advance(60000);
        assertEquals(1,e.starts.get());
        UsbDevice second=adapter(31);
        event(second,true,false);
        assertTrue(e.usbState,e.awaitingPermission);
        advance(60000);
        assertEquals(1,e.starts.get());
        manager.addOrUpdateUsbDevice(second,true);
        e.refreshUsb();
        until(()->e.online());
        assertFalse(e.waitingUsb());
        assertNotSame(old,e.link);
        assertEquals(second,e.attached);
        assertEquals(2,e.starts.get());
    }

    private void lost() throws Exception {
        e.link.close();
        until(()->!e.opening && e.waitingUsb());
    }
    private void flushVault() throws Exception {
        e.vault.load();
        until(()->e.vault.loaded);
        idle();
    }
    private void blockedRead() throws Exception {
        join();
        lost();
        keys.block();
        advance(5000);
        assertTrue(e.unlocking);
        assertTrue(keys.started.await(3,TimeUnit.SECONDS));
        assertEquals(1,e.starts.get());
    }
    private void stopped(int sessions) throws Exception {
        flushVault();
        advance(180000);
        assertFalse(e.opening);
        assertFalse(e.unlocking);
        assertFalse(e.waitingUsb());
        assertNull(e.retry.target());
        assertEquals(sessions,e.starts.get());
    }

    @Test public void exactBackoffAndResetAfterRecovery()throws Exception{
        join();
        lost();
        e.failCheck=true;
        PowerManager.WakeLock lock=getField(e,"lock");
        int expected=1;
        for(int delay:new int[]{5,15,30,60,60}){
            assertFalse("waiting must release wake lock",lock.isHeld());
            assertTrue(e.usbState,e.usbState.contains(delay+" sn"));
            advance(delay*1000-1);
            assertEquals(expected,e.starts.get());
            assertFalse(e.unlocking);
            advance(1);
            int next=++expected;
            until(()->e.starts.get()==next && e.waitingUsb()&&!e.opening&&!e.unlocking);
        }
        e.failCheck=false;
        advance(60000);
        until(()->e.online() && SSID.equals(e.retry.target()));
        flushVault();
        assertTrue(lock.isHeld());
        lost();
        assertTrue(e.usbState,e.usbState.contains("5 sn"));
        e.endUSB();
        stopped(expected+1);
    }

    @Test public void manualStopDiscardsLateUnlockAndKeepsProfile()throws Exception{
        blockedRead();
        e.endUSB();
        keys.release();
        stopped(1);
        assertTrue(e.vault.names.contains(SSID));
    }

    @Test public void forgetDiscardsLateUnlockAndErasesProfile()throws Exception{
        blockedRead();
        e.forget(SSID);
        keys.release();
        stopped(1);
        assertTrue(e.vault.names.isEmpty());
    }

    @Test public void detachedDuringUnlockCannotOpenStaleHandle()throws Exception{
        blockedRead();
        event(first,false,false);
        keys.release();
        until(()->!e.unlocking);
        idle();
        assertTrue(e.waitingUsb());
        assertEquals(1,e.starts.get());
        assertNull(e.attached);
        UsbDevice replacement=adapter(32);
        event(replacement,true,true);
        until(()->e.online());
        assertSame(replacement,e.attached);
        assertEquals(2,e.starts.get());
    }

    @Test public void rejectedLoginNeverWrites()throws Exception{
        e.join(first,SSID,"not-correct",true);
        until(()->!e.opening);
        assertTrue(e.usbState,e.usbState.contains("Parola"));
        stopped(1);
        assertTrue(e.vault.names.isEmpty());
        assertEquals(0,keys.writes.get());
    }

    @Test public void rejectedSavedKeyCancelsExistingRetry()throws Exception{
        join();
        // Simulate the router changing keys while the original session is up.
        e.vault.save(SSID,Link.derive(SSID,"obsolete"));
        flushVault();
        assertEquals(2,keys.writes.get());
        lost();
        advance(5000);
        until(()->e.starts.get()==2&&!e.opening);
        assertTrue(e.usbState,e.usbState.contains("Parola"));
        stopped(2);
        assertEquals(2,keys.writes.get());
    }

    @Test public void optedOutDoesNotPersistOrRecover()throws Exception{
        e.join(first,SSID,PASS,false);
        until(()->e.online());
        flushVault();
        assertEquals(0,keys.writes.get());
        e.link.close();
        until(()->!e.opening);
        stopped(1);
        assertTrue(e.vault.names.isEmpty());
    }

    @Test public void permissionLostBeforeUnlockRequiresUser()throws Exception{
        blockedRead();
        manager.revokePermission(first,e.getPackageName());
        keys.release();
        until(()->!e.unlocking&&e.awaitingPermission);
        assertTrue(e.waitingUsb());
        assertEquals(1,e.starts.get());
        e.endUSB();
        manager.addOrUpdateUsbDevice(first,true);
        e.refreshUsb();
        stopped(1);
    }

    @Test public void forgetDuringCommitDoesNotRearm()throws Exception{
        keys.block();
        e.join(first,SSID,PASS,true);
        until(()->e.online()&&keys.started.getCount()==0);
        e.forget(SSID);
        keys.release();
        flushVault();
        assertNull(e.retry.target());
        assertTrue(e.vault.names.isEmpty());
        assertTrue(e.online());
        e.link.close();
        until(()->!e.opening);
        stopped(1);
    }

    @Test public void saveFailureDoesNotArmUnusableRetry()throws Exception{
        keys.failWrite=true;
        e.join(first,SSID,PASS,true);
        until(()->e.online() && !e.vault.error.isEmpty() && e.retry.target()==null);
        idle();
        assertTrue(e.online());
        assertNull(e.retry.target());
        e.link.close();
        until(()->!e.opening);
        stopped(1);
        assertTrue(e.vault.names.isEmpty());
    }

    private void commitBlockedAfterReady()throws Exception{
        keys.block();
        e.join(first,SSID,PASS,true);
        until(()->e.online()&&keys.started.getCount()==0);
        assertEquals(SSID,e.retry.target());
        assertFalse(e.waitingUsb());
        assertEquals(0,keys.writes.get());
    }

    @Test public void unplugBeforeCommitCanStillReconnect()throws Exception{
        commitBlockedAfterReady();
        Link old=e.link;
        event(first,false,false);
        until(()->!e.opening&&e.waitingUsb());
        event(adapter(34),true,true);
        until(()->e.unlocking);
        assertEquals(1,e.starts.get());
        keys.release();
        until(()->e.online()&&e.vault.names.contains(SSID));
        assertNotSame(old,e.link);
        assertFalse(e.waitingUsb());
        assertEquals(2,e.starts.get());
    }

    @Test public void stopBeforeCommitCancelsRecovery()throws Exception{
        commitBlockedAfterReady();
        e.endUSB();
        assertFalse(e.waitingUsb());
        assertNull(e.retry.target());
        keys.release();
        until(()->!e.opening);
        stopped(1);
    }

    @Test public void failedCommitCancelsQueuedReadOfObsoletePassword()throws Exception{
        e.vault.save(SSID,Link.derive(SSID,"obsolete"));
        flushVault();
        keys.writes.set(0);
        keys.failWrite=true;
        commitBlockedAfterReady();
        lost();
        advance(5000);
        assertTrue(e.unlocking);
        keys.release();
        stopped(1);
        assertTrue(e.vault.names.contains(SSID));
        assertEquals(1,keys.writes.get());
    }

    @Test public void forgetAfterDetachCancelsBackoff()throws Exception{
        join();
        lost();
        e.forget(SSID);
        stopped(1);
        assertTrue(e.vault.names.isEmpty());
    }

    @Test public void clearAllDuringQueuedReadCancelsAutomaticLogin()throws Exception{
        blockedRead();
        e.forget(null);
        keys.release();
        stopped(1);
        assertTrue(e.vault.names.isEmpty());
    }

    @Test public void unpluggedProfileNeverAutostartsWithoutPermission()throws Exception{
        join();
        lost();
        manager.revokePermission(first,e.getPackageName());
        advance(5000);
        assertTrue(e.awaitingPermission);
        e.forget(SSID);
        manager.addOrUpdateUsbDevice(first,true);
        e.refreshUsb();
        stopped(1);
    }

    @Test public void forgetBeforeReadyCannotRestoreProfile()throws Exception{
        e.join(first,SSID,PASS,true);
        // Main looper paused and guest launched asynchronously. Any callback
        // for this session is older than the explicit forget operation.
        e.forget(SSID);
        until(()->e.online());
        flushVault();
        assertEquals(0,keys.writes.get());
        assertTrue(e.vault.names.isEmpty());
        assertNull(e.retry.target());
    }

    @Test public void rememberWaitsForFirstReady()throws Exception{
        File fixture=new File(System.getProperty("retry.fixture"));
        File hold=new File(fixture,"hold-ready");
        File received=new File(fixture,"login-received");
        assertTrue(hold.createNewFile());
        try{
            e.join(first,SSID,PASS,true);
            until(received::isFile);
            flushVault();
            assertFalse(e.online());
            assertNull(e.retry.target());
            assertEquals(0,keys.writes.get());
            assertTrue(e.vault.names.isEmpty());
        }finally{
            hold.delete();
            received.delete();
        }
        until(()->e.online()&&e.vault.names.contains(SSID)&&SSID.equals(e.retry.target()));
        assertEquals(1,keys.writes.get());
    }

    @Test public void manualSavedLoginCanBeCanceledWhileReading()throws Exception{
        e.vault.save(SSID,Link.derive(SSID,PASS));
        flushVault();
        keys.block();
        e.useSaved(first,SSID,false);
        assertTrue(keys.started.await(3,TimeUnit.SECONDS));
        assertTrue(e.unlocking);
        e.endUSB();
        keys.release();
        stopped(0);
    }

    @Test public void forgettingAnotherNetworkLeavesRetryIntact()throws Exception{
        e.vault.save("Other",Link.derive("Other","different"));
        flushVault();
        join();
        lost();
        e.forget("Other");
        flushVault();
        assertFalse(e.vault.names.contains("Other"));
        assertTrue(e.vault.names.contains(SSID));
        assertTrue(e.waitingUsb());
        advance(5000);
        until(()->e.online());
        assertEquals(2,e.starts.get());
    }
}
