package android.webkit;
public class MimeTypeMap {
    public static MimeTypeMap getSingleton(){ return new MimeTypeMap(); }
    public String getExtensionFromMimeType(String mime){ return mime.equals("application/pdf") ? "pdf" : null; }
}
