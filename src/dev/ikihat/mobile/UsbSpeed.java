package dev.ikihat.mobile;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicReferenceArray;

/** Explicit USB-only comparison. Run off the main thread. Nothing is written to disk. */
final class UsbSpeed {
    private static final String HOST = "https://speed.cloudflare.com/__down?bytes=";
    private static final String TIMEOUT = "Zaman aşımı";
    private static final String FAILED = "Ölçüm tamamlanamadı";
    private static final Locale TR = new Locale("tr", "TR");
    private UsbSpeed() {}

    static final class Result {
        final String text;
        final int choice; // 0 = inconclusive, 1 = single, 4 = parallel
        final double usbMBps,singleRate,multiRate;
        Result(String text, int choice) { this(text,choice,0,0); }
        Result(String text, int choice, double single,double multi) {
            this.text=text; this.choice=choice; singleRate=single;multiRate=multi;
            usbMBps=choice==4?multi:choice==1?single:0;
        }
    }

    static String test(Transfer.Route route) { return compare(route).text; }

    static Result compare(Transfer.Route route) { return compare(route,null); }
    static Result compare(Transfer.Route route, Runnable boundary) {
        if (route == null) return new Result("USB Wi-Fi bağlı değil.", 0);
        if (Thread.currentThread().isInterrupted()) return new Result("Ölçüm durduruldu.", 0);
        try {
            Trial single = new Trial(route, 1, 2000000);
            String first = "Tek bağlantı  " + single.run();
            if (single.failure.get() != null) return new Result(first, 0);
            first += "\nİlk veri " + TimeUnit.NANOSECONDS.toMillis(single.firstWait)
                    + " ms · Aktarım " + (single.bodyTime < 1000000L ? "çok kısa" : format(single.bodyRate));
            // Collect an optional counter snapshot outside either trial's timers.
            if (boundary!=null) boundary.run();
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            Trial multi = new Trial(route, 4, 1000000);
            String text = first + "\n4 bağlantı toplamı  " + multi.run();
            if (multi.failure.get() != null || single.bodyTime < 100000000L ||
                    multi.bodyTime < 100000000L || multi.peak < 2) return new Result(text, 0);
            // A larger payload amortizes connection setup. Do not attribute an
            // apparent gain from that alone to parallel transport.
            if (multi.rate < single.rate * 1.15) return new Result(text, 1, single.rate,multi.rate);
            return multi.bodyRate >= single.bodyRate ? new Result(text,4,single.rate,multi.rate) : new Result(text,0,single.rate,multi.rate);
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
            return new Result("Ölçüm durduruldu.", 0);
        }
    }

    private static String format(double rate) { return String.format(TR, "%.2f MB/sn", rate); }

    private static final class Trial {
        final Transfer.Route route;
        final int bytes;
        final Thread[] workers;
        final long[] firstByte, lastByte;
        final CountDownLatch ready, stopped, start = new CountDownLatch(1), done = new CountDownLatch(1);
        final AtomicInteger remaining;
        final AtomicReference<String> failure = new AtomicReference<>();
        final AtomicReferenceArray<HttpURLConnection> connections;
        volatile boolean cancelled;
        long firstWait = Long.MAX_VALUE, bodyTime;
        int peak;
        double rate, bodyRate;

        Trial(Transfer.Route route, int count, int size) {
            this.route = route;
            bytes = size;
            workers = new Thread[count];
            firstByte = new long[count];
            lastByte = new long[count];
            connections = new AtomicReferenceArray<>(count);
            ready = new CountDownLatch(count);
            stopped = new CountDownLatch(count);
            remaining = new AtomicInteger(count);
        }

