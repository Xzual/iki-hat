package dev.ikihat.mobile;

import java.io.EOFException;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Locale;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicReferenceArray;

/** Blocking downloader. The caller supplies an empty, private temporary file and one
 *  or two network-bound connections. Only publish the file after successful return. */
public final class Transfer {
    public interface Route {
        HttpURLConnection open(URL url) throws IOException;
    }
    public interface Listener {
        void progress(long done, long total, long first, long second);
        boolean cancelled();
        default boolean paused(){return false;}
        default void switched(int route){}
        default boolean browserFile(){return false;}
        default boolean allowFallback(){return false;}
        default void fallback(){}
        default boolean parallelUsb(){return false;}
        default void resumed(long bytes){}
        default void parallelStarted(){}
        default void parallelStopped(){}
    }

    private static final String CANCEL = "İndirme durduruldu.";
    private static final String SINGLE_ONLY = "Sunucu doğrulanabilir parçalı indirmeyi desteklemiyor. Tek hat seç.";
    private static final int RETRIES = 2;
    private static final long CHUNK = 1024 * 1024;
    private static final int STREAMS = 4;
    private static final long MIN_PARALLEL_BYTES = 8 * CHUNK;
    private static class Invalid extends IOException {
        private static final long serialVersionUID = 1;
        Invalid(String message) { super(message); }
    }

    private static final class NoRanges extends Invalid {
        private static final long serialVersionUID=1L;
        NoRanges(){super(SINGLE_ONLY);}
    }

    private final Route[] routes;
    private final File file;
    private final Listener listener;
    private final long[] counts = new long[2];
    private final AtomicReferenceArray<HttpURLConnection> active = new AtomicReferenceArray<>(STREAMS);
    private final AtomicReference<Exception> error = new AtomicReference<>();
    private final int[] lane={0,1};
    private long total = -1, lastUpdate, next;
    private URL target;
    private String tag;
    private Checkpoint state;

    private Transfer(File file, Route[] routes, Listener listener) {
        this.file = file;
        this.routes = routes.clone();
        this.listener = listener;
    }

    public static void download(URL url, File out, Route[] routes, Listener listener) throws Exception {
        if (routes == null || routes.length < 1 || routes.length > 2)
            throw new Invalid("Bir veya iki bağlantı seç.");
        validate(url);
        if (out.exists() && (!out.isFile() || out.length() != 0))
            throw new Invalid("Önce boş bir geçici dosya seç.");
        boolean success = false;
        try {
            try {
                new Transfer(out, routes, listener).run(url,
                    routes.length==1&&url.getQuery()==null&&listener.parallelUsb());
            } catch (NoRanges unsupported) {
                // Only a failed initial range probe can enter here. The second worker
                // is still gated and both workers have terminated before we retry.
                if(routes.length!=2 || out.length()!=0 || !listener.allowFallback())throw unsupported;
                listener.fallback();
                new Transfer(out,new Route[]{routes[0]},listener).run(url,false);
            }
            success = true;
        } finally {
            if (!success && !out.delete() && out.isFile()) {
                try (RandomAccessFile f = new RandomAccessFile(out, "rw")) { f.setLength(0); }
            }
        }
    }

    private static final ReentrantLock CACHE_LOCK=new ReentrantLock();

    // Clearing is best effort and never blocks the UI behind a download.
    static boolean clearCached(File cache){
        if(cache==null||!CACHE_LOCK.tryLock())return false;
        try{
            File dir=new File(cache,"resume10");
            if(!dir.exists())return true;
            File[] files=dir.listFiles();
            if(files==null)return false;
            boolean ok=true;
            for(File f:files)if(f.isFile()&&!f.delete())ok=false;
            return ok;
        }finally{CACHE_LOCK.unlock();}
    }

