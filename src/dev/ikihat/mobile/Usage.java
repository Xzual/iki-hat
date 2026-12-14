package dev.ikihat.mobile;

import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.*;
import android.os.*;
import android.view.*;
import android.widget.*;

import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;

/** The store holds only this day's and this month's totals per visible package.
 * All PackageManager calls and preference updates run off the VPN and UI threads.
 */
final class Usage {
    private static final ExecutorService io=Executors.newSingleThreadExecutor(r->new Thread(r,"VPN-usage"));
    private static final Locale TR=new Locale("tr","TR");
    private static final String OTHER="*";
    private static SharedPreferences prefs(Context c){
        return c.getSharedPreferences("vpn_usage10",Context.MODE_PRIVATE);
    }
    private static String owner(Context c,int uid) {
        if(uid>=10000)try{
            String[] apps=c.getPackageManager().getPackagesForUid(uid);
            if(apps!=null&&apps.length==1)return apps[0];
        }catch(RuntimeException ignored){}
        return OTHER;
    }
    private static String label(Context c,String pkg){
        if(OTHER.equals(pkg))return "Diğer";
        try{
            PackageManager pm=c.getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg,0)).toString();
        }catch(Exception hidden){return pkg;}
    }
    static void save(Context context,Map<Integer,long[]> delta){
        if(delta.isEmpty())return;
        Context c=context.getApplicationContext();
        LocalDate date=LocalDate.now();
        io.execute(()->{
            Map<String,long[]> rows=new HashMap<>();
            for(Map.Entry<Integer,long[]> row:delta.entrySet()) {
                String pkg=owner(c,row.getKey());
                add(rows.computeIfAbsent(pkg,k->new long[4]),row.getValue());
            }
            store(c,date,rows);
        });
    }
    private static void add(long[] to,long[] from){for(int i=0;i<4;i++)to[i]+=from[i];}
    private static String day(LocalDate d){return "d"+d+"|";}
    private static String month(LocalDate d){return "m"+d.withDayOfMonth(1)+"|";}
    // Only called by the serial I/O queue. Trim expired windows even if no
    // packets have crossed the VPN since the day rolled over.
    static void store(Context c,LocalDate date,Map<String,long[]> rows){
        SharedPreferences p=prefs(c);
        String day=day(date),month=month(date);
        SharedPreferences.Editor edit=p.edit();
        for(String key:p.getAll().keySet())
            if(!key.startsWith(day)&&!key.startsWith(month))edit.remove(key);
        for(Map.Entry<String,long[]> row:rows.entrySet()) {
            for(String prefix:new String[]{day,month})for(int i=0;i<4;i++){
                long n=row.getValue()[i];if(n==0)continue;
                String key=prefix+i+row.getKey();
                edit.putLong(key,p.getLong(key,0)+n);
            }
        }
        edit.apply();
    }
    static final class Row {
        final String title;
        final long[] n=new long[4];
        Row(String title){this.title=title;}
        long total(){return n[0]+n[1]+n[2]+n[3];}
    }
    static List<Row> read(Context c,LocalDate date,boolean monthly){
        String prefix=monthly?month(date):day(date);
        Row total=new Row("Toplam");
        Map<String,Row> rows=new HashMap<>();
        for(Map.Entry<String,?> item:prefs(c).getAll().entrySet()){
            String k=item.getKey();
            if(!k.startsWith(prefix)||k.length()<=prefix.length()+1||!(item.getValue() instanceof Long))continue;
            int i=k.charAt(prefix.length())-'0';if(i<0||i>3)continue;
            String pkg=k.substring(prefix.length()+1);
            rows.computeIfAbsent(pkg,p->new Row(label(c,p))).n[i]=(Long)item.getValue();
        }
        List<Row> list=new ArrayList<>(rows.values());
        for(Row row:list)add(total.n,row.n);
        list.sort((a,b)->Long.compare(b.total(),a.total()));
        list.add(0,total);
        return list;
    }
    static void show(Activity a){
        show(a,(a.getResources().getConfiguration().uiMode&Configuration.UI_MODE_NIGHT_MASK)==Configuration.UI_MODE_NIGHT_YES);
    }
    static void show(Activity a,boolean dark){new Usage(a,dark).open();}
    private final Activity a;
    private final boolean dark;
    private final Dialog dialog;
    private final int ink,mute,teal,purple,bg,card;
    private final float density;
    private TextView today,month;
    private ListView list;
    private int version;
    private Usage(Activity a,boolean dark){
        this.a=a;this.dark=dark;
        density=a.getResources().getDisplayMetrics().density;
        dialog=new Dialog(a);
        ink=dark?0xfff3f8ff:0xff102840;
        mute=dark?0xffbdcde2:0xff455e74;
        teal=dark?0xff76ecd4:0xff006b58;
        purple=dark?0xffb7baff:0xff5144a8;
        bg=dark?0xff0c192c:0xffedf5ff;
        card=dark?0xff192e45:0xffffffff;
    }
    private int dp(int n){return Math.round(n*density);}
    private Drawable pill(int color){
        GradientDrawable shape=new GradientDrawable();shape.setCornerRadius(dp(18));shape.setColor(color);
        shape.setStroke(dp(1),0x2284a5c5);return shape;
    }
    private TextView text(String s,int size,int color,boolean bold){
        TextView v=new TextView(a);v.setTextSize(size);v.setTextColor(color);v.setText(s);
        if(bold)v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setPadding(dp(10),dp(3),dp(10),dp(3));
        return v;
    }
    private TextView tab(String title,Runnable action){
        TextView v=text(title,15,ink,true);v.setMinHeight(dp(48));v.setGravity(Gravity.CENTER);
        v.setOnClickListener(view->action.run());return v;
    }
    private void open(){
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout root=new LinearLayout(a);root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(pill(bg));root.setPadding(dp(12),dp(14),dp(12),dp(8));
        root.addView(text("VPN veri kullanımı",21,ink,true));
        LinearLayout tabs=new LinearLayout(a);
        today=tab("Bugün",()->refresh(false));month=tab("Bu ay",()->refresh(true));
        tabs.addView(today,new LinearLayout.LayoutParams(0,-2,1));
        tabs.addView(month,new LinearLayout.LayoutParams(0,-2,1));
        root.addView(tabs);
        CheckBox enabled=new CheckBox(a);
        enabled.setText("VPN kullanımını bu cihazda say");
        enabled.setTextColor(ink);enabled.setTextSize(14);
        SharedPreferences pref=a.getSharedPreferences("routes",Context.MODE_PRIVATE);
        enabled.setChecked(pref.getBoolean("meter10",true));
        enabled.setOnCheckedChangeListener((v,on)->{
            pref.edit().putBoolean("meter10",on).apply();
            if(AppVpn.active)Toast.makeText(a,"Seçim bir sonraki VPN oturumunda geçerli.",Toast.LENGTH_SHORT).show();
        });
        root.addView(enabled);
        list=new ListView(a);list.setDivider(new ColorDrawable(0));list.setDividerHeight(dp(6));
        list.setPadding(0,dp(8),0,dp(8));
        root.addView(list,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout actions=new LinearLayout(a);
        TextView erase=tab("Sıfırla",()->new AlertDialog.Builder(a)
            .setTitle("VPN sayaçları sıfırlansın mı?")
            .setMessage("Bugün ve bu ay için kaydedilen tüm kullanım verileri bu cihazdan silinir.")
            .setNegativeButton("Vazgeç",null)
            .setPositiveButton("Sıfırla",(d,i)->{
                AppVpn.flushUsage();
                Context c=a.getApplicationContext();
                io.execute(()->prefs(c).edit().clear().apply());
                refresh(month.isSelected());
            }).show());
        erase.setTextColor(mute);
        TextView close=tab("Kapat",dialog::dismiss);close.setTextColor(teal);
        actions.addView(erase,new LinearLayout.LayoutParams(0,-2,1));
        actions.addView(close,new LinearLayout.LayoutParams(0,-2,1));
        root.addView(actions);
        dialog.setContentView(root);
        dialog.getWindow().setBackgroundDrawable(new ColorDrawable(0));
        dialog.show();
        dialog.getWindow().setLayout((int)(a.getResources().getDisplayMetrics().widthPixels*.94),
            (int)(a.getResources().getDisplayMetrics().heightPixels*.82));
        refresh(false);
    }
    private static String size(long n){
        if(n<1000)return n+" B";
        if(n<1000000)return String.format(TR,"%.1f kB",n/1e3);
        if(n<1000000000)return String.format(TR,"%.2f MB",n/1e6);
        return String.format(TR,"%.2f GB",n/1e9);
    }
    private void refresh(boolean monthly){
        int token=++version;
        today.setSelected(!monthly);month.setSelected(monthly);
        today.setBackground(monthly?null:pill(card));month.setBackground(monthly?pill(card):null);
        today.setTextColor(monthly?mute:teal);month.setTextColor(monthly?teal:mute);
        AppVpn.flushUsage();
        Context c=a.getApplicationContext();
        io.execute(()->{
            LocalDate date=LocalDate.now();
            store(c,date,Collections.emptyMap());
            List<Row> rows=read(c,date,monthly);
            a.runOnUiThread(()->{
                if(token!=version||a.isDestroyed()||a.isFinishing()||!dialog.isShowing())return;
                list.setAdapter(new BaseAdapter(){
                    public int getCount(){return rows.size()+1;}
                    public Object getItem(int i){return i<rows.size()?rows.get(i):null;}
                    public long getItemId(int i){return i;}
                    public boolean isEnabled(int i){return false;}
                    public boolean areAllItemsEnabled(){return false;}
                    public View getView(int i,View unused,ViewGroup parent){
                        if(i==rows.size())return text((rows.size()==1?"Bu dönemde VPN trafiği yok.\n":"")+
                            "Yalnızca İki Hat VPN trafiği ölçülür. İki Hat içindeki indirmeler dahil değildir. Sistem, ortak kimlik ve tanınmayan bağlantılar Diğer içinde gösterilir. Sayaçlar yaklaşık değerlerdir ve cihazda saklanır.",13,mute,false);
                        Row row=rows.get(i);long[] n=row.n;
                        LinearLayout box=new LinearLayout(a);box.setOrientation(LinearLayout.VERTICAL);
                        box.setPadding(dp(4),dp(8),dp(4),dp(8));box.setBackground(Glass.panel(dark,dp(18),dp(1),i==0));
                        box.addView(text(row.title+"  ·  "+size(row.total()),i==0?19:16,ink,true));
                        box.addView(text("↓ "+size(n[0]+n[2])+"     ↑ "+size(n[1]+n[3]),14,mute,false));
                        if(i==0){
                            box.addView(text("Telefon Wi-Fi   "+size(n[0]+n[1]),15,teal,true));
                            box.addView(text("USB Wi-Fi   "+size(n[2]+n[3]),15,purple,true));
                        }
                        return box;
                    }
                });
            });
        });
    }
}
