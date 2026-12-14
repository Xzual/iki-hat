package dev.ikihat.mobile;

import android.content.Context;
import android.content.res.AssetManager;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.Build;

import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Read-only snapshots. No opening devices, permission prompts, or network access. */
public final class Inventory {
    private static final String N14 = "0b05:17e8";
    private static final String LAN = "0bda:8153";
    private static final String HP = "03f0:534a";
    private static final String[] PARTS = {"Image", "fw.bin", "root.gz"};

    private static final String PLATFORM_OK = "ARM64 destekleniyor · libguest.so çalıştırma izni var.";
    private static final String HASH_OK = "Üç bileşenin SHA-256 değeri paketle eşleşti.";

    private Inventory() {}

    private static String id(UsbDevice d) {
        return String.format(Locale.ROOT, "%04x:%04x", d.getVendorId() & 65535,
                d.getProductId() & 65535);
    }

    private static String driver(String id) {
        switch (id) {
            case N14: return "rt2800usb";
            case LAN: return "r8152";
            case HP: return "hub";
            default: return "";
        }
    }

    // Untrusted USB strings are confined to the on-screen description. Suppress
    // control characters, directional overrides, markup and unbounded text.
    private static String name(String value) {
        if (value == null) return "";
        StringBuilder s = new StringBuilder();
        boolean gap = false;
        for (int i = 0; i < value.length() && s.length() < 42; i++) {
            char c = value.charAt(i);
            if (Character.isLetterOrDigit(c) || ".-_+()/".indexOf(c) >= 0) {
                if (gap && s.length() > 0) s.append(' ');
                s.append(c);
                gap = false;
            } else gap = true;
        }
        return s.toString();
    }

    private static String label(UsbDevice d, String id) {
        switch (id) {
            case N14: return "ASUS USB-N14 · RT5372";
            case LAN: return "Realtek RTL8153 · Ethernet";
            case HP: return "HP Travel USB-C · Dock";
            default:
                if (d.getDeviceClass() == UsbConstants.USB_CLASS_HUB) return "USB çoklayıcı";
                String maker = name(d.getManufacturerName());
                String model = name(d.getProductName());
                String text = model.startsWith(maker) ? model : (maker + " " + model).trim();
                return text.isEmpty() ? "USB aygıtı" : text;
        }
    }

    private static String channels(UsbDevice d) {
        // Match Link's first-interface selection and UsbWire's bulk requirements.
        if (d.getInterfaceCount() == 0) return "USB arayüzü görünmüyor.";
        UsbInterface iface = d.getInterface(0);
        int rx = 0, tx = 0;
        boolean[] addresses = new boolean[256];
        for (int j = 0; j < iface.getEndpointCount(); j++) {
            UsbEndpoint ep = iface.getEndpoint(j);
            if (ep.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK) continue;
            int addr = ep.getAddress();
            if ((addr & ~0x8f) != 0 || (addr & 15) == 0 || addresses[addr]
                    || ep.getMaxPacketSize() < 1) return "Geçersiz USB uç noktası.";
            addresses[addr] = true;
            if ((addr & 128) != 0) rx++; else tx++;
        }
        String s = "USB veri kanalları · " + rx + " giriş, " + tx + " çıkış";
        if (rx == 0 || tx == 0) s += "\nGiriş ve çıkış birlikte gerekli.";
        if (d.getConfigurationCount() != 1 || d.getInterfaceCount() != 1)
            s += "\nUSB düzeni bu sürümle uyumsuz olabilir.";
        return s;
    }

    private static String permission(UsbManager m, UsbDevice d) {
        try {
            return m.hasPermission(d) ? "Uygulamaya USB izni verildi" : "Uygulamanın USB izni yok";
        } catch (RuntimeException ignored) {
            return "USB izni okunamadı";
        }
    }