    // Engine serializes downloads. A private cache holds at most three direct,
    // single-route partials. Resubmitting an address is the only way to resume.
    // Neither the URL nor the validator itself is persisted.
    static void cached(URL url, File out, Route[] routes, Listener listener, File cache) throws Exception {
        if (routes == null || routes.length != 1 || listener.browserFile() || url == null ||
                url.getQuery()!=null || url.getRef()!=null || cache==null) {
            download(url,out,routes,listener);
            return;
        }
        validate(url);
        if (!out.isFile() || out.length()!=0) throw new Invalid("Boş bir geçici dosya gerekli.");
        File dir=new File(cache, "resume10");
        if(!dir.isDirectory()&&!dir.mkdir()){
            download(url,out,routes,listener);
            return;
        }
        if(!CACHE_LOCK.tryLock()){
            download(url,out,routes,listener);
            return;
        }
        try{downloadCached(url,out,routes,listener,dir);}
        finally{CACHE_LOCK.unlock();}
    }

    private static void downloadCached(URL url, File out, Route[] routes, Listener listener, File dir)throws Exception{
        Checkpoint state=new Checkpoint(dir,url);
        Transfer job=new Transfer(state.part,routes,listener);
        job.state=state;
        boolean keep=false;
        try {
            state.load(job);
            job.run(url,listener.parallelUsb());
            if(!state.part.renameTo(out))throw new IOException("Dosya kaydedilemedi.");
        } catch(IOException failure) {
            if (!(failure instanceof Invalid) && !listener.cancelled() &&
                    (job.total<0||state.offset<job.total)&&state.preserve()) {
                keep=true;
                throw new IOException("Aktarım kesildi. Aynı adresi tek hatla yeniden başlatırsan kaldığı yerden devam edebilir.", failure);
            }
            throw failure;
        } finally {
            if(!keep)state.clear();
        }
    }

    private static final class Checkpoint {
        final File part, metadata, pending;
        final String original;
        byte[] identity;
        MessageDigest body;
        long offset, saved, attempted;
        boolean snapshots=true;
        static final long MAX_AGE=24*60*60*1000L;
        static final long STEP=2*1024*1024L;

