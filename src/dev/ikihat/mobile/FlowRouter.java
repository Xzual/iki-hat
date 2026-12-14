package dev.ikihat.mobile;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Outgoing IPv4 classifier for an allowlisted TUN. The sender is the sole writer
 * of flow state. Receiver threads can independently update their line counters.
 * No default network exists here: a flow either uses its assigned lane or drops.
 */
final class FlowRouter {
    static final int DROP = -1, PHONE = 1, USB = 2, BOTH = PHONE | USB;
    interface Owner {
        int uid(int proto, int srcIp, int srcPort, int dstIp, int dstPort);
    }
    private static final int TCP = 6, UDP = 17, DNS_IP = 0xc0000235;
    private static final int LIMIT = 4096;
    private static final long UDP_CHECK_MS = 1000, UDP_GAP_MS = 250;
    private static final long TCP_IDLE = 600000, UDP_IDLE = 120000, DNS_IDLE = 15000;
    private static final long SYN_IDLE = 75000, FIN_IDLE = 60000;
    // Outbound data or acknowledgements indicate recent activity. A quiet
    // connection keeps its binding long after it stops affecting new choices.
    private static final long ACTIVE_MS = 1500;
    private static final double WEIGHT_LIMIT = 4.0;

    private static final class Rule {
        final int mode;
        int activePhone, activeUsb;
        Rule(int mode) { this.mode = mode; }
    }

    private static class Key {
        int protocol, src, dst, ports;
        void copy(Key k) {
            protocol = k.protocol; src = k.src; dst = k.dst; ports = k.ports;
        }
        public int hashCode() {
            int h = ((src * 31 + dst) * 31 + ports) * 31 + protocol;
            h ^= h >>> 16;
            h *= 0x7feb352d;
            return h ^ (h >>> 15);
        }
        public boolean equals(Object value) {
            if (!(value instanceof Key)) return false;
            Key k = (Key) value;
            return src == k.src && dst == k.dst && ports == k.ports && protocol == k.protocol;
        }
    }

    private static final class Flow extends Key {
        int uid, lane, syn;
        long touched, checked, ttl, activeAt;
        Rule policy, group;
        Flow older, newer;
        boolean expired(long now) { return now < touched || now - touched >= ttl; }
    }

    private static final class Line {
        private volatile long sent, received, connections;
        private volatile double speed;
        private long start = -1, up, down;
        private int samples;
        Line(double mb) { speed = mb; }
        synchronized void seed(double mb) {
            if (mb > 0 && !Double.isInfinite(mb)) speed = bounded(mb);
            start = -1;
        }
        private static double bounded(double mb) { return Math.max(0.01, Math.min(10000, mb)); }
        synchronized void record(boolean inbound, int bytes, long now) {
            if (inbound) received += bytes; else sent += bytes;
            // Ignore long idle gaps instead of learning a zero rate from silence.
            if (start < 0 || now - start > 2200) {
                start = now; up = down = 0; samples = 0;
            }
            if (inbound) down += bytes; else up += bytes;
            samples++;
            long elapsed = now - start;
            if (elapsed < 1000) return;
            // MB/s, decimal. Use the busier direction to avoid counting ACKs twice.
            long volume = Math.max(up, down);
            if (volume >= 64 * 1024 && samples >= 8) {
                double observed = volume / (elapsed * 1000.0);
                double limited = Math.min(speed * 2, Math.max(speed * 0.5, observed));
                speed = bounded(speed + 0.25 * (limited - speed));
            }
            start = now; up = down = 0; samples = 0;
        }
    }

    private final Map<Integer, Rule> rules = new HashMap<>();
    private final Rule common;
    private final Rule systemDns = new Rule(BOTH);
    private final Owner lookup;
    private final Map<Key, Flow> flows = new HashMap<>();
    private final Key key = new Key();
    private Flow oldest, newest;
    // Small, separate negative cache avoids repeated Binder calls for unowned UDP.
    private final Key[] denied = new Key[256];
    private final long[] deniedUntil = new long[256];
    private final Line phone = new Line(3.0), usb = new Line(1.5);
    private volatile long unknown, unresolved, drops;
    private volatile int count;
    private long lastSweep = -1;
    // Only the dispatch thread reads this, immediately after a successful route.
    private int routedUid;
    int routedUid(){return routedUid;}

    // Android filters the VPN interface. All captured flows use one policy.
    FlowRouter(int mode) {
        if(mode<PHONE||mode>BOTH)throw new IllegalArgumentException();
        common=new Rule(mode);
        lookup=null;
    }

