package dev.ikihat.mobile;

import android.content.Context;
import android.os.Looper;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;
import static org.junit.Assert.*;

/** Real JCE AES-GCM via a throw-away injected key. Never touches AndroidKeyStore. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=37, manifest=Config.NONE)
public class WifiVaultTest {
    static final class TemporaryKey implements WifiVault.Keys {
        SecretKey key;
        boolean locked;
        int creations, deletions;
        public SecretKey open(boolean create) throws Exception {
            assertNotSame(Looper.getMainLooper().getThread(), Thread.currentThread());
            if (locked) throw new GeneralSecurityException("never display this");
            if (key == null) {
                if (!create) throw new GeneralSecurityException();
                KeyGenerator g = KeyGenerator.getInstance("AES");
                g.init(256);
                key = g.generateKey();
                creations++;
            }
            return key;
        }
        public void destroy() { key = null; deletions++; }
    }
    private static final String A = " Ağ adı ", B = "Home";
    private static final String LOGIN = "2041c49f206164c4b120 " +
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    private static final String OTHER = "486f6d65 " +
            "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    Context context;
    File file;
    TemporaryKey testKey;
    WifiVault vault;

    @Before public void setUp() throws Exception {
        context = RuntimeEnvironment.getApplication();
        file = new File(context.getNoBackupFilesDir(), "usb-wifi.v1");
        Files.deleteIfExists(file.toPath());
        testKey = new TemporaryKey();
        vault = new WifiVault(context, testKey);
        reload();
        assertTrue(vault.names.isEmpty());
        assertTrue(vault.error.isEmpty());
        assertEquals(0, testKey.creations);
    }

    private void await(BooleanSupplier done) throws Exception {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (!done.getAsBoolean() && System.nanoTime() < deadline) {
            ShadowLooper.idleMainLooper();
            Thread.sleep(5);
        }
        assertTrue("Vault operation timed out. " + vault.error, done.getAsBoolean());
    }

    private void reload() throws Exception {
        vault.load(); await(() -> vault.loaded);
    }

    private String get(String ssid) throws Exception {
        AtomicReference<String> result = new AtomicReference<>();
        AtomicBoolean finished = new AtomicBoolean();
        vault.get(ssid, s -> {
            assertSame(Looper.getMainLooper().getThread(), Thread.currentThread());
            result.set(s); finished.set(true);
        });
        await(finished::get);
        return result.get();
    }

    private boolean save(String ssid, String login) throws Exception {
        AtomicReference<Boolean> finished = new AtomicReference<>();
        vault.save(ssid, login, success -> {
            assertSame(Looper.getMainLooper().getThread(), Thread.currentThread());
            assertTrue(finished.compareAndSet(null, success));
        });
        await(() -> finished.get() != null);
        return finished.get();
    }

    @Test public void saveCallbackOnlyConfirmsCommittedData() throws Exception {
        assertTrue(save(A, LOGIN));
        assertTrue(file.exists());
        assertEquals(Collections.singletonList(A), vault.names);
        assertFalse(save(B, LOGIN));
        assertFalse(vault.error.isEmpty());
        testKey.locked = true;
        assertFalse(save(B, OTHER));
        testKey.locked = false;
        assertEquals(LOGIN, get(A));
        assertNull(get(B));
        assertTrue(save(B, OTHER));
        assertEquals(OTHER, get(B));
    }

    @Test public void exactLoginOrderingAndRemoval() throws Exception {
        vault.save(A, LOGIN);
        vault.save(B, OTHER);
        assertEquals(LOGIN, get(A));
        assertEquals(Arrays.asList(B,A), vault.names);
        try { vault.names.clear(); fail(); } catch (UnsupportedOperationException expected) {}
        assertNull(get("Ağ adı"));
        assertNull(get("home"));
        vault.save(A, LOGIN);
        assertEquals(OTHER, get(B));
        assertEquals(Arrays.asList(A,B), vault.names);
        vault = new WifiVault(context, testKey);
        reload();
        assertEquals(Arrays.asList(A,B), vault.names);
        assertEquals(LOGIN, get(A));
        vault.forget(A);
        assertEquals(OTHER, get(B));
        assertEquals(Collections.singletonList(B), vault.names);
        vault.forget(B);
        reload();
        assertFalse(file.exists());
        assertTrue(vault.names.isEmpty());
        assertEquals(1, testKey.deletions);
        assertNull(testKey.key);
        assertEquals("", vault.error);
    }

    @Test public void freshNonceAndNoPlaintext() throws Exception {
        vault.save(A, LOGIN);
        assertEquals(LOGIN, get(A));
        byte[] before = Files.readAllBytes(file.toPath());
        String text = new String(before, StandardCharsets.UTF_8);
        assertFalse(text.contains(A));
        assertFalse(text.contains(LOGIN.substring(LOGIN.indexOf(' ') + 1)));
        vault.save(A, LOGIN);
        assertEquals(LOGIN, get(A));
        byte[] after = Files.readAllBytes(file.toPath());
        assertFalse(Arrays.equals(Arrays.copyOf(before,12), Arrays.copyOf(after,12)));
        assertEquals(1, testKey.creations);
        vault.save(B, LOGIN); // SSID salt mismatch
        await(() -> !vault.error.isEmpty());
        assertArrayEquals(after, Files.readAllBytes(file.toPath()));
        assertEquals(LOGIN, get(A));
        vault.save(A, LOGIN + "\n");
        await(() -> !vault.error.isEmpty());
        assertArrayEquals(after, Files.readAllBytes(file.toPath()));
    }

    @Test public void unavailableKeyNeverOverwritesCiphertext() throws Exception {
        vault.save(A, LOGIN);
        assertEquals(LOGIN, get(A));
        byte[] stored = Files.readAllBytes(file.toPath());
        testKey.locked = true;
        reload();
        assertTrue(vault.names.isEmpty());
        assertFalse(vault.error.isEmpty());
        assertFalse(vault.error.contains("never display"));
        assertNull(get(A));
        vault.save(B, OTHER);
        assertNull(get(B));
        assertArrayEquals(stored, Files.readAllBytes(file.toPath()));
        testKey.locked = false;
        assertEquals(LOGIN, get(A));
        testKey.key = null;
        vault.save(B, OTHER);
        assertNull(get(B));
        assertEquals(1, testKey.creations);
        assertArrayEquals(stored, Files.readAllBytes(file.toPath()));
    }

    @Test public void deniedFirstWriteDoesNotFallBackAndNewPasswordReplacesOld() throws Exception {
        testKey.locked = true;
        vault.save(A, LOGIN);
        await(() -> !vault.error.isEmpty());
        assertFalse(file.exists());
        assertTrue(vault.names.isEmpty());
        assertEquals(0, testKey.creations);
        testKey.locked = false;
        vault.save(A, LOGIN);
        assertEquals(LOGIN, get(A));
        String replacement = LOGIN.substring(0, LOGIN.indexOf(' ') + 1)
                + OTHER.substring(OTHER.indexOf(' ') + 1);
        vault.save(A, replacement);
        vault.forget(B);
        assertEquals(replacement, get(A));
        assertEquals(Collections.singletonList(A), vault.names);
        vault.clear();
        vault.save(B, OTHER);
        assertEquals(OTHER, get(B));
        assertNull(get(A));
        assertEquals(2, testKey.creations);
    }

    @Test public void tamperingOrTruncationFailsClosedAndAllowsReset() throws Exception {
        vault.save(A, LOGIN);
        assertEquals(LOGIN, get(A));
        byte[] stored = Files.readAllBytes(file.toPath());
        stored[stored.length - 1] ^= 1;
        Files.write(file.toPath(), stored);
        assertNull(get(A));
        vault.save(B, OTHER);
        reload();
        assertFalse(vault.error.isEmpty());
        assertTrue(vault.names.isEmpty());
        assertArrayEquals(stored, Files.readAllBytes(file.toPath()));
        Files.write(file.toPath(), new byte[3]);
        assertNull(get(A));
        vault.clear();
        reload();
        assertEquals("", vault.error);
        assertFalse(file.exists());
        vault.save(B, OTHER);
        assertEquals(OTHER, get(B));
        assertEquals(2, testKey.creations);
    }
}