        static MessageDigest sha(){
            try{return MessageDigest.getInstance("SHA-256");}
            catch(NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
        }
        static byte[] hash(String s){
            return sha().digest(s.getBytes(StandardCharsets.UTF_8));
        }
        Checkpoint(File dir, URL url){
            original=url.toExternalForm();
            StringBuilder key=new StringBuilder();
            for(byte b:hash(original)){
                key.append(Character.forDigit((b>>4)&15,16));
                key.append(Character.forDigit(b&15,16));
            }
            part=new File(dir,key+".part");
            metadata=new File(dir,key+".info");
            pending=new File(dir,key+".new");
            prune(dir,part);
        }
        private static void prune(File dir,File current){
            File[] files=dir.listFiles();
            if(files==null)return;
            long now=System.currentTimeMillis();
            Arrays.sort(files,(x,y)->Long.compare(y.lastModified(),x.lastModified()));
            int other=0;
            for(File f:files){
                String name=f.getName();
                if(name.endsWith(".new")){f.delete();continue;}
                if(!name.endsWith(".part"))continue;
                File info=new File(dir,name.substring(0,name.length()-5)+".info");
                long age=now-info.lastModified();
                if(!info.isFile()||age<0||age>MAX_AGE||(!f.equals(current)&&++other>2)){
                    info.delete();
                    f.delete();
                }
            }
            for(File f:files){
                String name=f.getName();
                if(name.endsWith(".info")&&!new File(dir,name.substring(0,name.length()-5)+".part").isFile())f.delete();
            }
        }
        void clear(){
            part.delete();
            metadata.delete();
            pending.delete();
            body=null;
            identity=null;
            attempted=saved=offset=0;
        }
        void load(Transfer job)throws IOException{
            if(!metadata.isFile()||!part.isFile()){clear();return;}
            // Rehash before contacting the server. The file may be longer than
            // the checkpoint because of abrupt shutdown or USB helper ranges.
            try(DataInputStream info=new DataInputStream(new FileInputStream(metadata));
                RandomAccessFile data=new RandomAccessFile(part,"rw")){
                byte[] id=new byte[32],expected=new byte[32],buf=new byte[131072];
                info.readFully(id);
                long pos=info.readLong();
                info.readFully(expected);
                if(pos<=0 || pos>data.length() || info.read()!=-1)throw new IOException();
                MessageDigest current=sha(),verify=sha();
                while(data.getFilePointer()<pos){
                    job.check();
                    int n=(int)Math.min(buf.length,pos-data.getFilePointer());
                    data.readFully(buf,0,n);
                    current.update(buf,0,n);
                    verify.update(buf,0,n);
                }
                if(!MessageDigest.isEqual(expected,verify.digest()))throw new IOException();
                data.setLength(pos);
                identity=id;
                body=current;
                attempted=offset=saved=pos;
            }catch(InterruptedIOException stop){throw stop;}
            catch(IOException damaged){clear();}
        }
        // Only public responses with an exact strong resource validator qualify.
        boolean eligible(HttpURLConnection c,String tag,long length){
            return tag!=null&&length>=2&&"bytes".equalsIgnoreCase(c.getHeaderField("Accept-Ranges"))&&eligibleRange(c);
        }
        void invalidate(){
            body=null;
            metadata.delete();
        }
        boolean eligibleRange(HttpURLConnection c){
            if(!original.equals(c.getURL().toExternalForm())||c.getHeaderField("Set-Cookie")!=null ||c.getHeaderField("WWW-Authenticate")!=null)return false;
            String policy=String.valueOf(c.getHeaderField("Cache-Control")).toLowerCase(Locale.ROOT);
            String vary=String.valueOf(c.getHeaderField("Vary")).toLowerCase(Locale.ROOT);
            return !policy.contains("no-store")&&!policy.contains("private")&&!vary.contains("*")
                    &&!vary.contains("cookie")&&!vary.contains("authorization");
        }
        boolean prepare(HttpURLConnection c,String tag,long length)throws IOException{
            byte[] id=eligible(c,tag,length)?hash(original+"\n"+length+"\n"+tag):null;
            if(offset>0 && offset<length && id!=null && Arrays.equals(id,identity))return true;
            // A fresh 200 always supersedes stale bytes.
            clear();
            if(part.exists())throw new IOException("Geçici dosya sıfırlanamadı.");
            identity=id;
            if(id!=null)body=sha();
            return false;
        }
        void append(byte[] buf,int n){
            if(body==null)return;
            body.update(buf,0,n);
            offset+=n;
            if(snapshots&&offset-attempted>=STEP){
                attempted=offset;
                try{save(((MessageDigest)body.clone()).digest());}
                catch(CloneNotSupportedException unsupported){snapshots=false;} // still save on disconnect
            }
        }
        private void save(byte[] digest){
            try(DataOutputStream out=new DataOutputStream(new FileOutputStream(pending))){
                out.write(identity);
                out.writeLong(offset);
                out.write(digest);
            }catch(IOException e){pending.delete();return;}
            if(pending.renameTo(metadata))saved=offset;
        }
        boolean preserve(){
            if(body==null || offset==0 || !part.isFile())return false;
            save(body.digest());
            if(saved<=0||!metadata.isFile()||part.length()<saved)return false;
            try(RandomAccessFile data=new RandomAccessFile(part,"rw")){data.setLength(saved);}
            catch(IOException failed){return false;}
            return true;
        }
    }

    private static void validate(URL url) throws Invalid {
        if (url == null || !"https".equalsIgnoreCase(url.getProtocol()) ||
            url.getHost().isEmpty() || url.getUserInfo() != null)
            throw new Invalid("Kullanıcı adı ve parola içermeyen bir HTTPS bağlantısı gerekli.");
    }

    private void check() throws IOException {
        while(listener.paused()&&!listener.cancelled()&&error.get()==null){
            try{Thread.sleep(120);}catch(InterruptedException ex){Thread.currentThread().interrupt();break;}
        }
        if (error.get() != null || listener.cancelled() || Thread.currentThread().isInterrupted())
            throw new InterruptedIOException(CANCEL);
    }

