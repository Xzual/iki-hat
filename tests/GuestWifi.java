package dev.ikihat.mobile;

import android.content.Context;
import android.hardware.usb.UsbDevice;
import java.io.File;
import java.net.URL;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Desktop JVM test. Only Android resources and physical USB are replaced. */
public final class GuestWifi {
    public static void main(String[] args) throws Exception {
        Context context = new Context();
        CountDownLatch result = new CountDownLatch(1);
        AtomicReference<Exception> failure = new AtomicReference<>();
        try (Link link = new Link(context, new UsbDevice(), null, null, s -> {
            System.out.println(s);
            if (s.contains("IP alındı")) result.countDown();
        })) {
            link.fastRequested="1".equals(System.getenv("TEST_VSOCK"));
            link.singleHt="1".equals(System.getenv("TEST_SINGLE_HT"));
            link.cores="2".equals(System.getenv("TEST_CORES"))?2:1;
            Thread daemon = new Thread(() -> {
                try { link.run(); }
                catch (Exception ex) { failure.set(ex); }
                finally { result.countDown(); }
            });
            daemon.setDaemon(true);
            daemon.start();
            long deadline = System.nanoTime()+TimeUnit.SECONDS.toNanos(100);
            while (!link.scanned && System.nanoTime()<deadline && result.getCount()!=0) {
                Thread.sleep(50);
            }
            if (failure.get()!=null) throw failure.get();
            if (!link.scanned) throw new AssertionError("scan did not finish");
            Link.AP selected = null;
            for (Link.AP ap : link.networks) {
                if ("TestVirtual".equals(ap.name)) selected = ap;
            }
            if (selected==null) throw new AssertionError("TestVirtual missing from Java scan result");
            if (!"WPA2".equals(selected.security)) throw new AssertionError("security: "+selected.security);
            System.out.println("Java selected "+selected.name+" ("+selected.security+")");
            link.login(selected.name,"Synthetic-Lab-Only");
            if (!result.await(105,TimeUnit.SECONDS)) throw new AssertionError("association timeout");
            if (failure.get()!=null) throw failure.get();
            if(link.fastActive!=link.fastRequested)throw new AssertionError("unexpected bridge "+link.bridgeName());
            String local=link.bridgeSpeed(3,link.radioVersion);
            if(!local.contains("Kesintisiz alım"))throw new AssertionError(local);
            System.out.println("PASS "+link.bridgeName()+" 3 trials "+local);
            Link.Stats initial=link.snapshot(link.radioVersion);
            if(initial==null||initial.count()!=link.cores||link.fallback)throw new AssertionError("no guest station data");
            File actual = new File(context.getCacheDir(),"downloaded.dat");
            File expected = new File(context.getCacheDir(),"root/test/binary.dat");
            Transfer.download(new URL("https://test.invalid/binary.dat"), actual,
                    new Transfer.Route[]{link}, new Transfer.Listener() {
                public boolean cancelled() { return false; }
                public void progress(long done, long total, long a, long b) { }
            });
            if (!Arrays.equals(Files.readAllBytes(expected.toPath()),Files.readAllBytes(actual.toPath()))) {
                throw new AssertionError("mismatched file");
            }
            Link.Stats last=link.snapshot(link.radioVersion);
            if(last==null||last.delta(initial,9)<=0||!last.describe(initial).contains("MHz"))
                throw new AssertionError("invalid guest radio or CPU statistics");
            if(last.technical(initial).isEmpty()||last.delta(initial,16)<=0)throw new AssertionError("missing network counters");
            System.out.println("PASS "+last.count()+" guest cores, TCP stats and guest station samples before/after download");
            System.out.println("PASS JVM Link + virtual guest + scan + WPA2 + DHCP + DNS + TLS + Transfer, "
                    +actual.length()+" bytes matched");
        }
    }
}
