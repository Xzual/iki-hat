package main

import (
	"encoding/binary"
	"encoding/hex"
	"errors"
	"io"
	"os"
	"testing"
	"time"

	"golang.org/x/sys/unix"
)

func TestHTOptions(t *testing.T) {
	for _, cmd := range []string{"", "ikht=0", "ikht=10", "aikht=1", "ikht=1a", "ikht=1;xyz"} {
		if htOptions(cmd) != "" {
			t.Fatal(cmd)
		}
	}
	const want = " ht_mcs=\"0xff 00 00 00 00 00 00 00 00 00 \"\n"
	if htOptions("console=ttyS0 ikht=1 ikport=12345") != want {
		t.Fatal("missing station override")
	}
}

func TestSSID(t *testing.T) {
	for raw, expected := range map[string]string{
		" ev ":                 " ev ",
		"\\xC4\\xB0ki Hat":     "İki Hat",
		"\\xff\\x00a":          "\xff\x00a",
		"\\t\\e\\n\\r\\\\\\\"": "\t\x1b\n\r\\\"",
		"":                     "", "\\x00\\x00": "", "\\x0": "", "\\xzz": "", "\\z": "",
		"123456789012345678901234567890123": "",
	} {
		if s := ssidHex(raw); s != hex.EncodeToString([]byte(expected)) {
			t.Errorf("%q -> %s", raw, s)
		}
	}
}
func TestSecurity(t *testing.T) {
	for raw, expected := range map[string]string{
		"[ESS]": "OPEN", "[WEP][ESS]": "OTHER", "[WPA-PSK-CCMP][ESS]": "OTHER",
		"[WPA2-EAP-CCMP][ESS]": "OTHER", "[WPA2-PSK-CCMP][ESS]": "WPA2",
		"[WPA2-SAE-CCMP][ESS]": "WPA3", "[WPA2-PSK+SAE-CCMP][ESS]": "WPA2",
		"[WPA2-PSK-CCMP-256][ESS]": "OTHER", "[WPA2-PSK-TKIP][ESS]": "OTHER",
		"[WPA2-PSK+PSK-SHA256-CCMP][ESS]": "WPA2",
		"[WPA2-PSK-SHA256-CCMP][ESS]":     "OTHER", "[WPA2-OWE-CCMP][ESS]": "OTHER",
		"[WPA2-FT/PSK-CCMP][ESS]": "OTHER",
	} {
		if got := security(raw); got != expected {
			t.Errorf("%s -> %s, want %s", raw, got, expected)
		}
	}
}
func TestList(t *testing.T) {
	data := "bssid / frequency / signal level / flags / ssid\n" +
		"x\t2412\t-55\t[WPA2-PSK-CCMP][ESS]\tHi\n" +
		"x\t2412\t-46\t[WPA2-PSK-CCMP][ESS]\tHi\n" +
		"x\t2412\t-35\t[ESS]\tHi\n" +
		"x\t2412\t-30\t[IBSS]\tHi\n" +
		"x\t5180\t-25\t[ESS]\tOther\n" +
		"x\t2412\t-21\t[ESS]\t\\x00\n"
	rows := accessPoints(data)
	if len(rows) != 2 || rows[0] != "AP 4869 -35 2412 OPEN" || rows[1] != "AP 4869 -46 2412 WPA2" {
		t.Fatal(rows)
	}
}