    private synchronized void progress(int id, long amount, boolean force) {
        counts[id] += amount;
        long now = System.nanoTime();
        if (force || now - lastUpdate >= 250000000L) {
            listener.progress(counts[0] + counts[1], total, counts[0], counts[1]);
            lastUpdate = now;
        }
    }

    private void close(int id) {
        HttpURLConnection c = active.getAndSet(id, null);
        if (c != null) {
            try { c.disconnect(); } catch (RuntimeException ignored) { }
        }
    }

    private HttpURLConnection request(int id, URL url, long start, long end) throws IOException {
        for (int hop = 0; hop <= 6; hop++) {
            check();
            validate(url);
            // A single-route transfer may have several sockets, never several routes.
            HttpURLConnection c = routes[routes.length==1?0:lane[id]].open(url);
            active.set(id, c);
            check();
            c.setInstanceFollowRedirects(false);
            c.setUseCaches(false);
            c.setConnectTimeout(12000);
            c.setReadTimeout(15000);
            c.setRequestProperty("Accept-Encoding", "identity");
            if (start >= 0) c.setRequestProperty("Range", "bytes=" + start + "-" + end);
            if (tag != null) c.setRequestProperty("If-Range", tag);
            int code = c.getResponseCode();
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                // A strong validator is only meaningful for one resource. Pin the
                // URL after the initial probe, including its query string.
                if (tag != null) throw new Invalid("Dosya adresi değişti. Tek hat seç.");
                String location = c.getHeaderField("Location");
                if (location == null) throw new Invalid("Sunucu yönlendirme adresi vermedi.");
                url = new URL(url, location);
                close(id);
                continue;
            }
            if (code == 408 || code == 502 || code == 503 || code == 504)
                throw new IOException("HTTP " + code);
            if (code == 416 && tag==null && start==0 && end==0) throw new NoRanges();
            if (code != 200 && code != 206)
                throw new Invalid("Dosya alınamadı (HTTP " + code + "). Doğrudan dosya bağlantısını kontrol et.");
            if (listener.browserFile()) {
                String type=c.getHeaderField("Content-Type");
                String kind=type==null?"":type.split(";",2)[0].trim();
                if("text/html".equalsIgnoreCase(kind)||"application/xhtml+xml".equalsIgnoreCase(kind))
                    throw new Invalid("Dosya yerine web sayfası geldi. Tarayıcıda oturumu kontrol edip indirme düğmesini yeniden kullan.");
            }
            String encoding = c.getHeaderField("Content-Encoding");
            if (encoding != null && !"identity".equalsIgnoreCase(encoding))
                throw new Invalid("Sunucunun aktarma biçimi desteklenmiyor.");
            return c;
        }
        throw new Invalid("Çok fazla yönlendirme var.");
    }

    private static boolean strong(String value) {
        return value != null && value.matches("\"[!#-~\\x80-\\xff]*\"");
    }

    private void retry(int attempt, IOException failure) throws Exception {
        check();
        if (failure instanceof Invalid) throw failure;
        if (attempt >= RETRIES) throw new IOException("Aktarım kesildi. Bağlantıları ve boş alanı kontrol et.", failure);
        for (int i = 0; i < (4 << attempt); i++) {
            Thread.sleep(100);
            check();
        }
    }

    private void probe(URL url) throws Exception {
        for (int attempt = 0; ; attempt++) {
            try {
                HttpURLConnection c = request(0, url, 0, 0);
                String etag = c.getHeaderField("ETag");
                String range = c.getHeaderField("Content-Range");
                if (c.getResponseCode() != 206 || !strong(etag) || range == null ||
                    !range.matches("bytes 0-0/[1-9][0-9]*")) throw new NoRanges();
                try { total = Long.parseLong(range.substring("bytes 0-0/".length())); }
                catch (NumberFormatException e) { throw new NoRanges(); }
                if (total < 2) throw new NoRanges();
                target = c.getURL();
                tag = etag;
                return;
            } catch (IOException e) {
                close(0);
                if(attempt==1 && !(e instanceof Invalid)){lane[0]=1;listener.switched(1);}
                retry(attempt, e);
            } finally { close(0); }
        }
    }

