package android.hardware.usb;
public class UsbDevice {
    public int getVendorId() { return 0xb05; }
    public int getProductId() { return 0x17e8; }
    public UsbInterface getInterface(int i) { return new UsbInterface(); }
}
