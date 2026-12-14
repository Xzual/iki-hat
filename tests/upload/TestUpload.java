package dev.ikihat.mobile;
import android.content.Context;
import android.net.Uri;
import java.net.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

public class TestUpload {
    static void require(boolean b) { if (!b) throw new AssertionError(); }
    static final class Mock extends HttpURLConnection implements Transfer.Route, Transfer.Listener {
        final CountDownLatch abort = new CountDownLatch(1);
        final ByteArrayOutputStream body = new ByteArrayOutputStream();
        final String mode;
        int opens;
        volatile boolean stopped;
        boolean sent;
        long done, total;
        Mock(String mode) throws Exception {
            super(new URL((mode.equals("unsafe") ? "http" : "https") + "://guest.test/store?secret=never-show"));
            this.mode = mode;
        }
        public void connect() {}
        public void disconnect() { abort.countDown(); }
        public boolean usingProxy() { return false; }
        public HttpURLConnection open(URL u) throws IOException {
            opens++;
            require(u == url);
            if (mode.equals("secret")) throw new IOException(url.toString());
            return this;
        }
        public OutputStream getOutputStream() {
            require(getDoOutput() && !getInstanceFollowRedirects() && getReadTimeout() > 0);
            return new OutputStream() {
                public void write(int i) { body.write(i); }
                public void write(byte[] b, int off, int n) throws IOException {
                    if (mode.equals("stall")) {
                        stopped = true;
                        try { require(abort.await(2, TimeUnit.SECONDS)); }
                        catch (InterruptedException e) { throw new AssertionError(e); }
                        throw new IOException("aborted");
                    }
                    body.write(b, off, n);
                }
                public void close() { sent = true; }
            };
        }
        public int getResponseCode() {
            require(sent);
            if (mode.equals("redirect")) return 307;
            if (mode.equals("denied")) return 403;
            return 201;
        }
        public boolean cancelled() { return stopped; }
        public void progress(long d, long t, long f, long s) {
            require(d == f && s == 0 && d >= done);
            done = d; total = t;
        }
        void validate(boolean form, long len, byte[] data) throws Exception {
            require(done == data.length && total == len && sent);
            if (len == -1) require(chunkLength > 0);
            else require(fixedContentLengthLong == body.size());
            if (form) {
                require("POST".equals(method));
                String ct = getRequestProperty("Content-Type");
                require(ct.startsWith("multipart/form-data; boundary="));
                String b = ct.substring(ct.indexOf('=') + 1);
                String bodyText = body.toString("UTF-8");
                require(bodyText.startsWith("--"+b+"\r\nContent-Disposition: form-data; name=\"file\"; filename=\""));
                require(!bodyText.contains("\r\nInjected:") && !bodyText.contains("/etc"));
                require(bodyText.endsWith("\r\n\r\n"+new String(data,"UTF-8")+"\r\n--"+b+"--\r\n"));
                require(bodyText.contains("Content-Type: application/octet-stream"));
            } else {
                require("PUT".equals(method) && Arrays.equals(body.toByteArray(),data));
                require("text/plain".equals(getRequestProperty("Content-Type")));
            }
        }
    }
    static void run(String mode, boolean form, long length, boolean ok) throws Exception {
        Mock mock = new Mock(mode);
        Context ctx = new Context();
        ctx.data = new byte[mode.equals("empty") ? 0 : 70000];
        Arrays.fill(ctx.data,(byte)'x');
        if (form) ctx.mime = "bad\r\nInjected: yes";
        List<String> notes = new ArrayList<>();
        try {
            Upload.send(ctx,new Uri(),"../../etc/a\"\r\nInjected: yes", length, mock.getURL(),form,mock,mock,notes::add);
            require(ok && notes.get(notes.size()-1).contains("201"));
            mock.validate(form,length,ctx.data);
        } catch (IOException e) {
            if (ok) throw e;
            require(!e.getMessage().contains("never-show") && !notes.toString().contains("never-show"));
            if (mode.equals("redirect")) require(e.getMessage().contains("307"));
            if (mode.equals("denied")) require(e.getMessage().contains("403"));
            if (mode.equals("stall") || mode.equals("size")) require(!mock.sent);
        }
        require(mock.opens == (mode.equals("unsafe") ? 0 : 1));
        if (mock.opens != 0) require(ctx.closed);
        if (mock.opens != 0 && !mode.equals("secret")) require(mock.abort.getCount() == 0);
        System.out.println("PASS " + mode + " " + (form ? "POST" : "PUT") + " length=" + length);
    }
    public static void main(String[] args) throws Exception {
        for (boolean form : new boolean[]{true,false}) {
            run("payload",form,70000,true);
            run("payload",form,-1,true);
            run("empty",form,0,true);
        }
        for (String mode : new String[]{"unsafe","redirect","denied","secret","stall"})
            run(mode,false,70000,false);
        run("size",true,69999,false);
        run("size",false,70001,false);
    }
}
