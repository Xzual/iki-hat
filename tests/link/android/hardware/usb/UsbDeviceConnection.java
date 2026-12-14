package android.hardware.usb;
public class UsbDeviceConnection {
    public volatile boolean claimed, closed;
    public boolean claimInterface(UsbInterface i, boolean force) { return claimed = !force; }
    public boolean releaseInterface(UsbInterface i) { claimed = false; return true; }
    public void close() { closed = true; }
}
