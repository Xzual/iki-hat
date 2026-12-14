package dev.ikihat.mobile;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;
import java.io.FileOutputStream;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowPackageManager;
import static org.junit.Assert.*;
import static org.robolectric.shadow.api.Shadow.extract;

/** Entirely synthetic launcher catalogue, with no device or network access. */
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner.class)
@Config(sdk=37,qualifiers="w360dp-h780dp-xhdpi")
public class PickerTest {
    private static final String[][] APPS={
        {"idm.internet.download.manager","1DM"},
        {"com.android.chrome","Chrome"},
        {"com.google.android.apps.docs","Drive"},
        {"com.samsung.android.myfiles","Dosyalarım"},
        {"org.mozilla.firefox","Firefox"},
        {"com.google.android.apps.photos","Fotoğraflar"},
        {"com.google.android.gm","Gmail"},
        {"com.google.android.apps.maps","Haritalar"},
        {"com.sec.android.app.sbrowser","Samsung Internet"},
        {"org.telegram.messenger","Telegram"},
        {"com.whatsapp","WhatsApp"},
        {"com.google.android.youtube","YouTube"}
    };
    private static final int EXTRA=80;
    private final Intent LAUNCHER=new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
    private final AtomicReference<Map<String,Integer>> applied=new AtomicReference<>();
    private Activity owner;
    private View body;
    private ListView list;
    private EditText query;
    private Dialog dialog;

    private void install(ShadowPackageManager pm,String pkg,String label,int index) {
        ApplicationInfo app=new ApplicationInfo();
        app.packageName=pkg;
        app.nonLocalizedLabel=label;
        app.flags=ApplicationInfo.FLAG_INSTALLED|ApplicationInfo.FLAG_HAS_CODE;
        // Stay well clear of Robolectric's randomized process UID.
        app.uid=android.os.Process.myUid()+100+index;
        ActivityInfo main=new ActivityInfo();
        main.packageName=pkg; main.name=pkg+".Home";
        main.applicationInfo=app; main.nonLocalizedLabel=label; main.exported=true; main.enabled=true;
        PackageInfo info=new PackageInfo();
        info.packageName=pkg; info.applicationInfo=app; info.activities=new ActivityInfo[]{main};
        info.requestedPermissions=new String[]{"android.permission.INTERNET"};
        info.requestedPermissionsFlags=new int[]{PackageInfo.REQUESTED_PERMISSION_GRANTED};
        pm.installPackage(info);
        ResolveInfo ri=new ResolveInfo();
        ri.nonLocalizedLabel=label; ri.activityInfo=main;
        pm.addResolveInfoForIntent(LAUNCHER,ri);
        if(index==0) {
            // One package may have more than one launcher alias.
            ResolveInfo alias=new ResolveInfo();
            alias.activityInfo=new ActivityInfo(main);
            alias.activityInfo.name=pkg+".Secondary";
            alias.nonLocalizedLabel=label;
            pm.addResolveInfoForIntent(LAUNCHER,alias);
        }
    }

    private static void settle() { ShadowLooper.idleMainLooper(320,TimeUnit.MILLISECONDS); }
    private static void await(BooleanSupplier ready,String why) throws Exception {
        for(int i=0;i<125;i++){
            settle();
            if(ready.getAsBoolean())return;
            Thread.sleep(20);
        }
        fail(why);
    }
    private static <T extends View> T find(View node,Class<T> type,String text) {
        if(node==null||node.getVisibility()!=View.VISIBLE)return null;
        if(type.isInstance(node)&&(text==null||
           (node instanceof TextView&&((TextView)node).getText().toString().startsWith(text))))
            return type.cast(node);
        if(node instanceof ViewGroup) {
            ViewGroup group=(ViewGroup)node;
            for(int i=0;i<group.getChildCount();i++) {
                T hit=find(group.getChildAt(i),type,text);
                if(hit!=null)return hit;
            }
        }
        return null;
    }
    private void press(String caption){
        View b=find(body,TextView.class,caption);
        assertNotNull(caption,b);
        assertTrue(caption,b.isEnabled());
        assertTrue(caption,b.performClick());
        settle();
    }
    private void show(Map<String,Integer> saved,boolean dark)throws Exception{
        applied.set(null);
        AppPicker.show(owner,dark,true,true,saved,applied::set);
        dialog=ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        assertTrue(dialog.isShowing());
        body=dialog.getWindow().getDecorView();
        await(()->(list=find(body,ListView.class,null))!=null&&list.getCount()>0,"launcher list");
        query=find(body,EditText.class,null);assertNotNull(query);
        assertEquals("Each launcher package once, excluding the caller",APPS.length+EXTRA,list.getCount());
    }
    private void search(String filter,int expected){
        query.setText(filter);settle();
        assertEquals("Search: "+filter,expected,list.getCount());
    }
    private void pick(String name,int choice){
        search(name,1);
        assertNotNull("row",list.getChildAt(0));
        assertTrue(list.performItemClick(list.getChildAt(0),0,list.getItemIdAtPosition(0)));
        settle();
        AlertDialog routes=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(routes); assertTrue(routes.isShowing());
        ListView choices=routes.getListView();
        assertEquals(4,choices.getCount());
        assertTrue(choices.performItemClick(choices.getChildAt(choice),choice,choices.getItemIdAtPosition(choice)));
        settle();
        assertFalse(routes.isShowing());
    }
    private void screenshot(String filename)throws Exception{
        query.clearFocus(); query.setCursorVisible(false);settle();
        assertTrue(body.getWidth()>0&&body.getHeight()>0);
        Bitmap b=Bitmap.createBitmap(body.getWidth(),body.getHeight(),Bitmap.Config.ARGB_8888);
        try(FileOutputStream out=new FileOutputStream(filename)){
            body.draw(new Canvas(b));
            assertTrue(b.compress(Bitmap.CompressFormat.PNG,100,out));
        }finally{b.recycle();}
    }

