package dev.ikihat.mobile;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.util.LruCache;
import java.lang.ref.WeakReference;
import java.util.concurrent.*;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import java.text.Collator;
import java.text.Normalizer;
import java.util.*;
import java.util.function.Consumer;

/** Temporary editor. The owner handles persistence, live link checks and VPN consent. */
public final class AppPicker {
    private static final Locale TR = new Locale("tr", "TR");
    private static final int HEADER = 0xff091e33;
    private static final String[] SHORT = {"Sistem", "Telefon", "USB", "Çift hat"};
    private static final ThreadPoolExecutor ICONS = new ThreadPoolExecutor(0,1,5L,TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(96), r -> {Thread t=new Thread(r,"App-icons");t.setDaemon(true);return t;},
            new ThreadPoolExecutor.DiscardOldestPolicy());
    private static final String[] ROUTES = {"Android varsayılanı", "Telefon Wi-Fi", "USB Wi-Fi", "Çift hat"};

    private final Activity a;
    private final Dialog dialog;
    private final boolean dark, phone, usb, hadSaved;
    private final int ink, muted, accent, mint, bg, surface, warning;
    private final Consumer<Map<String,Integer>> apply;
    private final List<Group> groups = new ArrayList<>(), shown = new ArrayList<>();
    private final Rows rows = new Rows();
    private LinearLayout heading, footer;
    private EditText search;
    private ListView list;
    private TextView empty, counts;
    private Button selected, proceed, reset;
    private AlertDialog choices;
    private Thread loader;
    private boolean onlySelected, loaded, failed;
    private volatile boolean dismissed;

    public static void show(Activity a, boolean dark, boolean phoneReady, boolean usbReady,
                            Map<String,Integer> saved, Consumer<Map<String,Integer>> apply) {
        if (a.isFinishing() || a.isDestroyed()) return;
        Map<String,Integer> copy = saved == null ? new HashMap<>() : new HashMap<>(saved);
        new AppPicker(a, dark, phoneReady, usbReady, !copy.isEmpty(), apply).open(copy);
    }

    private AppPicker(Activity a, boolean dark, boolean phone, boolean usb, boolean hadSaved,
                      Consumer<Map<String,Integer>> apply) {
        this.a = a;
        this.dark = dark;
        this.phone = phone;
        this.usb = usb;
        this.hadSaved = hadSaved;
        this.apply = apply;
        ink = dark ? 0xfff0f7ff : HEADER;
        muted = dark ? 0xffb0c5dc : 0xff445975;
        accent = dark ? 0xff76f6ce : 0xff006854;
        mint = dark ? 0xff164a48 : 0xffd7f9ed;
        bg = dark ? 0xff071327 : 0xffeaf2ff;
        surface = dark ? 0xe016293e : 0xeaffffff;
        warning = dark ? 0xffffc8a3 : 0xff8a3b12;
        dialog = new Dialog(a, dark ? android.R.style.Theme_Material_NoActionBar
                                   : android.R.style.Theme_Material_Light_NoActionBar);
        dialog.setOwnerActivity(a);
    }

