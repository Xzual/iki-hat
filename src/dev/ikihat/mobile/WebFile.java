package dev.ikihat.mobile;

import android.webkit.CookieManager;
import android.webkit.MimeTypeMap;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLDecoder;
import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/** One immutable, user-confirmed WebView download. Does not store cookies or page URLs. */
public final class WebFile {
    public final String url, host, name, mime;
    public final long length;
    private final String origin, agent;
    private final boolean session;
    private static final String INVALID = "Geçerli bir HTTPS indirme adresi gerekiyor.";
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]");
    private static final Pattern EXT = Pattern.compile("[a-zA-Z0-9]{1,16}");

    public WebFile(String url, String userAgent, String disposition, String mime, long length,
                   String pageUrl) throws IOException {
        URI uri = checked(url);
        this.url = stripFragment(url);
        origin = origin(uri);
        host = origin.substring("https://".length());
        boolean allowed = false;
        try { allowed = origin.equals(origin(checked(pageUrl))); }
        catch (IOException ignored) { /* anonymous only */ }
        session = allowed;
        agent = header(userAgent) ? userAgent : "";
        String type = mime == null ? "" : mime.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        this.mime = type.matches("[a-z0-9._+-]+/[a-z0-9._+-]+") ? type : "application/octet-stream";
        this.length = Math.max(-1, length);
        String suggested = dispositionName(disposition);
        if (suggested.isEmpty()) {
            String path = uri.getRawPath();
            suggested = decode(path.substring(path.lastIndexOf('/') + 1));
        }
        String leaf = leaf(suggested);
        String ext = extension(leaf);
        if (ext.isEmpty()) {
            ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(this.mime);
            if (ext == null || !EXT.matcher(ext).matches()) ext = "bin";
        } else leaf = leaf.substring(0, leaf.lastIndexOf('.'));
        name = compose(leaf, ext, false);
    }

    private WebFile(WebFile source, String filename, boolean enable) {
        url = source.url;
        host = source.host;
        origin = source.origin;
        agent = enable ? source.agent : "";
        name = filename;
        mime = source.mime;
        length = source.length;
        session = enable;
    }

    private static String stripFragment(String value) {
        int i = value.indexOf('#');
        return i < 0 ? value : value.substring(0, i);
    }

    private static URI checked(String value) throws IOException {
        try {
            if (value == null || CONTROL.matcher(value).find()) throw new IOException();
            URI uri = new URI(value);
            int port = uri.getPort();
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null ||
                uri.getRawUserInfo() != null || uri.getRawAuthority().contains("%") ||
                port == 0 || port > 65535 || uri.getRawAuthority().endsWith(":"))
                throw new IOException();
            return uri;
        } catch (Exception ignored) {
            throw new IOException(INVALID);
        }
    }

    private static String origin(URI uri) {
        int port = uri.getPort();
        return "https://" + uri.getHost().toLowerCase(Locale.ROOT)
                + (port == -1 || port == 443 ? "" : ":" + port);
    }

    private static boolean header(String value) {
        return value != null && !value.isEmpty() && value.matches("[ -~]+");
    }

    public boolean canUseSession() { return session; }
    public WebFile withoutSession() { return new WebFile(this, name, false); }

    public Transfer.Route wrap(Transfer.Route base) {
        return target -> {
            String address = stripFragment(target.toExternalForm());
            URI uri = checked(address);
            HttpURLConnection c = base.open(target);
            try {
                // Transfer handles redirects explicitly. Re-evaluate the scope and cookie path per hop.
                c.setInstanceFollowRedirects(false);
                if (session && origin.equals(origin(uri))) {
                    if (!agent.isEmpty()) c.setRequestProperty("User-Agent", agent);
                    c.setRequestProperty("Referer", origin + "/");
                    String cookies = CookieManager.getInstance().getCookie(address);
                    if (header(cookies)) c.setRequestProperty("Cookie", cookies);
                }
                return c;
            } catch (RuntimeException e) {
                c.disconnect();
                throw new IOException("Tarayıcı oturumu kullanılamadı. Oturumsuz indirmeyi dene.");
            }
        };
    }

    private static void safeText(String input) throws IOException {
        if (CONTROL.matcher(input).find()) throw new IOException("Dosya adı görünmez veya denetim karakteri içeriyor.");
    }

    private static String decode(String value) throws IOException {
        try {
            String result = URLDecoder.decode(value.replace("+", "%2B"), "UTF-8");
            safeText(result);
            return result.indexOf('\ufffd') >= 0 ? "" : result;
        } catch (IllegalArgumentException badEncoding) { return ""; }
    }

    // Split parameters only outside quoted strings. Prefer RFC 5987 UTF-8 filename*.
    private static String dispositionName(String value) throws IOException {
        if (value == null || value.isEmpty()) return "";
        safeText(value);
        String plain = "", utf8 = "";
        boolean quoted = false;
        int start = 0;
        for (int i = 0; i <= value.length(); i++) {
            char ch = i == value.length() ? ';' : value.charAt(i);
            if (quoted && ch == '\\' && i + 1 < value.length()) { i++; continue; }
            if (ch == '"') quoted = !quoted;
            if (ch != ';' || quoted) continue;
            String part = value.substring(start, i).trim();
            start = i + 1;
            int eq = part.indexOf('=');
            if (eq < 0) continue;
            String key = part.substring(0, eq).trim();
            String v = part.substring(eq + 1).trim();
            if (v.length() >= 2 && v.startsWith("\"") && v.endsWith("\""))
                v = v.substring(1, v.length() - 1).replace("\\\"", "\"").replace("\\\\","\\");
            if (key.equalsIgnoreCase("filename") && plain.isEmpty()) plain = v;
            if (key.equalsIgnoreCase("filename*") && utf8.isEmpty() && v.regionMatches(true, 0, "utf-8'", 0, 6)) {
                int sep = v.indexOf(39, 6);
                if (sep >= 0) utf8 = decode(v.substring(sep + 1));
            }
        }
        return utf8.isEmpty() ? plain : utf8;
    }

    private static String leaf(String value) throws IOException {
        safeText(value);
        String normalized = Normalizer.normalize(value, Normalizer.Form.NFKC).replace('\\', '/');
        return normalized.substring(normalized.lastIndexOf('/') + 1).trim().replaceAll("^[ .]+|[ .]+$", "");
    }

    private static String extension(String name) {
        int dot = name.lastIndexOf('.');
        String ext = dot > 0 ? name.substring(dot + 1) : "";
        return EXT.matcher(ext).matches() ? ext : "";
    }

    private static String compose(String stem, String ext, boolean manual) throws IOException {
        // Only one visible extension. Internal dots, path separators and punctuation cannot disguise it.
        String s = stem.replaceAll("[^\\p{L}\\p{N} _()+-]+", "_").trim().replaceAll(" +", " ");
        if (s.isEmpty() || s.matches("[_-]+")) {
            if (manual) throw new IOException("Geçerli bir dosya adı gir.");
            s = "dosya";
        }
        if (s.codePointCount(0, s.length()) > 55) s = s.substring(0, s.offsetByCodePoints(0, 55)).trim();
        return s + "." + ext;
    }

    public WebFile withName(String requested) throws IOException {
        if (requested == null) throw new IOException("Dosya adı gerekli.");
        String v = leaf(requested);
        String raw = Normalizer.normalize(requested, Normalizer.Form.NFKC);
        if (raw.contains("/") || raw.contains("\\") || v.isEmpty())
            throw new IOException("Yalnızca dosya adı gir.");
        String ext = extension(name);
        String supplied = extension(v);
        if (!supplied.isEmpty()) {
            if (!supplied.equalsIgnoreCase(ext)) throw new IOException("Dosya uzantısını koru (." + ext + ").");
            v = v.substring(0, v.lastIndexOf('.'));
        }
        return new WebFile(this, compose(v, ext, true), session);
    }
}