    @Test public void quickPicks() throws Exception {
        try(ActivityController<Activity> activity=Robolectric.buildActivity(Activity.class).setup()){
            owner=activity.get();
            ShadowPackageManager pm=extract(owner.getPackageManager());
            for(int i=0;i<APPS.length;i++)install(pm,APPS[i][0],APPS[i][1],i);
            for(int i=0;i<EXTRA;i++)install(pm,"sample.app.number"+i,"Uygulama "+i,APPS.length+i);
            show(Collections.emptyMap(),false);
            search("Chrome",1);press("USB");
            assertTrue(find(list,TextView.class,"USB").isSelected());
            press("Devam");
            assertEquals(Collections.singletonMap(APPS[1][0],2),applied.get());
            Map<String,Integer> rules=new HashMap<>(applied.get());applied.set(null);
            android.widget.LinearLayout root=new android.widget.LinearLayout(owner);
            owner.setContentView(root);
            AppPicker.populate(owner,root,true,rules,applied::set);
            await(()->find(root,TextView.class,"USB")!=null,"loaded saved controls");
            assertTrue(((View)find(root,TextView.class,"USB").getParent()).performClick());
            settle();
            AlertDialog routes=ShadowAlertDialog.getLatestAlertDialog();
            ListView choices=routes.getListView();
            assertTrue(choices.performItemClick(choices.getChildAt(3),3,choices.getItemIdAtPosition(3)));
            settle();
            assertEquals(Collections.singletonMap(APPS[1][0],3),applied.get());
            assertEquals(Collections.singletonMap(APPS[1][0],2),rules);
        }
    }

    @Test public void selectRestoreAndClear()throws Exception{
        try(ActivityController<Activity> activity=Robolectric.buildActivity(Activity.class).setup()){
            owner=activity.get();
            ShadowPackageManager pm=extract(owner.getPackageManager());
            for(int i=0;i<APPS.length;i++)install(pm,APPS[i][0],APPS[i][1],i);
            for(int i=0;i<EXTRA;i++)install(pm,"sample.app.number"+i,"Uygulama "+i,APPS.length+i);
            ActivityInfo self=new ActivityInfo();
            self.applicationInfo=owner.getApplicationInfo(); self.packageName=owner.getPackageName();
            self.name=owner.getPackageName()+".Main"; self.nonLocalizedLabel="İki Hat"; self.exported=true;
            ResolveInfo own=new ResolveInfo();own.activityInfo=self;pm.addResolveInfoForIntent(LAUNCHER,own);
            assertTrue(owner.getPackageManager().queryIntentActivities(LAUNCHER,0).size()>=APPS.length+EXTRA+1);
            show(Collections.emptyMap(),false);
            search("İki Hat",0);
            search("missing-personal-app",0);
            search("Uygulama 77",1);
            search("fotograflar",1);
            search("com.sec.android.app.sbrowser",1);
            pick("1DM",3);
            pick("chrome",1);
            pick("Drive",2);
            pick("Telegram",2);
            search("",APPS.length+EXTRA);
            screenshot("picker.png");
            press("Seçili"); assertEquals(4,list.getCount());
            screenshot("picker-selected.png");
            press("Devam");
            Map<String,Integer> rules=new HashMap<>();
            rules.put(APPS[0][0],3);rules.put(APPS[1][0],1);rules.put(APPS[2][0],2);rules.put(APPS[9][0],2);
            assertEquals(rules,applied.get());
            assertFalse(dialog.isShowing());
            show(Collections.unmodifiableMap(rules),true);
            press("Seçili"); assertEquals(4,list.getCount());
            screenshot("picker-night.png");
            press("Sıfırla");
            assertEquals(APPS.length+EXTRA,list.getCount());
            assertNotNull(find(body,TextView.class,"Seçili · 0"));
            press("Vazgeç"); assertNull(applied.get());
            show(Collections.unmodifiableMap(rules),false);
            for(int i:new int[]{0,1,2,9})pick(APPS[i][1],0);
            assertEquals(4,rules.size());
            press("Seçimi temizle"); assertEquals(Collections.emptyMap(),applied.get());
        }
    }
}
