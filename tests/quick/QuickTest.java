package dev.ikihat.mobile;
import android.app.*;
import android.appwidget.*;
import android.content.*;
import android.widget.*;
import android.view.View;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=37)
public class QuickTest {
    Application app;
    @Before public void setup() {
        app=RuntimeEnvironment.getApplication(); AppVpn.active=false; AppVpn.lanes=0;
        app.getSharedPreferences("routes",0).edit().clear().commit();
        app.getSharedPreferences("app_routes_v6",0).edit().clear().commit();
    }
    @After public void stop(){AppVpn.active=false; AppVpn.lanes=0;}

    @Test public void rulesMatchRequired() {
        assertNull(QuickAction.approved(app));
        RouteRules.save(app,RouteRules.global(FlowRouter.PHONE));
        assertNull(QuickAction.approved(app));
        app.getSharedPreferences("routes",0).edit().putString("approvedRules","{*=1}").commit();
        assertEquals(RouteRules.global(FlowRouter.PHONE),QuickAction.approved(app));
        RouteRules.save(app,RouteRules.global(FlowRouter.BOTH));
        assertNull(QuickAction.approved(app));
    }

    @Test public void noStaleToggle(){
        Intent start=QuickAction.intent(app,false), stop=QuickAction.intent(app,true);
        assertFalse(start.filterEquals(stop));
        assertNotEquals(QuickAction.pending(app,false),QuickAction.pending(app,true));
        Robolectric.buildActivity(QuickAction.class,stop).create().destroy();
        assertFalse(AppVpn.active);
        assertNull(shadowOf(app).getNextStartedActivity());
        Robolectric.buildActivity(QuickAction.class,start).create().destroy();
        assertFalse(AppVpn.active);
        assertEquals(Main.class.getName(),shadowOf(app).getNextStartedActivity().getComponent().getClassName());
        AppVpn.active=true;
        Robolectric.buildActivity(QuickAction.class,start).create().destroy();
        assertTrue(AppVpn.active);
        Robolectric.buildActivity(QuickAction.class,stop).create().destroy();
        assertFalse(AppVpn.active);
    }

    @Test public void startWithSavedRulesAndPermission() {
        RouteRules.save(app,RouteRules.global(FlowRouter.PHONE));
        app.getSharedPreferences("routes",0).edit().putString("approvedRules","{*=1}").commit();
        org.robolectric.shadows.ShadowVpnService.setPrepareResult(null);
        org.robolectric.android.controller.ServiceController<Engine> service=Robolectric.buildService(Engine.class).create();
        Engine engine=service.get();
        shadowOf(app).setComponentNameAndServiceForBindService(new ComponentName(app,Engine.class),engine.onBind(null));
        engine.wifi=org.robolectric.shadows.ShadowNetwork.newInstance(139);
        org.robolectric.android.controller.ActivityController<QuickAction> ctl=
            Robolectric.buildActivity(QuickAction.class,QuickAction.intent(app,false)).create().start().resume();
        org.robolectric.shadows.ShadowLooper.idleMainLooper(50,java.util.concurrent.TimeUnit.MILLISECONDS);
        assertTrue(AppVpn.active);
        AppVpn.end(app); ctl.pause().stop().destroy(); service.destroy();
    }
    @Test public void permissionDenialCannotStart() {
        RouteRules.save(app,RouteRules.global(FlowRouter.PHONE));
        app.getSharedPreferences("routes",0).edit().putString("approvedRules","{*=1}").commit();
        org.robolectric.shadows.ShadowVpnService.setPrepareResult(new Intent("android.vpn.CONSENT"));
        org.robolectric.android.controller.ServiceController<Engine> service=Robolectric.buildService(Engine.class).create();
        Engine engine=service.get();
        shadowOf(app).setComponentNameAndServiceForBindService(new ComponentName(app,Engine.class),engine.onBind(null));
        engine.wifi=org.robolectric.shadows.ShadowNetwork.newInstance(139);
        org.robolectric.android.controller.ActivityController<QuickAction> ctl=
            Robolectric.buildActivity(QuickAction.class,QuickAction.intent(app,false)).create().start().resume();
        org.robolectric.shadows.ShadowLooper.idleMainLooper(50,java.util.concurrent.TimeUnit.MILLISECONDS);
        assertFalse(AppVpn.active);
        assertEquals("android.vpn.CONSENT",shadowOf(app).getNextStartedActivity().getAction());
        ctl.get().onActivityResult(87,Activity.RESULT_CANCELED,null);
        assertTrue(ctl.get().isFinishing());
        assertFalse(AppVpn.active);
        ctl.pause().stop().destroy(); service.destroy();
    }
    @Test public void missingUsbReturnsToSetup() {
        RouteRules.save(app,RouteRules.global(FlowRouter.USB));
        app.getSharedPreferences("routes",0).edit().putString("approvedRules","{*=2}").commit();
        org.robolectric.android.controller.ServiceController<Engine> service=Robolectric.buildService(Engine.class).create();
        shadowOf(app).setComponentNameAndServiceForBindService(new ComponentName(app,Engine.class),service.get().onBind(null));
        org.robolectric.android.controller.ActivityController<QuickAction> ctl=
            Robolectric.buildActivity(QuickAction.class,QuickAction.intent(app,false)).create().start().resume();
        org.robolectric.shadows.ShadowLooper.idleMainLooper(2200,java.util.concurrent.TimeUnit.MILLISECONDS);
        assertFalse(AppVpn.active);
        assertEquals(Main.class.getName(),shadowOf(app).getNextStartedActivity().getComponent().getClassName());
        ctl.pause().stop().destroy(); service.destroy();
    }
    @Test public void tileUpdatesWhileListening() {
        org.robolectric.android.controller.ServiceController<QuickTile> service=Robolectric.buildService(QuickTile.class).create();
        QuickTile tile=service.get();
        tile.onStartListening();
        assertEquals(android.service.quicksettings.Tile.STATE_INACTIVE,tile.getQsTile().getState());
        AppVpn.active=true; QuickWidget.refresh(app);
        assertEquals(android.service.quicksettings.Tile.STATE_ACTIVE,tile.getQsTile().getState());
        // ShadowTileService is not a subclass of ShadowService in Robolectric 4.18.
        // Test only visibility transitions, without calling the broken mock teardown.
        tile.onStopListening();
        AppVpn.active=false;
        QuickWidget.refresh(app);
        assertEquals(android.service.quicksettings.Tile.STATE_ACTIVE,tile.getQsTile().getState());
    }
    private void check(String status, String action) {
        View panel=QuickWidget.views(app).apply(app,new FrameLayout(app));
        assertEquals(status,((TextView)panel.findViewById(R.id.quick_status)).getText().toString());
        assertEquals(action,((TextView)panel.findViewById(R.id.quick_action)).getText().toString());
        QuickWidget.refresh(app);
    }
    @Test public void widgetState() {
        check("VPN kapalı","VPN’i başlat");
        AppVpn.active=true; check("Hat bekleniyor","VPN’i durdur");
        AppVpn.lanes=FlowRouter.BOTH; check("Çift hat","VPN’i durdur");
        AppVpn.lanes=FlowRouter.USB; check("USB Wi-Fi","VPN’i durdur");
    }
    @Test @Config(qualifiers="night") public void night() {widgetState();}
}
