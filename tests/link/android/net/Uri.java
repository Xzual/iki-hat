package android.net;
public final class Uri {
    public final byte[] bytes;
    public Uri(byte[] bytes) { this.bytes = bytes; }
    public String getScheme() { return "content"; }
}