func TestStationEvents(t *testing.T) {
	var w supplicant
	w.event("<3>CTRL-EVENT-SSID-TEMP-DISABLED id=0 ssid=\"reason=WRONG_KEY\" auth_failures=1 duration=10 reason=CONN_FAILED")
	w.event("<3>CTRL-EVENT-SCAN-RESULTS")
	if w.badKey || w.lost {
		t.Fatal("false positive")
	}
	w.event("<3>CTRL-EVENT-DISCONNECTED bssid=00:00:00:00:00:00 reason=3")
	if !w.lost || w.badKey {
		t.Fatal("lost should be recoverable")
	}
	w.event("<3>CTRL-EVENT-SSID-TEMP-DISABLED id=0 ssid=\"lab\" auth_failures=1 duration=10 reason=WRONG_KEY\n")
	if !w.badKey {
		t.Fatal("missing wrong key signal")
	}
}
func TestBackoff(t *testing.T) {
	for i, n := range []int{5, 15, 30, 60, 60, 60} {
		if retryDelay(i).Seconds() != float64(n) {
			t.Fatal("bad delay", i)
		}
	}
}
func TestState(t *testing.T) {
	status := "ssid=wpa_state=COMPLETED\nid=0\nwpa_state=INACTIVE\n"
	if field(status, "wpa_state") != "INACTIVE" || field(status, "id") != "0" {
		t.Fatal("status")
	}
}

func TestCPUAccounting(t *testing.T) {
	busy, total := cpuCounters("cpu  100 10 20 50 7 3 5 1 98 9\ncpu0 0 0 0 0 0 0 0 0\n")
	if busy != 139 || total != 196 {
		t.Fatalf("busy %d total %d", busy, total)
	}
	for _, bad := range []string{"", "cpu", "cpu0 1 1 1 1 1 1 1 1", "cpu 1 2 3 4 5 6 7 -8"} {
		if b, n := cpuCounters(bad); b != -1 || n != -1 {
			t.Fatalf("invalid CPU %q", bad)
		}
	}
}

func TestWifiSnapshot(t *testing.T) {
	attr := func(typ uint16, data []byte) []byte {
		b := make([]byte, (4+len(data)+3)&^3)
		binary.NativeEndian.PutUint16(b, uint16(len(data)+4))
		binary.NativeEndian.PutUint16(b[2:], typ)
		copy(b[4:], data)
		return b
	}
	u32 := func(n uint32) []byte { return binary.NativeEndian.AppendUint32(nil, n) }
	u16 := func(n uint16) []byte { return binary.NativeEndian.AppendUint16(nil, n) }
	if width := channelMHz(attr(unix.NL80211_ATTR_CHANNEL_WIDTH, u32(unix.NL80211_CHAN_WIDTH_40))); width != 40 {
		t.Fatalf("width %d", width)
	}
	if width := channelMHz(attr(unix.NL80211_ATTR_WIPHY_CHANNEL_TYPE, u32(unix.NL80211_CHAN_HT20))); width != 20 {
		t.Fatalf("legacy width %d", width)
	}
	if width := channelMHz(nil); width != -1 {
		t.Fatalf("missing width %d", width)
	}
	var data []byte
	data = append(data, attr(0x8000|unix.NL80211_STA_INFO_RX_BITRATE, attr(unix.NL80211_RATE_INFO_BITRATE, u16(722)))...)
	tx := append(attr(unix.NL80211_RATE_INFO_BITRATE, u16(123)), attr(unix.NL80211_RATE_INFO_BITRATE32, u32(1444))...)
	tx = append(tx, attr(unix.NL80211_RATE_INFO_MCS, []byte{15})...)
	data = append(data, attr(unix.NL80211_STA_INFO_TX_BITRATE, tx)...)
	data = append(data, attr(unix.NL80211_STA_INFO_TX_RETRIES, u32(0xffffffff))...)
	data = append(data, attr(unix.NL80211_STA_INFO_TX_FAILED, u32(0))...)
	data = append(data, attr(unix.NL80211_STA_INFO_RX_DROP_MISC, binary.NativeEndian.AppendUint64(nil, 1<<36))...)
	sample := stationStats{width: 40, rxBytes: 12345, txBytes: 45678, busy: 5, total: 8}
	sample.parse(data)
	if got := sample.wire(); got != "STATS 722 1444 40 4294967295 0 68719476736 12345 45678 5 8 HT\n" {
		t.Fatalf("%q", got)
	}
	for _, bad := range [][]byte{nil, {}, {1, 0, 3, 0}, {0xff, 0xff, 1, 0}, attr(unix.NL80211_STA_INFO_TX_FAILED, u16(7))} {
		sample.parse(bad)
		if sample.ht || sample.rxRate != -1 || sample.txRate != -1 || sample.retries != -1 || sample.failed != -1 || sample.drop != -1 {
			t.Fatal("bogus counters")
		}
	}
}

