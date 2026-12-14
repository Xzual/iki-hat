package dev.ikihat.mobile;

import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbRequest;
import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Locale;
import java.util.concurrent.TimeoutException;

/**
 * USB/IP URBs for the in-app Linux guest only. The caller authenticates its
 * private loopback peer, obtains user permission, claims the N14 interface,
 * and releases/closes that connection after run returns. No server, discovery,
 * device export handshake, forced claims or Android USB configuration changes.
 *
 * Linux references: Documentation/usb/usbip_protocol.rst, vhci_tx.c, vhci_rx.c,
 * rt2x00usb.h, rt2x00usb.c, rt2800usb.c and rt2800.h.
 */
public final class UsbWire {
    private static final int DEVICE = 0x10002;
    private static final int SUBMIT = 1, UNLINK = 2, RET_SUBMIT = 3, RET_UNLINK = 4;
    private static final int EPIPE = -32, EIO = -5, ECONNRESET = -104, EREMOTEIO = -121;
    private static final int LIMIT = 256, BUDGET = 8 * 1024 * 1024;
    private static final int BURST_BYTES = 16 * 1024, BURST_FRAMES = 8;
    private static final int AGG_RX = 16384, AGG_RECORDS = 128, MAX_BULK = 65536, HEADER = 48;

    /** Cumulative per-link bulk statistics. No device, network or transfer identifiers. */
    public static final class Meter {
        // Reuse the queue lock for snapshots. No additional lock per packet.
        private final Object lock = new Object();
        private long received, sent, failed, drained, bytes;
        private int maxPacket;
        private long emptySince, emptyNs, zeroIn, fifoSince, fifoCalls, fifoNs;
        private long dataFrames, dataBytes, ampdu;
        private long outOfOrder, batches, recordsInBatches, invalidBatches;

        /** Nonempty IN successes, OUT successes, errors, IN queue drains, successful IN bytes. */
        public long[] snap() {
            synchronized (lock) {
                return new long[] { received, sent, failed, drained, bytes };
            }
        }

        /** Packet size, queue empty ns, zero INs, TX status calls and ns, data MPDUs, bytes,
         * A-MPDUs, IN order mismatches, multi-record INs, their records, malformed aggregate INs. */
        public long[] health() {
            synchronized (lock) {
                // Include only the part of an ongoing interval up to this sample.
                long now = System.nanoTime();
                return new long[] { maxPacket, emptyNs + (emptySince == 0 ? 0 : now - emptySince),
                        zeroIn, fifoCalls, fifoNs + (fifoSince == 0 ? 0 : now - fifoSince),
                        dataFrames, dataBytes, ampdu, outOfOrder, batches, recordsInBatches, invalidBatches };
            }
        }

        // Caller holds lock. Never start an interval for cancelled requests.
        private void endEmpty() {
            if (emptySince != 0) {
                emptyNs += System.nanoTime() - emptySince;
                emptySince = 0;
            }
        }

        // RXINFO(4), RXWI(16), frame, padding, RXD(4). Inspect descriptors
        // only. The optional guest driver requests 16 KiB for a train of
        // records. Commit counts only after validating its entire layout.
        private void dataFrames(byte[] buf, int offset, int n, boolean aggregate) {
            int end = offset + n;
            int records = 0, frames = 0, bytes = 0, grouped = 0;
            while (end - offset >= 36 && records < AGG_RECORDS) {
                int len = le16(buf, offset);
                if (len < 28 || len > 3840 || (len & 3) != 0 || len + 8 > end - offset) break;
                int flags = le16(buf, offset + 4 + len);
                int mpdu = le16(buf, offset + 6) & 0xfff;
                int pad = (flags & 0x4000) != 0 ? 2 : 0;
                if (mpdu < 10 || mpdu + pad > len - 16) break;
                records++;
                // Unicast data only, excluding null data, CRC and cipher errors.
                if (mpdu >= 24 && (flags & 0x12) == 0x12 && (flags & 0x704) == 0) {
                    frames++;
                    bytes += mpdu;
                    if ((flags & 0x8000) != 0) grouped++;
                }
                offset += len + 8;
                if (!aggregate) break;
            }
            if (aggregate && (records == 0 || (offset != end && end - offset != 4))) {
                invalidBatches++;
                return;
            }
            if (records > 1) {
                batches++;
                recordsInBatches += records;
            }
            dataFrames += frames;
            dataBytes += bytes;
            ampdu += grouped;
        }
    }