    private int dp(int v) { return Math.round(v * a.getResources().getDisplayMetrics().density); }
    private GradientDrawable shape(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color); d.setCornerRadius(dp(radius)); return d;
    }
    private GradientDrawable glass(int radius) {
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                dark ? new int[]{0xe0264359,0xec12243a,0xef182540}
                     : new int[]{0xfbffffff,0xecf9fcff,0xe5eff5ff});
        d.setCornerRadius(dp(radius));
        d.setStroke(Math.max(1,dp(1)),dark?0x414f95b9:0xffffffff);
        return d;
    }
    private int color(int mode) {
        if(mode==2)return dark?0xffc8c7ff:0xff473da4;
        if(mode==3)return dark?0xffa0e1ff:0xff005384;
        return mode==1?accent:muted;
    }
    private int fill(int mode) {
        if(mode==2)return dark?0xff34345c:0xffe9e5ff;
        if(mode==3)return dark?0xff1a405b:0xffd9efff;
        return mode==1?mint:bg;
    }
    private void pad(View v, int x, int y) { v.setPadding(dp(x), dp(y), dp(x), dp(y)); }
    private LinearLayout box(boolean vertical) {
        LinearLayout b = new LinearLayout(dialog.getContext());
        b.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        b.setGravity(Gravity.CENTER_VERTICAL);
        return b;
    }
    private LinearLayout.LayoutParams flex() { return new LinearLayout.LayoutParams(0, -2, 1); }
    private TextView text(String value, int size, int color, boolean bold) {
        TextView t = new TextView(dialog.getContext());
        t.setText(value); t.setTextSize(size); t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }
    private Button button(String title, View.OnClickListener action) {
        Button b = new Button(dialog.getContext());
        b.setText(title); b.setAllCaps(false); b.setTextSize(14); b.setTextColor(accent);
        b.setMinWidth(0); b.setMinimumWidth(0); b.setMinHeight(dp(48));
        b.setBackground(shape(bg, 13)); pad(b, 10, 8); b.setOnClickListener(action);
        return b;
    }
    private void hideKeyboard() {
        InputMethodManager imm = a.getSystemService(InputMethodManager.class);
        if (imm != null) imm.hideSoftInputFromWindow(search.getWindowToken(), 0);
        search.clearFocus();
    }

    private void open(Map<String,Integer> saved) {
        LinearLayout root = box(true);
        root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                dark?new int[]{0xff0a3644,bg,0xff172949}:new int[]{0xffd4f7fc,bg,0xffdce1fc}));
        root.setFocusableInTouchMode(true);
        root.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        root.setSaveFromParentEnabled(false);

        heading = box(true); pad(heading, 16, 10);
        LinearLayout title = box(false);
        title.addView(text("Uygulama hatları", 21, ink, true), flex());
        reset = button("Sıfırla", v -> {
            for (Group g : groups) g.mode = 0;
            onlySelected = false;
            refresh(true);
        });
        reset.setTextColor(accent); reset.setBackground(glass(18));
        reset.setContentDescription("Tüm uygulamaları varsayılan hatta döndür");
        title.addView(reset);
        heading.addView(title, -1, -2);
        TextView hint = text("Her uygulama için bir hat seç. Sistem seçeneği bağlantıyı Android’e bırakır.",
                14, muted, false);
        pad(hint, 0, 4); heading.addView(hint, -1, -2);
        root.addView(heading, -1, -2);

        LinearLayout tools = box(false);  pad(tools, 12, 9);
        search = new EditText(dialog.getContext());
        search.setHint("Uygulama ara"); search.setTextSize(16); search.setSingleLine(true);
        search.setTextColor(ink); search.setHintTextColor(muted);
        search.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        search.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        search.setSaveEnabled(false); search.setMinHeight(dp(48)); pad(search, 12, 8);
        search.setBackground(glass(20));
        search.setOnEditorActionListener((v, action, ev) -> {
            if (action != EditorInfo.IME_ACTION_DONE) return false;
            hideKeyboard(); return true;
        });
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
            public void afterTextChanged(Editable s) { refresh(true); }
        });
        LinearLayout.LayoutParams fill = flex(); fill.rightMargin = dp(8);
        tools.addView(search, fill);
        selected = button("Seçili · 0", v -> { onlySelected = !onlySelected; refresh(true); });
        tools.addView(selected);
        root.addView(tools, -1, -2);

        FrameLayout area = new FrameLayout(dialog.getContext()); 
        list = new ListView(dialog.getContext()); list.setSaveEnabled(false); list.setItemsCanFocus(true);
        list.setDivider(null); list.setDividerHeight(dp(9)); list.setClipToPadding(false);
        pad(list, 10, 8);
        empty = text("Uygulamalar yükleniyor…", 16, muted, false);
        empty.setGravity(Gravity.CENTER); pad(empty, 16, 8);
        area.addView(empty, -1, -1); area.addView(list, -1, -1);
        list.setEmptyView(empty); list.setAdapter(rows);
        list.setOnItemClickListener((parent, v, index, id) -> {
            if (index < shown.size()) choose(shown.get(index));
        });
        root.addView(area, new LinearLayout.LayoutParams(-1, 0, 1));

        footer = box(true); pad(footer, 12, 8); footer.setBackgroundColor(surface);
        counts = text("", 13, muted, true); pad(counts, 3, 5);
        counts.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        footer.addView(counts, -1, -2);
        LinearLayout actions = box(false);
        Button back = button("Vazgeç", v -> dialog.cancel());
        LinearLayout.LayoutParams left = flex(); left.rightMargin = dp(8);
        actions.addView(back, left);
        proceed = button("Devam", v -> {
            if (!loaded || failed || dismissed) return;
            Map<String,Integer> rules = new LinkedHashMap<>();
            for (Group g : groups) if (g.mode != 0)
                for (String pkg : g.names.keySet()) rules.put(pkg, g.mode);
            if (rules.isEmpty() && !hadSaved) return;
            dialog.dismiss(); apply.accept(rules);
        });
        proceed.setTextColor(dark ? HEADER : Color.WHITE); proceed.setBackground(shape(accent, 13));
        actions.addView(proceed, new LinearLayout.LayoutParams(0, -2, 1.45f));
        footer.addView(actions, -1, -2); root.addView(footer, -1, -2);
        refresh(false);

        Window w = dialog.getWindow();
        if (w == null) return;
        w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE |
                           WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        w.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        if (Build.VERSION.SDK_INT >= 30) {
            w.setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((v, insets) -> {
                Insets i = insets.getInsets(WindowInsets.Type.systemBars() |
                    WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                v.setPadding(i.left, i.top, i.right, i.bottom);
                return insets;
            });
        }
        // Keep the search field and list usable on small screens, also in landscape.
        root.getViewTreeObserver().addOnGlobalLayoutListener(() -> {
            int h = root.getHeight() - root.getPaddingTop() - root.getPaddingBottom();
            float scale = Math.max(1f, a.getResources().getConfiguration().fontScale);
            heading.setVisibility(h >= dp(415) * scale ? View.VISIBLE : View.GONE);
            counts.setVisibility(h >= dp(240) * scale ? View.VISIBLE : View.GONE);
            footer.setVisibility(h >= dp(190) * scale ? View.VISIBLE : View.GONE);
        });
        View owner = a.getWindow().getDecorView();
        View.OnAttachStateChangeListener lifecycle = new View.OnAttachStateChangeListener() {
            public void onViewAttachedToWindow(View v) {}
            public void onViewDetachedFromWindow(View v) { dialog.dismiss(); }
        };
        owner.addOnAttachStateChangeListener(lifecycle);
        dialog.setOnDismissListener(d -> {
            dismissed = true;
            owner.removeOnAttachStateChangeListener(lifecycle);
            if (loader != null) loader.interrupt();
            if (choices != null) choices.dismiss();
        });
        dialog.setContentView(root);
        dialog.show();
        w.setLayout(-1, -1);
        if(Build.VERSION.SDK_INT>=30){
            android.view.WindowInsetsController controller=w.getInsetsController();
            int flags=android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS|
                    android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            if(controller!=null)controller.setSystemBarsAppearance(dark?0:flags,flags);
        }
        root.requestFocus();
        loader = new Thread(() -> {
            List<Group> loadedGroups;
            try { loadedGroups = query(a.getPackageManager(), saved); }
            catch (RuntimeException error) { loadedGroups = null; }
            final List<Group> result = loadedGroups;
            if (!dismissed) a.runOnUiThread(() -> {
                if (dismissed || !dialog.isShowing() || a.isDestroyed()) return;
                loaded = true; failed = result == null;
                if (!failed) groups.addAll(result);
                refresh(true);
            });
        }, "Launcher-list");
        loader.start();
    }

    private static final class Group {
        final Map<String,String> names = new TreeMap<>();
        final int uid;
        int mode;
        boolean shared;
        String label, index;
        Group(int uid) { this.uid = uid; }
    }

    private static String fold(String s) {
        String normalized = Normalizer.normalize(s.toLowerCase(TR), Normalizer.Form.NFD);
        return normalized.replaceAll("\\p{M}+", "").replace('ı', 'i').trim();
    }

    private static List<Group> query(PackageManager pm, Map<String,Integer> saved) {
        Intent scan = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        Map<Integer, Group> found = new HashMap<>();
        int own = android.os.Process.myUid();
        for (ResolveInfo r : pm.queryIntentActivities(scan, 0)) {
            if (Thread.currentThread().isInterrupted()) return Collections.emptyList();
            if (r == null || r.activityInfo == null || !r.activityInfo.exported) continue;
            ApplicationInfo info = r.activityInfo.applicationInfo;
            if (info == null || info.uid == own || info.packageName == null) continue;
            Group g = found.computeIfAbsent(info.uid, Group::new);
            String pkg = info.packageName;
            if (g.names.containsKey(pkg)) continue;
            String label = "";
            try {
                CharSequence value = pm.getApplicationLabel(info);
                if (value != null) label = value.toString().replaceAll("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]+", " ").trim();
            } catch (RuntimeException ignored) {}
            g.names.put(pkg, label.isEmpty() ? pkg : label);
        }
        for (Group g : found.values()) {
            g.label = String.join(" · ", g.names.values());
            g.index = fold(g.label + " " + String.join(" ", g.names.keySet()));
            g.shared = g.names.size() > 1;
            if (!g.shared) {
                try {
                    String[] all = pm.getPackagesForUid(g.uid);
                    g.shared = all != null && all.length > 1;
                } catch (RuntimeException ignored) {}
            }
            for (String pkg : g.names.keySet()) {
                Integer mode = saved.get(pkg);
                if (mode == null || mode < 1 || mode > 3) continue;
                if (g.mode != 0 && g.mode != mode) { g.mode = 0; break; }
                g.mode = mode;
            }
        }
        List<Group> result = new ArrayList<>(found.values());
        Collator col = Collator.getInstance(TR);
        result.sort((x, y) -> {
            int c = col.compare(x.label, y.label);
            return c != 0 ? c : Integer.compare(x.uid, y.uid);
        });
        return result;
    }

    private boolean ready(int mode) {
        return ((mode & 1) == 0 || phone) && ((mode & 2) == 0 || usb);
    }

    private void choose(Group g) {
        hideKeyboard();
        String[] labels = ROUTES.clone();
        for (int i = 1; i <= 3; i++) if (!ready(i)) labels[i] += " · Hazır değil";
        LinearLayout title = box(true); pad(title, 21, 14);
        TextView name = text(g.label, 18, ink, true); name.setMaxLines(2); name.setEllipsize(TextUtils.TruncateAt.END);
        title.addView(name, -1, -2);
        String hint = "Çift hat, ayrı bağlantıları iki ağa dağıtır.";
        if (g.shared) hint += " Aynı Android kimliğini paylaşan uygulamalar bu kuralı birlikte kullanır.";
        title.addView(text(hint, 13, muted, false), -1, -2);
        choices = new AlertDialog.Builder(a, dark ? AlertDialog.THEME_DEVICE_DEFAULT_DARK : AlertDialog.THEME_DEVICE_DEFAULT_LIGHT)
            .setCustomTitle(title)
            .setSingleChoiceItems(labels, g.mode, (d, position) -> {
                g.mode = position; d.dismiss(); refresh(false);
            }).setNegativeButton("Vazgeç", null).create();
        choices.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        choices.show();
    }

    private void refresh(boolean top) {
        int[] count = new int[4];
        boolean wait = false;
        shown.clear();
        String needle = fold(search.getText().toString());
        for (Group g : groups) {
            count[g.mode] += g.names.size();
            wait |= !ready(g.mode);
            if ((!onlySelected || g.mode != 0) && g.index.contains(needle)) shown.add(g);
        }
        int total = count[1] + count[2] + count[3];
        selected.setText("Seçili · " + total);
        selected.setSelected(onlySelected);
        selected.setContentDescription(onlySelected ? "Tüm uygulamaları göster" : "Yalnızca seçili uygulamaları göster");
        selected.setBackground(shape(onlySelected ? accent : bg, 13));
        selected.setTextColor(onlySelected ? (dark ? HEADER : Color.WHITE) : accent);
        reset.setEnabled(total > 0); reset.setAlpha(total > 0 ? 1f : 0.45f);
        boolean valid = loaded && !failed && (total > 0 || hadSaved);
        proceed.setText(total == 0 && hadSaved ? "Seçimi temizle" : "Devam");
        proceed.setEnabled(valid); proceed.setAlpha(valid ? 1f : 0.42f);
        counts.setTextColor(wait ? warning : muted);
        counts.setText((total == 0 ? (count[0] + " uygulama · Henüz seçim yok")
                : ("Telefon " + count[1] + "   ·   USB " + count[2] + "   ·   Çift hat " + count[3]))
                + (wait ? "\nSeçilen hatlardan biri henüz hazır değil." : ""));
        counts.setVisibility(loaded && !failed ? View.VISIBLE : View.INVISIBLE);
        empty.setText(!loaded ? "Uygulamalar yükleniyor…" : failed ? "Uygulama listesi alınamadı."
                : groups.isEmpty() ? "Seçilebilir uygulama bulunamadı."
                : onlySelected && total == 0 ? "Seçili uygulama yok. Tümünü görmek için Seçili’ye dokun."
                : "Aramayla eşleşen uygulama yok.");
        rows.notifyDataSetChanged();
        if (top) list.setSelection(0);
    }

    // Icons are small raster snapshots. Keep only a bounded, screen-local cache.
    // Never draw a foreign package's unbounded drawable in the scrolling list.
    private final LruCache<String,Bitmap> cache=new LruCache<>(40);
    private final class Icon extends FrameLayout {
        private final ImageView pic;
        private final TextView letter;
        private volatile String current;
        Icon(){
            super(a);
            letter=text("",16,accent,true);
            letter.setGravity(Gravity.CENTER);
            pic=new ImageView(a);
            addView(letter,-1,-1);addView(pic,-1,-1);
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        }
        void bind(String pkg,String name,int mode){
            letter.setText(name.substring(0,name.offsetByCodePoints(0,1)).toUpperCase(TR));
            letter.setBackground(shape(fill(mode==0?1:mode),14));
            letter.setTextColor(color(mode==0?1:mode));
            if(pkg.equals(current)&&pic.getDrawable()!=null)return;
            current=pkg;pic.setImageDrawable(null);letter.setVisibility(VISIBLE);
            Bitmap known=cache.get(pkg);
            if(known!=null){showIcon(known);return;}
            loadIcon(new WeakReference<>(this),a.getApplicationContext().getPackageManager(),
                    pkg,Math.min(128,dp(38)),cache);
        }
        void showIcon(Bitmap b){letter.setVisibility(GONE);pic.setImageBitmap(b);}
    }

    private static void loadIcon(WeakReference<Icon> ref,PackageManager pm,String pkg,int px,
                                 LruCache<String,Bitmap> cache) {
        ICONS.execute(()->{
            Icon row=ref.get();
            if(row==null||!pkg.equals(row.current))return;
            Bitmap raster=cache.get(pkg);
            if(raster==null){
                try{
                    ApplicationInfo info=pm.getApplicationInfo(pkg,0);
                    if(info.icon==0)return;
                    Drawable d=pm.getApplicationIcon(info);
                    if(d==null)return;
                    raster=Bitmap.createBitmap(px,px,Bitmap.Config.ARGB_8888);
                    d.setBounds(0,0,px,px);d.draw(new Canvas(raster));
                    cache.put(pkg,raster);
                }catch(PackageManager.NameNotFoundException|RuntimeException ignored){return;}
            }
            final Bitmap icon=raster;
            row.post(()->{
                Icon target=ref.get();
                if(target!=null&&pkg.equals(target.current))target.showIcon(icon);
            });
        });
    }

    /** Saved rules are a snapshot. Only the owner can review, persist or restart a VPN. */
    static void populate(Activity a,LinearLayout parent,boolean dark,Map<String,Integer> saved,
                         Consumer<Map<String,Integer>> apply) {
        if(saved.isEmpty()||saved.containsKey("*")||a.isFinishing()||a.isDestroyed())return;
        AppPicker editor=new AppPicker(a,dark,true,true,true,apply);
        editor.savedRows(parent,new TreeMap<>(saved));
    }
    private void savedRows(LinearLayout parent,Map<String,Integer> saved){
        LinearLayout content=box(true);
        content.setBackground(glass(22));pad(content,15,11);
        TextView heading=text("Kayıtlı seçimler",17,ink,true);
        pad(heading,0,5);
        content.addView(heading,-1,-2);
        parent.addView(content,-1,-2);
        new Thread(()->{
            PackageManager pm=a.getPackageManager();
            Map<Integer,Group> grouped=new LinkedHashMap<>();
            for(String pkg:saved.keySet()){
                try{
                    ApplicationInfo info=pm.getApplicationInfo(pkg,0);
                    if(info.uid==android.os.Process.myUid()||info.uid<0)continue;
                    Group g=grouped.computeIfAbsent(info.uid,Group::new);
                    CharSequence label=pm.getApplicationLabel(info);
                    String name=label==null?"":label.toString().replaceAll("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]+"," ").trim();
                    g.names.put(pkg,name.isEmpty()?pkg:name);
                    g.mode=saved.get(pkg);
                    String[] all=pm.getPackagesForUid(info.uid);
                    g.shared=g.names.size()>1||all!=null&&all.length>1;
                }catch(PackageManager.NameNotFoundException|RuntimeException ignored){}
            }
            for(Group g:grouped.values())g.label=String.join(" · ",g.names.values());
            List<Group> result=new ArrayList<>(grouped.values());
            Collator col=Collator.getInstance(TR);
            result.sort((g,h)->col.compare(g.label,h.label));
            a.runOnUiThread(()->{
                if(a.isDestroyed()||a.isFinishing()||content.getParent()!=parent)return;
                if(result.isEmpty()){parent.removeView(content);return;}
                for(Group g:result){
                    LinearLayout row=box(false);pad(row,0,5);
                    Icon icon=new Icon();
                    icon.bind(g.names.keySet().iterator().next(),g.label,g.mode);
                    row.addView(icon,dp(36),dp(36));
                    TextView label=text(g.label,15,ink,true);
                    label.setMaxLines(2);label.setEllipsize(TextUtils.TruncateAt.END);pad(label,9,0);
                    row.addView(label,flex());
                    TextView chip=text(SHORT[g.mode]+"  ▾",14,color(g.mode),true);
                    chip.setBackground(shape(fill(g.mode),14));pad(chip,12,8);
                    chip.setGravity(Gravity.CENTER);chip.setMaxWidth(dp(118));
                    row.addView(chip,-2,-2);
                    row.setMinimumHeight(dp(56));
                    row.setContentDescription(g.label+", "+ROUTES[g.mode]+", hat değiştir");
                    row.setOnClickListener(v->editSaved(g,saved,content));
                    row.setFocusable(true);
                    content.addView(row,-1,-2);
                }
            });
        },"Rule-labels").start();
    }
    private void editSaved(Group g,Map<String,Integer> saved,View container){
        AlertDialog.Builder editor=new AlertDialog.Builder(a,dark?AlertDialog.THEME_DEVICE_DEFAULT_DARK:AlertDialog.THEME_DEVICE_DEFAULT_LIGHT);
        editor.setTitle(g.label+(g.shared?" · Ortak Android kimliği":""));
        editor.setSingleChoiceItems(ROUTES,g.mode,(d,mode)->{
            d.dismiss();
            if(mode==g.mode||!container.isAttachedToWindow()||a.isFinishing()||a.isDestroyed())return;
            Map<String,Integer> updated=new TreeMap<>(saved);
            for(String pkg:g.names.keySet()){
                if(mode==0)updated.remove(pkg);else updated.put(pkg,mode);
            }
            apply.accept(updated);
        });
        AlertDialog picker=editor.setNegativeButton("Vazgeç",null).create();
        picker.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        picker.show();
    }

    private final class Row {
        final LinearLayout layout = box(true);
        final Icon avatar = new Icon();
        final TextView title = text("", 15, ink, true);
        final TextView detail = text("", 12, muted, false);
        final TextView[] chips=new TextView[4];
        Group current;
        Row() {
            pad(layout, 10, 8); layout.setBackground(glass(20));
            LinearLayout info=box(false);
            info.addView(avatar,dp(38),dp(38));
            LinearLayout labels = box(true); pad(labels, 9, 0);
            title.setMaxLines(2); title.setEllipsize(TextUtils.TruncateAt.END);
            detail.setMaxLines(1); detail.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            labels.addView(title, -1, -2); labels.addView(detail, -1, -2);
            info.addView(labels,flex());
            info.setOnClickListener(v->choose(current));
            info.setMinimumHeight(dp(48));
            layout.addView(info,-1,-2);
            boolean wrap=a.getResources().getConfiguration().screenWidthDp <
                    315*Math.max(1f,a.getResources().getConfiguration().fontScale);
            LinearLayout bar=null;
            for(int i=0;i<chips.length;i++){
                if(i==0||i==2&&wrap){bar=box(false);layout.addView(bar,-1,-2);}
                final int m=i;
                TextView chip=chips[i]=text(SHORT[i],13,ink,true);
                chip.setGravity(Gravity.CENTER);chip.setMinHeight(dp(48));
                chip.setFocusable(true);
                chip.setOnClickListener(v->{
                    if(current.shared){choose(current);return;}
                    if(current.mode==m)return;
                    current.mode=m;
                    refresh(false);
                });
                LinearLayout.LayoutParams params=flex();
                params.setMargins(dp(2),dp(2),dp(2),0);
                bar.addView(chip,params);
            }
            layout.setTag(this);
        }
        void bind(Group g) {
            current=g;
            avatar.bind(g.names.keySet().iterator().next(),g.label,g.mode);
            title.setText(g.label);
            detail.setText(g.shared ? "Ortak Android kimliği" : g.names.keySet().iterator().next());
            for(int i=0;i<chips.length;i++){
                TextView t=chips[i];
                t.setSelected(i==g.mode);
                t.setTextColor(i==g.mode?color(i):muted);
                GradientDrawable d=shape(i==g.mode?fill(i):Color.TRANSPARENT,15);
                if(i==g.mode)d.setStroke(Math.max(1,dp(1)),(color(i)&0xffffff)|0x68000000);
                t.setBackground(d);
                t.setContentDescription(g.label+", "+ROUTES[i]);
            }
        }
    }

    private final class Rows extends BaseAdapter {
        public int getCount() { return shown.size(); }
        public Group getItem(int index) { return shown.get(index); }
        public long getItemId(int index) { return getItem(index).uid; }
        public boolean hasStableIds() { return true; }
        public View getView(int index, View recycled, ViewGroup parent) {
            Row r = recycled == null ? new Row() : (Row) recycled.getTag();
            r.bind(getItem(index)); return r.layout;
        }
    }
}
