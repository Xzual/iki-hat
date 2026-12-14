package dev.ikihat.mobile;
import android.app.*;
import android.content.*;
import android.os.Looper;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=37)
public class StorageTest {
    private final Context c=RuntimeEnvironment.getApplication();
    @Test public void rollingWindows(){
        LocalDate day=LocalDate.of(2026,12,30);
        Map<String,long[]> rows=new HashMap<>();
        rows.put("sample.one",new long[]{1000,0,2000,3000});
        rows.put("sample.two",new long[]{40,150,20,100});
        Usage.store(c,day,rows);
        Usage.store(c,day,rows);
        List<Usage.Row> data=Usage.read(c,day,false);
        assertEquals(3,data.size());
        assertEquals(12620,data.get(0).total());
        assertArrayEquals(new long[]{2080,300,4040,6200},data.get(0).n);
        assertEquals("sample.one",data.get(1).title);
        assertEquals(12000,data.get(1).total());
        Usage.store(c,day.plusDays(1),rows);
        assertEquals(6310,Usage.read(c,day.plusDays(1),false).get(0).total());
        assertEquals(18930,Usage.read(c,day.plusDays(1),true).get(0).total());
        Usage.store(c,day.plusDays(2),Collections.emptyMap());
        assertEquals(0,Usage.read(c,day.plusDays(2),true).get(0).total());
        assertEquals(0,Usage.read(c,day,true).get(0).total());
    }
    @Test public void opensBothThemes()throws Exception {
        try(org.robolectric.android.controller.ActivityController<Activity> ctrl=Robolectric.buildActivity(Activity.class).setup()){
            Activity a=ctrl.get();
            for(boolean dark:new boolean[]{true,false}){
                Usage.show(a,dark);
                Dialog d=ShadowDialog.getLatestDialog();
                assertTrue(d.isShowing());
                ExecutorService io=org.robolectric.util.ReflectionHelpers.getStaticField(Usage.class,"io");
                io.submit(()->{}).get(3,TimeUnit.SECONDS);
                Shadows.shadowOf(Looper.getMainLooper()).idle();
                d.dismiss();
            }
        }
    }
}
