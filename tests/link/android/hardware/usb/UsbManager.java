package android.hardware.usb;
public class UsbManager {
    public boolean allowed = true;
    public final UsbDeviceConnection connection = new UsbDeviceConnection();
    public boolean hasPermission(UsbDevice d) { return allowed; }
    public UsbDeviceConnection openDevice(UsbDevice d) { return connection; }
}