    FlowRouter(Map<Integer,Integer> uidModes, Owner lookup) {
        if (uidModes == null || lookup == null) throw new IllegalArgumentException();
        this.lookup = lookup;
        int shared = 0;
        for (Map.Entry<Integer,Integer> entry : uidModes.entrySet()) {
            Integer uid = entry.getKey(), mode = entry.getValue();
            if (uid == null || uid < 0 || mode == null || mode < PHONE || mode > BOTH)
                throw new IllegalArgumentException("Geçersiz uygulama kuralı.");
            rules.put(uid, new Rule(mode));
            if (shared == 0) shared = mode;
            else if (shared != mode) shared = DROP;
        }
        common = shared > 0 ? new Rule(shared) : null;
    }

    private Line line(int lane) {
        if (lane == PHONE) return phone;
        if (lane == USB) return usb;
        throw new IllegalArgumentException("Geçersiz hat.");
    }
    long sentBytes(int lane) { return line(lane).sent; }
    long receivedBytes(int lane) { return line(lane).received; }
    long connections(int lane) { return line(lane).connections; }
    double speedMBps(int lane) { return line(lane).speed; }
    long unknownOwners() { return unknown; }
    long unresolvedOwners() { return unresolved; }
    long dropped() { return drops; }
    int flowCount() { return count; }
    void seedUsb(double mbps){usb.seed(mbps);}
    void setSpeeds(double phoneMBps, double usbMBps) {
        phone.seed(phoneMBps); usb.seed(usbMBps);
    }
    void received(int lane, int bytes, long nowMs) {
        if ((lane == PHONE || lane == USB) && bytes > 0 && nowMs >= 0)
            line(lane).record(true, bytes, nowMs);
    }

    // Maintain a single activity queue on the sender thread. Each binding is
    // linked at most once. No table scan, per-packet allocations or receiver locks.
    private void retire(Flow f) {
        if (f.group == null) return;
        if (f.lane == PHONE) f.group.activePhone--;
        else f.group.activeUsb--;
        if (f.older == null) oldest = f.newer; else f.older.newer = f.newer;
        if (f.newer == null) newest = f.older; else f.newer.older = f.older;
        f.older = f.newer = null;
        f.group = null;
    }

    private void touch(Flow f, Rule group, long now) {
        if (f.group == group && f.activeAt == now) return;
        if (f.group == group && f == newest) {
            f.activeAt = now;
            return;
        }
        retire(f);
        f.group = group;
        f.activeAt = now;
        if (f.lane == PHONE) group.activePhone++; else group.activeUsb++;
        if (newest == null) oldest = f; else newest.newer = f;
        f.older = newest;
        newest = f;
    }

    private int assign(Rule rule, int available, long now) {
        int options = rule.mode & available;
        if (options != BOTH) return options == 0 ? DROP : options;
        while (oldest != null && (now < oldest.activeAt || now - oldest.activeAt >= ACTIVE_MS))
            retire(oldest);
        double p = phone.speed, u = usb.speed;
        // Estimate each new connection's share after joining its peers. Never
        // give a quiet app's first transfer to the slower path just because a
        // previous transfer used the faster one. Bound the ratio for parallel
        // bursts: both healthy paths participate by the fourth concurrent flow.
        p = Math.min(p, u * WEIGHT_LIMIT);
        u = Math.min(u, p * WEIGHT_LIMIT);
        double phoneShare = p / (rule.activePhone + 1);
        double usbShare = u / (rule.activeUsb + 1);
        if (phoneShare == usbShare) return rule.activePhone <= rule.activeUsb ? PHONE : USB;
        return phoneShare > usbShare ? PHONE : USB;
    }

    private static int u16(byte[] b, int i) {
        return ((b[i] & 255) << 8) | (b[i+1] & 255);
    }
    private static int i32(byte[] b, int i) {
        return (u16(b, i) << 16) | u16(b, i+2);
    }

    // The TUN supplies one complete IP datagram, without Ethernet framing.
    // Validate the network and transport header layout before consulting Android.
    private int parse(byte[] b, int at, int n) {
        if (b == null || n < 28 || n > 65535 || at < 0 || at > b.length - n) return DROP;
        int ip = (b[at] & 15) * 4;
        if ((b[at] & 0xf0) != 0x40 || ip < 20 || ip > n - 8 || u16(b, at+2) != n
                || (u16(b, at+6) & 0xbfff) != 0) return DROP;
        int t = at + ip;
        for (int i = at + 20; i < t; ) {
            int option = b[i++] & 255;
            if (option == 0) break;
            if (option == 1) continue;
            if (option == 131 || option == 137 || i >= t) return DROP;
            int len = b[i] & 255;
            if (len < 2 || i + len - 1 > t) return DROP;
            i += len - 1;
        }
        int proto = b[at+9] & 255;
        if (proto == UDP) {
            if (u16(b, t+4) != n - ip) return DROP;
        } else if (proto == TCP) {
            if (n - ip < 20) return DROP;
            int header = (b[t+12] & 0xf0) >>> 2;
            int flags = b[t+13] & 255;
            if (header < 20 || header > n - ip || (flags & 0x17) == 0
                    || Integer.bitCount(flags & 7) > 1) return DROP;
        } else return DROP;
        key.protocol = proto;
        key.src = i32(b, at+12); key.dst = i32(b, at+16);
        key.ports = i32(b, t);
        if (key.src == 0 || key.dst == 0 || (key.ports >>> 16) == 0 || (key.ports & 65535) == 0)
            return DROP;
        return t;
    }

