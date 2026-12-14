package android.hardware.usb;
public class UsbInterface{
    public int getId(){return 0;}
    public int getAlternateSetting(){return 0;}
    public int getEndpointCount(){return 2;}
    public UsbEndpoint getEndpoint(int i){return new UsbEndpoint(i==0?129:2);}
}
