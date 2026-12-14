package dev.ikihat.mobile;

import android.os.ParcelFileDescriptor;

/** Owns one detached stream socket. The caller shuts down the stack by closing its peer. */
final class PhoneStack {
    private PhoneStack() {}

    static void run(int ownedFd, long networkHandle, String dns) {
        if (ownedFd < 0) throw new IllegalArgumentException("Geçersiz aktarım kanalı.");
        // Keep initialization inside the guarded call. ART can fail to load or resolve
        // the library before native code has a chance to take ownership of the fd.
        try {
            System.loadLibrary("phone");
            runNative(ownedFd, networkHandle, dns);
        } catch (LinkageError | SecurityException unavailable) {
            try { ParcelFileDescriptor.adoptFd(ownedFd).close(); }
            catch (java.io.IOException ignored) { }
            throw new IllegalStateException("Telefon Wi-Fi bileşeni yüklenemedi.", unavailable);
        }
    }

    private static native void runNative(int ownedFd, long networkHandle, String dns);
}
