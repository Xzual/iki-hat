// JDK-only test shim. Pair stdin/stdout with the VM's USB/IP connection.
import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import android.hardware.usb.*;
import dev.ikihat.mobile.UsbWire;

public final class GuestWire {
    static final class MockSocket extends Socket {
        @Override public InputStream getInputStream() { return System.in; }
        @Override public OutputStream getOutputStream() { return System.out; }
        @Override public InetAddress getInetAddress() { return InetAddress.getLoopbackAddress(); }
        @Override public void setTcpNoDelay(boolean value) {}
    }

    static final class MockDevice extends UsbDeviceConnection {
        final byte[] regs = new byte[65536];
        final byte[] eeprom = new byte[512];

        MockDevice() {
            ByteBuffer.wrap(regs).order(ByteOrder.LITTLE_ENDIAN).putInt(0x1000, 0x53920222);
            ByteBuffer.wrap(eeprom).order(ByteOrder.LITTLE_ENDIAN)
                    .putShort(0, (short)0x5372).put(0x34, (byte)0x22)
                    .put(4, (byte)2).put(9, (byte)1);
        }

        @Override public int controlTransfer(int type, int req, int value, int index,
                                             byte[] data, int len, int timeout) {
            System.err.printf("USB vendor %02x/%02x i=%04x n=%d%n", type, req, index, len);
            if (type == 0xc0 && req == 1) return len;
            if (type == 0xc0 && (req == 7 || req == 9)) {
                System.arraycopy(req == 7 ? regs : eeprom, index, data, 0, len);
            } else if (type == 0x40 && req == 6) {
                System.arraycopy(data, 0, regs, index, len);
            } else {
                throw new AssertionError("Unexpected transfer");
            }
            return len;
        }
    }
    public static void main(String[] args) throws Exception {
        try { UsbWire.run(new MockDevice(), new UsbInterface(), new MockSocket()); }
        catch (EOFException closed) { /* Parent stopped after guest success */ }
    }
}
