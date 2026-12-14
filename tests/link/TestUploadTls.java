package dev.ikihat.mobile;

import android.content.Context;
import android.net.Uri;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Send a reproducible synthetic binary payload through the actual production tunnel.
 *  The separate TLS guest only accepts the complete, byte-exact request. */
final class TestUploadTls {
    static byte[] sample() {
        byte[] data = new byte[192013];
        new Random(823).nextBytes(data);
        return data;
    }
    static void run(Context ctx, Link link) throws Exception {
        byte[] body = sample();
        for (boolean post : new boolean[]{false, true}) {
            for (boolean chunked : new boolean[]{false, true}) {
                String path = chunked ? "/stream" : "/fixed";
                URL dest = new URL("https://guest.test" + path);
                List<String> events = new ArrayList<>();
                long[] done = {-1};
                long length = chunked ? -1 : body.length;
                Upload.send(ctx, new Uri(body), "sample.bin", length, dest, post, link,
                    new Transfer.Listener() {
                        public boolean cancelled() { return false; }
                        public void progress(long sent, long total, long first, long second) {
                            TestLink.require(sent >= done[0] && sent == first && second == 0 && total == length);
                            done[0] = sent;
                        }
                    }, events::add);
                TestLink.require(done[0] == body.length && events.get(events.size() - 1).contains("201"));
                System.out.println("PASS HTTPS CONNECT upload " + (post ? "multipart POST" : "PUT")
                        + " " + (chunked ? "chunked" : "fixed") + " " + body.length + " binary bytes");
            }
        }
    }
    static byte[] body(Socket socket, Map<String,String> headers, boolean chunked) throws Exception {
        DataInputStream in = new DataInputStream(socket.getInputStream());
        if (chunked) {
            TestLink.require("chunked".equalsIgnoreCase(headers.get("Transfer-Encoding")));
            TestLink.require(!headers.containsKey("Content-Length"));
            ByteArrayOutputStream chunks = new ByteArrayOutputStream();
            while (true) {
                int size = Integer.parseInt(FakeGuest.line(socket), 16);
                TestLink.require(size >= 0 && size < 300000 && chunks.size() < 300000);
                byte[] b = new byte[size];
                in.readFully(b);
                TestLink.require(FakeGuest.line(socket).isEmpty());
                if (size == 0) return chunks.toByteArray();
                chunks.write(b);
            }
        }
        TestLink.require(!headers.containsKey("Transfer-Encoding"));
        int length = Integer.parseInt(headers.get("Content-Length"));
        TestLink.require(length > 0 && length < 300000);
        byte[] b = new byte[length];
        in.readFully(b);
        return b;
    }
    static void receive(Socket socket, String request) throws Exception {
        boolean chunked = request.contains("/stream");
        boolean post = request.startsWith("POST ");
        TestLink.require(request.equals((post ? "POST " : "PUT ") + (chunked ? "/stream" : "/fixed") + " HTTP/1.1"));
        Map<String,String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        String h;
        while (!(h = FakeGuest.line(socket)).isEmpty()) {
            int i = h.indexOf(':');
            headers.put(h.substring(0, i), h.substring(i+1).trim());
        }
        byte[] actual = body(socket, headers, chunked);
        String mime = headers.get("Content-Type");
        byte[] expected = sample();
        if (post) {
            String prefix = "multipart/form-data; boundary=";
            TestLink.require(mime.startsWith(prefix));
            String boundary = mime.substring(prefix.length());
            TestLink.require(!boundary.isEmpty());
            ByteArrayOutputStream form = new ByteArrayOutputStream();
            form.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"sample.bin\""
                      + "\r\nContent-Type: application/octet-stream\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            form.write(expected);
            form.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.US_ASCII));
            expected = form.toByteArray();
        } else {
            TestLink.require("application/octet-stream".equals(mime));
        }
        TestLink.require(Arrays.equals(expected, actual));
        FakeGuest.send(socket, "HTTP/1.1 201 Created\r\nConnection: close\r\nContent-Length: 0\r\n\r\n");
    }
}