func TestExtendedSnapshot(t *testing.T) {
	v := guestCounters{wlanDrop: 1, wlanError: 2, ethDrop: 3, ethError: 4}
	v.softDrop, v.timeSqueeze = softnetCounts("12345678 0000000a 00000012 0 0 0\n00000041 0000000b 0000000A 0 0 0\n")
	v.tcp("Ip: Dummy\nIp: 15\nTcp: MaxConn OutSegs RetransSegs InSegs\nTcp: -1 120 6 5000000000\n",
		"TcpExt: Extra TCPOFODrop TCPOFOQueue\nTcpExt: 0 2 778\n")
	v.cpu("cpu 9 9 9 9 9 9 9 9 7 5\ncpu0 1 2 3 4 5 6 7 8 3 6\ncpu1 8 7 6 5 4 3 2 1 4 6\nintr 999\n")
	st := stationStats{ext: &v, ht: true}
	want := "STATS 0 0 0 0 0 0 0 0 0 0 HT X 1 2 3 4 21 28 5000000000 120 6 778 2 9 9 2 27 36 27 36\n"
	if got := st.wire(); got != want {
		t.Fatalf("extended stats %q", got)
	}
	st.ht = false
	if got := st.wire(); got != "STATS 0 0 0 0 0 0 0 0 0 0 X 1 2 3 4 21 28 5000000000 120 6 778 2 9 9 2 27 36 27 36\n" {
		t.Fatal(got)
	}
}
func TestMissingCounters(t *testing.T) {
	for _, bad := range []string{"", "1 ff", "1 0 no", "1 1 1\n2 3g 0"} {
		if x, y := softnetCounts(bad); x != -1 || y != -1 {
			t.Fatalf("partial softnet %q", bad)
		}
	}
	var v guestCounters
	v.tcp("Tcp: InSegs OutSegs\nTcp: 20\n", "TcpExt: TCPOFOQueue TCPOFODrop\nTcpExt: 0 bogus\n")
	if v.tcpIn != -1 || v.tcpOut != -1 || v.tcpRetrans != -1 || v.tcpOFO != 0 || v.tcpOFODrop != -1 {
		t.Fatalf("unexpected unavailable values %+v", v)
	}
	v.cpu("invalid")
	if v.cores != -1 || len(v.loads) != 0 || v.irq != -1 || v.softIRQ != -1 {
		t.Fatal("missing cpu")
	}
	v.cpu("cpu 0 10 5 200 30 1 44 0\ncpu0 0 10 5 200 30 1 44 0\n")
	if v.cores != 1 || v.irq != 1 || v.softIRQ != 44 || v.loads[0] != [2]int64{60, 290} {
		t.Fatal("single core")
	}
	var lines string
	for n := 0; n < 10; n++ {
		lines += "cpu" + string(rune('0'+n)) + " 1 2 3 4 5 6 7 8\n"
	}
	v.cpu(lines)
	if v.cores != 10 || len(v.loads) != 8 {
		t.Fatal("core cap")
	}
}