    public static String healthReport(long[] before, long[] after) {
        if (before == null || after == null || before.length != after.length ||
                (before.length != 8 && before.length != 12) ||
                after[0] <= 0 || (before[0] > 0 && before[0] != after[0])) return "";
        long[] d = new long[after.length];
        for (int i = 1; i < d.length; i++) {
            if (before[i] < 0 || after[i] < before[i]) return "";
            d[i] = after[i] - before[i];
        }
        String text = String.format(Locale.forLanguageTag("tr"),
                "USB IN paket sınırı %d B · Sıfır bayt %d\nKuyruk boş %.1f ms · TX durum %d okuma / %.1f ms",
                after[0], d[2], d[1] / 1e6, d[3], d[4] / 1e6);
        if (d[5] > 0) text += "\nVeri " + d[5] + " kare · Ort. " + d[6] / d[5] +
                " B · A-MPDU " + d[7] + " (%" + Math.round(100.0 * d[7] / d[5]) + ")";
        if (d.length == 12) {
            text += "\nUSB IN sıra farkı " + d[8];
            if (d[9] > 0) text += " · Çoklu aktarım " + d[9] + " (" + d[10] + " kayıt)";
            if (d[11] > 0) text += " · Geçersiz aktarım " + d[11];
        }
        return text;
    }

    private final Meter meter;
    private final UsbDeviceConnection usb;
    private final Socket socket;
    private final DataInputStream in;
    private final OutputStream out;
    private final UsbEndpoint[] endpoints = new UsbEndpoint[256];
    private final byte[] descriptors;
    private final int configLength, configId, ifaceId, alt;

    // At most one reader queues work and one worker reaps all bulk endpoints.
    private final HashMap<Integer, Transfer> pending = new HashMap<>();
    private final Transfer[] firstIn = new Transfer[16], lastIn = new Transfer[16];
    private int inFlightBytes, pendingIn;
    private volatile boolean stopping;
    private volatile Exception usbError;

    private static final class Transfer {
        int seq;
        final UsbEndpoint ep;
        boolean initialized;
        final boolean receive; boolean full;
        final ByteBuffer data;
        final UsbRequest request = new UsbRequest();
        boolean cancelled;
        Transfer older, newer;
        Transfer(int seq, boolean receive, int flags,int len,UsbEndpoint ep) {
            this.ep=ep;
            this.seq = seq;
            this.receive = receive;
            full = (flags & 1) != 0; // USBIP_URB_SHORT_NOT_OK
            data = ByteBuffer.allocateDirect(capacity(receive,len));
        }
    }

    private static int capacity(boolean receive, int len) {
        return !receive && len > 0 && len <= 2048 ? 2048 : len;
    }

    // rt2800usb can complete its entire 128-entry RX queue before the guest
    // refills it. Reserve the extra slots only for N14-sized direct buffers.
    // The aggregate profile needs all 64 large entries, even if normal RX
    // buffers remain cached. Retain at most 128 total and 64 over 4 KiB.
    private static final int LARGE_RX_LIMIT = 64;
    private final Transfer[] idle=new Transfer[128];
    private int cached, largeCached;
    // Even downloads generate many bulk OUT transfers for TCP ACKs. Keep
    // a separate, bounded pool so variable TX sizes cannot evict RX slots.
    private final Transfer[] txIdle=new Transfer[24];
    private int txCached;
    private final byte[] tx=new byte[MAX_BULK];
    // One copy from the direct USB buffer straight into a contiguous reply.
    // Batches stay at 16 KiB. An individual large URB can use the full array.
    private final byte[] output=new byte[MAX_BULK+HEADER], headerBytes=new byte[HEADER];
    private int buffered;
    private final ByteBuffer headerView=ByteBuffer.wrap(headerBytes);
    private Transfer obtain(int seq,int dir,int flags,byte[] bytes,int len,UsbEndpoint ep) throws IOException {
        Transfer t=null;
        synchronized (meter.lock){
            // Only this thread submits requests. Check before allocating
            // direct memory, including the rounded size of small OUTs.
            if (pending.size() >= LIMIT || inFlightBytes + capacity(dir==1,len) > BUDGET) {
                meter.failed++;
                throw new IOException("USB aktarım sınırı aşıldı.");
            }
            if(dir==1){
                for(int i=cached-1;i>=0;i--){
                    if(idle[i].ep!=ep||idle[i].data.capacity()!=len)continue;
                    t=idle[i];idle[i]=idle[--cached];idle[cached]=null;
                    if(len>4096)largeCached--;
                    break;
                }
            }else if(len>0&&len<=2048){
                for(int i=txCached-1;i>=0;i--){
                    if(txIdle[i].ep!=ep)continue;
                    t=txIdle[i];txIdle[i]=txIdle[--txCached];txIdle[txCached]=null;
                    break;
                }
            }
        }
        if(t==null)t=new Transfer(seq,dir==1,flags,len,ep);
        else { t.seq=seq; t.full=(flags&1)!=0; t.data.clear(); }
        if(dir==0){ t.data.put(bytes,0,len); t.data.flip(); }
        return t;
    }

