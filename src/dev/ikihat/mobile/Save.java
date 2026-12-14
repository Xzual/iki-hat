package dev.ikihat.mobile;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Environment;
import android.os.StatFs;
import android.provider.MediaStore;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;

/** API 29+. Only publish the download after the entire verified transfer has been copied. */
public final class Save {
    private Save() {}
    private static final String DIRECTORY = Environment.DIRECTORY_DOWNLOADS + "/İki Hat/";
    private static final String SPACE = "Boş alan yetersiz. Kayıt sırasında dosyanın iki kopyası için yer gerekebilir.";

    private static String name(URL url) {
        // Ignore query parameters and strip path separators, control and bidi characters.
        String path = url.getPath();
        String base = Uri.decode(path.substring(path.lastIndexOf('/') + 1))
                .replaceAll("[^\\p{L}\\p{N} ._()-]+", "_")
                .replaceAll("^[. ]+|[. ]+$", "");
        int dot = base.lastIndexOf('.');
        String ext = "bin";
        if (dot > 0 && base.substring(dot + 1).matches("[A-Za-z0-9]{1,12}")) {
            ext = base.substring(dot + 1).toLowerCase(Locale.ROOT);
            base = base.substring(0, dot);
        }
        if (base.isEmpty()) base = "dosya";
        if (base.length() > 56) base = base.substring(0, 56);
        return base + "-" + UUID.randomUUID().toString().substring(0, 8) + "." + ext;
    }

    private static void check(Transfer.Listener listener) throws InterruptedIOException {
        if (listener.cancelled() || Thread.currentThread().isInterrupted())
            throw new InterruptedIOException("İndirme durduruldu.");
    }

    private static long free(File dir) {
        if (dir == null) return Long.MAX_VALUE;
        try { return new StatFs(dir.getAbsolutePath()).getAvailableBytes(); }
        catch (RuntimeException ignored) { return Long.MAX_VALUE; } // let the actual write decide
    }

    private static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            out.append(Character.forDigit((b >> 4) & 15, 16));
            out.append(Character.forDigit(b & 15, 16));
        }
        return out.toString();
    }

    public static boolean clearPartials(Context ctx){
        return Transfer.clearCached(ctx.getCacheDir());
    }

    public static void fetch(Context ctx, URL url, Transfer.Route[] routes,
                             Transfer.Listener listener, Consumer<String> note, WebFile web) throws Exception {
        check(listener);
        if (!Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState()))
            throw new IOException("İndirilenler klasörü şu anda kullanılamıyor.");
        File cache = ctx.getCacheDir();
        File primary = ctx.getExternalCacheDir();
        File tmp = File.createTempFile("ikihat-", ".part", cache);
        ContentResolver resolver = ctx.getContentResolver();
        Uri pending = null;
        try {
            Transfer.cached(url, tmp, routes, new Transfer.Listener() {
                private boolean checked;
                public void progress(long done, long total, long first, long second) {
                    if (total >= 0 && !checked) {
                        checked = true;
                        long need = total - done;
                        long available = free(primary);
                        if (free(cache) < need || available < total ||
                            (Environment.isExternalStorageEmulated() && available - total < need))
                            throw new IllegalStateException(SPACE);
                    }
                    listener.progress(done, total, first, second);
                }
                public boolean browserFile(){return web!=null;}
                public boolean allowFallback(){return listener.allowFallback();}
                public void fallback(){listener.fallback();}
                public boolean parallelUsb(){return listener.parallelUsb();}
                public void resumed(long bytes){listener.resumed(bytes);}
                public void parallelStarted(){listener.parallelStarted();}
                public void parallelStopped(){listener.parallelStopped();}
                public boolean paused(){return listener.paused();}
                public void switched(int lane){listener.switched(lane);}
                public boolean cancelled() { return listener.cancelled(); }
            },cache);
            check(listener);
            long bytes = tmp.length();
            if (free(primary) < bytes) throw new IOException(SPACE);
            String fileName = web==null ? name(url) : web.name;
            String mime = MimeTypeMap.getSingleton()
                    .getMimeTypeFromExtension(fileName.substring(fileName.lastIndexOf('.') + 1));
            note.accept("İndirilenler klasörüne kaydediliyor…");
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
            values.put(MediaStore.MediaColumns.MIME_TYPE, mime == null ? "application/octet-stream" : mime);
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, DIRECTORY);
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            pending = resolver.insert(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values);
            if (pending == null) throw new IOException("İndirilenler klasöründe dosya oluşturulamadı.");
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            long copied = 0;
            try (FileInputStream in = new FileInputStream(tmp);
                 OutputStream out = resolver.openOutputStream(pending, "w")) {
                if (out == null) throw new IOException("Dosya yazma için açılamadı.");
                byte[] buf = new byte[131072];
                int n;
                while ((n = in.read(buf)) != -1) {
                    check(listener);
                    out.write(buf, 0, n);
                    sha.update(buf, 0, n);
                    copied += n;
                }
            }
            if (copied != bytes) throw new IOException("Kayıt eksik kaldı.");
            check(listener);
            values.clear();
            values.put(MediaStore.MediaColumns.IS_PENDING, 0);
            if (resolver.update(pending, values, null, null) != 1)
                throw new IOException("İndirilen dosya paylaşılan depoya kaydedilemedi.");
            // MediaStore may suffix an existing name to avoid overwriting another file.
            try(android.database.Cursor cur=resolver.query(pending,new String[]{MediaStore.MediaColumns.DISPLAY_NAME},null,null,null)){
                if(cur!=null&&cur.moveToFirst()&&!cur.isNull(0))fileName=cur.getString(0);
            }catch(Exception ignored){}
            pending = null; // committed, no rollback after this point
            note.accept("Kaydedildi • " + DIRECTORY + fileName + "\nSHA-256\n" + hex(sha.digest()));
        } finally {
            if (pending != null) {
                try { resolver.delete(pending, null, null); }
                catch (RuntimeException ignored) { /* MediaStore expires abandoned pending items. */ }
            }
            tmp.delete();
        }
    }
}
