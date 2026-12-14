package dev.ikihat.mobile;

import android.hardware.usb.UsbDeviceConnection;
import java.util.Locale;

/**
 * Non-mutating probe for USB-N14. The caller owns the connection and interface.
 * Protocol references (Linux drivers/net/wireless/ralink/rt2x00/):
 * rt2x00usb.h (USB_MULTI_READ), rt2x00usb.c (rt2x00usb_register_read_async),
 * rt2800.h (registers), rt2800lib.c (rt2800_wait_csr_ready, rt2800_probe_rt,
 * rt2800_load_firmware), rt2800usb.c (USB ID, CONFIG_RT2800USB_RT53XX).
 * No radio setup, firmware upload, EEPROM access, or data traffic.
 */
public final class Ralink {
    private Ralink() {}

    private static final int MAC_CSR0 = 0x1000;
    private static final int MAC_SYS_CTRL = 0x1004;
    private static final int PBF_SYS_CTRL = 0x0400;

    private static int little16(byte[] bytes, int offset) {
        return (bytes[offset] & 255) | ((bytes[offset + 1] & 255) << 8);
    }

    private static boolean isN14(byte[] d) {
        // USB device descriptor, not a configuration or interface descriptor.
        return d != null && d.length >= 18 && d[0] == 18 && d[1] == 1
            && little16(d, 8) == 0x0b05 && little16(d, 10) == 0x17e8;
    }

    private static Integer read(UsbDeviceConnection c, int register) {
        byte[] data = new byte[4];
        // IN | VENDOR | DEVICE, USB_MULTI_READ, wValue=0, wIndex=register.
        int n = c.controlTransfer(0xc0, 7, 0, register, data, data.length, 350);
        if (n != data.length) return null;
        int value = little16(data, 0) | (little16(data, 2) << 16);
        return value == -1 ? null : Integer.valueOf(value);
    }

    /** Call from a worker thread after obtaining USB permission and claiming without force. */
    public static String inspect(UsbDeviceConnection c) {
        if (c == null) return "USB bağlantısı açılamadı.";
        try {
            if (!isN14(c.getRawDescriptors())) {
                return "ASUS USB-N14 kimliği doğrulanamadı. Çip sorgulanmadı.";
            }
            Integer csr = null;
            for (int i = 0; i < 3; ++i) {
                if (i > 0) Thread.sleep(20);
                csr = read(c, MAC_CSR0);
                if (csr != null && csr != 0) break;
            }
            if (csr == null || csr == 0) {
                return "USB-N14 algılandı. Çipten geçerli sürüm bilgisi alınamadı. "
                    + "Adaptörü çıkarıp tekrar takarak dene.";
            }
            int id = csr >>> 16;
            String chip = String.format(Locale.ROOT,
                "Çip kimliği 0x%04X · Revizyon 0x%04X", id, csr & 65535);
            // RT5372 adapters can report 0x5392 in the chipset field.
            if (id != 0x5392 && id != 0x5390 && id != 0x5372 && id != 0x5370) {
                return chip + "\nBeklenmeyen çip kimliği. Diğer yazmaçlar okunmadı.";
            }
            Integer pbf = read(c, PBF_SYS_CTRL);
            Integer mac = read(c, MAC_SYS_CTRL);
            String flag = pbf == null ? "okunamadı" : (pbf & 0x80) != 0 ? "açık" : "kapalı";
            String state = mac == null ? "Alıcı ve verici durumu okunamadı."
                : "Alıcı " + ((mac & 8) != 0 ? "açık" : "kapalı")
                + " · Verici " + ((mac & 4) != 0 ? "açık" : "kapalı");
            return chip + "\nPBF hazır biti " + flag + "\n" + state
                + "\nBu test çipi okur. Wi-Fi bağlantısı kurmaz.";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "USB testi iptal edildi.";
        } catch (SecurityException e) {
            return "USB erişim izni yok. Tekrar izin ver.";
        } catch (RuntimeException e) {
            return "Çip okunamadı. Dock ve adaptör bağlantısını kontrol et.";
        }
    }
}