    /** The original GET stays open as a safe fallback. Each additional request
     *  owns a nonoverlapping tail segment, pinned to the final URL and validator.
     *  Do not fan out until the first extra 206 has been validated. */
    private final class Assist {
        final long step = total / STREAMS;
        final long[] written = new long[STREAMS];
        final Thread[] helpers = new Thread[STREAMS];
        final CountDownLatch verified = new CountDownLatch(1);
        volatile boolean failed, started;
        Assist(){
            for(int i=0;i<STREAMS;i++)written[i]=step*i;
        }
        long limit(int i){return i==STREAMS-1?total:(i+1)*step;}
        // On fallback a prefix of any segment may be overwritten. Credit each
        // byte once, without ever treating a sparse file length as a resume offset.
        synchronized void advance(long from,int n){
            long delta=0;
            for(int i=0;i<STREAMS;i++){
                long end=Math.min(from+n,limit(i));
                if(from<=written[i]&&end>written[i]){
                    delta+=end-written[i];
                    written[i]=end;
                }
            }
            progress(0,delta,false);
        }
        void start(){
            for(int i=1;i<STREAMS;i++){
                final int id=i;
                helpers[i]=new Thread(()->{
                    try {
                        if(id!=1)verified.await();
                        if(!failed)segment(id);
                    }catch(IOException | InterruptedException unavailable){
                        failed=true;
                    }catch(RuntimeException fatal){
                        failed=true;
                        error.compareAndSet(null,fatal);
                    }finally{
                        if(id==1)verified.countDown();
                        close(id);
                    }
                },"IkiHat-USB-"+id);
                helpers[i].start();
            }
        }
        void segment(int id)throws IOException{
            long pos=step*id, end=limit(id)-1;
            HttpURLConnection c=request(id,target,pos,end);
            String expected="bytes "+pos+"-"+end+"/"+total;
            long len=c.getContentLengthLong();
            if(c.getResponseCode()!=206||!tag.equals(c.getHeaderField("ETag"))||
                    !expected.equals(c.getHeaderField("Content-Range"))||
                    (len>=0&&len!=end-pos+1))throw new Invalid(SINGLE_ONLY);
            try(InputStream in=c.getInputStream();RandomAccessFile dst=new RandomAccessFile(file,"rw")){
                if(id==1){
                    started=true;
                    listener.parallelStarted();
                    verified.countDown();
                }
                byte[] buffer=new byte[65536];
                dst.seek(pos);
                while(pos<=end&&!failed){
                    check();
                    int n=block(in,buffer,(int)Math.min(buffer.length,end-pos+1));
                    if(n<0)throw new EOFException();
                    dst.write(buffer,0,n);
                    advance(pos,n);
                    pos+=n;
                }
                if(!failed&&in.read()!=-1)throw new Invalid(SINGLE_ONLY);
            }
        }
        boolean finish(boolean abort)throws InterruptedIOException{
            if(abort)failed=true;
            boolean interrupted=false;
            for(int i=1;i<STREAMS;i++){
                Thread t=helpers[i];
                while(t!=null&&t.isAlive()){
                    if(failed||listener.cancelled()||error.get()!=null)
                        for(int j=1;j<STREAMS;j++)close(j);
                    try{t.join(100);}
                    catch(InterruptedException e){failed=true;interrupted=true;}
                }
            }
            if(started)listener.parallelStopped();
            if(interrupted){Thread.currentThread().interrupt();throw new InterruptedIOException(CANCEL);}
            for(int i=1;i<STREAMS;i++)if(written[i]!=limit(i))return false;
            return !failed;
        }
    }