    private void sweep(long now) {
        if (lastSweep >= 0 && now >= lastSweep && now - lastSweep < 1000) return;
        Iterator<Flow> it = flows.values().iterator();
        while (it.hasNext()) {
            Flow f = it.next();
            if (f.expired(now)) { retire(f); it.remove(); }
        }
        count = flows.size();
        lastSweep = now;
    }
    private void remove(Flow flow) {
        retire(flow);
        flows.remove(flow);
        count = flows.size();
    }
    private int drop() { drops++; return DROP; }

    int route(byte[] packet, int off, int size, long nowMs, int availableMask) {
        int t = parse(packet, off, size);
        int available = availableMask & BOTH;
        if (t < 0 || nowMs < 0 || (lookup!=null && rules.isEmpty())) return drop();
        sweep(nowMs);
        boolean tcp = key.protocol == TCP;
        int flags = tcp ? packet[t+13] & 255 : 0;
        boolean syn = (flags & 0x12) == 2;
        boolean dns = key.dst == DNS_IP && (key.ports & 65535) == 53;
        Flow f = flows.get(key);
        int seq = syn ? i32(packet, t+4) : 0;
        if (f != null && (f.expired(nowMs) || (syn && f.syn != seq))) {
            remove(f);
            f = null;
        }
        // An established TCP stream cannot be reconstructed on another uplink.
        if (tcp && f == null && !syn) return drop();
        if (f == null && flows.size() >= LIMIT) return drop();
        if (f == null || syn || (!tcp && (nowMs - f.checked >= UDP_CHECK_MS
                || nowMs - f.touched >= UDP_GAP_MS))) {
            int index = key.hashCode() & 255;
            if (!tcp && nowMs < deniedUntil[index] && key.equals(denied[index])) return drop();
            int uid;
            if(lookup==null) uid=0;
            else try { uid = lookup.uid(key.protocol, key.src, key.ports >>> 16, key.dst, key.ports & 65535); }
            catch (RuntimeException unavailable) { uid = -1; }
            if (uid < 0) unknown++;
            Rule rule = lookup!=null && uid >= 0 ? rules.get(uid) : common;
            // Platform resolver traffic is not always attributed to an app. Scope
            // this exception strictly to the synthetic VPN resolver, never port 53 alone.
            if (rule == null && dns && uid < 10000)
                rule = common == null ? systemDns : common;
            if (rule == null) {
                if(uid<0)unresolved++;
                if (tcp && f != null) remove(f);
                if (!tcp) {
                    if (denied[index] == null) denied[index] = new Key();
                    denied[index].copy(key); deniedUntil[index] = nowMs + 150;
                }
                return drop();
            }
            // A different known owner means this tuple has been recycled.
            if (f != null && ((uid >= 0 && f.uid >= 0 && f.uid != uid)
                    || (f.lane & rule.mode) == 0)) {
                remove(f);
                f = null;
            }
            if (f == null) {
                // DNS must not compete with an app's data flows. Keep fixed DNS rules pinned.
                int lane = assign(dns && rule.mode == BOTH ? systemDns : rule, available, nowMs);
                if (lane == DROP) return drop();
                f = new Flow();
                f.copy(key); f.lane = lane; f.uid = uid; f.syn = seq;
                f.ttl = tcp ? SYN_IDLE : dns ? DNS_IDLE : UDP_IDLE;
                flows.put(f, f);
                count = flows.size();
                if (!dns) line(lane).connections++;
            }
            if (uid >= 0) f.uid = uid;
            f.policy = rule;
            f.checked = nowMs;
        }
        f.touched = nowMs;
        if (tcp && !syn) {
            if ((flags & 4) != 0) remove(f);
            else if ((flags & 1) != 0) f.ttl = FIN_IDLE;
            else if (f.ttl != FIN_IDLE) f.ttl = TCP_IDLE;
        }
        if ((available & f.lane) == 0) { retire(f); return drop(); }
        if ((flags & 4) == 0 && !dns && f.policy.mode == BOTH && f.ttl != FIN_IDLE)
            touch(f, f.policy, nowMs);
        else retire(f);
        routedUid = lookup==null ? -1 : f.uid;
        line(f.lane).record(false, size, nowMs);
        return f.lane;
    }
}
