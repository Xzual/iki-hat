package dev.ikihat.mobile;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.*;

/** Loopback CTL/USB/DATA endpoints in a separate process, with a real TLS server. */
public class FakeGuest {
    static Socket socket(int port, String greeting) throws Exception {
        Socket s = new Socket("127.0.0.1", port);
        s.setSoTimeout(12000);
        send(s, greeting + "\n");
        return s;
    }
    static void send(Socket s, String text) throws Exception {
        // A successful DOWN write can immediately close this socket on another thread.
        OutputStream stream=s.getOutputStream();
        stream.write(text.getBytes(StandardCharsets.US_ASCII));
        stream.flush();
    }
    static String line(Socket s) throws Exception {
        StringBuilder b = new StringBuilder();
        while (true) {
            int c = s.getInputStream().read();
            if (c == -1) throw new EOFException();
            if (c == '\n') return b.toString();
            if (c != '\r') b.append((char)c);
        }
    }
    static final java.util.concurrent.CountDownLatch parallel = new java.util.concurrent.CountDownLatch(4);
    static void serve(Socket data) {
        try (Socket socket = data) {
            String host = line(socket);
            if(host.equals("parallel.test")){
                parallel.countDown();
                if(!parallel.await(3,java.util.concurrent.TimeUnit.SECONDS))throw new IOException("serialized remote dials");
                send(socket,"OK\n");
                return;
            }
            if (!host.equals("guest.test") && !host.equals("wrong.test")) throw new IOException("host");
            send(socket, "OK\n");
            SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
            try (SSLSocket ssl = (SSLSocket) factory.createSocket(socket, host, 443, true)) {
                ssl.setUseClientMode(false);
                ssl.startHandshake();
                String req = line(ssl);
                if (req.startsWith("PUT ") || req.startsWith("POST ")) {
                    TestUploadTls.receive(ssl, req);
                    return;
                }
                if (!req.startsWith("GET /")) throw new IOException("method");
                while (!line(ssl).isEmpty()) { }
                if (req.contains("/wait")) {
                    send(ssl, "HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Length: 256\r\n\r\n!");
                    ssl.getInputStream().read(); // wait for client cancellation
                } else {
                    send(ssl, "HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Length: 5\r\n\r\nhello");
                }
            }
        } catch (Exception ignored) { /* TLS rejection or explicit closure */ }
    }
    public static void main(String[] args) throws Exception {
        int port = -1;
        String key = "";
        for (String a : args) for (String t : a.split(" ")) {
            if (t.startsWith("ikport=")) port = Integer.parseInt(t.substring(7));
            if (t.startsWith("ikkey=")) key = t.substring(6);
        }
        java.util.List<String> argsList=java.util.Arrays.asList(args);
        boolean direct=argsList.contains("-ihvsock");
        if (direct!=argsList.stream().anyMatch(a->a.contains(" ikvsock=1"))) throw new IOException("transport flags disagree");
        java.io.File marker=new java.io.File(System.getenv("TESTROOT"),"priorHandshake");
        if(argsList.contains("-rejectArm")){
            java.nio.file.Files.write(marker.toPath(),key.getBytes(StandardCharsets.US_ASCII));
            try(Socket ctl=socket(port,key+" CTL");Socket usb=socket(port,key+" USB")){
                send(ctl,"ATTACH\n");
                if(ctl.getInputStream().read()!=-1)throw new IOException("early login");
            }
            return;
        }
        if(marker.exists()){
            if(key.equals(new String(java.nio.file.Files.readAllBytes(marker.toPath()),StandardCharsets.US_ASCII)))
                throw new IOException("stale token");
            if(!argsList.toString().contains("ikagg=1"))throw new IOException("missing aggregation");
            if(!marker.delete())throw new IOException("marker");
        }
        int option=argsList.indexOf("-smp");
        if(option<0||option+1>=args.length||!args[option+1].matches("[12]"))throw new IOException("missing core count");
        if(new java.io.File(System.getenv("TESTROOT"),"simulateBootFailure").exists()&&"2".equals(args[option+1]))
            return;
        if (key.isEmpty() || port < 0) throw new IOException("missing test handshake");
        try (Socket invalid = socket(port, "invalid CTL")) {
            if (invalid.getInputStream().read() != -1) throw new IOException("invalid token accepted");
        }
        try (Socket invalid=socket(port,direct?"invalid VCTL":key+" VCTL")) {
            if(invalid.getInputStream().read()!=-1)throw new IOException("bad VCTL accepted");
        }
        boolean active=direct&&"2".equals(args[option+1]);
        try (Socket ctl = socket(port, key + (active?" VCTL":" CTL")); Socket usb = socket(port, key + " USB")) {
            send(ctl, "DRIVER\nWLAN\n");
            String message=line(ctl);
            if ("SCAN".equals(message)) {
                send(ctl,"AP 49454545 -63 2437 WPA2\nAP 20c49e20 -42 2412 WPA3\n"
                    +"AP 0a -40 2437 WPA2\nAP 636164 -100 2412 OPEN\nSCANNED\n");
                if(!"SCAN".equals(line(ctl)))throw new IOException("expected rescan");
                send(ctl,"AP 49454545 -66 2437 WPA2\nSCANFAIL\n");
                message=line(ctl);
            }
            if (TestLink.REJECTED.equals(message)) {
                send(ctl, "BADKEY\n");
                ctl.getInputStream().read();
                return;
            }
            if (!TestLink.VECTOR.equals(message)) throw new IOException("wrong test vector");
            send(ctl, "READY\n");
            for (;;) {
                String opcode=line(ctl);
                if ("S".equals(opcode)) {
                    try(Socket b=socket(port,key+" DATA")){
                        send(b,"STATS 722 650 20 43 5 2 6050000 16000 600 1900 HT\n");
                    }
                    continue;
                }
                if ("B".equals(opcode)) {
                    try(Socket b=socket(port,key+" DATA")){
                        send(b,"LOCAL -61 2437\n");
                        DataInputStream in=new DataInputStream(b.getInputStream());
                        byte[] block=new byte[16384];
                        for(int i=0;i<16;i++){
                            in.readFully(block);
                            b.getOutputStream().write(block);
                        }
                        if(in.read()!=0x53)throw new IOException();
                        for(int i=0;i<64;i++){
                            block[0]=(byte)i;
                            b.getOutputStream().write(block);
                        }
                    }
                    continue;
                }
                if ("P".equals(opcode)) {
                    Socket data = socket(port, key + " DATA");
                    new Thread(() -> serve(data)).start();
                    continue;
                }
                if (!"V".equals(opcode)) throw new IOException("unexpected opcode");
                // Test-only commands on a live VPN socket trigger guest events.
                try (Socket vpn=socket(port,key+" DATA")) {
                    send(vpn,"OK\n");
                    String command=line(vpn);
                    if ("BADKEY".equals(command)) {
                        send(ctl,"BADKEY\n");
                        ctl.getInputStream().read();
                        return;
                    }
                    if ("STALL".equals(command)) {
                        if (!"V".equals(line(ctl))) throw new IOException("expected second V");
                    } else if (!"DOWN".equals(command)) throw new IOException("unknown command");
                    send(ctl,"DOWN\n");
                    if(vpn.getInputStream().read()!=-1)throw new IOException("stale VPN still active");
                    Thread.sleep(700);
                    send(ctl,"RESTORED\n");
                }
            }
        }
    }
}
