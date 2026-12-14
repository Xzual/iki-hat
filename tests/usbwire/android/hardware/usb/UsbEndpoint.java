package android.hardware.usb;
public class UsbEndpoint{
  int addr;
  UsbEndpoint(int a){addr=a;}
  public int getType(){return 2;}
  public int getMaxPacketSize(){return 512;}
  public int getAddress(){return addr;}
}
