package android.content;
import android.net.Uri;
import java.io.*;
public class Context {
    public byte[] data;
    public String mime = "text/plain";
    public boolean closed;
    public Context getContentResolver() { return this; }
    public String getType(Uri file) { return mime; }
    public InputStream openInputStream(Uri file) {
        return new ByteArrayInputStream(data) {
            public void close() { closed = true; }
        };
    }
}
