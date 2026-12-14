package dev.ikihat.mobile;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Optional USB network profiles, separate from settings and backups. A WPA2
 * PSK grants network access. Neither SSIDs nor PSKs appear in filenames, key
 * aliases or error messages. Only the ordered names are cached in memory.
 */
final class WifiVault {
    private static final String STORE = "AndroidKeyStore";
    private static final String ALIAS = "dev.ikihat.mobile.usbwifi.v1";
    private static final String FILE = "usb-wifi.v1";
    private static final int MAX = 256, IV = 12, TAG = 16;
    private static final byte[] AAD = ALIAS.getBytes(StandardCharsets.US_ASCII);
    private static final String HEX = "0123456789abcdef";
    private static final String READ_ERROR =
            "Kayıtlı ağlar açılamadı. Tekrar dene. Sorun sürerse kayıtları temizleyip ağları yeniden ekle.";
    // Serialize across service recreation as well as within a single service.
    private static final ExecutorService SERIAL = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "USB-profiles");
        t.setDaemon(true);
        return t;
    });
    private final AtomicLong loads = new AtomicLong();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Context app;
    private final Keys keys;
    volatile boolean loaded;
    volatile String error = "";
    volatile List<String> names = Collections.emptyList();

    // Only tests inject keys. The production path never falls back to another provider.
    interface Keys {
        SecretKey open(boolean create) throws Exception;
        void destroy() throws Exception;
    }

    private static final class DeviceKeys implements Keys {
        private KeyStore store() throws Exception {
            KeyStore ks = KeyStore.getInstance(STORE);
            ks.load(null);
            return ks;
        }
        public SecretKey open(boolean create) throws Exception {
            KeyStore ks = store();
            Key key = ks.getKey(ALIAS, null);
            if (key instanceof SecretKey) return (SecretKey) key;
            if (!create || key != null || ks.containsAlias(ALIAS))
                throw new GeneralSecurityException();
            KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE);
            g.init(new KeyGenParameterSpec.Builder(ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(256)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true)
                    .build());
            return g.generateKey();
        }
        public void destroy() throws Exception { store().deleteEntry(ALIAS); }
    }

    WifiVault(Context ctx) { this(ctx, new DeviceKeys()); }

    WifiVault(Context ctx, Keys keys) {
        app = ctx.getApplicationContext();
        this.keys = keys;
    }

    private AtomicFile file() throws IOException {
        File dir = app.getNoBackupFilesDir();
        if (dir == null || !dir.isDirectory()) throw new IOException();
        return new AtomicFile(new File(dir, FILE));
    }

    private static final class Records extends LinkedHashMap<String,byte[]> {
        void wipe() {
            for (byte[] value : values()) Arrays.fill(value, (byte)0);
            clear();
        }
    }

    private void publish(Records rows) {
        names = Collections.unmodifiableList(new ArrayList<>(rows.keySet()));
        error = "";
    }

    void load() {
        long ticket = loads.incrementAndGet();
        loaded = false;
        SERIAL.execute(() -> {
            Records rows = new Records();
            try {
                read(rows);
                publish(rows);
            } catch (Exception ex) {
                names = Collections.emptyList();
                error = READ_ERROR;
            } finally {
                rows.wipe();
                if (ticket == loads.get()) loaded = true;
            }
        });
    }

    void get(String ssid, Consumer<String> result) {
        SERIAL.execute(() -> {
            Records rows = new Records();
            String answer = null;
            try {
                read(rows);
                publish(rows);
                byte[] key = rows.get(ssid);
                if (key == null) error = "Bu ağın kaydı bulunamadı.";
                else answer = login(ssid, key);
            } catch (Exception ex) {
                error = READ_ERROR;
            } finally {
                rows.wipe();
            }
            final String reply = answer;
            main.post(() -> result.accept(reply));
        });
    }

    /** Call only for a successful, explicitly remembered connection. */
    void save(String ssid, String derived) { save(ssid, derived, null); }

    /** Completion runs on the main thread after the atomic write was checked. */
    void save(String ssid, String derived, Consumer<Boolean> done) {
        SERIAL.execute(() -> {
            boolean saved = false;
            Records old = new Records(), next = new Records();
            try {
                next.put(ssid, parse(ssid, derived));
                read(old);
                if (old.size() >= MAX && !old.containsKey(ssid)) {
                    error = "Kayıt sınırına ulaşıldı. Bir ağı unut ve tekrar dene.";
                    return;
                }
                for (Map.Entry<String,byte[]> row : old.entrySet())
                    if (!ssid.equals(row.getKey())) next.put(row.getKey(), row.getValue());
                write(next);
                publish(next);
                saved = true;
            } catch (Exception ex) {
                error = "Ağ kaydedilemedi. Mevcut bağlantı etkilenmez.";
            } finally {
                old.wipe();
                next.wipe();
                if (done != null) {
                    final boolean success = saved;
                    main.post(() -> done.accept(success));
                }
            }
        });
    }

    void forget(String ssid) {
        SERIAL.execute(() -> {
            Records rows = new Records();
            try {
                read(rows);
                byte[] removed = rows.remove(ssid);
                if (removed != null) {
                    Arrays.fill(removed, (byte)0);
                    if (rows.isEmpty()) erase(); else write(rows);
                }
                publish(rows);
            } catch (Exception ex) {
                error = "Kayıt silinemedi. Tekrar dene.";
            } finally {
                rows.wipe();
            }
        });
    }

    /** Explicit user reset works even when old ciphertext cannot be opened. */
    void clear() {
        SERIAL.execute(() -> {
            try {
                erase();
                error = "";
            } catch (Exception ex) {
                error = "Kayıtlar tamamen silinemedi. Tekrar dene.";
            }
        });
    }

    private void erase() throws Exception {
        AtomicFile f = file();
        f.delete();
        if (present(f) || new File(f.getBaseFile() + ".new").exists()) throw new IOException();
        names = Collections.emptyList();
        keys.destroy();
    }

    private static boolean present(AtomicFile f) {
        // API 29 AtomicFile can restore a previous transaction from .bak.
        return f.getBaseFile().exists() || new File(f.getBaseFile() + ".bak").exists();
    }

    private static byte[] bytes(String ssid) throws IOException {
        if (ssid == null || ssid.length() > 32) throw new IOException();
        byte[] name = ssid.getBytes(StandardCharsets.UTF_8);
        if (name.length == 0 || name.length > 32 ||
                !new String(name, StandardCharsets.UTF_8).equals(ssid)) throw new IOException();
        for (int i = 0; i < ssid.length(); ) {
            int code = ssid.codePointAt(i);
            if (Character.isISOControl(code) || Character.getType(code) == Character.FORMAT
                    || code == 0x2028 || code == 0x2029) throw new IOException();
            i += Character.charCount(code);
        }
        return name;
    }

    private static void hex(byte[] src, char[] dst, int offset) {
        for (byte b : src) {
            dst[offset++] = HEX.charAt((b & 255) >>> 4);
            dst[offset++] = HEX.charAt(b & 15);
        }
    }

    // Match Link.derive exactly, without deriving the WPA key a second time.
    private static String login(String ssid, byte[] key) throws IOException {
        byte[] name = bytes(ssid);
        char[] result = new char[name.length * 2 + 65];
        try {
            hex(name, result, 0);
            result[name.length * 2] = ' ';
            hex(key, result, name.length * 2 + 1);
            return new String(result);
        } finally { Arrays.fill(result, '\0'); }
    }

    private static byte[] parse(String ssid, String login) throws IOException {
        byte[] name = bytes(ssid);
        int start = name.length * 2 + 1;
        char[] prefix = new char[start];
        hex(name, prefix, 0);
        prefix[start - 1] = ' ';
        if (login == null || login.length() != start + 64 || !login.startsWith(new String(prefix)))
            throw new IOException();
        byte[] key = new byte[32];
        for (int i = 0; i < key.length; i++) {
            int a = HEX.indexOf(login.charAt(start++)), b = HEX.indexOf(login.charAt(start++));
            if (a < 0 || b < 0) {
                Arrays.fill(key, (byte)0);
                throw new IOException();
            }
            key[i] = (byte)((a << 4) | b);
        }
        return key;
    }

    private static byte[] stored(AtomicFile f) throws IOException {
        try (FileInputStream in = f.openRead()) {
            long n = in.getChannel().size();
            if (n < IV + TAG + 2 || n > IV + TAG + 2 + MAX * 65) throw new IOException();
            byte[] data = new byte[(int)n];
            new java.io.DataInputStream(in).readFully(data);
            if (in.read() != -1) throw new IOException();
            return data;
        }
    }

    private void read(Records rows) throws Exception {
        AtomicFile f = file();
        byte[] encrypted;
        try {
            encrypted = stored(f);
        } catch (FileNotFoundException missing) {
            if (present(f)) throw missing;
            return;
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, keys.open(false),
                new GCMParameterSpec(TAG * 8, encrypted, 0, IV));
        cipher.updateAAD(AAD);
        byte[] plain = cipher.doFinal(encrypted, IV, encrypted.length - IV);
        try {
            ByteBuffer in = ByteBuffer.wrap(plain);
            int count = in.getShort() & 65535;
            if (count > MAX || count == 0) throw new IOException();
            for (int i = 0; i < count; i++) {
                int n = in.get() & 255;
                if (n < 1 || n > 32 || in.remaining() < n + 32) throw new IOException();
                byte[] name = new byte[n];
                in.get(name);
                String ssid = new String(name, StandardCharsets.UTF_8);
                if (!Arrays.equals(bytes(ssid), name) || rows.containsKey(ssid)) throw new IOException();
                byte[] key = new byte[32];
                in.get(key);
                rows.put(ssid, key);
            }
            if (in.hasRemaining()) throw new IOException();
        } finally { Arrays.fill(plain, (byte)0); }
    }

    private void write(Records rows) throws Exception {
        // The encrypted payload stores count, then UTF-8 length, SSID and raw PSK per entry.
        ByteBuffer clear = ByteBuffer.allocate(2 + 65 * rows.size());
        byte[] encrypted;
        try {
            clear.putShort((short)rows.size());
            for (Map.Entry<String,byte[]> row : rows.entrySet()) {
                byte[] name = bytes(row.getKey());
                clear.put((byte)name.length).put(name).put(row.getValue());
            }
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, keys.open(true));
            cipher.updateAAD(AAD);
            byte[] iv = cipher.getIV();
            if (iv == null || iv.length != IV) throw new GeneralSecurityException();
            byte[] body = cipher.doFinal(clear.array(), 0, clear.position());
            encrypted = ByteBuffer.allocate(IV + body.length).put(iv).put(body).array();
        } finally { Arrays.fill(clear.array(), (byte)0); }

        AtomicFile f = file();
        FileOutputStream out = f.startWrite();
        try {
            out.write(encrypted);
            out.getFD().sync();
        } catch (Exception failed) {
            f.failWrite(out);
            throw failed;
        }
        f.finishWrite(out);
        // Some Android releases log rename failures instead of throwing them.
        if (!Arrays.equals(encrypted, stored(f))) throw new IOException();
    }
}
