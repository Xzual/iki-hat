package android.content;
import android.hardware.usb.UsbManager;
import java.io.*;

public class Context {
    public Context getContentResolver() { return this; }
    public String getType(android.net.Uri file) { return "application/octet-stream"; }
    public InputStream openInputStream(android.net.Uri file) { return new ByteArrayInputStream(file.bytes); }
    public final UsbManager manager = new UsbManager();
    public final String nativeLibraryDir = System.getenv("TESTROOT");
    public Context getApplicationInfo() { return this; }
    public File getCacheDir() { return new File(nativeLibraryDir); }
    public Context getAssets() { return this; }
    public InputStream open(String name) {
        File asset=new File(nativeLibraryDir,name);
        if(asset.isFile())try{return new FileInputStream(asset);}catch(IOException e){throw new IllegalStateException(e);}
        return new ByteArrayInputStream(name.equals("arm.sha256")?
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855".getBytes(java.nio.charset.StandardCharsets.US_ASCII):new byte[0]);
    }
    public <T> T getSystemService(Class<T> type) { return type.cast(manager); }
}
