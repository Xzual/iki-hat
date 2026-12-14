package dev.ikihat.mobile;

import android.webkit.CookieManager;
import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static dev.ikihat.mobile.TransferTest.*;

/** End-to-end browser policy and downloader test with offline, deterministic HTTP responses. */
public final class BrowserIntegration {
    static final String FIRST = "sid=before";
    static final String NEXT = "sid=after";
    static final String UA = "TestWebView";

    static final class BrowserEvents extends Events {
        int fallbackCount;
        public boolean allowFallback() { return true; }
        public boolean browserFile() { return true; }
        public void fallback() { require(done == 0); fallbackCount++; }
    }

    static final class Server extends Mock {
        boolean sent;
        Server(URL u, int route, String mode, List<Server> calls) {
            super(u, route, mode, new AtomicInteger());
            // WebFile looks up the cookie as soon as the connection is
            // opened. A parallel lane may then cancel before sending headers.
            calls.add(this);
        }

        public int getResponseCode() throws IOException {
            if (responseCode != -1) return responseCode;
            sent = true;
            if (url.getPath().equals("/")) {
                // Simulate a new WebView cookie between the initial and redirected request.
                CookieManager.getInstance().value = NEXT;
                if (mode.startsWith("cdn")) {
                    headers.put("Location", "https://cdn.invalid/download?token=private");
                    return responseCode = 302;
                }
                if (mode.equals("port")) {
                    headers.put("Location", "https://example.invalid:8443/download");
                    return responseCode = 307;
                }
                return super.getResponseCode();
            }
            if (mode.equals("416") && getRequestProperty("Range") != null) return responseCode = 416;
            if (mode.equals("html")) {
                // A login page returned with success instead of a file must not trigger fallback.
                headers.put("Content-Type"," Text/HTML ; charset=UTF-8");
                length = payload.length;
                return responseCode = 200;
            }
            String type = mode.equals("xhtml") || (mode.equals("part-html") && route == 1)
                    ? "application/xhtml+xml; charset=utf-8" : "application/octet-stream";
            headers.put("Content-Type", type);
            return super.getResponseCode();
        }
    }

    static void test(String mode, int routeCount, boolean fallback, boolean success) throws Exception {
        payload = new byte[3300013];
        new Random(732).nextBytes(payload);
        WebFile wf = new WebFile(BASE + "?token=private", UA, "attachment; filename=test.bin",
                                "application/octet-stream", payload.length, BASE + "login?token=secret");
        if (mode.equals("anonymous")) wf = wf.withoutSession();
        CookieManager cm = CookieManager.getInstance();
        cm.value = FIRST;
        cm.calls = 0;
        List<Server> calls = new CopyOnWriteArrayList<>();
        Transfer.Route[] routes = new Transfer.Route[routeCount];
        for (int i = 0; i < routeCount; i++) {
            int id = i;
            routes[i] = wf.wrap(u -> new Server(u, id, mode, calls));
        }
        File part = File.createTempFile("ikihat-web", ".part");
        BrowserEvents events = new BrowserEvents();
        try {
            Transfer.download(new URL(wf.url), part, routes, events);
            require(success && Arrays.equals(payload, Files.readAllBytes(part.toPath())));
            require(events.done == payload.length && events.total == payload.length);
            if (routeCount == 2 && !fallback) require(events.first > 0 && events.second > 0);
            else require(events.first == payload.length && events.second == 0);
        } catch (IOException e) {
            if (success) throw e;
            require(!part.exists() && !e.getMessage().contains("token="));
        } finally { part.delete(); }

        require(events.fallbackCount == (fallback ? 1 : 0));
        int ranged = 0, whole = 0, session = 0;
        for (Server call : calls) {
            require(!call.getInstanceFollowRedirects());
            if (call.sent && !call.getURL().getPath().equals("/")) {
                if (call.getRequestProperty("Range") == null) whole++;
                else ranged++;
            }
            if (fallback) require(call.route == 0);
            if (wf.canUseSession() && call.getURL().getHost().equals("example.invalid") && call.getURL().getPort() == -1) {
                require((session++ == 0 ? FIRST : NEXT).equals(call.getRequestProperty("Cookie")));
                require(UA.equals(call.getRequestProperty("User-Agent")));
                require(BASE.equals(call.getRequestProperty("Referer")));
            } else {
                for (String h : new String[]{"User-Agent","Cookie","Referer","Authorization"})
                    require(call.getRequestProperty(h) == null);
            }
        }
        require(cm.calls == session && calls.size() >= 2);
        if (fallback) require(ranged == 1 && whole == 1);
        else if (routeCount == 2) require(ranged > 0 && whole == 0);
        else require(ranged == 0 && whole == 1);
        System.out.println("PASS browser " + mode + ", " + routeCount + " routes, fallback=" + fallback);
    }

    public static void main(String[] args) throws Exception {
        test("normal", 1, false, true);
        test("normal", 2, false, true);
        for (String mode : new String[]{"no-ranges","weak","416"}) test(mode, 2, true, true);
        for (String mode : new String[]{"mismatch","bad-range","html","xhtml","part-html"})
            test(mode, 2, false, false);
        test("html", 1, false, false);
        test("cdn", 1, false, true);
        test("cdn", 2, false, true);
        test("port", 2, false, true);
        test("anonymous", 2, false, true);
    }
}