        String run() throws InterruptedException {
            try {
                for (int i = 0; i < workers.length; ++i) {
                    final int id = i;
                    workers[i] = new Thread(() -> request(id), "USB-speed-" + id);
                    workers[i].setDaemon(true);
                    workers[i].start();
                }
                if (!ready.await(5, TimeUnit.SECONDS)) return fail(TIMEOUT);
                // One wall clock per trial. Includes TCP, TLS and all setup on the route.
                long begin = System.nanoTime();
                start.countDown();
                if (!done.await(55, TimeUnit.SECONDS)) return fail(TIMEOUT);
                if (failure.get() != null) return failure.get();
                long elapsed = 0;
                for (int i = 0; i < workers.length; ++i) {
                    elapsed = Math.max(elapsed, lastByte[i] - begin);
                    firstWait = Math.min(firstWait, firstByte[i] - begin);
                    int active = 0;
                    for (int j = 0; j < workers.length; ++j)
                        if (firstByte[j] <= firstByte[i] && lastByte[j] > firstByte[i]) ++active;
                    peak = Math.max(peak, active);
                }
                long total = (long)bytes * workers.length;
                rate = total * 1000.0 / Math.max(1L, elapsed);
                bodyTime = elapsed - firstWait;
                bodyRate = (total - 1) * 1000.0 / Math.max(1L, bodyTime);
                String label = format(rate);
                // Four requests may be open while only some of their bodies overlap.
                if (peak < workers.length) label += peak == 1 ? "\nAktarımlar sırayla gerçekleşti."
                        : "\nAynı anda en fazla " + peak + " aktarım görüldü.";
                return label;
            } finally {
                cancelled = true;
                start.countDown();
                if (remaining.get() > 0) {
                    for (Thread t : workers) if (t != null) t.interrupt();
                    for (int i = 0; i < workers.length; i++) close(i);
                    stopped.await(500, TimeUnit.MILLISECONDS);
                }
            }
        }

        private void close(int id) {
            HttpURLConnection c = connections.getAndSet(id, null);
            if (c != null) try { c.disconnect(); } catch (RuntimeException ignored) {}
        }

        private String fail(String reason) {
            failure.compareAndSet(null, reason);
            done.countDown();
            return failure.get();
        }

        private void request(int id) {
            try {
                ready.countDown();
                start.await();
                if (cancelled || failure.get() != null) return;
                HttpURLConnection c = route.open(new URL(HOST + bytes));
                connections.set(id, c);
                if (cancelled || failure.get() != null) return;
                c.setRequestMethod("GET");
                c.setUseCaches(false);
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(15000);
                c.setReadTimeout(24000);
                c.setRequestProperty("Cache-Control", "no-cache, no-store");
                c.setRequestProperty("Accept-Encoding", "identity");
                c.setRequestProperty("Connection", "close");
                int status = c.getResponseCode();
                if (status != 200) { fail("HTTP " + status); return; }
                String encoding = c.getHeaderField("Content-Encoding");
                String mime = c.getHeaderField("Content-Type");
                long length = c.getContentLengthLong();
                if ((length >= 0 && length != bytes) || c.getHeaderField("Content-Range") != null ||
                    (encoding != null && !encoding.equalsIgnoreCase("identity")) ||
                    (mime != null && mime.toLowerCase(Locale.ROOT).contains("html"))) {
                    fail("Beklenmeyen test yanıtı"); return;
                }
                try (InputStream in = c.getInputStream()) {
                    byte[] data = new byte[32768];
                    int count = 0;
                    while (count < bytes) {
                        if (cancelled || failure.get() != null) return;
                        // Read one byte first so its timestamp excludes later payload.
                        int n = in.read(data, 0, count == 0 ? 1 : Math.min(data.length, bytes - count));
                        if (n <= 0) { fail("Eksik veri"); return; }
                        if (count == 0) firstByte[id] = System.nanoTime();
                        count += n;
                    }
                    lastByte[id] = System.nanoTime();
                    // Chunked responses lack a declared size. Confirm the actual end.
                    if (length < 0 && in.read() != -1) fail("Beklenmeyen veri boyutu");
                }
            } catch (SocketTimeoutException e) {
                fail(TIMEOUT);
            } catch (IOException | RuntimeException | InterruptedException e) {
                fail(FAILED);
            } finally {
                close(id);
                stopped.countDown();
                if (remaining.decrementAndGet() == 0) done.countDown();
            }
        }
    }
}
