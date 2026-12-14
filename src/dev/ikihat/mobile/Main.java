package dev.ikihat.mobile;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.graphics.drawable.*;
import android.hardware.usb.*;
import android.os.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import android.webkit.WebView;
import android.webkit.WebSettings;
import android.webkit.WebViewClient;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceError;
import android.webkit.CookieManager;
import android.webkit.WebStorage;
import android.webkit.RenderProcessGoneDetail;
import android.view.inputmethod.EditorInfo;
import java.net.URI;
import java.io.*;
import java.util.*;

public class Main extends Activity {
    private int NAVY=0xff10273b, MUTE=0xff4e6372, GREEN=0xff086953, MINT=0xffd8f7ec,
            BACK=0xffeff4f5, DARKRED=0xff99352d, WHITE=Color.WHITE;
    private static final int HEADER=0xff10273b;
    private boolean dark,eco,themePending;
    private int purple=0xff5145b1, purpleBg=0xffe4e5ff;
    private Glass.Chart chart;
    private ImageView logo,emblem;
    private Button[] lanesUI,fileLanes;
    private Button otherRoutes;
    private LinearLayout laneBar;
    private View diagnostics,about,advanced;
    private ProgressBar fileProgress;
    private Button filesPause;
    private static final int[] TAB_ICONS={R.drawable.ih_home,R.drawable.ih_apps,R.drawable.ih_files};
    private static final int[] DOWNLOAD_ROUTES={3,1,0};
    private int theme;
    private final String[] themes={"Sistemi izle","Açık","Koyu"};
    private boolean systemDark(){
        return (getResources().getConfiguration().uiMode&android.content.res.Configuration.UI_MODE_NIGHT_MASK)==android.content.res.Configuration.UI_MODE_NIGHT_YES;
    }
    private boolean subtle(){
        PowerManager power=getSystemService(PowerManager.class);
        return eco||power.isPowerSaveMode()||!android.animation.ValueAnimator.areAnimatorsEnabled();
    }
    private GradientDrawable glass(int radius,boolean hero){
        return Glass.panel(dark,dp(radius),Math.max(1,dp(1)),hero);
    }
    private Drawable icon(int id,int color,int size){
        Drawable d=getDrawable(id).mutate();d.setTint(color);d.setBounds(0,0,dp(size),dp(size));return d;
    }
    private void mark(TextView v,int id,int color){
        v.setCompoundDrawables(icon(id,color,21),null,null,null);v.setCompoundDrawablePadding(dp(8));
    }
    private ImageView glyph(LinearLayout parent,int id,int color,int size){
        ImageView v=new ImageView(this);v.setImageDrawable(icon(id,color,size));
        parent.addView(v,dp(size),dp(size));return v;
    }
    private Button[] segments(LinearLayout parent,boolean file){
        LinearLayout bar=row(parent,false);bar.setBackground(shade(dark?0x99071024:0xaaddE8F6,20));pad(bar,3,3);
        ((LinearLayout.LayoutParams)bar.getLayoutParams()).topMargin=dp(4);
        if(!file)laneBar=bar;
        Button[] list=new Button[3];String[] labels={"Telefon","USB","Çift hat"};
        for(int i=0;i<3;i++){
            final int index=i;
            Button item=list[i]=button(bar,labels[i],false,v->{
                if(file){modes.setSelection(DOWNLOAD_ROUTES[index]);fileSelection(DOWNLOAD_ROUTES[index]);}
                else chooseGlobal(index+1);
            });
            item.setTextSize(14);item.setMinWidth(0);pad(item,0,3);item.setMinHeight(dp(44));
            item.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1));
        }
        return list;
    }
    private void highlight(Button[] list,int selected,boolean enabled){
        for(int i=0;i<list.length;i++){
            Button v=list[i];boolean on=selected==i;
            if(v.getTag()==null||v.isSelected()!=on){
                v.setTag(on);v.setSelected(on);
                v.setBackground(on?shade(i==1?purpleBg:MINT,17):null);
                v.setTextColor(on?(i==1?purple:GREEN):MUTE);
                v.setTypeface(on?Typeface.DEFAULT_BOLD:Typeface.DEFAULT);
            }
            v.setEnabled(enabled);
        }
    }
    private void fileSelection(int mode){
        if(mode>=0&&mode<Engine.MODES.length&&pref.getInt("down",0)!=mode)pref.edit().putInt("down",mode).apply();
        for(int i=0;i<DOWNLOAD_ROUTES.length;i++)if(mode==DOWNLOAD_ROUTES[i]){
            highlight(fileLanes,i,true);set(otherRoutes,"Diğer hatlar  ▾");return;
        }
        highlight(fileLanes,-1,true);if(mode>=0&&mode<Engine.MODES.length)set(otherRoutes,Engine.MODES[mode]+"  ▾");
    }
    private Button pause,vpn,vpnAction;
    private TextView vpnInfo,liveRates,vpnRates,vpnTip;
    private static final String PERM="dev.ikihat.mobile.ALLOW_N14";
    private static final String[] TABS={"Ana ekran","Uygulamalar","Dosyalar"};
    private final Handler timer=new Handler(Looper.getMainLooper());
    private final Button[] tabs=new Button[TABS.length];
    private final View[] scroll=new View[10];
    private Engine e;
    private int tab, pending;
    private LinearLayout root,page,card;
    private TextView wifi,lan,n14,checks,usbHint,chip,session,result,measure,cap,desc;
    private EditText ssid,pass,url;
    private Button probe,quick,speed,join,disconnect,download,cancel;
    private Spinner modes,upModes,kind;
    private Button upSpeed,showName,checkAssets,scan,clear,send,cancelUp,pick;
    private EditText endpoint;
    private TextView inventory,recent,driver,waiting,selected,sendMeasure,sent;
    private ProgressBar upBar;
    private LinearLayout resultsBox;
    private CheckBox automatic;
    private List<Link.AP> lastList;
    private String autoDevice,chosenName;
    private android.net.Uri chosen;
    private boolean reading;
    private long chosenBytes;
    private SharedPreferences pref;
    private ProgressBar bar;
    private boolean bound,visible,noticeAsked;
    private int dp(int v){return Math.round(v*getResources().getDisplayMetrics().density);}
    private GradientDrawable shade(int color,int radius){
        GradientDrawable shape=new GradientDrawable();shape.setCornerRadius(dp(radius));shape.setColor(color);return shape;
    }
    private LinearLayout row(LinearLayout parent,boolean vertical){
        LinearLayout v=new LinearLayout(this);v.setOrientation(vertical?1:0);v.setGravity(Gravity.CENTER_VERTICAL);
        parent.addView(v,-1,-2);return v;
    }
    private void pad(View v,int x,int y){v.setPadding(dp(x),dp(y),dp(x),dp(y));}
    private TextView text(LinearLayout parent,String t,int size,int color,boolean bold){
        TextView v=new TextView(this);v.setText(t);v.setTextColor(color);v.setTextSize(size);v.setLineSpacing(dp(2),1);
        if(bold)v.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        pad(v,0,4);parent.addView(v,-1,-2);return v;
    }
    private TextView note(String t){return text(card,t,14,MUTE,false);}
    private TextView heading(String t){return text(card,t,19,NAVY,true);}
    private void block(String title){
        card=row(page,true);card.setBackground(glass(23,false));pad(card,16,13);
        ((LinearLayout.LayoutParams)card.getLayoutParams()).bottomMargin=dp(13);
        if(title!=null)heading(title);
    }
    private Button button(LinearLayout parent,String title,boolean filled,View.OnClickListener cb){
        Button b=new Button(this);b.setText(title);b.setTextSize(15);b.setAllCaps(false);b.setMinHeight(dp(48));
        b.setStateListAnimator(null);b.setBackground(Glass.button(dark,filled,dp(17),dp(1)));b.setTextColor(filled?(dark?HEADER:WHITE):GREEN);pad(b,10,10);
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);p.topMargin=dp(8);
        parent.addView(b,p);b.setOnClickListener(cb);return b;
    }
    private void enable(View b,boolean on){b.setEnabled(on);b.setAlpha(on?1f:0.47f);}
    private TextView line(String title){
        LinearLayout line=row(card,false);pad(line,0,6);
        TextView name=text(line,title,16,NAVY,true);
        name.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1));
        TextView value=text(line,"…",13,GREEN,true);value.setBackground(shade(BACK,10));pad(value,10,6);
        value.setLayoutParams(new LinearLayout.LayoutParams(-2,-2));return value;
    }
    private EditText field(String hint,int type){
        EditText v=new EditText(this);v.setTextColor(NAVY);v.setHintTextColor(MUTE);v.setTextSize(16);
        v.setHint(hint);v.setSingleLine();v.setInputType(type);v.setSaveEnabled(false);
        v.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        v.setBackground(shade(BACK,12));pad(v,13,13);LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);
        p.topMargin=dp(9);card.addView(v,p);return v;
    }
    private void screen(int i){
        ScrollView wrap=new ScrollView(this);scroll[i]=wrap;wrap.setFillViewport(true);
        page=new LinearLayout(this);page.setOrientation(1);pad(page,16,7);wrap.addView(page,-1,-2);
        root.addView(scroll[i],new LinearLayout.LayoutParams(-1,0,1));
    }
    private TextView title,settings,homeState,total,homeCount,phoneName,secondName,filesStatus,uploadStatus;
    private Button primary,back,activeTransfer;
    private CheckBox remember;
    private LinearLayout savedBox,appRows;
    private TextView storageNote;
    private Button grantAgain;
    private UsbDevice listedDevice;
    private List<String> shownNames;
    private Map<String,Integer> shownRules;
    private String savedChoice,pendingDevice;
    private boolean starting,dialogOpen;
    private int previousSettings,performanceParent;
    private CheckBox compatibleWifi,directBridge;
    private Button profileMode;
    private TextView profileInfo;
    private View coreCard,bridgeCard;
    private Button localTest,recommended;
    private TextView bridgeInfo;
    private TextView radioInfo;
    private Button compareUsb,usbPerformance,usbMode,coreMode,moreUsb;
    private TextView usbResult,usbGuide,usbDownload,coreInfo,coreHistory;
    private static final int[] DEST={0,5,8};
    private static final String[] HEADINGS={"İki Hat","USB Wi-Fi","İndir","Yükle","","Uygulamalar","Ayarlar","Geçmiş","Dosyalar","USB performansı"};
    private static int parentTab(int i){return i==5?1:i==2||i==3||i==4||i==7||i==8?2:0;}
    private void select(int i){
        if(tab!=4&&i==4)priorTab=tab;
        if(i==6&&tab!=6&&tab!=9)previousSettings=tab;
        if(i==9&&tab!=9)performanceParent=tab;
        if(tab==1&&i!=1&&pending==0)pass.setText("");
        boolean motion=tab!=i&&visible&&i!=4&&!subtle();
        tab=i;
        if(i!=0){emblem.animate().cancel();emblem.setRotation(0);}
        if(i==4&&web==null)openBrowser();
        if(web!=null){if(i==4&&web.getVisibility()==View.VISIBLE)web.onResume();else web.onPause();}
        head.setVisibility(i==4?View.GONE:View.VISIBLE);
        logo.setVisibility(i==0?View.VISIBLE:View.GONE);
        set(title,HEADINGS[i]);title.setTextSize(i==0?25:i==5||i==8?23:20);
        back.setVisibility(i==0||i==5||i==8?View.GONE:View.VISIBLE);
        settings.setVisibility(i==6||i==9?View.GONE:View.VISIBLE);
        for(int x=0;x<tabs.length;x++){
            boolean active=x==parentTab(i);
            tabs[x].setBackground(active?shade(MINT,24):null);
            int ink=active?GREEN:MUTE;
            tabs[x].setCompoundDrawables(null,icon(TAB_ICONS[x],ink,22),null,null);
            tabs[x].setTextColor(ink);tabs[x].setSelected(active);
        }
        for(int x=0;x<scroll.length;x++)scroll[x].setVisibility(i==x?View.VISIBLE:View.GONE);
        View showing=scroll[i];
        showing.animate().cancel();showing.setAlpha(1);showing.setTranslationY(0);
        if(motion){
            showing.setTranslationY(dp(5));showing.setAlpha(.68f);
            showing.animate().translationY(0).alpha(1).setDuration(175).start();
        }
        if(getCurrentFocus()!=null)getSystemService(android.view.inputmethod.InputMethodManager.class)
            .hideSoftInputFromWindow(getCurrentFocus().getWindowToken(),0);
        if(i==1)getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
        if(e!=null){
            e.refreshUsb();
            if(i==6&&about.getVisibility()==View.VISIBLE){listedDevice=e.attached;set(inventory,Inventory.describe(e.manager));}
        }
        render();
    }
    private TextView networkRow(String label,boolean phone,View.OnClickListener action){
        LinearLayout line=row(card,false);pad(line,0,6);
        ImageView symbol=glyph(line,phone?R.drawable.ih_wifi:R.drawable.ih_usb,phone?GREEN:purple,23);
        ((LinearLayout.LayoutParams)symbol.getLayoutParams()).rightMargin=dp(10);
        LinearLayout labelBox=row(line,true);
        labelBox.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1));
        text(labelBox,label,15,NAVY,true);
        TextView sub=text(labelBox,"",13,MUTE,false);pad(sub,0,0);sub.setMaxLines(1);sub.setEllipsize(TextUtils.TruncateAt.END);
        if(phone)phoneName=sub;else secondName=sub;
        TextView speed=text(line,"…",13,GREEN,true);speed.setBackground(shade(BACK,12));pad(speed,9,7);
        speed.setLayoutParams(new LinearLayout.LayoutParams(-2,-2));speed.setMaxWidth(dp(137));
        TextView arrow=text(line,"  ›",21,MUTE,true);arrow.setLayoutParams(new LinearLayout.LayoutParams(-2,-2));
        line.setOnClickListener(action);
        return speed;
    }
    private CheckBox allApps;
    private final class Toggle extends Drawable{
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        final boolean on;
        Toggle(boolean state){on=state;setBounds(0,0,dp(44),dp(26));}
        public void draw(Canvas c){
            paint.setColor(on?GREEN:dark?0xff42556f:0xff9cadc3);
            c.drawRoundRect(0,0,dp(44),dp(26),dp(13),dp(13),paint);
            paint.setColor(on&&dark?HEADER:Color.WHITE);
            c.drawCircle(dp(on?31:13),dp(13),dp(10),paint);
        }
        public void setAlpha(int a){paint.setAlpha(a);}
        public int getOpacity(){return PixelFormat.TRANSLUCENT;}
        public void setColorFilter(ColorFilter f){paint.setColorFilter(f);}
    }
    private void chooseGlobal(int mode){
        if(!RouteRules.all(savedRules)||mode==RouteRules.needed(savedRules))return;
        Map<String,Integer> to=RouteRules.global(mode);
        if(scopeEditable()){saveRules(to);return;}
        if(!AppVpn.active||requestedRules!=null)return;
        String unavailable=missing(to);
        if(unavailable!=null){toast(unavailable);return;}
        new AlertDialog.Builder(this).setTitle(RouteRules.lane(mode)+" seçilsin mi?")
            .setMessage("Tüm uygulamaların VPN bağlantısı yeniden başlayacak. Açık bağlantılar kesilebilir ve kısa süreliğine Android’in varsayılan ağı kullanılabilir."+
                (mode==3?" Çift hat, yeni bağlantıları iki Wi-Fi ağına dağıtır.":""))
            .setPositiveButton("Hattı değiştir",(dialog,which)->{
                if(!AppVpn.active||requestedRules!=null||missing(to)!=null){toast("Hatları tekrar kontrol et.");return;}
                AppVpn.end(this);askVpn(to);render();
            }).setNegativeButton("Vazgeç",null).show();
    }
    private boolean scopeEditable(){
        return !AppVpn.active&&!starting&&pending==0&&requestedRules==null;
    }
    private void phoneSettings(){
        try{startActivity(new Intent(android.provider.Settings.Panel.ACTION_WIFI));}
        catch(Exception ex){toast("Ayarlar → Bağlantılar → Wi-Fi");}
    }
    private boolean editingForm(){
        return url.length()+ssid.length()+pass.length()+endpoint.length()>0||chosen!=null||web!=null&&tab==4||pending!=0||starting||requestedRules!=null;
    }
    private void changeTheme(int index){
        pref.edit().putInt("theme10",index).apply();recreate();
    }
    private void themePanel(){
        new AlertDialog.Builder(this).setTitle("Görünüm").setSingleChoiceItems(themes,theme,(dialog,index)->{
            dialog.dismiss();
            if(theme==index)return;
            if(editingForm())new AlertDialog.Builder(this).setTitle("Tema değiştirilsin mi?")
                .setMessage("Açık sayfa, giriş alanları ve dosya seçimi sıfırlanır. Başlamış aktarımlar devam eder.")
                .setNegativeButton("Vazgeç",null).setPositiveButton("Değiştir",(d,w)->changeTheme(index)).show();
            else changeTheme(index);
        }).setNegativeButton("Vazgeç",null).show();
    }
    @Override public void onConfigurationChanged(android.content.res.Configuration config){
        super.onConfigurationChanged(config);
        if(theme==0&&systemDark()!=dark){
            if(editingForm())themePending=true;
            else recreate();
        }else themePending=false;
    }
    private void build(){
        root=new LinearLayout(this);root.setOrientation(1);root.setBackground(new Glass.Sky(dark));
        root.setOnApplyWindowInsetsListener((v,w)->{
            if(Build.VERSION.SDK_INT>=30){
                Insets z=w.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()|WindowInsets.Type.ime());
                v.setPadding(z.left,z.top,z.right,z.bottom);
            }
            return w;
        });
        head=row(root,false);pad(head,16,8);
        logo=new ImageView(this);logo.setImageResource(R.drawable.ih_logo);head.addView(logo,dp(39),dp(32));
        back=button(head,"←",false,v->onBackPressed());back.setMinWidth(0);back.setTextSize(20);pad(back,0,0);
        back.setBackground(null);back.setTextColor(NAVY);back.setContentDescription("Geri");
        back.setLayoutParams(new LinearLayout.LayoutParams(dp(42),dp(46)));
        title=text(head,"İki Hat",26,NAVY,true);title.setTypeface(Typeface.DEFAULT_BOLD);title.setSingleLine();title.setEllipsize(TextUtils.TruncateAt.END);
        title.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1));pad(title,5,3);
        settings=text(head,"Ayarlar",14,NAVY,true);settings.setBackground(glass(23,false));
        settings.setLayoutParams(new LinearLayout.LayoutParams(dp(46),dp(46)));pad(settings,0,0);
        settings.setTextColor(Color.TRANSPARENT);settings.setContentDescription("Ayarlar");
        settings.setForeground(new InsetDrawable(icon(R.drawable.ih_gear,NAVY,23),dp(11)));
        settings.setGravity(Gravity.CENTER);settings.setOnClickListener(v->select(6));

        screen(0);
        savedRules=RouteRules.read(this);
        block(null);
        card.setBackground(glass(26,true));pad(card,17,13);
        LinearLayout hero=row(card,false);
        LinearLayout info=row(hero,true);info.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1));
        homeState=text(info,"Hatlar kontrol ediliyor",14,GREEN,true);
        total=text(info,"",32,NAVY,true);total.setTypeface(Typeface.DEFAULT_BOLD);
        emblem=glyph(hero,R.drawable.ih_power,GREEN,46);pad(emblem,10,10);emblem.setBackground(glass(23,false));
        homeCount=text(card,"",13,MUTE,false);
        chart=new Glass.Chart(this,dark);card.addView(chart,-1,dp(53));chart.setVisibility(View.GONE);
        card.setOnClickListener(v->Usage.show(this,dark));
        block(null);pad(card,14,5);
        wifi=networkRow("Telefon Wi-Fi",true,v->phoneSettings());
        View divider=new View(this);divider.setBackgroundColor(dark?0x586a8298:0x4a7898aa);card.addView(divider,-1,dp(1));
        n14=networkRow("USB Wi-Fi",false,v->select(1));
        block(null);
        LinearLayout scope=card;pad(scope,13,7);
        allApps=new CheckBox(this);allApps.setText("Tüm uygulamalar");allApps.setTextColor(NAVY);
        allApps.setTextSize(16);allApps.setMinHeight(dp(45));
        allApps.setButtonDrawable(null);allApps.setGravity(Gravity.CENTER_VERTICAL);
        scope.addView(allApps,new LinearLayout.LayoutParams(-1,-2));
        allApps.setOnClickListener(v->{
            if(scopeEditable())saveRules(allApps.isChecked()?RouteRules.global(FlowRouter.BOTH):RouteRules.selected(this));
            else render();
        });
        lanesUI=segments(scope,false);
        primary=button(page,"Başlat",true,v->primaryAction());
        primary.setTextSize(18);primary.setMinHeight(dp(58));
        ((LinearLayout.LayoutParams)primary.getLayoutParams()).topMargin=0;
        desc=text(page,"",14,MUTE,false);desc.setGravity(Gravity.CENTER);pad(desc,10,12);
        activeTransfer=button(page,"",false,v->{if(e!=null)select(e.uploading&&!e.working?3:2);});

        screen(5);
        block("Uygulama hatları");
        vpnInfo=text(card,"",15,GREEN,true);
        vpnRates=text(card,"",14,NAVY,false);vpnRates.setBackground(shade(BACK,12));pad(vpnRates,10,9);
        vpn=button(card,"Uygulama ve hat seç",true,v->apps());
        vpnAction=button(card,"",false,v->{
            if(AppVpn.active){AppVpn.end(this);render();return;}
            savedRules=RouteRules.read(this);
            if(savedRules.isEmpty())pickRules();else reviewRules(savedRules);
        });
        vpnTip=note("");updateVpn();
        mark(button(card,"Veri kullanımı",false,v->Usage.show(this,dark)),R.drawable.ih_chart,GREEN);
        appRows=row(page,true);

        screen(8);
        block("İndirmeler");
        filesStatus=text(card,"",15,GREEN,true);
        fileProgress=progress();
        filesPause=button(card,"Duraklat",false,v->{if(e!=null&&e.working){e.paused=!e.paused;render();}});
        filesPause.setVisibility(View.GONE);fileProgress.setVisibility(View.GONE);
        mark(button(card,"Bağlantıdan indir ve sırayı gör",true,v->select(2)),R.drawable.ih_down,dark?HEADER:WHITE);
        mark(button(card,"Tarayıcıyı aç",false,v->select(4)),R.drawable.ih_globe,GREEN);
        mark(button(card,"İndirilenler klasörü",false,v->{try{startActivity(new Intent(DownloadManager.ACTION_VIEW_DOWNLOADS));}catch(Exception err){toast("Dosyalar → İndirilenler → İki Hat");}}),R.drawable.ih_files,GREEN);
        block("Yükleme");
        uploadStatus=note("");
        mark(button(card,"Dosya yükle",false,v->select(3)),R.drawable.ih_up,GREEN);
        mark(button(page,"Aktarım geçmişi",false,v->select(7)),R.drawable.ih_clock,GREEN);

        screen(7);
        block("Son aktarımlar");
        note("Son 10 işlem bu cihazda saklanır. Dosya adları ve adresleri geçmişe yazılmaz.");
        recent=note("");
        button(card,"Geçmişi temizle",false,v->{if(e!=null){e.clearHistory();render();}});

        block("Yarım indirmeler");
        note("Uygun dosyalarda aynı bağlantıyı tek hatla tekrar başlat. En fazla üç yarım indirme, 24 saat boyunca devam etmek için kullanılabilir.");
        button(card,"Yarım dosyaları sil",false,v->{
            if(e==null||e.working){toast("Önce indirme bitsin.");return;}
            new AlertDialog.Builder(this).setTitle("Yarım dosyalar silinsin mi?")
                .setMessage("Tamamlanan dosyalar korunur. Yarım indirmelere baştan başlaman gerekir.")
                .setNegativeButton("Vazgeç",null).setPositiveButton("Sil",(dialog,which)->{
                    if(e!=null&&!e.working)toast(Save.clearPartials(this)?"Yarım dosyalar silindi.":"Bazı dosyalar silinemedi.");
                }).show();
        });

        screen(6);
        block("Tercihler");
        note("İki Hat 10.0  ·  Deneysel");
        button(card,"Tema  ·  "+themes[theme],false,v->themePanel());
        CheckBox savePower=new CheckBox(this);savePower.setText("Pil tasarrufu");savePower.setTextColor(NAVY);
        savePower.setMinHeight(dp(48));savePower.setChecked(eco);card.addView(savePower,-1,-2);
        savePower.setOnCheckedChangeListener((v,on)->{eco=on;pref.edit().putBoolean("eco10",on).apply();});
        note("Hareketleri azaltır ve ekranı daha seyrek günceller.");
        if(Build.VERSION.SDK_INT>=33)button(card,"Hızlı ayarlara ekle",false,v->QuickTile.pin(this));
        button(card,"Veri kullanımı",false,v->Usage.show(this,dark));
        block("Bağlantılar");
        button(card,"USB performansı",true,v->select(9));
        button(card,"USB Wi-Fi ve kayıtlı ağlar",false,v->select(1));
        showName=button(card,"Bağlı Wi-Fi adını göster",false,v->readName());
        automatic=new CheckBox(this);automatic.setText("USB Wi-Fi ekranında izinli adaptörle ağları tara");
        automatic.setTextSize(14);automatic.setTextColor(NAVY);
        automatic.setChecked(pref.getBoolean("autoscan",true));card.addView(automatic,-1,-2);
        automatic.setOnCheckedChangeListener((v,on)->{pref.edit().putBoolean("autoscan",on).apply();if(on)autoDevice=null;});
        CheckBox autoJoin=new CheckBox(this);autoJoin.setText("USB takılınca son kayıtlı ağa bağlan");
        autoJoin.setTextColor(NAVY);autoJoin.setTextSize(14);autoJoin.setMinHeight(dp(48));
        autoJoin.setChecked(pref.getBoolean("attach10",false));card.addView(autoJoin,-1,-2);
        autoJoin.setOnCheckedChangeListener((v,on)->{
            pref.edit().putBoolean("attach10",on).apply();
            if(e!=null)e.pendingAttach=on&&e.attached!=null;
        });
        note("Android izin verdiğinde son kayıtlı ağı dener. VPN ayrıca başlatılır.");
        advanced=button(page,"Gelişmiş ayarlar  ▾",false,v->{
            boolean reveal=diagnostics.getVisibility()!=View.VISIBLE;
            diagnostics.setVisibility(reveal?View.VISIBLE:View.GONE);about.setVisibility(reveal?View.VISIBLE:View.GONE);
            set((Button)v,reveal?"Gelişmiş ayarlar  ▴":"Gelişmiş ayarlar  ▾");
            if(reveal&&e!=null)set(inventory,Inventory.describe(e.manager));
        });
        block("Hatları karşılaştır");diagnostics=card;diagnostics.setVisibility(View.GONE);
        lan=line("Ethernet");
        checks=text(card,"",15,GREEN,true);
        quick=button(card,"İnterneti test et",true,v->{if(e!=null){e.test(false);render();}});
        speed=button(card,"İndirme hızlarını ölç",false,v->{if(e!=null){e.test(true);render();}});
        upSpeed=button(card,"Yükleme hızlarını ölç",false,v->{if(e!=null){e.probeAll(2);render();}});
        note("İnternet testi Google’a küçük bir istek gönderir. Hız ölçümü her bağlı hatta Cloudflare’dan 2 MB indirir veya 1 MB boş test verisi gönderir.");
        note("Yerel köprü testi telefonla sanal sistem arasındaki aktarımı ölçer. İnternet kullanmaz. USB sinyali gösterilirse −50 dBm, −80 dBm’den daha güçlüdür.");
        block("Cihaz ve sürücüler");about=card;about.setVisibility(View.GONE);cap=note("");
        driver=note("");chip=text(card,"",14,NAVY,false);
        probe=button(card,"Yalnızca çipi kontrol et",false,v->authorize(1));
        checkAssets=button(card,"Paket bütünlüğünü doğrula",false,v->{if(e!=null){e.verifyAssets();render();}});
        inventory=note("");
        button(card,"Tanı raporunu kopyala",false,v->copyReport());
        note("Rapora ağ adları, parolalar, dosya adları ve bağlantı adresleri eklenmez.");
        button(card,"Lisanslar",false,v->licenses());

        screen(9);
        block("USB profili");
        profileInfo=text(card,"",15,GREEN,true);
        profileMode=button(card,"Profil seç",false,v->{
            if(e==null)return;
            String[] list=Build.VERSION.SDK_INT>=30?Engine.PROFILES:Arrays.copyOf(Engine.PROFILES,2);
            new AlertDialog.Builder(this).setTitle("USB profili")
                .setSingleChoiceItems(list,e.usbProfile(),(dialog,index)->{
                    pref.edit().putInt("usbProfile9",index).apply();
                    dialog.dismiss();render();
                    toast(e.opening||e.online()?"Uygulamak için USB Wi-Fi’yi kesip tekrar bağlan.":"Sonraki USB bağlantısında uygulanacak.");
                }).setNegativeButton("Vazgeç",null).show();
        });
        note(Build.VERSION.SDK_INT>=30?
            "ARM64 ve toplu alım deneyseldir. Hız düşerse veya bağlantı kesilirse 8.0 uyumlu profili seç.":
            "Toplu alım deneyseldir. ARM64 profili Android 11 ve üzerini gerektirir.");
        block("USB hız testi");
        usbResult=text(card,"",16,GREEN,true);
        usbResult.setTextIsSelectable(true);
        usbGuide=note("");
        compareUsb=button(card,"Testi başlat  ·  6 MB",true,v->{
            if(e==null)return;
            if(e.usbTest!=null)e.cancelUsbTest();
            else if(e.online())e.compareUsb();
            else select(1);
            render();
        });
        final String sample="https://speed.cloudflare.com/__down?bytes=30000000";
        Button sampleButton=button(card,"USB ile dosya indir  ·  30 MB",false,v->{
            if(e==null||!e.online()){toast("Önce USB Wi-Fi’ye bağlan.");return;}
            if(e.working||e.testing||e.uploading){toast("Önce mevcut işlemin bitmesini bekle.");return;}
            String reply=e.enqueue(1,sample);
            if(e.working){notifyPermission();select(2);}
            toast(reply);render();
        });
        sampleButton.setOnLongClickListener(v->{
            getSystemService(android.content.ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Cloudflare",sample));
            toast("30 MB dosya adresi kopyalandı.");
            return true;
        });
        note("Cloudflare’dan tek bağlantıyla İndirilenler → İki Hat klasörüne kaydeder. Aynı adresi başka uygulamada denemek için düğmeye basılı tut.");
        localTest=button(card,"Yerel köprüyü ölç",false,v->{
            if(e!=null&&e.online()){e.compareUsb(true);render();}
        });
        moreUsb=button(card,"Test ayrıntıları",false,v->usbReport());
        note("Hız testi Cloudflare’dan 6 MB indirir. Yerel ölçüm internet kullanmaz.");
        coreHistory=note("");
        block("USB köprüsü");bridgeCard=card;
        directBridge=new CheckBox(this);
        directBridge.setText("Doğrudan aktarım");
        directBridge.setTextSize(16);directBridge.setTextColor(NAVY);
        directBridge.setMinHeight(dp(48));directBridge.setSaveEnabled(false);
        directBridge.setChecked(pref.getBoolean("directBridge",true));
        card.addView(directBridge,-1,-2);
        bridgeInfo=text(card,"",14,GREEN,true);
        directBridge.setOnCheckedChangeListener((v,on)->{
            pref.edit().putBoolean("directBridge",on).apply();
            render();
        });
        note("USB verisi daha kısa bir yoldan taşınır. Sorun yaşarsan kapatıp yeniden bağlan.");
        recommended=button(card,"Önerilen ayarları seç",false,v->{
            pref.edit().putBoolean("directBridge",true).putBoolean("singleHt",false).putInt("usbCores",1).apply();
            directBridge.setChecked(true);compatibleWifi.setChecked(false);render();
            toast("Doğrudan aktarım, Standart ve 1 çekirdek seçildi. Sonraki bağlantıda uygulanır.");
        });
        block("USB Wi-Fi ayarı");
        compatibleWifi=new CheckBox(this);
        compatibleWifi.setText("Uyumluluk modu");
        compatibleWifi.setTextSize(16);compatibleWifi.setTextColor(NAVY);
        compatibleWifi.setMinHeight(dp(48));compatibleWifi.setSaveEnabled(false);
        compatibleWifi.setChecked(pref.getBoolean("singleHt",false));
        card.addView(compatibleWifi,-1,-2);
        compatibleWifi.setOnCheckedChangeListener((v,on)->{
            pref.edit().putBoolean("singleHt",on).apply();
            render();
        });
        radioInfo=text(card,"",14,GREEN,true);
        note("Sinyal güçlüyken hız düşükse dene. 802.11n için tek kablosuz akış kullanır. Hız düşerse kapat.");
        block("Sanal işlemci");coreCard=card;
        coreInfo=note("");
        coreMode=button(card,"Çekirdek seç",false,v->{
            if(e==null)return;
            new AlertDialog.Builder(this).setTitle("USB için sanal çekirdek")
                .setSingleChoiceItems(new String[]{"1 çekirdek","2 çekirdek"},e.usbCores()-1,(dialog,index)->{
                    pref.edit().putInt("usbCores",index+1).apply();
                    dialog.dismiss();render();
                }).setNegativeButton("Vazgeç",null).show();
        });
        note("Hızlar yakınsa 1 çekirdekte kal. İki çekirdek daha fazla pil kullanabilir.");
        block("İki Hat indirmeleri");
        usbDownload=text(card,"",16,GREEN,true);
        usbMode=button(card,"İndirme modu",false,v->{
            if(e==null)return;
            new AlertDialog.Builder(this).setTitle("USB indirme modu")
                .setSingleChoiceItems(Engine.USB_MODES,e.usbMode(),(dialog,index)->{
                    pref.edit().putInt("usbMode",index).apply();dialog.dismiss();render();
                }).setNegativeButton("Vazgeç",null).show();
        });
        note("Otomatik mod tek bağlantıyla başlar. Dört bağlantı testte avantaj sağlarsa bu oturumda uygun dosyaları paralel indirir.");
        note("İki Hat’ta yalnız USB seçilen yeni indirmeler için geçerlidir. Paralel indirme en az 8 MiB ve sunucu desteği gerektirir. Tek bağlantıya dönülürse veri kullanımı artabilir.");
        block("Sonuçları okuma");
        note("İlk satırlar internet hızını MB/sn olarak gösterir. Adaptörün anlık kablosuz bağlantı hızı Mb/sn ile ölçülür. 8 megabit 1 megabayttır.");
        note("Tekrar ve başarısız sayıları gönderime aittir. Alımda atılan çerçeveler farklı nedenlerden kaynaklanabilir. Bu sayı tek başına internet paket kaybı oranını vermez.");

        screen(1);
        block("İkinci bağlantı");
        usbHint=note("Adaptörü dock’a tak.");
        session=text(card,"",15,GREEN,true);
        grantAgain=button(card,"İzin ver ve bağlan",true,v->{
            if(e!=null&&grantNeeded()){savedChoice=e.retry.target();authorize(4);}
        });
        usbPerformance=button(card,"USB performansı",true,v->select(9));
        disconnect=button(card,"Bağlantıyı kes",false,v->stopUsb());disconnect.setTextColor(DARKRED);
        savedBox=row(card,true);
        storageNote=text(card,"",14,DARKRED,false);storageNote.setOnClickListener(v->storageOptions());
        scan=button(card,"İzin ver ve ağları tara",true,v->{
            if(e==null)return;
            if(e.choosing())e.command(null,null);else authorize(3);
        });
        resultsBox=row(card,true);
        block("Ağa bağlan");
        note("Bir ağ seç veya adını gir. 2,4 GHz WPA2 Kişisel gerekir.");
        ssid=field("Ağ adı",InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        pass=field("Wi-Fi parolası",InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        pass.setImeOptions(EditorInfo.IME_ACTION_DONE|EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        remember=new CheckBox(this);remember.setText("Bu ağı hatırla");remember.setTextColor(NAVY);remember.setTextSize(15);
        remember.setSaveEnabled(false);card.addView(remember,-1,dp(48));
        note("Seçersen ağ adı ve erişim anahtarı bu telefonda şifreli saklanır. Adaptörü tekrar takınca aynı ağ denenir.");
        join=button(card,"Bağlan",true,v->authorize(2));
        screen(2);
        block("Dosya indir");
        button(card,"Tarayıcıdan dosya bul",false,v->select(4));

        url=field("https://…",InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);
        url.setHint("Dosya bağlantısı  ·  https://…");
        fileLanes=segments(card,true);
        otherRoutes=button(card,"Diğer hatlar  ▾",false,v->{
            new AlertDialog.Builder(this).setTitle("İndirme hattı").setSingleChoiceItems(Engine.MODES,modes.getSelectedItemPosition(),(dialog,pos)->{
                modes.setSelection(pos);fileSelection(pos);dialog.dismiss();
            }).setNegativeButton("Vazgeç",null).show();
        });
        modes=choose("İndirme hattı",Engine.MODES,"down",0);
        modes.setVisibility(View.GONE);
        fileSelection(modes.getSelectedItemPosition());
        download=button(card,"İndirmeyi başlat",true,v->{
            if(e==null)return;
            String reply=e.enqueue(modes.getSelectedItemPosition(),url.getText().toString());
            if(e.working){notifyPermission();if(reply.startsWith("Sıraya")||reply.startsWith("İndirme başlatıldı"))url.setText("");}
            toast(reply);render();
        });
        block("Aktarım");
        liveRates=text(card,"",14,GREEN,true);
        bar=progress();measure=text(card,"",15,GREEN,true);measure.setTextIsSelectable(true);result=note("");result.setTextIsSelectable(true);
        pause=button(card,"Duraklat",false,v->{if(e!=null){e.paused=!e.paused;render();}});
        cancel=button(card,"Geçerli indirmeyi durdur",false,v->{if(e!=null){e.stopping=true;render();}});cancel.setTextColor(DARKRED);
        button(card,"İndirilenler klasörünü aç",false,v->{try{startActivity(new Intent(DownloadManager.ACTION_VIEW_DOWNLOADS));}catch(Exception err){toast("Dosyalar → İndirilenler → İki Hat");}});
        block("İndirme sırası");waiting=note("");
        clear=button(card,"Bekleyenleri kaldır",false,v->{if(e!=null){e.queue.clear();render();}});
        block("Hangi hat?");
        note("Kesilirse aynı adresi tek hatla yeniden başlat. Uygun dosyalar kaldığı yerden devam eder.");
        note("Tarayıcıda gezinirken ikinci hattı kullanmak için Yalnız USB Wi-Fi seç. İki hattı aynı dosyada kullanmak için Wi-Fi + USB Wi-Fi seç. Sunucu HTTP aralıklarını ve güçlü ETag doğrulamasını desteklemeli.");
        note("Dosya İndirilenler → İki Hat klasörüne kaydedilir. İki kopyaya yetecek alan bırak. USB ile yalnızca HTTPS 443 kullanılabilir.");

        screen(3);
        block("Dosya yükle");
        selected=note("Yalnızca seçtiğin dosya gönderilir.");
        pick=button(card,"Telefondan dosya seç",false,v->{
            try{startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),41);}
            catch(Exception ex){toast("Dosya seçici açılamadı.");}
        });
        endpoint=field("https://… yükleme adresi",InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);
        upModes=choose("Yükleme hattı",Engine.SEND_MODES,"up",0);
        kind=choose("Sunucunun istediği yöntem",new String[]{"PUT  ·  Dosyanın kendisi","POST  ·  Form dosyası"},"method",0);
        send=button(card,"Gönderimi gözden geçir",true,v->confirmUpload());
        block("Gönderim");upBar=progress();
        sendMeasure=text(card,"",15,GREEN,true);sent=note("");
        cancelUp=button(card,"Gönderimi iptal et",false,v->{if(e!=null)e.stopUp=true;});cancelUp.setTextColor(DARKRED);
        block("Hedef adresi");
        note("Dosya kabul eden güvendiğin bir HTTPS adresi gerekir. PUT için örneğin imzalı bir yükleme bağlantısı kullan. POST tek dosyayı file alanında gönderir.");
        note("Yükleme ve indirme aynı anda farklı hatlarda çalışabilir. Bu seçimler yalnızca İki Hat içindeki aktarımları etkiler. USB hattı telefonun VPN bağlantısını kullanmaz.");
        browser=new LinearLayout(this);
        browser.setOrientation(LinearLayout.VERTICAL);
        root.addView(browser,new LinearLayout.LayoutParams(-1,0,1));
        scroll[4]=browser;
        LinearLayout nav=row(root,false);pad(nav,5,5);nav.setBackground(glass(33,false));
        LinearLayout.LayoutParams dock=(LinearLayout.LayoutParams)nav.getLayoutParams();
        dock.setMargins(dp(12),dp(4),dp(12),dp(9));
        for(int i=0;i<TABS.length;i++){
            int index=i;
            Button b=tabs[i]=button(nav,TABS[i],false,v->select(DEST[index]));pad(b,0,3);
            b.setTextSize(12);b.setMaxLines(1);b.setMinWidth(0);b.setGravity(Gravity.CENTER);b.setCompoundDrawablePadding(dp(2));
            b.setLayoutParams(new LinearLayout.LayoutParams(0,dp(54),1));
        }
        setContentView(root);select(0);
    }
    private Spinner choose(String title,String[] entries,String key,int start){
        TextView t=text(card,title+"    ▾",14,GREEN,true);if("down".equals(key))t.setVisibility(View.GONE);t.setPadding(0,dp(14),0,0);
        Spinner spin=new Spinner(this);spin.setBackground(shade(BACK,12));spin.setContentDescription(title);
        spin.setAdapter(new ArrayAdapter<String>(this,android.R.layout.simple_spinner_dropdown_item,entries));
        LinearLayout.LayoutParams mp=new LinearLayout.LayoutParams(-1,dp(52));mp.topMargin=dp(6);card.addView(spin,mp);
        int idx=pref.getInt(key,start);spin.setSelection(idx>=0&&idx<entries.length?idx:start);
        spin.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){
            public void onNothingSelected(AdapterView<?> a){}
            public void onItemSelected(AdapterView<?> a,View v,int pos,long id){pref.edit().putInt(key,pos).apply();if("down".equals(key))fileSelection(pos);}
        });
        return spin;
    }
    private ProgressBar progress(){
        ProgressBar v=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        v.setMax(100);card.addView(v,-1,dp(15));return v;
    }
    private void readName(){
        if(checkSelfPermission("android.permission.ACCESS_FINE_LOCATION")==PackageManager.PERMISSION_GRANTED){
            try{startActivity(new Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS));}
            catch(Exception ex){toast("Ağ adını görmek için konum hizmetini aç.");}
            return;
        }
        new AlertDialog.Builder(this).setTitle("Bağlı Wi-Fi adını göster")
            .setMessage("Android, telefonun bağlı olduğu Wi-Fi adını okumak için hassas konum izni ister. Uygulama GPS konumunu okumaz. Ağ adını görmeden de dosya aktarabilirsin.")
            .setNegativeButton("Vazgeç",null).setPositiveButton("İzin iste",(v,w)->
             requestPermissions(new String[]{"android.permission.ACCESS_COARSE_LOCATION","android.permission.ACCESS_FINE_LOCATION"},9)).show();
    }
    private void confirmUpload(){
        if(e==null||e.uploading)return;
        final android.net.Uri source=chosen;
        final String title=chosenName,to=endpoint.getText().toString().trim();
        final int which=upModes.getSelectedItemPosition();
        final boolean multi=kind.getSelectedItemPosition()==1;
        final long len=chosenBytes;
        if(source==null){toast("Önce göndermek istediğin dosyayı seç.");return;}
        if(!Engine.valid(to)){toast("Geçerli bir HTTPS yükleme adresi gir.");return;}
        try{
            java.net.URL parsed=new java.net.URL(to);
            if(to.contains("\\")||!parsed.toURI().isAbsolute()||parsed.toURI().getHost()==null)throw new IOException();
            String host=parsed.getAuthority();
            new AlertDialog.Builder(this).setTitle("Bu dosya gönderilsin mi?")
               .setMessage(title+"\n"+(len<0?"Boyut bilinmiyor":Engine.bytes(len))+"\n\nHedef sunucu\n"+host+"\n\n"+
                   Engine.SEND_MODES[which]+"  ·  "+(multi?"POST":"PUT")+"\n\nYalnızca güvendiğin bir sunucuya gönder. PUT mevcut dosyanın üzerine yazabilir.")
               .setNegativeButton("Vazgeç",null).setPositiveButton("Gönder",(v,w)->{
                   if(e!=null&&!e.uploading){
                      e.send(which,source,title,len,to,multi);
                      if(e.uploading)notifyPermission();
                      render();
                   }
               }).show();
        }catch(Exception bad){toast("Hedef adresi doğrulanamadı.");}
    }
    private void startRules(){
        if(savedRules.isEmpty()||AppVpn.active||requestedRules!=null)return;
        Map<String,Integer> actual=RouteRules.read(this);
        if(!actual.equals(savedRules)){savedRules=actual;if(actual.isEmpty()){select(5);return;}}
        String approved=pref.getString("approvedRules","");
        if(approved.equals(new TreeMap<>(actual).toString())&&missing(actual)==null)askVpn(actual);
        else reviewRules(actual);
    }
    private void cancelStart(){
        starting=false;requestedRules=null;pending=0;pendingDevice=null;savedChoice=null;
        if(usbGrant!=null){usbGrant.cancel();usbGrant=null;}
    }
    private void stopUsb(){
        cancelStart();
        if(e!=null){
            if(e.attached!=null)autoDevice=e.attached.getDeviceName();
            e.endUSB();
        }
        pass.setText("");render();
    }
    private void stopSession(){
        Runnable stop=()->{if(AppVpn.active)AppVpn.end(this);stopUsb();};
        if(e.working||e.uploading)new AlertDialog.Builder(this).setTitle("Bağlantılar kapatılsın mı?")
            .setMessage("USB kullanan aktarımlar yarıda kalabilir. VPN kapatılınca uygulamalar Android’in varsayılan ağına döner.")
            .setPositiveButton("Durdur",(d,w)->stop.run()).setNegativeButton("Vazgeç",null).show();
        else stop.run();
    }
    private boolean needsPhone(){return (RouteRules.needed(savedRules)&FlowRouter.PHONE)!=0;}
    private boolean needsUsb(){return savedRules.isEmpty()||(RouteRules.needed(savedRules)&FlowRouter.USB)!=0;}
    private boolean grantNeeded(){return e.waitingUsb()&&e.attached!=null&&!e.manager.hasPermission(e.attached);}
    private void primaryAction(){
        if(e==null)return;
        e.refreshUsb();
        if(grantNeeded()){savedChoice=e.retry.target();authorize(4);return;}
        if(e.choosing()&&!AppVpn.active){select(1);return;}
        if(AppVpn.active){AppVpn.end(this);render();return;}
        if(starting||e.waitingUsb()||e.unlocking||pending!=0){stopSession();return;}
        if(e.opening&&(!e.online()||savedRules.isEmpty())){stopSession();return;}
        if(needsPhone()&&e.wifi==null){phoneSettings();return;}
        if(!needsUsb()||e.online()){if(savedRules.isEmpty())select(5);else startRules();return;}
        if(e.attached==null){select(1);return;}
        if(!e.verified){select(6);if(about.getVisibility()!=View.VISIBLE)advanced.performClick();return;}
        starting=true;
        if(e.vault.names.isEmpty()){
            authorize(3);select(1);
        }else{
            savedChoice=e.vault.names.get(0);authorize(4);
        }
    }
    private void completeStart(){
        if(!starting||pending!=0||e.unlocking||!visible||!hasWindowFocus())return;
        if(e.online()){
            starting=false;
            if(tab==1)select(0);
            startRules();
        }else if(!e.opening&&!e.waitingUsb()){
            starting=false;
            if(tab==0)select(1);
        }
    }
    private void privateDialog(AlertDialog d){
        d.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        d.show();
    }
    private void storageOptions(){
        if(e==null||e.vault.error.isEmpty())return;
        privateDialog(new AlertDialog.Builder(this).setTitle("Kayıtlı ağlar")
            .setMessage(e.vault.error)
            .setPositiveButton("Tekrar dene",(d,w)->{if(e!=null)e.vault.load();})
            .setNegativeButton("Vazgeç",null)
            .setNeutralButton("Kayıtları sil",(d,w)->forgetNetwork(null)).create());
    }
    private void forgetNetwork(String name){
        privateDialog(new AlertDialog.Builder(this).setTitle(name==null?"Tüm kayıtlar silinsin mi?":"Bu ağı unut?")
            .setMessage((name==null?"Tüm USB ağlarının kayıtları silinecek.":name+" ağının kaydı silinecek.")+
                " Bağlanmak için parolayı tekrar girmen gerekir. Açık bağlantı kapanmaz.")
            .setNegativeButton("Vazgeç",null).setPositiveButton("Sil",(d,w)->{
                if(e==null)return;
                if(Objects.equals(name,savedChoice)||name==null)cancelStart();
                e.forget(name);pass.setText("");remember.setChecked(false);
                if(name==null||name.equals(ssid.getText().toString()))ssid.setText("");
            }).create());
    }
    private void editNetwork(String name,boolean saved){
        if(e==null)return;
        ssid.setText(name);pass.setText("");remember.setChecked(saved);
        pass.requestFocus();pass.post(()->{
            ((ScrollView)scroll[1]).smoothScrollTo(0,((View)ssid.getParent()).getTop());
            getSystemService(android.view.inputmethod.InputMethodManager.class).showSoftInput(pass,0);
        });
    }
    private void profile(String name){
        if(e==null)return;
        boolean busy=e.opening&&!e.choosing()||e.waitingUsb()||e.unlocking;
        String[] choices=busy?new String[]{"Unut"}:new String[]{"Bağlan","Parolayı değiştir","Unut"};
        privateDialog(new AlertDialog.Builder(this).setTitle(name).setItems(choices,(d,which)->{
            if(e==null)return;
            if(busy||which==2){forgetNetwork(name);return;}
            if(which==0){savedChoice=name;authorize(4);}
            else editNetwork(name,true);
        }).setNegativeButton("Kapat",null).create());
    }
    private void showSaved(){
        List<String> names=e.vault.names;
        if(shownNames!=names){
            shownNames=names;
            savedBox.removeAllViews();
            if(!names.isEmpty()){
                text(savedBox,"Kayıtlı ağlar",15,NAVY,true);
                for(String name:names){
                    Button b=button(savedBox,name+"    ›",false,v->profile(name));
                    b.setMaxLines(2);b.setEllipsize(TextUtils.TruncateAt.END);
                    b.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
                }
            }
        }
        String err=e.vault.error;
        storageNote.setVisibility(err.isEmpty()?View.GONE:View.VISIBLE);
        if(!err.isEmpty())set(storageNote,err+"  ·  Seçenekler");
    }
    private void ruleRows(){
        if(Objects.equals(shownRules,savedRules))return;
        Map<String,Integer> snapshot=new TreeMap<>(savedRules);
        shownRules=snapshot;appRows.removeAllViews();
        if(snapshot.isEmpty()||RouteRules.all(snapshot))return;
        AppPicker.populate(this,appRows,dark,snapshot,updated->{
            if(shownRules!=snapshot||!savedRules.equals(snapshot))return;
            if(AppVpn.active)new AlertDialog.Builder(this).setTitle("VPN durdurulsun mu?")
                .setMessage("Hat değişimi için VPN kapatılır. Uygulamalar Android’in varsayılan ağına döner.")
                .setNegativeButton("Vazgeç",null).setPositiveButton("Durdur ve düzenle",(d,w)->{
                    AppVpn.end(this);render();reviewRules(updated);
                }).show();
            else if(scopeEditable()){saveRules(updated);toast("Seçimler kaydedildi.");}
        });
    }
    private Map<String,Integer> savedRules,requestedRules;
    private void apps(){
        if(RouteRules.all(savedRules)){select(0);return;}
        if(AppVpn.active){
            new AlertDialog.Builder(this).setTitle("Yönlendirme durdurulsun mu?")
                .setMessage("Kuralları düzenlemek için önce VPN kapatılır. Uygulamalar Android’in varsayılan bağlantısına döner.")
                .setNegativeButton("Vazgeç",null).setPositiveButton("Durdur ve düzenle",(d,w)->{
                    AppVpn.end(this);render();pickRules();
                }).show();
        }else pickRules();
    }
    private void pickRules(){
        savedRules=RouteRules.read(this);
        AppPicker.show(this,dark,e!=null&&e.wifi!=null,e!=null&&e.online(),savedRules,this::reviewRules);
    }
    private void saveRules(Map<String,Integer> rules){
        if(!savedRules.equals(rules))pref.edit().remove("approvedRules").apply();
        savedRules=new TreeMap<>(rules);
        RouteRules.save(this,savedRules);render();
    }
    private String missing(Map<String,Integer> rules){
        int need=RouteRules.needed(rules);
        if((need&FlowRouter.PHONE)!=0&&(e==null||e.wifi==null))return "Önce telefonun Wi-Fi ağına bağlan.";
        if((need&FlowRouter.USB)!=0&&(e==null||!e.online()))return "Önce USB Wi-Fi ağına bağlan.";
        return null;
    }
    private void reviewRules(Map<String,Integer> rules){
        if(rules.isEmpty()){
            saveRules(rules);toast("Uygulama seçimleri temizlendi.");return;
        }
        String issue=missing(rules);
        String info=RouteRules.summary(rules)+"\n\n";
        if(rules.containsValue(FlowRouter.BOTH))info+="Çift hat, yeni bağlantıları iki Wi-Fi ağına dağıtır. Tek bağlantı aynı hatta kalır. İki farklı IP bazı sitelerde oturumu etkileyebilir.\n\n";
        if(RouteRules.all(rules))info+="Bu profildeki tüm uygulamalar ve sonradan kurdukların için geçerlidir. İki Hat kendi bağlantılarını ayrı yönetir. IPv4 TCP ve UDP trafiği yönlendirilir. Başka bir VPN kapanabilir. Ek şifreleme yoktur. Bu mod açıkken kişisel uygulama seçimlerin saklanır.";
        else info+="Yalnız seçilen uygulamaların IPv4 TCP ve UDP trafiği yönlendirilir. Sistem DNS istekleri ortak olabilir. Başka bir VPN kapanabilir. Ek şifreleme yoktur.\n\nSeçimler bu telefona kaydedilir.";
        if(issue!=null)info+="\n\n"+issue+" Seçimlerini şimdilik kaydedebilirsin.";
        AlertDialog.Builder confirm=new AlertDialog.Builder(this).setTitle(issue==null?"Yerel VPN açılsın mı?":"Bağlantı bekleniyor")
            .setMessage(info).setNegativeButton("Vazgeç",null);
        if(issue==null)confirm.setPositiveButton("Etkinleştir",(d,w)->askVpn(rules))
            .setNeutralButton("Kaydet",(d,w)->{saveRules(rules);toast("Kaydedildi. VPN kapalı.");});
        else confirm.setPositiveButton("Kaydet",(d,w)->{saveRules(rules);toast("Hatlar hazır olduğunda Başlat’a dokun.");});
        confirm.show();
    }
    private void askVpn(Map<String,Integer> rules){
        requestedRules=new TreeMap<>(rules);
        try{
            Intent ask=android.net.VpnService.prepare(this);
            if(ask!=null)startActivityForResult(ask,87);else startApps();
        }catch(Exception err){requestedRules=null;toast("VPN izni alınamadı.");}
    }
    private void startApps(){
        Map<String,Integer> rules=requestedRules;requestedRules=null;
        if(AppVpn.active||rules==null||rules.isEmpty())return;
        String issue=missing(rules);
        if(issue!=null){toast(issue);return;}
        try{
            if(!RouteRules.all(rules))RouteRules.byUid(this,rules);
            saveRules(rules);AppVpn.begin(this);notifyPermission();
            pref.edit().putString("approvedRules",new TreeMap<>(rules).toString()).apply();
            select(0);
        }catch(Exception ex){toast("VPN açılamadı. Uygulama seçimini kontrol et.");}
    }
    private void updateVpn(){
        boolean running=AppVpn.active;
        String summary=!running&&!savedRules.isEmpty()?"\n"+RouteRules.summary(savedRules):"";
        set(vpnInfo,AppVpn.status+summary);
        String lines=AppVpn.counters;
        vpnRates.setVisibility(running&&!lines.isEmpty()?View.VISIBLE:View.GONE);
        set(vpnRates,lines);
        boolean global=RouteRules.all(savedRules);
        set(vpn,global?"Ana ekranda hat seçimini gör":savedRules.isEmpty()?"Uygulama ve hat seç":"Uygulama hatlarını düzenle");
        vpnAction.setVisibility(running||!savedRules.isEmpty()?View.VISIBLE:View.GONE);
        set(vpnAction,running?"Yönlendirmeyi kapat":"Kaydedilen kuralları başlat");
        vpnAction.setTextColor(running?DARKRED:GREEN);
        set(vpnTip,global?"Özel seçimlerin saklı. Geri dönmek için VPN kapalıyken ana ekranda Tüm uygulamalar işaretini kaldır.":running?"Sayaçlar bu VPN oturumunu gösterir. Bir hat koparsa çift hatlı uygulamaların yeni bağlantıları diğer hattı kullanır.":
            "Her uygulama için telefon Wi-Fi, USB Wi-Fi veya çift hat seç. Çift hat ayrı bağlantıları dağıtır.");
    }
    protected void onActivityResult(int req,int code,Intent i){
        super.onActivityResult(req,code,i);
        if(req==87){if(code==RESULT_OK)startApps();else{requestedRules=null;toast("VPN izni verilmedi.");}return;}
        if(req!=41||code!=RESULT_OK||i==null||i.getData()==null)return;
        android.net.Uri file=i.getData();
        if(!"content".equals(file.getScheme())){toast("Sistem dosya seçicisinden dosya seç.");return;}
        chosen=null;selected.setText("Dosya okunuyor…");reading=true;
        new Thread(()->{
            String name="dosya.bin";long size=-1;
            try(android.database.Cursor c=getContentResolver().query(file,new String[]{"_display_name","_size"},null,null,null)){
                if(c!=null&&c.moveToFirst()){
                    int n=c.getColumnIndex("_display_name"),s=c.getColumnIndex("_size");
                    if(n>=0&&!c.isNull(n))name=c.getString(n).replaceAll("[\\p{Cntrl}\\p{Cf}]","_");
                    if(s>=0&&!c.isNull(s))size=Math.max(-1,c.getLong(s));
                }
            }catch(Exception ignored){}
            final long len=size;final String title=name;
            runOnUiThread(()->{
                reading=false;chosen=file;chosenBytes=len;chosenName=title;
                selected.setText(title+"  ·  "+(len<0?"Boyut bilinmiyor":Engine.bytes(len)));
                render();
            });
        },"Metadata").start();
    }
    private void nearby(){
        Link l=e.link;
        List<Link.AP> list=l!=null&&e.choosing()?l.networks:null;
        if(lastList==list)return;
        lastList=list;resultsBox.removeAllViews();
        if(list==null||list.isEmpty())return;
        text(resultsBox,"Yakındaki ağlar",16,NAVY,true);
        button(resultsBox,"Tüm ağları göster  ·  "+list.size()+"  ▾",false,v->{
            String[] items=new String[list.size()];

            for(int i=0;i<list.size();i++){
                Link.AP a=list.get(i);
                String sec="OPEN".equals(a.security)?"Açık":"OTHER".equals(a.security)?"Diğer":a.security;
                items[i]=a.name+"\n"+sec+"   ·   "+a.rssi+" dBm   ·   "+a.mhz+" MHz";

            }
            privateDialog(new AlertDialog.Builder(this).setTitle("USB Wi-Fi ağı seç").setItems(items,(q,j)->selectAP(list.get(j)))
                .setNegativeButton("Kapat",null).create());
        });
        int shown=0;
        for(Link.AP a:list)if("WPA2".equals(a.security)){
            Button first=button(resultsBox,a.name+"   ·   "+a.rssi+" dBm",false,v->selectAP(a));
            first.setContentDescription(a.name+" WPA2 "+a.rssi+" dBm");first.setMaxLines(2);first.setEllipsize(TextUtils.TruncateAt.END);
            if(++shown>=3)break;
        }
    }
    void selectAP(Link.AP a){
        if(!"WPA2".equals(a.security)){toast("Bu sürüm WPA2 Kişisel (AES) ağlara bağlanır.");return;}
        if(e==null||!e.choosing())return;
        if(e.vault.names.contains(a.name))profile(a.name);else editNetwork(a.name,false);
    }
    private void toast(String s){Toast.makeText(this,s,Toast.LENGTH_LONG).show();}
    private void usbReport(){
        if(e==null||e.comparisonDetails().isEmpty())return;
        final String details=e.comparisonDetails();
        final String report="İki Hat 10.0 · USB\n"+e.comparisonResult()+"\n\n"+details;
        new AlertDialog.Builder(this).setTitle("Test ayrıntıları")
            .setMessage(details+"\n\n"+(e.localOnly?
                "Bu test yalnızca telefonla sanal Linux arasındaki aktarımı ölçer. İnternet kullanmaz.":
                "Kanal doluluğuna kendi trafiğin de dahildir. Klasik ve ARM64 köprülerinin yerel trafiği TCP sayaçlarına girer. A-MPDU, birlikte gönderilen Wi-Fi çerçevelerini gösterir. Tekrar sayısı sürücünün tahminidir. Çizgi, ölçüm alınamadığı anlamına gelir."))
            .setPositiveButton("Kapat",null).setNeutralButton("Raporu kopyala",(dialog,which)->{
                getSystemService(android.content.ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("USB",report));
                toast("USB raporu kopyalandı.");
            }).show();
    }
    private void copyReport(){
        if(e==null)return;
        String report="İki Hat 10.0 • "+Build.MODEL+" • Android "+Build.VERSION.RELEASE+"\n"+e.integrity+"\n"+
            "Wi-Fi "+e.state(e.wifi)+" • LAN "+e.state(e.lan)+"\n"+"\n"+e.chip+"\n"+e.usbState+"\n"+e.details+"\n"+e.comparisonResult()+"\n"+e.comparisonDetails()+"\n"+Inventory.summary(e.manager);
        getSystemService(android.content.ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("İki Hat",report));
        toast("Tanı raporu kopyalandı.");
    }
    private void licenses(){
        try{
            String[] files=getAssets().list("licenses");
            new AlertDialog.Builder(this).setTitle("Lisanslar").setItems(files,(dialog,index)->{
                try(BufferedReader r=new BufferedReader(new InputStreamReader(getAssets().open("licenses/"+files[index])))){
                    StringBuilder b=new StringBuilder();String s;
                    while((s=r.readLine())!=null)b.append(s).append('\n');
                    new AlertDialog.Builder(this).setTitle(files[index]).setMessage(b).setPositiveButton("Kapat",null).show();
                }catch(Exception e){toast("Belge açılamadı.");}
            }).show();
        }catch(Exception err){toast("Lisanslar bulunamadı.");}
    }
    private void notifyPermission(){
        if(Build.VERSION.SDK_INT>=33&&!noticeAsked&&checkSelfPermission("android.permission.POST_NOTIFICATIONS")!=PackageManager.PERMISSION_GRANTED){
            noticeAsked=true;requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"},5);
        }
    }
    private PendingIntent usbGrant;
    private void authorize(int action){
        if(e==null||pending!=0||e.unlocking)return;
        UsbDevice d=e.device();
        if(d==null){cancelStart();toast("USB Wi-Fi adaptörünü tak.");return;}
        if(action==2&&(ssid.length()==0||pass.length()==0)){toast("Ağ adı ve 8–63 baytlık WPA2 parolası gerekli.");return;}
        if(action!=1&&!e.verified){cancelStart();toast("Sürücü kontrolünü bekle.");return;}
        if(e.manager.hasPermission(d)){go(d,action);return;}
        pending=action;pendingDevice=d.getDeviceName();
        try{
            usbGrant=PendingIntent.getBroadcast(this,11,new Intent(PERM).setPackage(getPackageName()),
                PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_CANCEL_CURRENT|PendingIntent.FLAG_ONE_SHOT);
            e.manager.requestPermission(d,usbGrant);
        }catch(Exception x){cancelStart();toast("USB izin penceresi açılamadı.");}
    }
    private void go(UsbDevice d,int action){
        autoDevice=d.getDeviceName();
        if(action==1)e.inspect(d);
        else if(action==3){e.connect(d,null,null);notifyPermission();}
        else if(action==2){
            e.join(d,ssid.getText().toString(),pass.getText().toString(),remember.isChecked());
            pass.setText("");remember.setChecked(false);notifyPermission();
        }else if(action==4){
            String name=savedChoice;savedChoice=null;
            e.useSaved(d,name,e.waitingUsb());notifyPermission();
        }
        render();
    }
    private final BroadcastReceiver receiver=new BroadcastReceiver(){
        public void onReceive(Context c,Intent i){
            if(!PERM.equals(i.getAction())||pending==0)return;
            int action=pending;pending=0;usbGrant=null;
            UsbDevice d=e==null?null:e.device();
            if(d!=null&&d.getDeviceName().equals(pendingDevice)&&e.manager.hasPermission(d)){
                pendingDevice=null;go(d,action);
            }else{cancelStart();pass.setText("");toast("USB erişimi verilmedi veya adaptör değişti.");}
        }
    };
    private final ServiceConnection sc=new ServiceConnection(){
        public void onServiceConnected(ComponentName name,IBinder binder){e=((Engine.Local)binder).get();render();}
        public void onServiceDisconnected(ComponentName name){e=null;}
    };
    private void set(TextView v,String s){if(!TextUtils.equals(v.getText(),s))v.setText(s);}
    private void badge(TextView v,String s,boolean active){
        set(v,s);v.setTextColor(active?(v==n14?purple:GREEN):MUTE);
        ((GradientDrawable)v.getBackground()).setColor(active?(v==n14?purpleBg:MINT):BACK);
    }
    private void home(){
        boolean running=AppVpn.active,live=e.online(),waiting=e.waitingUsb(),auth=grantNeeded();
        boolean recovery=e.link!=null&&e.link.recovering;
        boolean busy=starting||e.unlocking||pending!=0||e.opening&&!live;
        boolean dual=live&&e.wifi!=null;
        int mask=RouteRules.needed(savedRules);
        boolean global=RouteRules.all(savedRules);
        allApps.setChecked(global);allApps.setEnabled(scopeEditable());
        if(!Boolean.valueOf(global).equals(allApps.getTag())){
            allApps.setTag(global);
            allApps.setCompoundDrawables(null,null,new Toggle(global),null);
        }
        laneBar.setVisibility(global?View.VISIBLE:View.GONE);
        if(global)highlight(lanesUI,mask-1,scopeEditable()||running);
        boolean routing=running&&!AppVpn.counters.isEmpty();
        int lanes=AppVpn.lanes;
        String headline=running?(!routing?"VPN başlatılıyor…":lanes==3?"İki hat etkin":lanes==0?"Hat bekleniyor":
            lanes==1?"Telefon Wi-Fi etkin":"USB Wi-Fi etkin"):
            dual?"İki hat hazır":live?"USB Wi-Fi bağlı":e.wifi!=null?"Telefon Wi-Fi bağlı":"Bağlantı bekleniyor";
        if(waiting||recovery)headline=auth?"USB izni gerekli":"USB yeniden bağlanıyor";
        else if(busy&&!live)headline=e.choosing()?"Bir ağ seç":"Bağlantı hazırlanıyor";
        set(homeState,"●   "+(routing?(recovery||waiting?headline:"VPN açık  ·  "+headline):running?"VPN başlatılıyor":"VPN kapalı"));
        boolean retry=waiting||recovery||busy&&!live;
        int symbol=retry?R.drawable.ih_retry:running?R.drawable.ih_shield:R.drawable.ih_power;
        if(!Integer.valueOf(symbol).equals(emblem.getTag())){
            emblem.animate().cancel();emblem.setRotation(0);emblem.setTag(symbol);
            emblem.setImageDrawable(icon(symbol,retry?(dark?0xffffcc78:0xff9a5700):GREEN,26));
        }
        if(retry&&visible&&!subtle()&&isInteractive()&&emblem.getRotation()%360==0){
            emblem.setRotation(0);emblem.animate().rotation(360).setDuration(850).start();
        }
        chart.sample(routing,AppVpn.phoneMBps(),AppVpn.usbMBps());
        int size=routing?30:headline.length()>18?21:24;
        if(!Integer.valueOf(size).equals(total.getTag())){total.setTextSize(size);total.setTag(size);}
        set(total,routing?AppVpn.totalRate:headline);
        set(homeCount,global?(routing?"VPN indirme hızı  ·  Tüm uygulamalar":RouteRules.summary(savedRules)):routing?"VPN indirme hızı   ·   "+savedRules.size()+" uygulama":
            savedRules.isEmpty()?"Uygulamalar için hat seçebilirsin.":savedRules.size()+" uygulama için seçimler kayıtlı");
        String name=e.phoneSSID();int split=name.lastIndexOf("  ·  ");
        if(split>0)name=name.substring(0,split);
        set(phoneName,!name.isEmpty()?name:e.wifi==null?"Ağ seç":"Wi-Fi ayarları");
        set(secondName,live?e.usbName:auth?"İzin gerekli":waiting||recovery?"Tekrar denenecek":e.attached==null?"Adaptör bekleniyor":
            e.usbState.startsWith("Parola kabul")?"Parolayı değiştir":
            e.vault.names.isEmpty()?"Ağ seç":"Kayıtlı ağlar");
        badge(wifi,e.wifi==null?"Kapalı":running&&(mask&1)!=0?((lanes&1)!=0?AppVpn.phoneRate:"Bekliyor"):"Bağlı",e.wifi!=null);
        badge(n14,live?(running&&(mask&2)!=0?((lanes&2)!=0?AppVpn.usbRate:"Bekliyor"):"Bağlı"):recovery||waiting?"Bekliyor":"Kapalı",live);
        boolean stop=running||waiting||busy&&!e.choosing()||live&&savedRules.isEmpty();
        String action=auth?"İzin ver ve bağlan":running?"VPN’i durdur":stop?"Durdur":e.choosing()?"Ağ seç":
            needsPhone()&&e.wifi==null?"Telefon Wi-Fi’yi aç":needsUsb()&&!live&&e.attached!=null&&
            !e.manager.hasPermission(e.attached)?"İzin ver ve bağlan":"Başlat";
        set(primary,action);
        if(!Boolean.valueOf(stop).equals(primary.getTag())){
            primary.setTag(stop);mark(primary,stop?R.drawable.ih_stop:R.drawable.ih_power,dark?HEADER:WHITE);
        }
        enable(primary,stop||!e.inspecting&&e.vault.loaded&&(!needsUsb()||!e.verifying));
        String info=auth?"Adaptörü yeniden kullanmak için Android onayı gerekiyor.":waiting||recovery?e.usbState:
            running&&!routing?AppVpn.status:
            running&&lanes!=mask&&!global?"Tek hat seçilen uygulamalar kendi bağlantısını bekler.":
            global&&running?"Hattı değiştirmek için yukarıdan seçim yap.":
            running?"Hızlar yalnızca VPN üzerinden geçen indirmeleri gösterir.":
            e.choosing()?"USB Wi-Fi üzerinden bağlanacağın ağı seç.":
            busy?"Bağlantı hazır olduğunda bu ekran güncellenecek.":
            live&&savedRules.isEmpty()?"Uygulamalar sekmesinden her uygulama için hat seçebilirsin.":
            needsUsb()&&!live&&e.attached==null?"İkinci hat için USB Wi-Fi adaptörünü tak.":
            needsPhone()&&e.wifi==null?"Telefonun Wi-Fi ayarlarından bir ağ seç.":
            needsUsb()&&!live&&e.vault.names.isEmpty()?"USB Wi-Fi için ikinci modemin ağını seç.":
            global?"İki Hat dışındaki uygulamalar seçtiğin hattı kullanır.":"Başlat ile kayıtlı seçimlerini kullan.";
        if(!e.vault.error.isEmpty())info="Kayıtlı ağları görmek için USB Wi-Fi’ye dokun.";
        if(!running&&!e.opening&&!waiting&&!busy&&!"Yönlendirme kapalı".equals(AppVpn.status))info=AppVpn.status;
        set(desc,info);
        activeTransfer.setVisibility(e.working||e.uploading?View.VISIBLE:View.GONE);
        if(e.working||e.uploading)set(activeTransfer,(e.working?"İndirme":"Yükleme")+"   "+e.rates+"  ›");
    }
    private void autoAttach(){
        if(!e.pendingAttach||e.attached==null||!visible||!hasWindowFocus())return;
        if(e.opening||e.unlocking||e.waitingUsb()||starting||pending!=0||e.inspecting||
                ssid.length()>0||pass.length()>0||!pref.getBoolean("attach10",false)){
            e.pendingAttach=false;return;
        }
        if(!e.vault.loaded||e.verifying)return;
        e.pendingAttach=false;
        if(!e.verified||e.vault.names.isEmpty()||!e.vault.error.isEmpty())return;
        String name=e.vault.names.get(0);
        if(e.manager.hasPermission(e.attached)){e.useSaved(e.attached,name,false);notifyPermission();}
        else{savedChoice=name;authorize(4);}
    }
    private void render(){
        if(e==null)return;
        autoAttach();
        if(visible)completeStart();
        if(visible&&tab!=0)chart.sample(AppVpn.active&&!AppVpn.counters.isEmpty(),AppVpn.phoneMBps(),AppVpn.usbMBps());
        if(tab==0){home();return;}
        if(tab==4){if(web!=null)updateBrowser();return;}
        if(tab==5){updateVpn();ruleRows();return;}
        if(tab==7){set(recent,e.history.isEmpty()?"Kayıtlı aktarım yok.":e.history);return;}
        if(tab==8){
            filesPause.setVisibility(e.working&&!e.stopping&&e.percent<100?View.VISIBLE:View.GONE);
            set(filesPause,e.paused?"Devam et":"Duraklat");
            fileProgress.setVisibility(e.working?View.VISIBLE:View.GONE);
            fileProgress.setIndeterminate(e.working&&e.percent<0);
            if(e.working&&e.percent>=0)fileProgress.setProgress(e.percent);
            set(filesStatus,e.working?(e.paused?"Duraklatıldı":e.percent<0?"İndiriliyor…":"İndiriliyor  ·  %"+e.percent)+"  ·  "+e.queue.size()+" bekliyor\n"+e.rates:
                e.downloadResult.isEmpty()?"Tarayıcıdan veya bir bağlantıdan indir.":e.downloadResult);
            set(uploadStatus,e.uploading?"Gönderiliyor…":"Bir dosya seç ve yükleme hattını belirle.");
            return;
        }
        if(tab==9){
            boolean running=e.usbTest!=null,live=e.online();
            String result=e.comparisonResult();
            int mode=e.usbMode();
            Link current=e.link;
            int learned=current==null?0:current.streams();
            int profile=e.usbProfile();
            String info=current==null?"Sonraki bağlantı":!live?"Hazırlanıyor…":
                "Etkin · "+Engine.PROFILES[current.activeProfile()];
            if(current!=null&&live){
                if(!current.startupNote.isEmpty())info+="\n"+current.startupNote;
                if(profile!=current.profile)info+="\nDeğişiklik için USB Wi-Fi’yi kesip tekrar bağlan.";
            }
            set(profileInfo,info);
            set(profileMode,Engine.PROFILES[profile]+"   ›");
            enable(profileMode,!running);
            coreCard.setVisibility(profile>=2?View.GONE:View.VISIBLE);
            bridgeCard.setVisibility(profile>=2?View.GONE:View.VISIBLE);
            boolean compat=e.singleHt();
            set(radioInfo,current==null?"Sonraki bağlantı · "+Engine.radioName(compat):
                current.singleHt==compat?"Etkin mod · "+Engine.radioName(compat):
                "Şu an "+Engine.radioName(current.singleHt)+" etkin. Değişiklik için USB Wi-Fi’yi kesip tekrar bağlan.");
            int selected=e.usbCores();
            boolean direct=e.directBridge();
            String choice=direct?"Doğrudan":"Klasik";
            String bridge=current==null?"Sonraki bağlantı · "+choice:
                !live?"Bağlantı bekleniyor":"Etkin köprü · "+current.bridgeName();
            if(current!=null&&live&&(direct!=current.fastRequested||!direct&&current.fastActive))
                bridge+="\n"+choice+" seçildi. Uygulamak için USB Wi-Fi’yi kesip tekrar bağlan.";
            set(bridgeInfo,bridge);
            recommended.setVisibility(!direct||compat||selected!=1?View.VISIBLE:View.GONE);
            localTest.setVisibility(live&&!running?View.VISIBLE:View.GONE);
            enable(localTest,live&&!e.testing);
            set(coreMode,selected+" çekirdek   ›");
            String active=current==null?"USB Wi-Fi açıldığında seçimin uygulanır.":
                current.fallback&&selected==2?"Yedek ayarla tek çekirdek etkin.":
                current.cores==selected?current.cores+" çekirdek etkin.":
                "Şu an "+current.cores+" çekirdek etkin. Yeni seçim için USB Wi-Fi’yi kesip tekrar bağlan.";
            set(coreInfo,active);
            String history=e.coreHistory();
            coreHistory.setVisibility(history.isEmpty()?View.GONE:View.VISIBLE);
            if(!history.isEmpty())set(coreHistory,"Son testler · Tek / Dört bağlantı (MB/sn)\n"+history);
            moreUsb.setVisibility(e.comparisonDetails().isEmpty()?View.GONE:View.VISIBLE);
            set(usbMode,"Mod  ·  "+Engine.USB_MODES[mode]+"   ›");
            set(usbDownload,!live?"USB bağlantısı bekleniyor":e.parallelDownloads(current)?
                "Uygun dosyalarda 4 bağlantıya kadar":mode==0&&learned==0?"Test öncesi tek bağlantı":"Tek bağlantı kullanılacak");
            set(usbResult,!live?"USB Wi-Fi bağlı değil":result.isEmpty()?"Ölçüme hazır":result);
            set(usbGuide,!live?"Önce adaptörü modeme bağla.":running?"Test bitene kadar USB adaptörünü takılı tut.":
                e.testing?"Diğer hız testinin bitmesini bekle.":AppVpn.active||e.working||e.uploading?
                "Sağlıklı bir karşılaştırma için VPN’i ve diğer aktarımları durdurabilirsin.":
                !result.isEmpty()&&e.localOnly?"Yerel ölçüm · 3 denemenin ortanca değeri":
                !result.isEmpty()&&mode==0&&learned>0?
                    (learned==1?"Otomatik seçim · Tek bağlantı":"Otomatik seçim · Paralel indirme"):
                    "Bu testte yalnızca USB hattı kullanılır.");
            set(compareUsb,running?"Testi durdur":live?"Testi başlat  ·  6 MB":"USB Wi-Fi’ye bağlan");
            enable(compareUsb,running?!e.cancellingUsbTest():!live||!e.testing);
            return;
        }
        if(tab==1||tab==6){
            UsbDevice d=e.attached;
            boolean present=d!=null,live=e.online(),choosing=e.choosing();
            if(!present){
                autoDevice=null;if(!e.inspecting)e.chip="";
                if(pending!=0){cancelStart();pass.setText("");}
            }
            boolean granted=present&&e.manager.hasPermission(d);
            boolean avail=present&&!e.opening&&!e.inspecting&&!e.unlocking&&!e.waitingUsb()&&pending==0;
            if(tab==6){
                if(about.getVisibility()==View.VISIBLE&&!Objects.equals(listedDevice,d)){listedDevice=d;set(inventory,Inventory.describe(e.manager));}
                badge(lan,e.state(e.lan),e.lan!=null);
                boolean canRead=checkSelfPermission("android.permission.ACCESS_FINE_LOCATION")==PackageManager.PERMISSION_GRANTED;
                showName.setVisibility(e.phoneSSID().isEmpty()&&e.wifi!=null?View.VISIBLE:View.GONE);
                set(showName,canRead?"Ağ adı için konum ayarları":"Bağlı Wi-Fi adını göster");
                set(checks,e.details);set(cap,Build.MODEL+"  •  Android "+Build.VERSION.RELEASE+"\n"+e.support);
                enable(checkAssets,!e.verifying&&!e.opening);
                enable(quick,!e.testing);enable(speed,!e.testing);enable(upSpeed,!e.testing);
                set(chip,e.chip);chip.setVisibility(e.chip.isEmpty()?View.GONE:View.VISIBLE);
                set(driver,(choosing||live?"rt2800usb etkin.\n":"rt2800usb  ·  USB-N14 sürücüsü\n")+e.integrity);
                enable(probe,avail);return;
            }
            usbPerformance.setVisibility(live?View.VISIBLE:View.GONE);
            set(usbHint,live?e.usbName:!present?"USB Wi-Fi adaptörünü tak.":granted?"Adaptör hazır":"Adaptör için USB izni gerekiyor.");
            set(session,e.verifying?"Adaptör hazırlanıyor…":!e.verified?"Ayarlar’dan sürücüyü kontrol et.":live&&e.link!=null?"Bağlı · "+Engine.PROFILES[e.link.activeProfile()]:e.usbState);
            grantAgain.setVisibility(e.waitingUsb()&&present&&!granted?View.VISIBLE:View.GONE);
            enable(grantAgain,pending==0);
            enable(join,((avail&&e.verified)||choosing)&&pending==0&&!e.unlocking);
            scan.setVisibility(live||e.waitingUsb()||e.opening&&!choosing?View.GONE:View.VISIBLE);
            enable(scan,choosing||avail&&e.verified);
            set(scan,choosing?"Yeniden tara":granted||!present?"Ağları tara":"İzin ver ve ağları tara");
            boolean edit=(!e.opening||choosing)&&pending==0&&!e.unlocking&&!e.waitingUsb();
            ssid.setEnabled(edit);pass.setEnabled(edit);remember.setEnabled(edit);
            ((View)ssid.getParent()).setVisibility(live||e.waitingUsb()||e.opening&&!choosing?View.GONE:View.VISIBLE);
            disconnect.setVisibility(e.opening||e.waitingUsb()||e.unlocking?View.VISIBLE:View.GONE);
            set(disconnect,choosing?"Taramayı kapat":live?"Bağlantıyı kes":"Durdur");
            showSaved();nearby();
            if(visible&&hasWindowFocus()&&avail&&granted&&e.verified&&automatic.isChecked()
                    &&e.vault.loaded&&e.vault.names.isEmpty()&&e.vault.error.isEmpty()
                    &&!d.getDeviceName().equals(autoDevice)&&ssid.length()==0&&pass.length()==0){
                autoDevice=d.getDeviceName();e.connect(d,null,null);notifyPermission();
            }
            return;
        }
        if(tab==2){
            set(liveRates,e.rates);liveRates.setVisibility(e.working?View.VISIBLE:View.GONE);
            set(pause,e.paused?"Devam et":"Duraklat");pause.setVisibility(e.working&&!e.stopping&&e.percent<100?View.VISIBLE:View.GONE);
        set(download,e.working?"Sıraya ekle  ·  "+e.queue.size()+" / 10":"İndirmeyi başlat");
        set(waiting,e.queue.isEmpty()?"Sıra boş. İndirme sürerken yeni bir adres ekleyebilirsin.":e.pending());
        clear.setVisibility(e.queue.isEmpty()?View.GONE:View.VISIBLE);
        set(measure,e.measure);set(result,e.paused&&e.working?"İndirme duraklatıldı":e.transfer);measure.setVisibility(e.measure.isEmpty()?View.GONE:View.VISIBLE);
        bar.setIndeterminate(e.percent<0&&e.working);if(e.percent>=0)bar.setProgress(e.percent);
        cancel.setVisibility(e.working?View.VISIBLE:View.GONE);
        enable(cancel,!e.stopping);return;
        }
        enable(pick,!e.uploading&&!reading);enable(send,!e.uploading&&!reading);
        upModes.setEnabled(!e.uploading);kind.setEnabled(!e.uploading);endpoint.setEnabled(!e.uploading);
        upBar.setIndeterminate(e.upPercent<0&&e.uploading);if(e.upPercent>=0)upBar.setProgress(e.upPercent);
        set(sendMeasure,e.upMeasure);sendMeasure.setVisibility(e.upMeasure.isEmpty()?View.GONE:View.VISIBLE);
        set(sent,e.upState);cancelUp.setVisibility(e.uploading?View.VISIBLE:View.GONE);enable(cancelUp,!e.stopUp);
    }
    private boolean isInteractive(){return getSystemService(PowerManager.class).isInteractive();}
    private final Runnable tick=new Runnable(){public void run(){
        if(visible){
            if(themePending&&!editingForm()&&hasWindowFocus()){themePending=false;recreate();return;}
            if(isInteractive())render();
            timer.postDelayed(this,starting||tab==1?500:eco||getSystemService(PowerManager.class).isPowerSaveMode()?2400:1000);
        }
    }};
    private void share(Intent i){
        if(Intent.ACTION_SEND.equals(i.getAction())){
            String s=i.getStringExtra(Intent.EXTRA_TEXT);
            if(s!=null){url.setText(s.trim());select(2);}
        }
    }
    public void onCreate(Bundle state){
        pref=getSharedPreferences("routes",MODE_PRIVATE);
        theme=pref.getInt("theme10",0);if(theme<0||theme>=themes.length)theme=0;
        dark=theme==0?systemDark():theme==2;
        eco=pref.getBoolean("eco10",false);
        NAVY=0xff102647;MUTE=0xff435976;GREEN=0xff006b59;BACK=0xffe6effb;
        MINT=0xffc3f6e9;
        if(dark){
            setTheme(R.style.Night);
            NAVY=0xfff4f8ff;MUTE=0xffc2d2e6;GREEN=0xff71f4d1;MINT=0xff12534f;
            purple=0xffcfceff;purpleBg=0xff34356e;
            BACK=0xff0b1724;WHITE=0xff182b3b;DARKRED=0xffffa9a2;
        }
        super.onCreate(state);
        if(Build.VERSION.SDK_INT>=30)getWindow().setDecorFitsSystemWindows(false);
        getWindow().setStatusBarColor(dark?0xff09162d:0xffe9f3ff);
        getWindow().setNavigationBarColor(dark?0xff0a1830:0xffdceafb);
        getWindow().getDecorView().setSystemUiVisibility(dark?0:View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        build();
        if(state==null)share(getIntent());
        else{
            int restore=state.getInt("screen10",0);
            previousSettings=state.getInt("beforeSettings",0);
            performanceParent=state.getInt("beforePerf",6);
            if(restore>=0&&restore<scroll.length&&restore!=4){
                if(restore==6)tab=6;
                if(restore==9)tab=9;
                select(restore);
            }
        }
        if(Build.VERSION.SDK_INT>=33)registerReceiver(receiver,new IntentFilter(PERM),RECEIVER_NOT_EXPORTED);
        else registerReceiver(receiver,new IntentFilter(PERM));
        bound=bindService(new Intent(this,Engine.class),sc,BIND_AUTO_CREATE);
    }
    // WebView is created only on first use. The native download prompt never runs
    // scripts from the site and receives only the URL and response metadata.
    private LinearLayout browser,head;
    private EditText address;
    private WebView web;
    private ProgressBar pageProgress;
    private TextView browserTask,webStatus,availableTitle,availableLines;
    private Button previous,forward,refresh,again,returnPage;
    private ScrollView landing;
    private FrameLayout viewport;
    private AlertDialog capture;
    private WebFile lastFile;
    private String committed;
    private int priorTab;
    private boolean editing;
    private Button tool(LinearLayout parent,String label,String hint,View.OnClickListener cb){
        Button b=button(parent,label,false,cb);
        b.setTextSize(15);b.setMinWidth(0);b.setContentDescription(hint);pad(b,0,2);
        b.setLayoutParams(new LinearLayout.LayoutParams(0,dp(46),1));
        return b;
    }
    private void openBrowser(){
        browser.removeAllViews();
        LinearLayout top=row(browser,false);pad(top,10,8);top.setBackgroundColor(WHITE);
        address=new EditText(this);address.setTextColor(NAVY);address.setHintTextColor(MUTE);
        address.setBackground(shade(BACK,18));address.setSingleLine();address.setTextSize(15);
        address.setHint("Web adresi veya arama");address.setSelectAllOnFocus(true);
        address.setContentDescription("Adres ve arama çubuğu");address.setSaveEnabled(false);
        address.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        address.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        address.setImeOptions(EditorInfo.IME_ACTION_GO|EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        pad(address,14,4);top.addView(address,new LinearLayout.LayoutParams(0,dp(46),1));
        address.setOnEditorActionListener((v,id,ev)->{
            if(id==EditorInfo.IME_ACTION_GO||id==EditorInfo.IME_ACTION_SEARCH||
                (ev!=null&&ev.getKeyCode()==KeyEvent.KEYCODE_ENTER&&ev.getAction()==KeyEvent.ACTION_DOWN)){
                navigate();return true;
            }return false;
        });
        address.setOnFocusChangeListener((v,on)->editing=on);
        Button go=button(top,"Git",true,v->navigate());go.setMinWidth(0);pad(go,1,3);
        LinearLayout.LayoutParams gp=new LinearLayout.LayoutParams(dp(52),dp(46));gp.leftMargin=dp(7);go.setLayoutParams(gp);
        pageProgress=new ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal);
        browser.addView(pageProgress,-1,dp(4));pageProgress.setMax(100);
        viewport=new FrameLayout(this);browser.addView(viewport,new LinearLayout.LayoutParams(-1,0,1));
        try{
            web=new WebView(this);viewport.addView(web,-1,-1);web.setVisibility(View.GONE);
            WebSettings cfg=web.getSettings();
            cfg.setAllowContentAccess(false);cfg.setAllowFileAccess(false);
            cfg.setAllowFileAccessFromFileURLs(false);cfg.setAllowUniversalAccessFromFileURLs(false);
            cfg.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
            cfg.setSafeBrowsingEnabled(true);cfg.setGeolocationEnabled(false);
            cfg.setJavaScriptCanOpenWindowsAutomatically(false);cfg.setSupportMultipleWindows(false);
            cfg.setJavaScriptEnabled(true);cfg.setDomStorageEnabled(true);cfg.setBuiltInZoomControls(true);
            cfg.setDisplayZoomControls(false);cfg.setUseWideViewPort(true);cfg.setLoadWithOverviewMode(true);
            CookieManager.getInstance().setAcceptThirdPartyCookies(web,false);
        }catch(RuntimeException|LinkageError x){
            destroyBrowser();
            TextView err=text(browser,"Android System WebView açılamadı. WebView’i güncelle veya Dosyalar’dan bir indirme bağlantısı gir.",16,NAVY,false);
            pad(err,18,20);return;
        }
        web.setWebViewClient(new WebViewClient(){
            public boolean shouldOverrideUrlLoading(WebView w,WebResourceRequest req){
                if(!req.isForMainFrame())return false;
                if(secureAddress(req.getUrl().toString()))return false;
                toast("Yalnızca HTTPS sayfaları açılabilir.");return true;
            }
            public void onPageStarted(WebView w,String u,Bitmap icon){
                if(w!=web||!secureAddress(u))return;
                if(!editing)showAddress(u);
                webStatus.setVisibility(View.GONE);
            }
            public void onPageCommitVisible(WebView w,String u){
                if(w==web&&secureAddress(u)){committed=u;if(!editing)showAddress(u);}
            }
            public void doUpdateVisitedHistory(WebView w,String u,boolean reload){
                if(w==web&&secureAddress(u)&&!editing)showAddress(u);
            }
            public void onPageFinished(WebView w,String u){
                if(w!=web)return;
                if(!editing&&secureAddress(w.getUrl()))showAddress(w.getUrl());
                updateBrowser();
            }
            public void onReceivedError(WebView w,WebResourceRequest request,WebResourceError error){
                if(w!=web||!request.isForMainFrame()||error.getErrorCode()==ERROR_UNSUPPORTED_SCHEME)return;
                if(capture!=null&&capture.isShowing())return;
                webStatus.setText("Sayfa açılamadı. Bağlantını kontrol edip yenile.");
                webStatus.setVisibility(View.VISIBLE);
            }
            public boolean onRenderProcessGone(WebView view,RenderProcessGoneDetail detail){
                if(view==web){
                    destroyBrowser();if(tab==4)openBrowser();
                    toast("Sayfa kapandı. Adresi yeniden açabilirsin.");
                }
                return true;
            }
        });
        web.setWebChromeClient(new WebChromeClient(){
            public void onProgressChanged(WebView w,int n){
                if(w==web)pageProgress.setProgress(n<100?n:0);
            }
        });
        WebView source=web;
        web.setDownloadListener((u,ua,cd,type,len)->{
            if(web==source&&source.getVisibility()==View.VISIBLE)detect(u,ua,cd,type,len);
        });
        web.setOnLongClickListener(v->{
            if(v!=web)return false;
            WebView.HitTestResult hit=web.getHitTestResult();
            if(hit==null||hit.getExtra()==null)return false;
            int type=hit.getType();
            if(type!=WebView.HitTestResult.SRC_ANCHOR_TYPE&&type!=WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE&&type!=WebView.HitTestResult.IMAGE_TYPE)return false;
            manualFile(hit.getExtra());return true;
        });
        landing=new ScrollView(this);viewport.addView(landing,-1,-1);
        LinearLayout home=new LinearLayout(this);home.setOrientation(1);landing.addView(home,-1,-2);pad(home,16,18);
        LinearLayout panel=row(home,true);panel.setBackground(shade(WHITE,20));pad(panel,18,18);
        text(panel,"İKİ HAT   /   TARAYICI",12,GREEN,true);
        text(panel,"Dosyayı bul, hattı seç",23,NAVY,true);
        text(panel,"Bir site açıp indirme düğmesine dokun. Dosya algılandığında tek hat veya iki hat seçebilirsin.",15,MUTE,false);
        button(panel,"Adres gir veya ara",true,v->{
            address.requestFocus();address.selectAll();
            getSystemService(android.view.inputmethod.InputMethodManager.class).showSoftInput(address,0);
        });
        returnPage=button(panel,"Açık sayfaya dön",false,v->browserBack());
        again=button(panel,"Son indirmeyi tekrar seç",false,v->{if(lastFile!=null)offer(lastFile);});
        LinearLayout status=row(home,true);status.setBackground(shade(WHITE,20));pad(status,17,13);
        ((LinearLayout.LayoutParams)status.getLayoutParams()).topMargin=dp(14);
        availableTitle=text(status,"İndirme hatları",16,NAVY,true);
        availableLines=text(status,"",14,MUTE,false);
        status.setOnClickListener(v->select(0));
        TextView tip=text(home,"Bağlantıya uzun basarak da indirmeyi deneyebilirsin. Sayfalar Android’in varsayılan bağlantısıyla açılır.",14,MUTE,false);
        pad(tip,6,15);
        TextView info=text(home,"Adres çubuğundaki aramalar DuckDuckGo’ya gönderilir. Yalnızca HTTPS desteklenir.",13,MUTE,false);
        pad(info,6,1);
        webStatus=text(browser,"",13,DARKRED,false);pad(webStatus,12,4);webStatus.setVisibility(View.GONE);
        browserTask=text(browser,"",14,GREEN,true);pad(browserTask,14,10);
        browserTask.setOnClickListener(v->select(2));
        LinearLayout bottom=row(browser,false);bottom.setBackgroundColor(WHITE);pad(bottom,6,5);
        previous=tool(bottom,"←","Geri",v->browserBack());
        forward=tool(bottom,"→","İleri",v->{if(web.canGoForward()){showWeb();web.goForward();}});
        tool(bottom,"Ana","Başlangıç",v->showHome());
        refresh=tool(bottom,"↻","Yenile",v->{if(web.getProgress()<100)web.stopLoading();else web.reload();});
        tool(bottom,"•••","Tarayıcı menüsü",v->browserMenu());
        updateBrowser();
    }
    private static boolean secureAddress(String u){
        if(u==null||u.isEmpty()||u.contains("\\"))return false;
        try{
            URI parsed=new URI(u);int port=parsed.getPort();
            return "https".equalsIgnoreCase(parsed.getScheme())&&parsed.getHost()!=null&&
                parsed.getRawUserInfo()==null&&port!=0&&port<=65535;
        }catch(Exception ignored){return false;}
    }
    private void showAddress(String url){
        set(address,url);address.setSelection(0);address.scrollTo(0,0);
    }
    private void navigate(){
        String q=address.getText().toString().trim();
        if(q.isEmpty()||web==null)return;
        if(!q.matches("(?i)^https://.*")){
            if(q.matches("(?i)^[a-z][a-z0-9+.\\-]*:.*")&&!q.matches("[^/ ]+:[0-9]+(/.*)?")){
                toast("Yalnızca HTTPS adresleri açılabilir.");return;
            }
            if(q.contains(".")&&!q.contains(" "))q="https://"+q;
            else q="https://duckduckgo.com/?q="+android.net.Uri.encode(q);
        }
        if(!secureAddress(q)){toast("Geçerli bir HTTPS adresi gir.");return;}
        showWeb();showAddress(q);web.loadUrl(q);
    }
    private void showWeb(){
        getSystemService(android.view.inputmethod.InputMethodManager.class).hideSoftInputFromWindow(address.getWindowToken(),0);
        address.clearFocus();editing=false;webStatus.setVisibility(View.GONE);
        landing.setVisibility(View.GONE);web.setVisibility(View.VISIBLE);web.requestFocus();web.onResume();
    }
    private void showHome(){
        web.stopLoading();web.onPause();web.setVisibility(View.GONE);landing.setVisibility(View.VISIBLE);
        address.setText("");address.clearFocus();editing=false;webStatus.setVisibility(View.GONE);pageProgress.setProgress(0);
        updateBrowser();
    }
    private void updateBrowser(){
        if(web==null||again==null)return;
        boolean pageOpen=web.getVisibility()==View.VISIBLE;
        enable(previous,pageOpen||secureAddress(web.getUrl()));enable(forward,pageOpen&&web.canGoForward());
        enable(refresh,pageOpen);set(refresh,pageOpen&&web.getProgress()<100?"×":"↻");
        again.setVisibility(lastFile==null?View.GONE:View.VISIBLE);
        returnPage.setVisibility(!pageOpen&&secureAddress(web.getUrl())?View.VISIBLE:View.GONE);
        if(!pageOpen){
            ArrayList<String> ready=new ArrayList<>();
            if(e!=null&&e.canUse(3))ready.add("Telefon Wi-Fi");
            if(e!=null&&e.canUse(1))ready.add("USB Wi-Fi");
            if(e!=null&&e.canUse(4))ready.add("Ethernet");
            boolean dual=e!=null&&(e.canUse(0)||e.canUse(2));
            set(availableTitle,(dual?"Çift hat hazır":ready.isEmpty()?"İndirme hattı bağlı değil":"Tek hatla indirilebilir")+"   ›");
            availableTitle.setTextColor(ready.isEmpty()?NAVY:GREEN);
            set(availableLines,ready.isEmpty()?"Bağlantılarını görmek için ana ekranı aç.":String.join("   ·   ",ready));
        }
        boolean busy=e!=null&&e.working;
        set(browserTask,busy?((e.paused?"Duraklatıldı":"İndiriliyor")+"  ·  "+(e.percent<0?"…":"%"+e.percent)+"   "+e.rates+"   ›"):(e==null||e.downloadResult.isEmpty()?"İndirmelere git":e.downloadResult+"  ·  Ayrıntılar")+"   ›");
    }
    private void browserBack(){
        if(web==null||web.getVisibility()!=View.VISIBLE){
            if(web!=null&&secureAddress(web.getUrl())){showWeb();showAddress(web.getUrl());}
            else select(priorTab);
        }else if(web.canGoBack()){web.goBack();}
        else select(priorTab);
    }
    @Override public void onBackPressed(){
        if(tab==4)browserBack();
        else if(tab==6)select(previousSettings);
        else if(tab==9)select(performanceParent);
        else if(tab==2||tab==3||tab==7)select(8);
        else if(tab!=0)select(0);
        else super.onBackPressed();
    }
    private void manualFile(String target){
        if(!secureAddress(target)){toast("Bu bağlantı doğrudan bir HTTPS dosyası değil.");return;}
        detect(target,web.getSettings().getUserAgentString(),null,null,-1);
    }
    private void browserMenu(){
        String[] opts={"Açık adresi indir","Son indirmeyi tekrar seç","Sayfa adresini kopyala","İndirmelere git","Tarayıcı verilerini temizle"};
        new AlertDialog.Builder(this).setTitle("Tarayıcı").setItems(opts,(d,i)->{
            String u=web==null?null:web.getUrl();
            if(i==1){if(lastFile!=null)offer(lastFile);else toast("Henüz dosya algılanmadı.");}
            else if(i==3)select(2);
            else if(i==4)clearBrowser();
            else if(!secureAddress(u)||web.getVisibility()!=View.VISIBLE)toast("Önce bir sayfa aç.");
            else if(i==0)manualFile(u);
            else getSystemService(android.content.ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Adres",u));
        }).show();
    }
    private void clearBrowser(){
        new AlertDialog.Builder(this).setTitle("Tarayıcı verileri silinsin mi?")
            .setMessage("Çerezler, site verileri, önbellek ve açık sayfa silinir. Oturum isteyen indirmeler kesilebilir.")
            .setPositiveButton("Temizle",(d,w)->{
                if(web==null)return;
                web.stopLoading();web.clearHistory();web.clearCache(true);web.clearFormData();
                android.webkit.WebViewDatabase.getInstance(this).clearHttpAuthUsernamePassword();
                WebStorage.getInstance().deleteAllData();CookieManager.getInstance().removeAllCookies(null);
                lastFile=null;destroyBrowser();openBrowser();
            }).setNegativeButton("Vazgeç",null).show();
    }
    private void destroyBrowser(){
        WebView old=web;web=null;committed=null;editing=false;
        if(old!=null){viewport.removeView(old);old.stopLoading();old.destroy();}
    }
    private void detect(String u,String ua,String disposition,String mime,long size){
        if(tab!=4||isFinishing()||isDestroyed()||web==null||!visible)return;
        if(capture!=null&&capture.isShowing())return;
        try{
            if(!secureAddress(u)){toast("Bu indirme desteklenmiyor. Doğrudan HTTPS dosya bağlantısı gerekli.");return;}
            lastFile=new WebFile(u,ua,disposition,mime,size,committed);
            webStatus.setVisibility(View.GONE);pageProgress.setProgress(0);
            if(committed!=null&&!editing)showAddress(committed);
            if(committed==null&&web.getVisibility()==View.VISIBLE)showHome();
            offer(lastFile);
        }catch(IOException ex){toast(ex.getMessage());}
    }
    private void offer(WebFile file){
        if(isFinishing()||isDestroyed()||(capture!=null&&capture.isShowing()))return;
        ScrollView box=new ScrollView(this);
        LinearLayout body=new LinearLayout(this);body.setOrientation(1);body.setFocusableInTouchMode(true);
        box.addView(body,-1,-2);pad(body,22,8);
        String size=file.length<0?"Boyut bilinmiyor":file.length<1000?file.length+" B":
                file.length<1000000?String.format(Locale.forLanguageTag("tr"),"%.1f KB",file.length/1e3):Engine.bytes(file.length);
        text(body,file.host+"   ·   "+size,14,MUTE,false);
        EditText name=new EditText(this);name.setSingleLine();name.setTextSize(16);
        name.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        name.setContentDescription("Dosya adı");name.setSaveEnabled(false);
        name.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        name.setText(file.name);name.setTextColor(NAVY);name.setBackground(shade(BACK,12));
        pad(name,12,12);body.addView(name,-1,-2);
        TextView label=text(body,"İndirme hattı",16,NAVY,true);pad(label,0,9);
        RadioGroup routes=new RadioGroup(this);body.addView(routes,-1,-2);
        int wanted=pref.getInt("webMode",0),best=-1;
        boolean usbOk=!file.host.contains(":");
        for(int mode:new int[]{0,3,1,2,4}){
            if((mode==2||mode==4)&&(e==null||e.lan==null))continue;
            boolean ready=e!=null&&e.canUse(mode)&&((mode!=0&&mode!=1)||usbOk);
            RadioButton b=new RadioButton(this);b.setId(100+mode);
            b.setText(mode==0?"İki hat  ·  Wi-Fi + USB Wi-Fi":mode==2?"İki hat  ·  Wi-Fi + Ethernet":
                    mode==3?"Yalnız telefon Wi-Fi":Engine.MODES[mode]);
            b.setTextSize(15);b.setTextColor(NAVY);b.setMinHeight(dp(46));
            routes.addView(b,-1,-2);enable(b,ready);
            if(ready&&(best==-1||mode==wanted))best=mode;
        }
        if(!usbOk)text(body,"USB Wi-Fi yalnız IPv4 ve standart HTTPS portunu destekler.",13,MUTE,false);
        CheckBox single=new CheckBox(this);single.setTextColor(NAVY);single.setTextSize(14);
        single.setText("Sunucu parçalı indirmeye izin vermezse telefon Wi-Fi ile indir.");
        single.setChecked(true);single.setMinHeight(dp(48));body.addView(single,-1,-2);
        single.setVisibility(View.GONE);
        routes.setOnCheckedChangeListener((group,id)->single.setVisibility(id==100||id==102?View.VISIBLE:View.GONE));
        if(best!=-1)routes.check(100+best);
        boolean offline=best==-1;
        CheckBox sessionBox=new CheckBox(this);
        if(file.canUseSession()&&!offline){
            sessionBox.setText("Bu site için tarayıcı oturumumu kullan");
            sessionBox.setTextColor(NAVY);sessionBox.setTextSize(14);sessionBox.setMinHeight(dp(48));body.addView(sessionBox,-1,-2);
        }
        TextView error=text(body,"",14,DARKRED,false);
        if(offline)error.setText("Uygun hat bağlı değil. Bağlandıktan sonra Tarayıcı menüsünden “Son indirmeyi tekrar seç” seçeneğini kullan.");
        else error.setVisibility(View.GONE);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("İndirme algılandı").setView(box)
            .setNegativeButton("Vazgeç",null).setPositiveButton(offline?"Ana ekran":e.working?"Sıraya ekle":"İndir",null).create();
        capture=dialog;dialog.setOnDismissListener(d->{if(capture==dialog)capture=null;});
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        dialog.show();body.requestFocus();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            if(offline){dialog.dismiss();select(0);return;}
            int mode=routes.getCheckedRadioButtonId()-100;
            try{
                WebFile job=file.withName(name.getText().toString());
                if(!sessionBox.isChecked())job=job.withoutSession();
                if(e==null||!e.canUse(mode))throw new IOException("Seçilen hat bağlı değil. Bağlantını kontrol et.");
                boolean queued=e.working;
                String issue=e.enqueueWeb(mode,job,(mode==0||mode==2)&&single.isChecked());
                if(issue!=null)throw new IOException(issue);
                pref.edit().putInt("webMode",mode).apply();
                dialog.dismiss();notifyPermission();
                toast((queued?"Sıraya eklendi":"İndirme başladı")+"  ·  "+Engine.MODES[mode]);render();
            }catch(IOException err){error.setText(err.getMessage());error.setVisibility(View.VISIBLE);box.post(()->box.fullScroll(View.FOCUS_DOWN));}
        });
    }

    @Override protected void onSaveInstanceState(Bundle state){
        super.onSaveInstanceState(state);
        state.putInt("screen10",tab);state.putInt("beforeSettings",previousSettings);state.putInt("beforePerf",performanceParent);
    }
    protected void onNewIntent(Intent i){
        super.onNewIntent(i);
        if(e!=null)e.refreshUsb();
        if(UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(i.getAction()))select(0);
        else share(i);
    }
    protected void onResume(){super.onResume();if(e!=null)e.refreshUsb();}
    protected void onStart(){super.onStart();visible=true;if(web!=null&&tab==4&&web.getVisibility()==View.VISIBLE)web.onResume();tick.run();}
    protected void onStop(){if(web!=null)web.onPause();visible=false;emblem.animate().cancel();emblem.setRotation(0);timer.removeCallbacks(tick);super.onStop();}
    protected void onDestroy(){
        cancelStart();pass.setText("");
        if(capture!=null)capture.dismiss();
        destroyBrowser();
        unregisterReceiver(receiver);if(bound)unbindService(sc);super.onDestroy();
    }
}
