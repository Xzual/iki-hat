package dev.ikihat.mobile;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

/** Publishes only VPN state, never selected apps, SSIDs or connection details. */
public final class QuickWidget extends AppWidgetProvider {
    static String state() {
        if (!AppVpn.active) return "VPN kapalı";
        if (AppVpn.lanes == 0) return "Hat bekleniyor";
        return RouteRules.lane(AppVpn.lanes);
    }

    static void refresh(Context c) {
        try { QuickTile.refresh(); } catch (RuntimeException ignored) {}
        try {
            AppWidgetManager m=AppWidgetManager.getInstance(c);
            int[] ids=m.getAppWidgetIds(new ComponentName(c,QuickWidget.class));
            if (ids.length!=0) m.updateAppWidget(ids,views(c));
        } catch (RuntimeException ignored) {}
    }

    static RemoteViews views(Context c) {
        RemoteViews v=new RemoteViews(c.getPackageName(),R.layout.quick_panel);
        boolean running=AppVpn.active;
        v.setTextViewText(R.id.quick_status,state());
        v.setTextViewText(R.id.quick_action,running?"VPN’i durdur":"VPN’i başlat");
        v.setOnClickPendingIntent(R.id.quick_action,QuickAction.pending(c,running));
        Intent i=new Intent(c,Main.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        v.setOnClickPendingIntent(R.id.quick_open,PendingIntent.getActivity(c,1002,i,PendingIntent.FLAG_IMMUTABLE));
        return v;
    }

    @Override public void onUpdate(Context c,AppWidgetManager m,int[] ids) {
        try { if (ids.length!=0) m.updateAppWidget(ids,views(c)); }
        catch (RuntimeException ignored) {}
    }
}