    private static int le16(byte[] b, int p) {
        return (b[p] & 255) | ((b[p + 1] & 255) << 8);
    }

    private static int be32(byte[] b, int p) {
        return (b[p] << 24) | ((b[p + 1] & 255) << 16) | ((b[p + 2] & 255) << 8) | (b[p + 3] & 255);
    }

    // Exactly one USB_MULTI_READ of TX_STA_FIFO on the control endpoint.
    static boolean isFifo(byte[] h) {
        return h != null && h.length >= 48 && be32(h, 0) == SUBMIT && be32(h, 8) == DEVICE
                && be32(h, 12) == 1 && be32(h, 16) == 0 && be32(h, 24) == 4
                && (h[40] & 255) == 0xc0 && h[41] == 7 && le16(h, 42) == 0
                && le16(h, 44) == 0x1718 && le16(h, 46) == 4;
    }

    private UsbWire(UsbDeviceConnection c, UsbInterface iface, Socket s, Meter m) throws IOException {
        meter = m == null ? new Meter() : m;
        if (s.getInetAddress() == null || !s.getInetAddress().isLoopbackAddress()) {
            throw new IOException("USB bağlantısı yalnızca yerel konuk için açılır.");
        }
        usb = c;
        socket = s;
        byte[] d = c.getRawDescriptors();
        if (d == null || d.length < 36 || d[0] != 18 || d[1] != 1
            || le16(d,8) != 0x0b05 || le16(d,10) != 0x17e8 || d[17] != 1
            || d[18] != 9 || d[19] != 2 || d[22] != 1
            || le16(d,20) < 18 || le16(d,20) > d.length - 18) {
            throw new IOException("USB-N14 yapılandırması doğrulanamadı.");
        }
        descriptors = d.clone();
        // Do not forward manufacturer, product or serial strings to the guest.
        descriptors[14] = descriptors[15] = descriptors[16] = descriptors[24] = 0;
        configLength = le16(d,20);
        configId = d[23] & 255;
        ifaceId = iface.getId();
        alt = iface.getAlternateSetting();
        if (d[27] != 9 || d[28] != 4 || (d[29] & 255) != ifaceId
            || (d[30] & 255) != alt || (d[31] & 255) != iface.getEndpointCount()) {
            throw new IOException("USB arayüzü eşleşmedi.");
        }
        descriptors[35] = 0;
        boolean rx = false, tx = false;
        for (int i = 0; i < iface.getEndpointCount(); i++) {
            UsbEndpoint ep = iface.getEndpoint(i);
            if (ep.getType() != 2) continue; // bulk only
            int address = ep.getAddress();
            if ((address & ~0x8f) != 0 || (address & 15) == 0 || endpoints[address] != null) {
                throw new IOException("Geçersiz USB uç noktası.");
            }
            endpoints[address] = ep;
            if ((address & 128) != 0) {
                rx = true;
                // rt2x00usb_find_endpoints selects the last bulk IN endpoint.
                synchronized (meter.lock) { meter.maxPacket = ep.getMaxPacketSize(); }
            } else tx = true;
        }
        if (!rx || !tx) throw new IOException("USB veri kanalları bulunamadı.");
        s.setTcpNoDelay(true);
        in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 32768));
        out = s.getOutputStream();
    }

    public static void run(UsbDeviceConnection c, UsbInterface iface, Socket s) throws Exception {
        run(c, iface, s, null);
    }

    public static void run(UsbDeviceConnection c, UsbInterface iface, Socket s, Meter meter)
            throws Exception {
        try (Socket owned = s) {
            new UsbWire(c, iface, owned, meter).serve();
        }
    }

    // Reading the Ralink TX status FIFO is a synchronous Android call, but
    // independent bulk URBs can be submitted while that single read is in
    // progress. Keep every control request, unlink and their replies in order.
    // No speculative FIFO reads, no caching and no writes on this thread.
    private final Object fifoLock = new Object();
    private final byte[] fifoHeader = new byte[48], fifoValue = new byte[4];
    private Thread fifoThread;
    private volatile boolean readingStatus;
    private int fifoSeq, fifoFlags;

    private void readStatus() {
        try {
            for (;;) {
                synchronized (fifoLock) {
                    while (!readingStatus && !stopping) fifoLock.wait();
                    if (stopping) return;
                }
                answerControl(fifoHeader, fifoSeq, 1, fifoFlags, fifoValue);
                synchronized (fifoLock) {
                    readingStatus = false;
                    fifoLock.notifyAll();
                }
            }
        } catch (Exception failure) {
            if (!stopping) {
                usbError = failure;
                stopping = true;
                closeSocket();
            }
        } finally {
            synchronized (fifoLock) {
                readingStatus = false;
                fifoLock.notifyAll();
            }
        }
    }

    private void answerControl(byte[] h, int seq, int dir, int flags, byte[] bytes) throws IOException {
        int n = control(h, dir, bytes);
        if (n > bytes.length) throw new IOException("USB yanıtı beklenenden uzun.");
        int status = n < 0 ? EPIPE : (n < bytes.length && (flags & 1) != 0 ? EREMOTEIO : 0);
        reply(RET_SUBMIT, seq, status, Math.max(n, 0), dir == 1 ? bytes : null);
    }

    private void serve() throws Exception {
        Thread worker = new Thread(this::reap, "N14-completions");
        worker.start();
        try {
            byte[] h = new byte[48];
            ByteBuffer header = ByteBuffer.wrap(h); // USB/IP is big-endian
            while (!stopping) {
                in.readFully(h);
                int cmd = header.getInt(0), seq = header.getInt(4), dev = header.getInt(8);
                int dir = header.getInt(12), ep = header.getInt(16), flags = header.getInt(20);
                if (dev != DEVICE || (dir & ~1) != 0 || ep < 0 || ep > 15) {
                    throw new IOException("Geçersiz USB/IP cihazı veya uç noktası.");
                }
                if (readingStatus) {
                    if (ep == 0) {
                        synchronized (fifoLock) {
                            while (readingStatus && !stopping) fifoLock.wait();
                            if (stopping) break;
                        }
                    } else if (seq == fifoSeq) {
                        throw new IOException("Yinelenen USB/IP isteği.");
                    }
                }
                if (cmd == UNLINK && ep == 0) {
                    unlink(seq, flags);
                    continue;
                }
                int len = header.getInt(24), packets = header.getInt(32);
                if (cmd != SUBMIT || len < 0 || len > (ep == 0 ? 4096 : MAX_BULK)
                    || (packets != 0 && packets != -1)) {
                    throw new IOException("Geçersiz USB/IP istek uzunluğu veya türü.");
                }
                synchronized (meter.lock) {
                    if (pending.containsKey(seq)) throw new IOException("Yinelenen USB/IP isteği.");
                }
                if (ep == 0) {
                    if (dir == 1 && len == 4 && isFifo(h)) {
                        synchronized (fifoLock) {
                            if (fifoThread == null) {
                                fifoThread = new Thread(this::readStatus, "N14-status");
                                fifoThread.start();
                            }
                            System.arraycopy(h, 0, fifoHeader, 0, h.length);
                            fifoSeq = seq;
                            fifoFlags = flags;
                            readingStatus = true;
                            fifoLock.notifyAll();
                        }
                    } else {
                        byte[] bytes = new byte[len];
                        if (dir == 0) in.readFully(bytes, 0, len);
                        answerControl(h, seq, dir, flags, bytes);
                    }
                } else {
                    if (dir == 0) in.readFully(tx, 0, len);
                    UsbEndpoint endpoint = endpoints[ep | (dir << 7)];
                    if (endpoint == null) {
                        synchronized (meter.lock) { meter.failed++; }
                        reply(RET_SUBMIT, seq, EPIPE, 0, null);
                    } else {
                        queue(obtain(seq,dir,flags,tx,len,endpoint), endpoint);
                    }
                }
            }
        } catch (IOException e) {
            if (usbError != null) throw usbError;
            throw e;
        } finally {
            stopping = true;
            closeSocket();
            synchronized (fifoLock) { fifoLock.notifyAll(); }
            synchronized (meter.lock) {
                meter.endEmpty();
                for (Transfer t : pending.values()) {
                    if (!t.cancelled) {
                        t.cancelled = true;
                        if (t.receive) untrackIn(t, false);
                        try { t.request.cancel(); } catch (RuntimeException ignored) {}
                    }
                }
                meter.lock.notifyAll();
            }
            // Never close a queued request before the native completion returns.
            // In case of physical removal the caller closes the connection.
            boolean interrupted = false;
            while (worker.isAlive()) {
                try { worker.join(); } catch (InterruptedException e) { interrupted = true; }
            }
            while (fifoThread != null && fifoThread.isAlive()) {
                try { fifoThread.join(); } catch (InterruptedException e) { interrupted = true; }
            }
            while(cached>0)idle[--cached].request.close();
            while(txCached>0)txIdle[--txCached].request.close();
            if (interrupted) Thread.currentThread().interrupt();
        }
        if (usbError != null) throw usbError;
    }

    private void closeSocket() {
        try { socket.close(); } catch (IOException ignored) {}
    }

    // Enumeration is local: Android already owns the real address and configuration.
    private int control(byte[] h, int direction, byte[] bytes) {
        int type = h[40] & 255, req = h[41] & 255;
        int value = le16(h,42), index = le16(h,44), n = bytes.length;
        if (direction != (type >>> 7) || le16(h,46) != n) return -1;
        if (type == 0x80 && req == 6) {
            if (value != 0x100 && value != 0x200) return -1;
            boolean device = value == 0x100;
            int count = Math.min(n, device ? 18 : configLength);
            System.arraycopy(descriptors, device ? 0 : 18, bytes, 0, count);
            return count;
        }
        if ((type == 0x80 || type == 0x81 || type == 0x82) && req == 0 && n == 2) return 2;
        if (type == 0x80 && req == 8 && n == 1) { bytes[0] = (byte)configId; return 1; }
        if (type == 0x81 && req == 10 && index == ifaceId && n == 1) {
            bytes[0] = (byte)alt;
            return 1;
        }
        if (type == 0 && req == 5 && value < 128 && n == 0) return 0;
        if (type == 0 && req == 9 && (value == configId || value == 0) && n == 0) return 0;
        if (type == 1 && req == 11 && value == alt && index == ifaceId && n == 0) return 0;

        // The allowed vendor commands are the ones used by Linux rt2800usb.
        // Includes volatile register setup and firmware in RAM, no EEPROM write.
        boolean allowed = false;
        if (type == 0xc0) {
            allowed = (req == 1 && value == 17 && index == 0 && n == 4)
                || (req == 7 && value == 0 && n > 0 && n <= 64)
                || (req == 9 && value == 0 && n > 0 && n <= 1024);
        } else if (type == 0x40) {
            allowed = (req == 1 && (value == 1 || value == 8) && index == 0 && n == 0)
                || (req == 12 && value == 0 && index == 0 && n == 0)
                || (req == 6 && value == 0 && n > 0 && n <= 64 && index >= 8
                    && index + n <= 65536);
            // Do not allow writes to the eFuse programming registers. The driver
            // only issues a 4-byte read trigger with EFUSE_CTRL_MODE == 0.
            if (req == 6 && index < 0x5a0 && index + n > 0x580) {
                allowed &= index == 0x580 && n == 4 && (bytes[0] & 0xc0) == 0;
            }
        } else if (type == 2 && req == 1 && value == 0 && n == 0
                && index < 256 && endpoints[index] != null) {
            allowed = true; // CLEAR_FEATURE(ENDPOINT_HALT)
        }
        if (!allowed) return -1;
        boolean fifo = isFifo(h);
        if (fifo) synchronized (meter.lock) {
            meter.fifoCalls++;
            meter.fifoSince = System.nanoTime();
        }
        try {
            return usb.controlTransfer(type, req, value, index, bytes, n, 1000);
        } finally {
            if (fifo) synchronized (meter.lock) {
                meter.fifoNs += System.nanoTime() - meter.fifoSince;
                meter.fifoSince = 0;
            }
        }
    }

    // Per-endpoint submission order, independent of USB/IP sequence numbers.
    // Remove unlinks immediately so a late cancellation cannot skew subsequent
    // counts. Never hold a completed URB behind another one for this metric.
    // Both operations run under meter.lock and reuse the Transfer's links.
    private void trackIn(Transfer t) {
        int ep = t.ep.getAddress() & 15;
        t.older = lastIn[ep];
        if (t.older != null) t.older.newer = t;
        else firstIn[ep] = t;
        lastIn[ep] = t;
        if (pendingIn++ == 0) meter.endEmpty();
    }

    private void untrackIn(Transfer t, boolean completed) {
        int ep = t.ep.getAddress() & 15;
        if (completed && firstIn[ep] != t) meter.outOfOrder++;
        if (t.older != null) t.older.newer = t.newer;
        else firstIn[ep] = t.newer;
        if (t.newer != null) t.newer.older = t.older;
        else lastIn[ep] = t.older;
        t.older = t.newer = null;
        pendingIn--;
    }

    private void queue(Transfer t, UsbEndpoint ep) throws IOException {
        boolean success = false;
        synchronized (meter.lock) {
            try {
                if (t.initialized || t.request.initialize(usb, ep)) {
                    t.initialized=true;
                    t.request.setClientData(t);
                    success = t.request.queue(t.data.capacity() == 0 ? null : t.data);
                }
                if (success) {
                    pending.put(t.seq, t);
                    if (t.receive) trackIn(t);
                    inFlightBytes += t.data.capacity();
                    meter.lock.notifyAll();
                }
            } finally {
                if (!success) {
                    meter.failed++;
                    t.request.close();
                }
            }
        }
        if (!success) reply(RET_SUBMIT, t.seq, EIO, 0, null);
    }

    private synchronized void unlink(int seq, int target) throws IOException {
        boolean cancelled = false;
        synchronized (meter.lock) {
            Transfer t = pending.get(target);
            if (t != null && !t.cancelled) {
                t.cancelled = true;
                if (t.receive) untrackIn(t, false);
                // Completion may have arrived from USB but not yet been returned
                // to the guest. Unlink wins here, suppress RET_SUBMIT either way.
                t.request.cancel();
                cancelled = true;
            }
        }
        reply(RET_UNLINK, seq, cancelled ? ECONNRESET : 0, 0, null);
    }

    // Serialize UNLINK and completion visibility on the wire. Always take the
    // output lock before pending. No socket I/O holds the pending map lock.
    private synchronized int complete(UsbRequest r) throws IOException {
        if (buffered > 0) {
            int size = HEADER;
            synchronized (meter.lock) {
                Transfer t = (Transfer) r.getClientData();
                if (t != null && t.receive) size += t.data.position();
            }
            if (buffered + size > BURST_BYTES) flush();
        }
        synchronized (meter.lock) {
            Transfer t = (Transfer) r.getClientData();
            if (t == null || t.request != r || pending.remove(t.seq) != t) {
                throw new IOException("Beklenmeyen USB aktarımı.");
            }
            inFlightBytes -= t.data.capacity();
            if (t.receive && !t.cancelled) untrackIn(t, !stopping);
            if (t.cancelled || stopping) { r.close(); return 0; }
            // Snapshot all fields before publishing this transfer for reuse.
            boolean receive = t.receive;
            int n = t.data.position();
            int status = n < t.data.limit() && (t.full || !receive) ? EREMOTEIO : 0;
            appendHeader(RET_SUBMIT, t.seq, status, n);
            int offset = buffered;
            if (receive && n > 0) {
                t.data.flip();
                t.data.get(output, offset, n);
                buffered += n;
            }
            boolean large = t.data.capacity() > 4096;
            if (receive && n > 0 && cached < idle.length && (!large || largeCached < LARGE_RX_LIMIT)) {
                idle[cached++] = t;
                if (large) largeCached++;
            }
            else if (!receive && status==0 && n>0 && t.data.capacity()==2048 && txCached<txIdle.length) txIdle[txCached++]=t;
            else r.close();
            boolean more = pendingIn > 0;
            if (receive && !more) {
                meter.drained++;
                meter.emptySince = System.nanoTime();
            }
            if (status != 0) meter.failed++;
            else if (!receive) meter.sent++;
            else if (n > 0) {
                meter.received++;
                meter.bytes += n;
                meter.dataFrames(output, offset, n, t.data.capacity() == AGG_RX);
            } else meter.zeroIn++;
            return more && receive && status == 0 && n > 0 ? buffered : 0;
        }
    }

    private void reap() {
        try {
            long deadline = 0;
            int misses = 0, skip = 0, skipFifth = 0;
            for (;;) {
                synchronized (meter.lock) {
                    while (pending.isEmpty() && !stopping) meter.lock.wait();
                    if (stopping) {
                        if (pending.isEmpty()) return;
                        if (deadline == 0) deadline = System.nanoTime() + 1_000_000_000L;
                        if (System.nanoTime() >= deadline) return;
                    }
                }
                UsbRequest r;
                try { r = usb.requestWait(200); }
                catch (TimeoutException e) { continue; }
                // Optional requestWait(0) polls never wait for a batch. Empty
                // polls can throw through JNI. After three consecutive misses,
                // probe every 2nd, then 4th, then 8th eligible completion. A
                // single hit restores full draining. Never delay a sparse reply.
                for (int count = 1; ; count++) {
                    if (r == null) throw new IOException("USB bağlantısı kesildi.");
                    int staged = complete(r);
                    if (staged == 0 || stopping || count >= BURST_FRAMES || staged >= BURST_BYTES) break;
                    if (skip > 0) { skip--; break; }
                    // Avoid a new timeout on every four-frame burst. Probe
                    // for a fifth frame again after seven full groups of four.
                    if (count == 4 && skipFifth > 0) { skipFifth--; break; }
                    try { r = usb.requestWait(0); }
                    catch (TimeoutException empty) { r = null; }
                    if (r == null) {
                        if (count == 4) skipFifth = 7;
                        misses = Math.min(5, misses + 1);
                        if (misses >= 3) skip = (1 << (misses - 2)) - 1;
                        break;
                    }
                    misses = 0;
                }
                synchronized (this) { if (!stopping) flush(); }
            }
        } catch (Exception e) {
            if (!stopping) {
                usbError = e;
                stopping = true;
                closeSocket();
            }
        }
    }

    // Serialize complete frames, including a possible bulk IN payload.
    private synchronized void reply(int command, int seq, int status, int n, byte[] payload)
            throws IOException {
        if (buffered + HEADER + (payload == null ? 0 : n) > BURST_BYTES) flush();
        appendHeader(command, seq, status, n);
        if (payload != null && n > 0) {
            System.arraycopy(payload, 0, output, buffered, n);
            buffered += n;
        }
        flush();
    }

    // Caller owns the output lock. Immediate replies also flush staged RX.
    private void appendHeader(int command, int seq, int status, int n) {
        headerView.putInt(0,command).putInt(4,seq).putInt(20,status).putInt(24,n);
        System.arraycopy(headerBytes, 0, output, buffered, HEADER);
        buffered += HEADER;
    }

    private void flush() throws IOException {
        if (buffered == 0) return;
        int n = buffered;
        buffered = 0;
        out.write(output, 0, n);
        out.flush();
    }
}
