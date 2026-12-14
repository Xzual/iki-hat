package android.webkit;
public class CookieManager {
    static final CookieManager ONE = new CookieManager();
    public static CookieManager getInstance(){ return ONE; }
    public String value, last;
    public int calls;
    public synchronized String getCookie(String url){ calls++; last = url; return value; }
}
