package dev.ikihat.mobile;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import java.util.*;
import static dev.ikihat.mobile.FlowRouter.*;

/** Store package names privately. Re-resolve UIDs on every activation. */
final class RouteRules {
    private static SharedPreferences store(Context c){
        return c.getSharedPreferences("app_routes_v6",Context.MODE_PRIVATE);
    }
    private static final String ALL="*";
    static boolean all(Map<String,Integer> rules){return rules.size()==1&&rules.containsKey(ALL);}
    static Map<String,Integer> global(int mode){
        if(mode<PHONE||mode>BOTH)throw new IllegalArgumentException();
        return Collections.singletonMap(ALL,mode);
    }
    static Map<String,Integer> read(Context c){
        int mode=store(c).getInt(ALL,0);
        return mode>=PHONE&&mode<=BOTH?global(mode):selected(c);
    }
    static Map<String,Integer> selected(Context c){
        Map<String,Integer> clean=new TreeMap<>();
        PackageManager pm=c.getPackageManager();
        for(Map.Entry<String,?> row:store(c).getAll().entrySet()){
            if(ALL.equals(row.getKey()))continue;
            Object val=row.getValue();
            if(!(val instanceof Integer))continue;
            int m=(Integer)val;
            if(m<PHONE||m>BOTH)continue;
            try{
                int uid=pm.getPackageUid(row.getKey(),0);
                if(uid>=0&&uid!=android.os.Process.myUid())clean.put(row.getKey(),m);
            }catch(PackageManager.NameNotFoundException|SecurityException ignored){}
        }
        return clean;
    }
    static Map<Integer,Integer> byUid(Context c,Map<String,Integer> rules)throws PackageManager.NameNotFoundException{
        Map<Integer,Integer> modes=new HashMap<>();
        if(rules.isEmpty())throw new IllegalArgumentException();
        for(Map.Entry<String,Integer> row:rules.entrySet()){
            int uid=c.getPackageManager().getPackageUid(row.getKey(),0),m=row.getValue();
            if(uid<0||uid==android.os.Process.myUid()||m<PHONE||m>BOTH)throw new IllegalArgumentException();
            Integer prev=modes.put(uid,m);
            if(prev!=null&&prev.intValue()!=m)throw new IllegalArgumentException();
        }
        return modes;
    }
    static void save(Context c,Map<String,Integer> rules){
        if(all(rules)){store(c).edit().putInt(ALL,needed(rules)).apply();return;}
        SharedPreferences.Editor edit=store(c).edit().clear();
        for(Map.Entry<String,Integer> row:rules.entrySet())edit.putInt(row.getKey(),row.getValue());
        edit.apply();
    }
    static int needed(Map<String,Integer> rules){
        int need=0;
        for(int mode:rules.values())need|=mode;
        return need;
    }
    static String lane(int m){return m==BOTH?"Çift hat":m==USB?"USB Wi-Fi":"Telefon Wi-Fi";}
    static String summary(Map<String,Integer> rules){
        if(all(rules))return "Tüm uygulamalar  ·  "+lane(needed(rules));
        int[] count=new int[4];
        for(int m:rules.values())count[m]++;
        ArrayList<String> lines=new ArrayList<>();
        if(count[PHONE]>0)lines.add("Telefon "+count[PHONE]);
        if(count[USB]>0)lines.add("USB "+count[USB]);
        if(count[BOTH]>0)lines.add("Çift hat "+count[BOTH]);
        return String.join("   ·   ",lines);
    }
}