    private void single(URL url, boolean parallel) throws Exception {
        byte[] buf = new byte[65536];
        long pos=0;
        Assist parts=null;
        for (int attempt = 0; ; attempt++) {
            try {
                HttpURLConnection c=null;
                if(pos==0){
                    tag=null;
                    c=request(0,url,-1,-1);
                    if(c.getResponseCode()!=200||c.getHeaderField("Content-Range")!=null)
                        throw new Invalid("Sunucu yalnızca bir dosya parçası gönderdi.");
                    total=c.getContentLengthLong();
                    target=c.getURL();
                    if(total>0&&strong(c.getHeaderField("ETag")))tag=c.getHeaderField("ETag");
                    if(state!=null && state.prepare(c,tag,total)){
                        close(0);
                        pos=state.offset;
                    }
                }
                if(pos>0){
                    c=request(0,target,pos,total-1);
                    String expected="bytes "+pos+"-"+(total-1)+"/"+total;
                    long remaining=c.getContentLengthLong();
                    if(c.getResponseCode()!=206||!tag.equals(c.getHeaderField("ETag"))||
                        (remaining>=0&&remaining!=total-pos)||
                        !expected.equals(c.getHeaderField("Content-Range")))
                        throw new Invalid("Sunucu kalan parçayı doğrulamadı. Baştan indir.");
                    if(state!=null&&!state.eligibleRange(c))state.invalidate();
                    if(counts[0]==0){
                        counts[0]=pos;
                        listener.resumed(pos);
                    }
                }
                progress(0, 0, true);
                try (RandomAccessFile dst = new RandomAccessFile(file, "rw");
                     InputStream in = c.getInputStream()) {
                    // Android may reclaim cache files between prefix verification
                    // and the range request. Never seek beyond a missing prefix.
                    if(dst.length()<pos)throw new Invalid("Geçici veri silindi. İndirmeyi yeniden başlat.");
                    dst.seek(pos);
                    boolean assisting=false;
                    try {
                        while (true) {
                            check();
                            if(assisting&&(pos==parts.step||parts.failed)){
                                assisting=false;
                                if(parts.finish(false)){
                                    check();
                                    pos=total;
                                    return;
                                }
                                // All helper writes have stopped. Overwrite the whole
                                // speculative tail from the untouched initial stream.
                                check();
                            }
                            int max=assisting?(int)Math.min(buf.length,parts.step-pos):buf.length;
                            int n = pos==0 ? in.read(buf,0,max) : block(in,buf,max);
                            if (n < 0) break;
                            if (total >= 0 && n > total - pos)
                                throw new Invalid("Dosya boyutu sunucu bilgisiyle uyuşmuyor.");
                            dst.write(buf, 0, n);
                            if(state!=null)state.append(buf,n);
                            if(parallel&&attempt==0&&pos==0&&n>0&&tag!=null&&target.getQuery()==null
                                    &&total>=MIN_PARALLEL_BYTES
                                    &&"bytes".equalsIgnoreCase(c.getHeaderField("Accept-Ranges"))){
                                parts=new Assist();
                                assisting=true;
                                parts.start();
                            }
                            if(parts==null)progress(0,n,false);
                            else parts.advance(pos,n);
                            pos+=n;
                        }
                    }finally{
                        if(assisting)parts.finish(true);
                    }
                    if (total >= 0 && pos != total) throw new EOFException();
                }
                return;
            } catch (IOException e) {
                close(0);
                // Never append to a partial response without a validated range.
                if (pos != 0 && (tag==null || pos>=total)) throw new Invalid("Tek hat aktarımı yarıda kaldı. İndirmeyi yeniden başlat.");
                retry(attempt, e);
            } finally { close(0); }
        }
    }

    // Each USB range opens a new CONNECT and TLS session. Retain work for
    // both lanes while reducing setup cost on large files.
    static long chunkSize(long size) {
        return Math.min(size/2, Math.max(CHUNK, Math.min(8*CHUNK, size/10)));
    }