// Simulate a NETLINK_GENERIC multipart survey from rt2800usb. This driver
// may mark all channels IN_USE even though only the primary one is relevant.
func TestChannelSurvey(t *testing.T) {
	bo := binary.NativeEndian
	u32 := func(n uint32) []byte { return bo.AppendUint32(nil, n) }
	u64 := func(n uint64) []byte { return bo.AppendUint64(nil, n) }
	attr := func(k uint16, v []byte) []byte {
		field := make([]byte, (len(v)+7)&^3)
		bo.PutUint16(field, uint16(len(v)+4))
		bo.PutUint16(field[2:], k)
		copy(field[4:], v)
		return field
	}
	header := func(kind uint16, payload []byte) []byte {
		p := make([]byte, unix.NLMSG_HDRLEN+len(payload))
		bo.PutUint32(p, uint32(len(p)))
		bo.PutUint16(p[4:], kind)
		bo.PutUint16(p[6:], unix.NLM_F_MULTI)
		bo.PutUint32(p[8:], 4)
		copy(p[unix.NLMSG_HDRLEN:], payload)
		return p
	}
	entry := func(mhz uint32, active, busy uint64, inUse bool) []byte {
		info := attr(unix.NL80211_SURVEY_INFO_FREQUENCY, u32(mhz))
		if inUse {
			info = append(info, attr(unix.NL80211_SURVEY_INFO_IN_USE, nil)...)
		}
		info = append(info, attr(unix.NL80211_SURVEY_INFO_PAD, nil)...)
		info = append(info, attr(unix.NL80211_SURVEY_INFO_TIME, u64(active))...)
		info = append(info, attr(unix.NL80211_SURVEY_INFO_TIME_BUSY, u64(busy))...)
		data := []byte{unix.NL80211_CMD_NEW_SURVEY_RESULTS, 1, 0, 0}
		data = append(data, attr(unix.NL80211_ATTR_IFINDEX, u32(7))...)
		data = append(data, attr(unix.NL80211_ATTR_SURVEY_INFO, info)...)
		return header(32, data)
	}
	dump := func() surveyDump { return surveyDump{family: 32, seq: 4, index: 7, freq: 2437} }
	other := entry(2412, 160, 130, true)
	target := entry(2437, 5000000000, 800, true)
	done := header(unix.NLMSG_DONE, u32(0))
	d := dump()
	if end, ok := d.consume(append(other, target...)); end || !ok {
		t.Fatal("rejected valid data")
	}
	if end, ok := d.consume(append(other, done...)); !end || !ok {
		t.Fatal("missing end of multipart dump")
	}
	if d.sample != (channelSurvey{2437, 5000000000, 800}) {
		t.Fatalf("wrong channel or counter width: %+v", d.sample)
	}
	output := stationStats{ext: &guestCounters{cores: 1, loads: [][2]int64{{100, 200}}}, ht: true, survey: d.sample}
	if got := output.wire(); got != "STATS 0 0 0 0 0 0 0 0 0 0 HT X 0 0 0 0 0 0 0 0 0 0 0 0 0 1 100 200 Y 2437 5000000000 800\n" {
		t.Fatal(got)
	}
	d = dump()
	if end, ok := d.consume(append(other, done...)); !end || !ok || d.sample.valid() {
		t.Fatal("other channel accepted")
	}
	interrupted := entry(2437, 80, 0, true)
	bo.PutUint16(interrupted[6:], unix.NLM_F_DUMP_INTR)
	for _, invalid := range [][]byte{
		target[:len(target)-2], interrupted, header(unix.NLMSG_ERROR, u32(5)),
		header(unix.NLMSG_DONE, u32(5)), append(target, target...),
		entry(2437, 0, 0, true), entry(2437, 80, 90, true), entry(2437, 10, 1, false),
		entry(2437, ^uint64(0), 0, true),
	} {
		d = dump()
		if _, ok := d.consume(invalid); ok {
			t.Fatalf("invalid dump accepted: %x", invalid)
		}
	}
	d = dump()
	d.index = 8
	if _, ok := d.consume(target); ok {
		t.Fatal("different interface accepted")
	}
	d = dump()
	if end, ok := d.consume(append(entry(2437, 700, 0, true), done...)); !end || !ok || !d.sample.valid() {
		t.Fatal("zero busy is valid")
	}
	for _, f := range []int64{0, 2413, 2477, 5200} {
		if (channelSurvey{f, 9, 1}).valid() {
			t.Fatalf("invalid frequency %d", f)
		}
	}
}