    private static String snapshot(UsbManager m, boolean compact) {
        if (m == null) return "USB hizmeti kullanılamıyor.";
        ArrayList<String> entries = new ArrayList<>();
        String n14 = null;
        try {
            for (UsbDevice d : m.getDeviceList().values()) {
                String id = id(d);
                if (compact) {
                    // Do not access any device strings, paths or permissions here.
                    String known = driver(id);
                    entries.add(known.isEmpty() ? id : id + " (" + known + ")");
                    continue;
                }
                String text = label(d, id) + " · " + id;
                if (N14.equals(id)) {
                    text += "\nGereken sürücü · rt2800usb\n" + permission(m, d) + "\n" + channels(d);
                    if (n14 == null) { n14 = text; continue; }
                } else if (LAN.equals(id)) {
                    text += "\nGereken sürücü · r8152\nEthernet’i Android yönetir.";
                }
                entries.add(text);
            }
        } catch (RuntimeException ignored) {
            return "USB listesi okunamadı. Tekrar dene.";
        }
        if (entries.isEmpty() && n14 == null) return "Görünür USB aygıtı yok.";
        Collections.sort(entries);
        if (compact) return String.join(" · ", entries);
        entries.add(0, n14 == null ? "ASUS USB-N14 görünmüyor." : n14);
        return String.join("\n\n", entries)
                + "\n\nListede görünmek internet bağlantısını doğrulamaz.";
    }

    public static String describe(UsbManager manager) { return snapshot(manager, false); }

    public static String summary(UsbManager manager) { return snapshot(manager, true); }

    private static Map<String, String> manifest(AssetManager assets) throws IOException {
        Map<String, String> hashes = new HashMap<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                assets.open("components.sha256"), StandardCharsets.US_ASCII))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.length() < 67 || !line.startsWith("  ", 64)) throw new IOException();
                String part = line.substring(66);
                String digest = line.substring(0, 64);
                if (!Arrays.asList(PARTS).contains(part) || !digest.matches("[0-9a-f]{64}")
                        || hashes.put(part, digest) != null) throw new IOException();
            }
        }
        if (hashes.size() != PARTS.length) throw new IOException();
        return hashes;
    }

    private static String nativeCheck(Context ctx) {
        try {
            if (!Arrays.asList(Build.SUPPORTED_ABIS).contains("arm64-v8a"))
                return "Android ARM64 desteği bulunamadı.";
            String dir = ctx.getApplicationInfo().nativeLibraryDir;
            if (dir == null) return "ARM64 çalışma dizini bulunamadı.";
            File exe = new File(dir, "libguest.so");
            if (!exe.isFile()) return "libguest.so bulunamadı.";
            if (!exe.canExecute()) return "libguest.so çalıştırma izni yok.";
            byte[] header = new byte[20];
            try (DataInputStream in = new DataInputStream(new FileInputStream(exe))) {
                in.readFully(header);
            }
            // ELF64 little endian, EM_AARCH64. Never start the guest for this check.
            if (header[0] != 127 || header[1] != 'E' || header[2] != 'L' || header[3] != 'F'
                    || header[4] != 2 || header[5] != 1 || (header[18] & 255) != 183 || header[19] != 0)
                return "libguest.so ARM64 biçiminde değil.";
            return PLATFORM_OK;
        } catch (Exception ignored) {
            return "ARM64 bileşeni denetlenemedi.";
        }
    }

    /** Accept only an unmodified successful return value from verify(). */
    public static boolean verified(String result) {
        return (PLATFORM_OK + "\n" + HASH_OK).equals(result);
    }

    /** Run on a worker thread. Compares the installed assets with the APK's
     * own manifest. This does not check the publisher's identity or execute code. */
    public static String verify(Context ctx) {
        String platform = nativeCheck(ctx);
        try {
            AssetManager assets = ctx.getAssets();
            Map<String, String> hashes = manifest(assets);
            byte[] buf = new byte[131072];
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            for (String part : PARTS) {
                try (InputStream in = assets.open(part, AssetManager.ACCESS_STREAMING)) {
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        if (Thread.currentThread().isInterrupted()) return "Denetim durduruldu.";
                        sha.update(buf, 0, n);
                    }
                } catch (IOException ignored) {
                    return platform + "\n" + part + " okunamadı.";
                }
                StringBuilder digest = new StringBuilder();
                for (byte b : sha.digest()) digest.append(String.format(Locale.ROOT, "%02x", b & 255));
                if (!hashes.get(part).contentEquals(digest))
                    return platform + "\n" + part + " için SHA-256 uyuşmuyor.";
            }
            return platform + "\n" + HASH_OK;
        } catch (Exception ignored) {
            return platform + "\nPaketin SHA-256 listesi doğrulanamadı.";
        }
    }
}
