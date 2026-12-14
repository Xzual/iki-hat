package dev.ikihat.mobile;
import java.io.*;
import java.net.*;
import android.hardware.usb.*;
final class UsbWire {
    static final class Meter {
        long[] snap(){return new long[5];}
        long[] health(){return new long[8];}
    }
    static String healthReport(long[] before,long[] after){return "";}
    static void run(UsbDeviceConnection c, UsbInterface i, Socket channel,Meter meter) throws IOException {
        while (channel.getInputStream().read() >= 0) { /* dummy USB peripheral */ }
    }
}
