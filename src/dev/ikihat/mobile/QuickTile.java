package dev.ikihat.mobile;

import android.app.Activity;
import android.app.StatusBarManager;
import android.content.ComponentName;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.widget.Toast;
import java.lang.ref.WeakReference;

/** Android owns listening lifetime. Only retain the currently visible tile. */
public final class QuickTile extends TileService {
    private static WeakReference<QuickTile> visible=new WeakReference<>(null);

    static void pin(Activity a) {
        if (Build.VERSION.SDK_INT < 33) return;
        try {
            a.getSystemService(StatusBarManager.class).requestAddTileService(
                new ComponentName(a,QuickTile.class),"İki Hat",Icon.createWithResource(a,R.drawable.quick_icon),
                a.getMainExecutor(),result -> {
                    String message=result==StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED?"İki Hat eklendi.":
                        result==StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED?"İki Hat zaten ekli.":
                        "Hızlı ayarları düzenleyerek İki Hat’ı ekleyebilirsin.";
                    Toast.makeText(a,message,Toast.LENGTH_SHORT).show();
                });
        } catch (RuntimeException ex) {
            Toast.makeText(a,"Hızlı ayarlardan İki Hat’ı ekle.",Toast.LENGTH_SHORT).show();
        }
    }

    @Override public void onStartListening() {
        super.onStartListening();
        visible=new WeakReference<>(this);
        refresh();
    }
    @Override public void onStopListening() {
        if (visible.get()==this) visible.clear();
        super.onStopListening();
    }
    static void refresh() {
        QuickTile service=visible.get();
        if (service==null) return;
        Tile t=service.getQsTile();
        if (t==null) return;
        t.setLabel("İki Hat");
        t.setSubtitle(QuickWidget.state());
        t.setContentDescription("İki Hat · "+QuickWidget.state()+" · "+(AppVpn.active?"Durdur":"Başlat"));
        t.setState(AppVpn.active?Tile.STATE_ACTIVE:Tile.STATE_INACTIVE);
        t.updateTile();
    }

    @Override public void onClick() {
        super.onClick();
        boolean stop=AppVpn.active;
        Runnable open=()->{
            try {
                if (Build.VERSION.SDK_INT>=34) startActivityAndCollapse(QuickAction.pending(this,stop));
                else startActivityAndCollapse(QuickAction.intent(this,stop));
            } catch (RuntimeException error) {
                Toast.makeText(this,"VPN’i İki Hat’tan yönetebilirsin.",Toast.LENGTH_SHORT).show();
            }
        };
        if (isLocked()) unlockAndRun(open); else open.run();
    }
}
