package dev.ikihat.mobile;

import java.io.*;
import java.net.*;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Random;

/** Child #1 simulates process termination; #2 reuses the private cache.
 * All network responses are generated in memory. */
public class ResumeTest implements Transfer.Listener, Transfer.Route {
    static final int M=1024*1024;
    static final byte[] payload = new byte[10*M+15];
    static {new Random(22).nextBytes(payload);}
    static final String URL_TEXT="https://example.invalid/public/payload.zip";
    static File cache;
    final String mode;
    boolean stopped;
    volatile boolean disabled;
    long resumed,progress;
    int attempts;
    static void check(boolean ok){if(!ok)throw new IllegalStateException("Assertion failed");}
    ResumeTest(String mode){this.mode=mode;}
    boolean is(String what){return mode.equals(what);}
    public boolean cancelled(){return stopped;}
    public boolean browserFile(){return is("browser");}
    public boolean parallelUsb(){return is("sparse");}
    public void resumed(long count){check(resumed==0&&count>0);resumed=count;}
    public void progress(long done,long total,long one,long two){
        check(progress<=done && total==payload.length && one==done && two==0);
        progress=done;
    }
    String etag(){return is("changed")?"\"changed\"":is("weak")?"W/\"sensitive\"":"\"sensitive\"";}
    public HttpURLConnection open(URL u)throws IOException{
        if(disabled)throw new IOException("offline");
        return new HttpURLConnection(u){
            int start, end=payload.length-1;
            public boolean usingProxy(){return false;}
            public void disconnect(){}
            public void connect(){}
            public int getResponseCode(){
                if(responseCode!=-1)return responseCode;
                String request=getRequestProperty("Range");
                if(request==null)return responseCode=200;
                check(etag().equals(getRequestProperty("If-Range")));
                if(is("evicted"))check(find(".part").delete());
                String[] pair=request.substring(6).split("-");
                start=Integer.parseInt(pair[0]);end=Integer.parseInt(pair[1]);
                if(!is("sparse"))attempts++;
                return responseCode=206;
            }
            public long getContentLengthLong(){return end-start+1;}
            public String getHeaderField(String k){
                if(k.equals("Accept-Ranges"))return is("no-ranges")?null:"bytes";
                if(k.equals("Cache-Control")&&is("private"))return "private, max-age=12";
                if(k.equals("Set-Cookie")&&is("cookie"))return "session=secret";
                if(k.equals("ETag"))return is("bad-tag")&&start!=0?"\"wrong\"":etag();
                if(k.equals("Content-Range")&&start!=0)return "bytes "+(is("bad-range")?1:start)+"-"+end+"/"+payload.length;
                return null;
            }
            public InputStream getInputStream(){
                return new InputStream(){
                    int pos=start;
                    public int read(){return pos>end?-1:payload[pos++]&255;}
                    public int read(byte[] b,int off,int len)throws IOException{
                        if(pos>end)return -1;
                        if(start==0&&pos>=M&&is("sparse")){
                            try{Thread.sleep(100);}catch(InterruptedException e){throw new IOException(e);}
                            disabled=true;throw new IOException("offline");
                        }
                        if(pos>=3*M&&start==0){
                            if(is("interrupt"))Runtime.getRuntime().halt(0);
                            if(is("cancel"))stopped=true;
                            if(is("disconnect")||is("private")||is("cookie")||is("weak")||
                                is("no-ranges")||is("browser")||is("query")||is("cancel")){
                                disabled=true;throw new IOException("offline");
                            }
                        }
                        int n=Math.min(end-pos+1,len);
                        System.arraycopy(payload,pos,b,off,n);
                        pos+=n;return n;
                    }
                };
            }
        };
    }
    static File find(String suffix){
        File[] f=new File(cache,"resume10").listFiles((dir,name)->name.endsWith(suffix));
        if(f==null||f.length==0)return null;
        check(f.length==1);return f[0];
    }
    static void test(String mode,boolean success,boolean shouldResume,boolean saved)throws Exception{
        ResumeTest trial=new ResumeTest(mode);
        File out=File.createTempFile("out",".tmp",cache);
        try{
            Transfer.cached(new URL(URL_TEXT+(trial.is("query")?"?token=x":"")),out,new Transfer.Route[]{trial},trial,cache);
            check(success);
            check(Arrays.equals(payload,Files.readAllBytes(out.toPath())));
            check(trial.progress==payload.length);
            check((trial.resumed>0)==shouldResume);
            check((trial.attempts==1)==shouldResume);
        }catch(IOException ex){if(success)throw ex;check(out.length()==0);}
        finally{out.delete();}
        check(saved==(find(".info")!=null));
        check(saved==(find(".part")!=null));
        if(saved){
            byte[] metadata=Files.readAllBytes(find(".info").toPath());
            String visible=new String(metadata,"ISO-8859-1");
            check(!visible.contains("sensitive")&&!visible.contains("example.invalid"));
            check(find(".part").length()==(trial.is("sparse")?M:3*M));
        }
        System.out.println("PASS "+mode+" resume="+trial.resumed+" kept="+saved);
    }
    static void disconnect()throws Exception{test("disconnect",false,false,true);}
    public static void main(String[] args)throws Exception{
        cache=new File(args[0]);
        if(args.length==2){test("interrupt",false,false,true);throw new AssertionError("failed to halt");}
        check(find(".part").length()>2*M);
        test("after-restart",true,true,false);
        disconnect();test("same",true,true,false);
        disconnect();check(Transfer.clearCached(cache));test("cleared",true,false,false);
        disconnect();test("changed",true,false,false);
        disconnect();test("evicted",false,false,false);
        disconnect();test("bad-tag",false,false,false);
        disconnect();test("bad-range",false,false,false);
        disconnect();
        try(RandomAccessFile f=new RandomAccessFile(find(".part"),"rw")){f.writeInt(0);}
        test("damaged",true,false,false);
        disconnect();
        check(find(".info").setLastModified(System.currentTimeMillis()-25*60*60*1000L));
        test("expired",true,false,false);
        test("sparse",false,false,true);
        test("sparse-recovery",true,true,false);
        for(String m:new String[]{"query","browser","cookie","private","weak","no-ranges","cancel"})test(m,false,false,false);
    }
}