    // Coalesce short TLS reads before a file write. Never cross a range end.
    // On I/O failure the caller resumes from the last committed file offset.
    private int block(InputStream in, byte[] data, int limit) throws IOException {
        int used=in.read(data,0,limit);
        if(used<=0)return used;
        long until=System.nanoTime()+40000000L;
        while(used<limit && used<32768 && System.nanoTime()<until) {
            check();
            int n=in.read(data,used,limit-used);
            if(n<=0)break;
            used+=n;
        }
        return used;
    }

    private synchronized long take(long step) {
        long pos = next;
        next += Math.min(step, total - next);
        return pos;
    }

    private void worker(int id, long step) throws Exception {
        byte[] buf = new byte[65536];
        try (RandomAccessFile dst = new RandomAccessFile(file, "rw")) {
            // Reserve one chunk per route, then let faster routes claim more.
            for (long offset = id * step; offset < total; offset = take(step)) {
                long end = offset + Math.min(step, total - offset) - 1;
                long pos = offset;
                for (int attempt = 0; pos <= end; attempt++) {
                    try {
                        HttpURLConnection c = request(id, target, pos, end);
                        String expected = "bytes " + pos + "-" + end + "/" + total;
                        long len = c.getContentLengthLong();
                        if (c.getResponseCode() != 206 || !tag.equals(c.getHeaderField("ETag")) ||
                            !expected.equals(c.getHeaderField("Content-Range")) ||
                            (len >= 0 && len != end - pos + 1))
                            throw new Invalid("Dosya sürümü veya parça aralığı değişti. Tek hat seç.");
                        try (InputStream in = c.getInputStream()) {
                            dst.seek(pos);
                            while (pos <= end) {
                                check();
                                int n = block(in, buf, (int) Math.min(buf.length, end - pos + 1));
                                if (n == -1) throw new EOFException();
                                dst.write(buf, 0, n);
                                pos += n;
                                progress(lane[id], n, false);
                            }
                        }
                    } catch (IOException e) {
                        close(id);
                        if (pos > end) throw e;
                        if(attempt==1 && !(e instanceof Invalid)){
                            lane[id]=1-lane[id];listener.switched(lane[id]);
                        }
                        retry(attempt, e);
                    } finally { close(id); }
                }
            }
        }
    }

    private void run(URL url,boolean parallel) throws Exception {
        check();
        int n = routes.length;
        CountDownLatch finished = new CountDownLatch(n);
        // Keep the caller available to disconnect a blocked socket on cancellation.
        CountDownLatch ready = new CountDownLatch(1);
        for (int i = 0; i < n; i++) {
            final int id = i;
            Thread t = new Thread(() -> {
                try {
                    if (n == 1) {
                        single(url,parallel);
                    } else {
                        if (id == 0) {
                            probe(url);
                            next = chunkSize(total) * 2;
                            progress(0, 0, true);
                            ready.countDown();
                        } else {
                            ready.await();
                            check();
                        }
                        worker(id, chunkSize(total));
                    }
                } catch (Exception e) {
                    error.compareAndSet(null, e);
                } finally {
                    ready.countDown();
                    close(id);
                    finished.countDown();
                }
            }, "IkiHat-" + id);
            t.start();
        }
        boolean interrupted = false;
        while (finished.getCount() > 0) {
            try {
                if (finished.await(120, TimeUnit.MILLISECONDS)) break;
                if (listener.cancelled()) error.compareAndSet(null, new InterruptedIOException(CANCEL));
            } catch (InterruptedException e) {
                interrupted = true;
                error.compareAndSet(null, new InterruptedIOException(CANCEL));
            }
            if (error.get() != null)for(int i=0;i<active.length();i++)close(i);
        }
        if (interrupted) Thread.currentThread().interrupt();
        if (listener.cancelled() || interrupted) throw new InterruptedIOException(CANCEL);
        if (error.get() != null) throw error.get();
        long bytes = counts[0] + counts[1];
        if (file.length() != bytes || (total >= 0 && total != bytes))
            throw new Invalid("Dosya boyutu doğrulanamadı.");
        progress(0, 0, true);
    }
}