// A local, unprivileged socket pair exercises the file-backed bridge without
// requiring a hypervisor. Keep both endpoints nonblocking until USB hand-off.
func localStreams(t *testing.T) (*vmStream, *vmStream) {
	t.Helper()
	pair, e := unix.Socketpair(unix.AF_UNIX, unix.SOCK_STREAM|unix.SOCK_CLOEXEC|unix.SOCK_NONBLOCK, 0)
	if e != nil {
		t.Fatal(e)
	}
	first := &vmStream{f: os.NewFile(uintptr(pair[0]), "a"), local: vmAddr{3, 12345}, remote: vmAddr{2, 23456}}
	second := &vmStream{f: os.NewFile(uintptr(pair[1]), "b"), local: first.remote, remote: first.local}
	t.Cleanup(func() { first.Close(); second.Close() })
	if e = waitStream(pair[0], time.Second); e != nil {
		t.Fatal(e)
	}
	if e = waitStream(pair[0], -time.Second); !errors.Is(e, os.ErrDeadlineExceeded) {
		t.Fatal(e)
	}
	return first, second
}

func TestGuestStream(t *testing.T) {
	a, b := localStreams(t)
	if a.LocalAddr().Network() != "vsock" || a.RemoteAddr().String() != "2:23456" {
		t.Fatal("wrong endpoint")
	}
	if e := a.SetReadDeadline(time.Now().Add(10 * time.Millisecond)); e != nil {
		t.Fatal(e)
	}
	var scratch [1]byte
	if _, e := a.Read(scratch[:]); !errors.Is(e, os.ErrDeadlineExceeded) {
		t.Fatal("read did not time out", e)
	}
	if e := a.SetDeadline(time.Time{}); e != nil {
		t.Fatal(e)
	}
	original := token
	token = "0123456789abcdef0123456789abcdef"
	defer func() { token = original }()
	for _, kind := range []string{"VCTL", "CTL", "USB", "DATA"} {
		if !greet(a, kind) {
			t.Fatal("greet", kind)
		}
		expected := token + " " + kind + "\n"
		got := make([]byte, len(expected))
		b.SetReadDeadline(time.Now().Add(time.Second))
		if _, e := io.ReadFull(b, got); e != nil || string(got) != expected {
			t.Fatal("invalid greeting")
		}
	}
	done := make(chan error, 1)
	go func() { _, e := a.Read(scratch[:]); done <- e }()
	a.Close()
	select {
	case e := <-done:
		if e == nil {
			t.Fatal("expected closed error")
		}
	case <-time.After(time.Second):
		t.Fatal("close failed to wake blocked read")
	}
}
func TestKernelStream(t *testing.T) {
	a, b := localStreams(t)
	f, e := kernelStream(a)
	if e != nil {
		t.Fatal(e)
	}
	defer f.Close()
	if flags, e := unix.FcntlInt(f.Fd(), unix.F_GETFL, 0); e != nil || flags&unix.O_NONBLOCK != 0 {
		t.Fatal("kernel descriptor should block")
	}
	if flags, e := unix.FcntlInt(f.Fd(), unix.F_GETFD, 0); e != nil || flags&unix.FD_CLOEXEC == 0 {
		t.Fatal("descriptor unexpectedly inheritable")
	}
	a.Close()
	if _, e := b.Write([]byte("ok")); e != nil {
		t.Fatal(e)
	}
	var buf [2]byte
	if _, e := io.ReadFull(f, buf[:]); e != nil || string(buf[:]) != "ok" {
		t.Fatal("handoff failed", e)
	}
	for _, port := range []uint32{0, 1, 1023, 65536, 0xffffffff} {
		if c, e := vmDial(port); c != nil || !errors.Is(e, unix.EINVAL) {
			t.Fatal("invalid port accepted", port)
		}
	}
}
