package dev.ikihat.mobile;
import android.webkit.CookieManager;
import java.io.*;
import java.net.*;

public class TestWebFile {
    static final String URL = "https://files.test/download?key=secret";
    static final String PAGE = "https://FILES.test:443/private?x=hidden";
    static class Mock extends HttpURLConnection {
        Mock(URL url) { super(url); }
        public void connect() {}
        public void disconnect() {}
        public boolean usingProxy() { return false; }
    }
    interface Run { void run() throws Exception; }
    static void reject(Run f) throws Exception {
        try { f.run(); throw new AssertionError("unexpected acceptance"); }
        catch (IOException e) { check(!e.getMessage().contains("secret")); }
    }
    static void check(boolean val){ if (!val) throw new AssertionError(); }
    static WebFile web(String u, String disposition, String page) throws Exception {
        return new WebFile(u,"sample-agent",disposition,"application/pdf; charset=binary",123,page);
    }
    static void anonymous(HttpURLConnection c) {
        check(!c.getInstanceFollowRedirects());
        for(String h : new String[]{"User-Agent","Cookie","Referer","Authorization"})
            check(c.getRequestProperty(h)==null);
    }
    public static void main(String[] args) throws Exception {
        WebFile w = web(URL + "#anchor","attachment; filename=default.pdf; filename*=UTF-8'tr'%C3%87ay%20A+B.pdf", PAGE);
        check(w.url.equals(URL) && w.host.equals("files.test") && w.length==123 && w.mime.equals("application/pdf"));
        check(w.name.equals("Çay A+B.pdf") && w.canUseSession());
        check(web(URL,"attachment; filename=\"../../report;1.pdf\"", PAGE).name.equals("report_1.pdf"));
        check(web(URL,"attachment; filename=archive.pdf.apk", PAGE).name.equals("archive_pdf.apk"));
        check(web("https://files.test/%C3%96zet.zip?noext=.txt",null,null).name.equals("Özet.zip"));
        check(web(URL,null,null).name.equals("download.pdf"));
        check(new WebFile("https://files.test/",null,null,null,-5,null).name.equals("dosya.bin"));
        check(w.withName("Yeni ad").name.equals("Yeni ad.pdf"));
        check(w.withName(w.name).name.equals(w.name));
        for(String s : new String[]{"../a","..\\a","x\r\nt","a\u202eb","x.apk","."}) reject(() -> w.withName(s));
        reject(()->web(URL,"attachment; filename*=utf-8''bad%0a.pdf", PAGE));
        reject(()->web("https://files.test/bad%0d.pdf",null,PAGE));
        System.out.println("PASS UTF-8 disposition, safe names, MIME fallback, extension preservation");
        for(String s : new String[]{"https://secret@files.test/path","http://files.test","blob:https://files.test","data:,","https://files.test:65536","https://files.test\\@secret/"})
            reject(()->web(s,null,PAGE));
        CookieManager cookies = CookieManager.getInstance();
        cookies.value = "a=first";
        Transfer.Route r = w.withName("final").wrap(Mock::new);
        HttpURLConnection c = r.open(new URL(w.url));
        check(!c.getInstanceFollowRedirects() && cookies.last.equals(URL));
        check(c.getRequestProperty("Cookie").equals("a=first"));
        check(c.getRequestProperty("User-Agent").equals("sample-agent"));
        check(c.getRequestProperty("Referer").equals("https://files.test/"));
        cookies.value = "b=second";
        String path = "https://files.test/next?path=2";
        check(r.open(new URL(path)).getRequestProperty("Cookie").equals("b=second"));
        check(cookies.last.equals(path));
        System.out.println("PASS exact origin only, current cookie per request path, origin-only referrer");
        for(String s : new String[]{"https://files.test:444/a","https://sub.files.test/a","https://files.test.example.org/"}) {
            anonymous(r.open(new URL(s)));
            anonymous(web(URL,null,s).wrap(Mock::new).open(new URL(URL)));
        }
        reject(()->r.open(new URL("http://files.test/")));
        reject(()->r.open(new URL("https://secret@files.test/")));
        anonymous(w.withoutSession().withName("private").wrap(Mock::new).open(new URL(URL)));
        anonymous(web(URL,null,null).wrap(Mock::new).open(new URL(URL)));
        check(cookies.calls == 2);
        cookies.value = "bad\r\nInjected: cookie";
        check(r.open(new URL(URL)).getRequestProperty("Cookie")==null);
        System.out.println("PASS anonymous redirects, HTTPS enforcement, user opt-out, header protection");
    }
}
