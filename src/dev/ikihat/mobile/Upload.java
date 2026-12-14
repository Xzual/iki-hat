package dev.ikihat.mobile;

import android.content.Context;
import android.net.Uri;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** One streaming HTTPS request. No application retry, redirect or response-body logging. */
public final class Upload {
    private Upload() {}
    private static final class Problem extends IOException {
        private static final long serialVersionUID = 1L;
        Problem(String s) { super(s); }
    }
    private static final String TIMEOUT = "Gönderim zaman aşımına uğradı. Yeniden denemeden önce sunucuyu kontrol et.";
    private static String safeName(String input) {
        if (input == null) return "dosya.bin";
        String name = input.replaceAll("[^\\p{L}\\p{N} _().-]+", "_")
                           .replaceAll("^[ .]+|[ .]+$", "");
        if (name.isEmpty()) return "dosya.bin";
        return name.codePointCount(0, name.length()) <= 100 ? name : name.substring(0, name.offsetByCodePoints(0, 100));
    }
    private static void check(Transfer.Listener listener) throws InterruptedIOException {
        if (listener.cancelled() || Thread.currentThread().isInterrupted())
            throw new InterruptedIOException("Gönderim durduruldu.");
    }
    // HttpURLConnection has no write timeout. Disconnect on cancellation or stalled I/O.
    private static final class Guard {
        final CountDownLatch done = new CountDownLatch(1);
        volatile long last = System.nanoTime();
        volatile boolean timeout;
        void watch(HttpURLConnection c, InputStream in, Transfer.Listener listener) {
            Thread owner = Thread.currentThread();
            Thread t = new Thread(() -> {
                try {
                    while (!done.await(125, TimeUnit.MILLISECONDS)) {
                        timeout = System.nanoTime() - last > TimeUnit.SECONDS.toNanos(60);
                        if (owner.isInterrupted() || listener.cancelled() || timeout) {
                            c.disconnect();
                            try { in.close(); } catch (IOException ignored) {}
                            return;
                        }
                    }
                } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
            }, "IkiHat-upload-watch");
            t.setDaemon(true);
            t.start();
        }
        void tick(Transfer.Listener listener) throws IOException {
            check(listener);
            if (timeout) throw new Problem(TIMEOUT);
            last = System.nanoTime();
        }
    }

    public static void send(Context ctx, Uri file, String displayName, long length, URL destination,
                            boolean multipart, Transfer.Route route, Transfer.Listener listener,
                            Consumer<String> note) throws Exception {
        if (file == null || !"content".equals(file.getScheme()) || length < -1)
            throw new Problem("Sistem dosya seçicisinden bir dosya seç.");
        if (destination == null || !"https".equalsIgnoreCase(destination.getProtocol())
                || destination.getHost().isEmpty() || destination.getUserInfo() != null)
            throw new Problem("Kullanıcı adı ve parola içermeyen bir HTTPS yükleme adresi gir.");
        if (route == null) throw new Problem("Seçilen bağlantı hazır değil.");
        check(listener);
        String boundary = "IkiHat" + UUID.randomUUID().toString().replace("-", "");
        String mime = null;
        try { mime = ctx.getContentResolver().getType(file); } catch (RuntimeException ignored) {}
        if (mime == null || !mime.matches("[A-Za-z0-9.+_-]+/[A-Za-z0-9.+_-]+")) mime = "application/octet-stream";
        byte[] header = multipart ? ("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\""
                + safeName(displayName) + "\"\r\nContent-Type: " + mime + "\r\n\r\n")
                .getBytes(StandardCharsets.UTF_8) : new byte[0];
        byte[] tail = multipart ? ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.US_ASCII) : new byte[0];
        if (length > Long.MAX_VALUE - header.length - tail.length) throw new Problem("Dosya çok büyük.");
        Guard guard = new Guard();
        HttpURLConnection c = null;
        int status;
        try (InputStream in = ctx.getContentResolver().openInputStream(file)) {
            if (in == null) throw new Problem("Dosya okunamadı. Dosyayı yeniden seç.");
            check(listener);
            c = route.open(destination);
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(20000);
            c.setReadTimeout(30000);
            c.setUseCaches(false);
            c.setDoOutput(true);
            c.setRequestMethod(multipart ? "POST" : "PUT");
            c.setRequestProperty("Content-Type", multipart ? "multipart/form-data; boundary=" + boundary : mime);
            if (length < 0) c.setChunkedStreamingMode(32768);
            else c.setFixedLengthStreamingMode(length + header.length + tail.length);
            guard.watch(c, in, listener);
            listener.progress(0, length, 0, 0);
            guard.tick(listener);
            // Only finalize the outgoing stream after the entire chosen file has been read.
            // In particular, do not finish a truncated chunked request on cancellation.
            OutputStream out = c.getOutputStream();
            guard.tick(listener);
            if (multipart) out.write(header);
            byte[] buf = new byte[32768];
            long sent = 0, last = System.nanoTime();
            while (true) {
                guard.tick(listener);
                int n = in.read(buf);
                guard.tick(listener);
                if (n < 0) break;
                if (length >= 0 && n > length - sent) throw new Problem("Dosya boyutu değişti. Dosyayı yeniden seç.");
                out.write(buf, 0, n);
                sent += n;
                long now = System.nanoTime();
                if (now - last >= 250000000L) {
                    listener.progress(sent, length, sent, 0);
                    last = now;
                }
            }
            if (length >= 0 && sent != length) throw new Problem("Dosya eksik okundu. Gönderim tamamlanmadı.");
            if (multipart) out.write(tail);
            out.close();
            guard.tick(listener);
            listener.progress(sent, length, sent, 0);
            note.accept("Dosya gönderildi. Sunucudan yanıt bekleniyor…");
            status = c.getResponseCode();
            guard.tick(listener);
            if (status >= 300 && status < 400)
                throw new Problem("Sunucu yönlendirme istedi (HTTP " + status + "). Doğrudan yükleme adresini kullan.");
            if (status < 200 || status >= 300)
                throw new Problem("Sunucu yüklemeyi onaylamadı (HTTP " + status + ").");
        } catch (Exception e) {
            check(listener);
            if (e instanceof Problem) throw e;
            if (guard.timeout || e instanceof SocketTimeoutException) throw new Problem(TIMEOUT);
            // Low-level exception text may contain a signed URL or a provider path.
            throw new Problem("Gönderim doğrulanamadı. Dosya erişimini, bağlantıyı ve sunucuyu kontrol et.");
        } finally {
            guard.done.countDown();
            if (c != null) c.disconnect();
        }
        note.accept("Sunucu dosyayı kabul etti (HTTP " + status + ").");
    }
}
