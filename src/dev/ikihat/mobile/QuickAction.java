package dev.ikihat.mobile;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.*;
import android.net.VpnService;
import android.os.*;
import android.widget.Toast;
import java.util.Map;
import java.util.TreeMap;

/** Only an immutable PendingIntent or this app can open the private activity.
 * Never interpret a stale "stop" action as permission to start a new VPN. */
public final class QuickAction extends Activity implements ServiceConnection {
    private static final String START="dev.ikihat.mobile.QUICK_START", STOP="dev.ikihat.mobile.QUICK_STOP";
    private final Handler handler=new Handler(Looper.getMainLooper());
    private Engine engine;
    private Map<String,Integer> approved;
    private boolean resumed,asked,bound,notice;
    private long deadline;

    static Intent intent(Context c,boolean stop) {
        return new Intent(c,QuickAction.class).setAction(stop?STOP:START)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
    }
    static PendingIntent pending(Context c,boolean stop) {
        return PendingIntent.getActivity(c,stop?1001:1000,intent(c,stop),PendingIntent.FLAG_IMMUTABLE);
    }
    static Map<String,Integer> approved(Context c) {
        Map<String,Integer> rules=RouteRules.read(c);
        String last=c.getSharedPreferences("routes",MODE_PRIVATE).getString("approvedRules","");
        if (rules.isEmpty() || !last.equals(new TreeMap<>(rules).toString())) return null;
        return rules;
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (state!=null) { finish(); return; }
        String action=getIntent().getAction();
        if (STOP.equals(action)) {
            if (AppVpn.active) AppVpn.end(this);
            done();
            return;
        }
        if (!START.equals(action)||AppVpn.active) { done(); return; }
        try {
            approved=approved(this);
            if (approved==null) { setup("Önce uygulamadan hat seçip VPN’i başlat."); return; }
            deadline=SystemClock.uptimeMillis()+2000;
            bound=bindService(new Intent(this,Engine.class),this,BIND_AUTO_CREATE);
            if (!bound) setup("Bağlantıları kontrol et.");
        } catch (Exception ex) { setup("VPN ayarlarını kontrol et."); }
    }

    @Override protected void onResume() {
        super.onResume(); resumed=true; check();
    }
    @Override protected void onPause() {
        resumed=false;
        handler.removeCallbacksAndMessages(null);
        super.onPause();
    }
    @Override public void onServiceConnected(ComponentName name,IBinder binder) {
        engine=((Engine.Local)binder).get(); check();
    }
    @Override public void onServiceDisconnected(ComponentName name) {
        engine=null; done();
    }
    private void check() {
        handler.removeCallbacksAndMessages(null);
        if (!resumed||isFinishing()||asked||approved==null) return;
        if (AppVpn.active) { done(); return; }
        try {
            int need=RouteRules.needed(approved);
            if (engine==null || ((need&FlowRouter.PHONE)!=0 && engine.wifi==null)
                    || ((need&FlowRouter.USB)!=0 && !engine.online())) {
                if (SystemClock.uptimeMillis()<deadline) {
                    if (!notice&&deadline-SystemClock.uptimeMillis()<1700) {
                        notice=true;
                        android.widget.TextView message=new android.widget.TextView(this);
                        int pad=(int)(getResources().getDisplayMetrics().density*22);
                        message.setText("İki Hat  ·  Hatlar kontrol ediliyor…");
                        message.setBackgroundResource(R.drawable.quick_back);
                        message.setTextColor(getColor(R.color.quick_fore));
                        message.setPadding(pad,pad,pad,pad);
                        android.widget.FrameLayout panel=new android.widget.FrameLayout(this);
                        panel.setPadding(pad,pad,pad,pad);
                        panel.addView(message,new android.widget.FrameLayout.LayoutParams(-2,-2,android.view.Gravity.CENTER));
                        setContentView(panel);
                    }
                    handler.postDelayed(this::check,100);
                }
                else setup("Önce seçtiğin hatları bağla.");
                return;
            }
            if (!approved.equals(approved(this))) { setup("Hat seçimin değişti. Ayarlarını kontrol et."); return; }
            if (!RouteRules.all(approved)) RouteRules.byUid(this,approved);
            Intent ask=VpnService.prepare(this);
            if (ask!=null) {
                asked=true; startActivityForResult(ask,87);
                return;
            }
            AppVpn.begin(this);
            done();
        } catch (Exception ex) { setup("VPN başlatılamadı. Seçimlerini kontrol et."); }
    }
    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if (request!=87||result!=RESULT_OK) { done(); return; }
        try {
            if (VpnService.prepare(this)!=null) { done(); return; }
        } catch (Exception denied) { done(); return; }
        asked=false; check();
    }
    private void setup(String message) {
        if (isFinishing()) return;
        Toast.makeText(this,message,Toast.LENGTH_LONG).show();
        startActivity(new Intent(this,Main.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_SINGLE_TOP));
        done();
    }
    private void done() { QuickWidget.refresh(this); finish(); }
    @Override protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (bound) unbindService(this);
        super.onDestroy();
    }
}
