// Linux guest process. No listener, interactive shell or stored credentials.
package main

import (
	"bufio"
	"context"
	"encoding/binary"
	"encoding/hex"
	"fmt"
	"io"
	"net"
	"os"
	"os/exec"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"syscall"
	"time"

	"golang.org/x/sys/unix"
)

var host, token string

// The guest chooses its transport once, before authentication. From that
// point all sockets for this process use the same fixed host endpoint.
var vsockPort uint32

type bridgeStream interface {
	net.Conn
	syscall.Conn
}

type vmAddr struct{ cid, port uint32 }

func (a vmAddr) Network() string { return "vsock" }
func (a vmAddr) String() string  { return fmt.Sprintf("%d:%d", a.cid, a.port) }

// net.FileConn does not support AF_VSOCK. os.NewFile registers an already
// nonblocking stream with Go's poller and supports cancellation on Close.
type vmStream struct {
	f             *os.File
	local, remote vmAddr
}

func (c *vmStream) Read(p []byte) (int, error)            { return c.f.Read(p) }
func (c *vmStream) Write(p []byte) (int, error)           { return c.f.Write(p) }
func (c *vmStream) Close() error                          { return c.f.Close() }
func (c *vmStream) LocalAddr() net.Addr                   { return c.local }
func (c *vmStream) RemoteAddr() net.Addr                  { return c.remote }
func (c *vmStream) SetDeadline(t time.Time) error         { return c.f.SetDeadline(t) }
func (c *vmStream) SetReadDeadline(t time.Time) error     { return c.f.SetReadDeadline(t) }
func (c *vmStream) SetWriteDeadline(t time.Time) error    { return c.f.SetWriteDeadline(t) }
func (c *vmStream) SyscallConn() (syscall.RawConn, error) { return c.f.SyscallConn() }

func waitStream(fd int, timeout time.Duration) error {
	end := time.Now().Add(timeout)
	p := []unix.PollFd{{Fd: int32(fd), Events: unix.POLLOUT}}
	for {
		left := time.Until(end)
		if left <= 0 {
			return os.ErrDeadlineExceeded
		}
		n, e := unix.Poll(p, int(left/time.Millisecond)+1)
		if e == unix.EINTR {
			continue
		}
		if e != nil {
			return e
		}
		if n == 0 {
			return os.ErrDeadlineExceeded
		}
		status, e := unix.GetsockoptInt(fd, unix.SOL_SOCKET, unix.SO_ERROR)
		if e != nil {
			return e
		}
		if status != 0 {
			return syscall.Errno(status)
		}
		if p[0].Revents&(unix.POLLERR|unix.POLLHUP|unix.POLLNVAL) != 0 {
			return unix.ECONNRESET
		}
		if p[0].Revents&unix.POLLOUT != 0 {
			return nil
		}
	}
}

// Only host CID 2 and the ephemeral port supplied on the guest command line.
// Do not send even the per-session greeting until connect has completed.
func vmDial(port uint32) (bridgeStream, error) {
	if port < 1024 || port > 65535 {
		return nil, unix.EINVAL
	}
	fd, e := unix.Socket(unix.AF_VSOCK, unix.SOCK_STREAM|unix.SOCK_CLOEXEC|unix.SOCK_NONBLOCK, 0)
	if e != nil {
		return nil, e
	}
	defer func() {
		if fd >= 0 {
			unix.Close(fd)
		}
	}()
	e = unix.Connect(fd, &unix.SockaddrVM{CID: unix.VMADDR_CID_HOST, Port: port})
	if e == unix.EINPROGRESS || e == unix.EINTR || e == unix.EALREADY {
		e = waitStream(fd, 2*time.Second)
	}
	if e != nil {
		return nil, e
	}
	peer, e := unix.Getpeername(fd)
	target, ok := peer.(*unix.SockaddrVM)
	if e != nil || !ok || target.CID != unix.VMADDR_CID_HOST || target.Port != port {
		return nil, unix.ENOTCONN
	}
	local, e := unix.Getsockname(fd)
	addr, ok := local.(*unix.SockaddrVM)
	if e != nil || !ok {
		return nil, unix.ENOTCONN
	}
	f := os.NewFile(uintptr(fd), "vsock")
	if f == nil {
		return nil, unix.EBADF
	}
	fd = -1 // f owns it now
	if e = f.SetDeadline(time.Time{}); e != nil {
		f.Close()
		return nil, e
	}
	return &vmStream{f, vmAddr{addr.CID, addr.Port}, vmAddr{target.CID, target.Port}}, nil
}

func tcpDial() (bridgeStream, error) {
	c, e := net.DialTimeout("tcp4", host, 4*time.Second)
	if e != nil {
		return nil, e
	}
	t := c.(*net.TCPConn)
	t.SetNoDelay(true)
	return t, nil
}
func greet(c bridgeStream, kind string) bool {
	if c.SetWriteDeadline(time.Now().Add(3*time.Second)) != nil {
		return false
	}
	_, err := fmt.Fprintf(c, "%s %s\n", token, kind)
	return err == nil && c.SetWriteDeadline(time.Time{}) == nil
}
func dial(kind string) bridgeStream {
	label := kind
	for i := 0; i < 8; i++ {
		var c bridgeStream
		var e error
		if vsockPort != 0 {
			c, e = vmDial(vsockPort)
			if kind == "CTL" {
				if e != nil {
					// No greeting was sent. This decision is made before
					// any USB, proxy or VPN goroutine starts.
					vsockPort = 0
					c, e = tcpDial()
				} else {
					label = "VCTL"
				}
			}
		} else {
			c, e = tcpDial()
		}
		if e == nil {
			if greet(c, label) {
				return c
			}
			c.Close()
			return nil
		}
		if vsockPort != 0 {
			return nil
		}
		time.Sleep(time.Second)
	}
	return nil
}

// Only the USB path transfers ownership to the guest kernel. After sending
// the greeting, Go performs no further reads or writes on this socket.
// dup shares O_NONBLOCK with the original fd, so clear it only at hand-off.
func kernelStream(usb bridgeStream) (*os.File, error) {
	raw, e := usb.SyscallConn()
	if e != nil {
		return nil, e
	}
	fd := -1
	var dupErr error
	if e = raw.Control(func(original uintptr) {
		fd, dupErr = unix.FcntlInt(original, unix.F_DUPFD_CLOEXEC, 0)
	}); e != nil {
		return nil, e
	}
	if dupErr != nil {
		return nil, dupErr
	}
	if e = unix.SetNonblock(fd, false); e != nil {
		unix.Close(fd)
		return nil, e
	}
	return os.NewFile(uintptr(fd), "usb-vhci"), nil
}
func valid(s string, lo, hi int) bool {
	b, e := hex.DecodeString(s)
	return e == nil && len(b) >= lo && len(b) <= hi
}
func attach() bool {
	list, _ := filepath.Glob("/sys/devices/platform/vhci_hcd*/attach")
	if len(list) == 0 {
		return false
	}
	usb := dial("USB")
	if usb == nil {
		return false
	}
	defer usb.Close()
	file, e := kernelStream(usb)
	if e != nil {
		return false
	}
	defer file.Close()
	fd := file.Fd() // blocking fd for the kernel worker threads
	text := fmt.Sprintf("0 %d 65538 3", fd)
	return os.WriteFile(list[0], []byte(text), 0600) == nil
}
func proxy(ctx context.Context) {
	link := dial("DATA")
	if link == nil {
		return
	}
	defer link.Close()
	defer context.AfterFunc(ctx, func() { link.Close() })()
	link.SetDeadline(time.Now().Add(30 * time.Second))
	name, e := bufio.NewReader(io.LimitReader(link, 256)).ReadString('\n')
	if e != nil {
		return
	}
	name = strings.TrimSpace(name)
	if len(name) == 0 || strings.ContainsAny(name, "/:@ ") {
		return
	}
	remote, e := (&net.Dialer{Timeout: 15 * time.Second}).DialContext(ctx, "tcp4", net.JoinHostPort(name, "443"))
	if e != nil {
		fmt.Fprintln(link, "ERROR")
		return
	}
	defer remote.Close()
	defer context.AfterFunc(ctx, func() { remote.Close() })()
	link.SetDeadline(time.Time{})
	fmt.Fprintln(link, "OK")
	go func() { io.Copy(remote, link); remote.(*net.TCPConn).CloseWrite() }()
	io.Copy(link, remote)
}

// SCAN_RESULTS encodes arbitrary SSID bytes using wpa_supplicant printf_encode.
// Keep the original bytes (including spaces) so WPA2 derivation uses the exact salt.
func ssidHex(s string) string {
	var b []byte
	for len(s) > 0 && len(b) < 32 {
		ch := s[0]
		s = s[1:]
		if ch == '\\' {
			if len(s) == 0 {
				return ""
			}
			ch = s[0]
			s = s[1:]
			switch ch {
			case 'x':
				if len(s) < 2 {
					return ""
				}
				v, e := strconv.ParseUint(s[:2], 16, 8)
				if e != nil {
					return ""
				}
				ch = byte(v)
				s = s[2:]
			case 'e':
				ch = 27
			case 't':
				ch = '\t'
			case 'n':
				ch = '\n'
			case 'r':
				ch = '\r'
			case '\\', '"':
			default:
				return ""
			}
		}
		b = append(b, ch)
	}
	if len(s) != 0 || strings.Trim(string(b), "\x00") == "" {
		return ""
	}
	return hex.EncodeToString(b)
}

func security(flags string) string {
	mode := "OPEN"
	for _, flag := range strings.Split(strings.Trim(flags, "[]"), "][") {
		if strings.HasPrefix(flag, "WPA2-") {
			cap := strings.TrimPrefix(flag, "WPA2-")
			// Only ordinary PSK + CCMP is supported, including transition mode.
			fields := strings.FieldsFunc(cap, func(r rune) bool { return r == '+' || r == '-' })
			var psk, ccmp, sae bool
			for i, k := range fields {
				switch k {
				case "PSK":
					psk = psk || i+1 == len(fields) || fields[i+1] != "SHA256"
				case "CCMP":
					ccmp = ccmp || i+1 == len(fields) || fields[i+1] != "256"
				case "SAE":
					sae = true
				}
			}
			if psk && ccmp {
				return "WPA2"
			}
			if sae {
				return "WPA3"
			}
			mode = "OTHER"
		} else if strings.HasPrefix(flag, "WPA") || strings.HasPrefix(flag, "OWE") || flag == "WEP" || strings.HasPrefix(flag, "OSEN") || strings.HasPrefix(flag, "RSN") {
			mode = "OTHER"
		}
	}
	return mode
}

// Reduce duplicate SSIDs to the strongest observation of each security class.
// Neither BSSIDs nor client details are sent out of the guest.
func accessPoints(data string) []string {
	type ap struct {
		ssid, mode  string
		signal, mhz int
	}
	best := map[string]ap{}
	var result []ap
	for _, line := range strings.Split(data, "\n") {
		f := strings.SplitN(line, "\t", 5)
		if len(f) != 5 || !strings.Contains(f[3], "[ESS]") {
			continue
		}
		ssid := ssidHex(f[4])
		mhz, e1 := strconv.Atoi(f[1])
		signal, e2 := strconv.Atoi(f[2])
		if ssid == "" || e1 != nil || e2 != nil || mhz < 2400 || mhz > 2500 {
			continue
		}
		mode := security(f[3])
		key := ssid + ":" + mode
		if old, ok := best[key]; !ok || old.signal < signal {
			best[key] = ap{ssid, mode, signal, mhz}
		}
	}
	for _, a := range best {
		result = append(result, a)
	}
	sort.Slice(result, func(i, j int) bool {
		if result[i].signal != result[j].signal {
			return result[i].signal > result[j].signal
		}
		if result[i].ssid != result[j].ssid {
			return result[i].ssid < result[j].ssid
		}
		return result[i].mode < result[j].mode
	})
	var lines []string
	for _, a := range result {
		lines = append(lines, fmt.Sprintf("AP %s %d %d %s", a.ssid, a.signal, a.mhz, a.mode))
	}
	return lines
}

// Each user-requested scan uses a separate unconfigured client and a local
// datagram channel. Tear it down before opening the configurable station.
func scan() ([]string, bool) {
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	dir, e := os.MkdirTemp("/run", "scan-")
	if e != nil {
		return nil, false
	}
	defer os.RemoveAll(dir)
	job := exec.CommandContext(ctx, "/sbin/wpa_supplicant", "-q", "-Dnl80211", "-i", "wlan0", "-C", dir)
	if job.Start() != nil {
		return nil, false
	}
	exited := make(chan struct{})
	go func() { job.Wait(); close(exited) }()
	defer func() {
		job.Process.Signal(syscall.SIGTERM)
		select {
		case <-exited:
		case <-time.After(2 * time.Second):
			cancel()
			<-exited
		}
	}()
	var sock *net.UnixConn
	for {
		sock, e = net.DialUnix("unixgram", &net.UnixAddr{Name: dir + "/client", Net: "unixgram"}, &net.UnixAddr{Name: dir + "/wlan0", Net: "unixgram"})
		if e == nil {
			break
		}
		os.Remove(dir + "/client")
		select {
		case <-exited:
			return nil, false
		case <-ctx.Done():
			return nil, false
		case <-time.After(100 * time.Millisecond):
		}
	}
	defer sock.Close()
	deadline, _ := ctx.Deadline()
	sock.SetDeadline(deadline)
	buf := make([]byte, 65536)
	ready := false
	receive := func() (string, bool) {
		n, e := sock.Read(buf)
		if e != nil {
			return "", false
		}
		msg := string(buf[:n])
		if strings.HasPrefix(msg, "<") && strings.Contains(msg, ">CTRL-EVENT-SCAN-FAILED") {
			return "", false
		}
		if strings.HasPrefix(msg, "<") && strings.Contains(msg, ">CTRL-EVENT-SCAN-RESULTS") {
			ready = true
		}
		return msg, true
	}
	request := func(command string) (string, bool) {
		if _, e := sock.Write([]byte(command)); e != nil {
			return "", false
		}
		for {
			msg, ok := receive()
			if !ok || !strings.HasPrefix(msg, "<") {
				return msg, ok
			}
		}
	}
	if m, ok := request("ATTACH"); !ok || !strings.HasPrefix(m, "OK") {
		return nil, false
	}
	if m, ok := request("SCAN"); !ok || (!strings.HasPrefix(m, "OK") && !strings.HasPrefix(m, "FAIL-BUSY")) {
		return nil, false
	}
	for !ready {
		if _, ok := receive(); !ok {
			return nil, false
		}
	}
	res, ok := request("SCAN_RESULTS")
	if !ok || !strings.HasPrefix(res, "bssid /") {
		return nil, false
	}
	return accessPoints(res), true
}

// Advertise HT MCS 0..7 in compatibility mode. The supplicant applies
// this to the station profile, retaining normal WPA2, WMM and rate control.
// No radio register, regulatory channel, or power changes.
func htOptions(cmd string) string {
	for _, field := range strings.Fields(cmd) {
		if field == "ikht=1" {
			return " ht_mcs=\"0xff 00 00 00 00 00 00 00 00 00 \"\n"
		}
	}
	return ""
}

func main() {
	cmd, _ := os.ReadFile("/proc/cmdline")
	var port uint32
	var tryVM bool
	for _, s := range strings.Fields(string(cmd)) {
		if s == "ikvsock=1" {
			tryVM = true
		}
		if strings.HasPrefix(s, "ikport=") {
			p, e := strconv.Atoi(s[7:])
			if e == nil && p > 1023 && p <= 65535 {
				host = "10.245.77.1:" + strconv.Itoa(p)
				port = uint32(p)
			}
		}
		if strings.HasPrefix(s, "ikkey=") {
			token = s[6:]
		}
	}
	if !valid(token, 16, 16) || host == "" {
		fmt.Println("IK: PARAM")
		return
	}
	if tryVM {
		vsockPort = port
	}
	fmt.Println("IK: DIAL")
	c := dial("CTL")
	if c == nil {
		fmt.Println("IK: LINK")
		return
	}
	defer c.Close()
	if !attach() {
		fmt.Fprintln(c, "ATTACH")
		return
	}
	fmt.Fprintln(c, "DRIVER")
	for i := 0; ; i++ {
		if _, e := os.Stat("/sys/class/net/wlan0"); e == nil {
			break
		}
		if i >= 150 {
			fmt.Fprintln(c, "NOWLAN")
			return
		}
		time.Sleep(200 * time.Millisecond)
	}
	fmt.Fprintln(c, "WLAN")
	in := bufio.NewScanner(c)
	for {
		if !in.Scan() {
			return
		}
		if in.Text() != "SCAN" {
			break
		}
		lines, ok := scan()
		if !ok {
			fmt.Fprintln(c, "SCANFAIL")
			continue
		}
		for _, line := range lines {
			fmt.Fprintln(c, line)
		}
		fmt.Fprintln(c, "SCANNED")
	}
	parts := strings.Fields(in.Text())
	if len(parts) != 2 || !valid(parts[0], 1, 32) || !valid(parts[1], 32, 32) {
		return
	}
	config := "update_config=0\nctrl_interface=/run/wpa\nnetwork={\n disabled=1\n ssid=" + parts[0] + "\n psk=" + parts[1] + "\n key_mgmt=WPA-PSK\n proto=RSN\n pairwise=CCMP\n scan_ssid=1\n" + htOptions(string(cmd)) + "}\n"
	if os.WriteFile("/tmp/wpa.conf", []byte(config), 0600) != nil {
		fmt.Fprintln(c, "CONFIG")
		return
	}
	if err := station(c, in); err != "" {
		fmt.Fprintln(c, err)
	}
}

// Only the guest manages radio association. Android receives state changes,
// never supplicant events, IP addresses or credentials.
type supplicant struct {
	sock         *net.UnixConn
	lost, badKey bool
}

func (w *supplicant) event(raw string) {
	_, kind, ok := strings.Cut(raw, ">")
	if !ok || !strings.HasPrefix(raw, "<") {
		return
	}
	if strings.HasPrefix(kind, "CTRL-EVENT-DISCONNECTED ") {
		w.lost = true
	}
	if strings.HasPrefix(kind, "CTRL-EVENT-SSID-TEMP-DISABLED id=0 ") &&
		strings.HasSuffix(strings.TrimSpace(kind), " reason=WRONG_KEY") {
		w.badKey = true
	}
}
func (w *supplicant) command(cmd string) (string, error) {
	w.sock.SetDeadline(time.Now().Add(3 * time.Second))
	if _, e := w.sock.Write([]byte(cmd)); e != nil {
		return "", e
	}
	var data [8192]byte
	for {
		n, e := w.sock.Read(data[:])
		if e != nil {
			return "", e
		}
		msg := string(data[:n])
		if strings.HasPrefix(msg, "<") {
			w.event(msg)
			continue
		}
		return strings.TrimSpace(msg), nil
	}
}
func (w *supplicant) enabled() bool {
	for _, cmd := range []string{"ATTACH", "ENABLE_NETWORK 0"} {
		if res, e := w.command(cmd); e != nil || res != "OK" {
			return false
		}
	}
	return true
}
func field(status, key string) string {
	for _, line := range strings.Split(status, "\n") {
		if s, ok := strings.CutPrefix(line, key+"="); ok {
			return s
		}
	}
	return ""
}

func retryDelay(n int) time.Duration {
	return []time.Duration{5, 15, 30, 60}[min(n, 3)] * time.Second
}

func usable(ip net.IP) bool {
	return ip.To4() != nil && ip.IsGlobalUnicast() && !strings.HasPrefix(ip.String(), "10.245.77.")
}

// Check the actual interface and kernel route against the lease the current
// DHCP process installed. A leftover marker or an AP alone cannot imply READY.
func validLease() bool {
	bound, _ := os.ReadFile("/tmp/bound")
	pair := strings.Fields(string(bound))
	if len(pair) != 2 {
		return false
	}
	ip, gw := net.ParseIP(pair[0]).To4(), net.ParseIP(pair[1]).To4()
	if !usable(ip) || !usable(gw) {
		return false
	}
	dns, _ := os.ReadFile("/etc/resolv.conf")
	ns := strings.Fields(string(dns))
	if len(ns) < 2 || ns[0] != "nameserver" || !usable(net.ParseIP(ns[1])) {
		return false
	}
	iface, e := net.InterfaceByName("wlan0")
	if e != nil {
		return false
	}
	addrs, e := iface.Addrs()
	if e != nil {
		return false
	}
	match := false
	for _, a := range addrs {
		if addr, ok := a.(*net.IPNet); ok && addr.IP.Equal(ip) {
			match = true
			break
		}
	}
	if !match {
		return false
	}
	routes, _ := os.ReadFile("/proc/net/route")
	gateway := fmt.Sprintf("%02X%02X%02X%02X", gw[3], gw[2], gw[1], gw[0])
	for _, row := range strings.Split(string(routes), "\n") {
		f := strings.Fields(row)
		if len(f) > 7 && f[0] == "wlan0" && f[1] == "00000000" && f[2] == gateway && f[7] == "00000000" {
			return true
		}
	}
	return false
}

// Keep DHCP in the foreground and track the exact process. On every new
// association remove the previous lease and acquire another, even when the
// access point uses the same SSID or address as before.
type dhcp struct {
	cmd     *exec.Cmd
	done    chan struct{}
	started time.Time
}

func (d *dhcp) stop() {
	if d.cmd != nil {
		// Kill the lease hook in the same group to prevent stale delayed writes.
		syscall.Kill(-d.cmd.Process.Pid, syscall.SIGKILL)
		<-d.done
		d.cmd = nil
	}
	clear := exec.Command("/sbin/set-lease", "deconfig")
	clear.Env = append(os.Environ(), "interface=wlan0")
	clear.Run()
}
func (d *dhcp) start() bool {
	os.Remove("/tmp/bound")
	cmd := exec.Command("/bin/udhcpc", "-i", "wlan0", "-s", "/sbin/set-lease", "-f", "-n", "-t", "6", "-T", "3")
	cmd.SysProcAttr = &syscall.SysProcAttr{Setpgid: true}
	if cmd.Start() != nil {
		return false
	}
	d.cmd = cmd
	d.started = time.Now()
	done := make(chan struct{})
	d.done = done
	go func() { cmd.Wait(); close(done) }()
	return true
}
func (d *dhcp) exited() bool {
	select {
	case <-d.done:
		return true
	default:
		return false
	}
}

// One epoch owns all data sockets accepted during a validated lease.
// Closing it leaves the USB and control channels ready for reassociation.
type connectionEpoch struct {
	ctx    context.Context
	cancel context.CancelFunc
}

func (e *connectionEpoch) start() {
	e.ctx, e.cancel = context.WithCancel(context.Background())
}
func (e *connectionEpoch) stop() {
	if e.cancel != nil {
		e.cancel()
	}
	e.ctx, e.cancel = nil, nil
}

// On-demand diagnostic. Fixed-size loopback only. No destination or user data.
func bridgeTest(ctx context.Context, signal string) {
	s := dial("DATA")
	if s == nil {
		return
	}
	defer s.Close()
	defer context.AfterFunc(ctx, func() { s.Close() })()
	s.SetDeadline(time.Now().Add(12 * time.Second))
	rssi, _ := strconv.Atoi(field(signal, "RSSI"))
	freq, _ := strconv.Atoi(field(signal, "FREQUENCY"))
	if _, err := fmt.Fprintf(s, "LOCAL %d %d\n", rssi, freq); err != nil {
		return
	}
	block := make([]byte, 16384)
	for i := 0; i < 16; i++ {
		if _, err := io.ReadFull(s, block); err != nil {
			return
		}
		if _, err := s.Write(block); err != nil {
			return
		}
	}
	// The client starts the timer before sending this marker. Measure a
	// single continuous receive stream after the 7.2 echo measurement.
	var start [1]byte
	if _, err := io.ReadFull(s, start[:]); err != nil || start[0] != 0x53 {
		return
	}
	for i := 0; i < 64; i++ {
		block[0] = byte(i)
		if _, err := s.Write(block); err != nil {
			return
		}
	}
}

// S is an on-demand, read-only snapshot. All counters are signed decimal
// integers. -1 means unavailable, zero is a valid counter. Rates are in
// 100 kbit/s units, channel width is in MHz and CPU times are USER_HZ ticks.
// No hardware address, SSID or other station identifiers leave the guest.
// Optional HT indicates an 802.11n MCS. X begins the v7.5 guest counters.
// A reports the requested Ralink RX configuration and register readback.
type stationStats struct {
	survey                        channelSurvey
	ext                           *guestCounters
	ht                            bool
	rxRequested, rxActive         string
	rxRate, txRate, width         int64
	retries, failed, drop         int64
	rxBytes, txBytes, busy, total int64
}

// Linux bool module parameters are Y or N. Never forward arbitrary sysfs text.
func rxSwitch(raw string) int {
	switch strings.TrimSpace(raw) {
	case "Y":
		return 1
	case "N":
		return 0
	default:
		return -1
	}
}

func (s stationStats) wire() string {
	mode := ""
	if s.ht {
		mode = " HT"
	}
	extra := s.ext.wire()
	if s.ext != nil && s.survey.valid() {
		extra += fmt.Sprintf(" Y %d %d %d", s.survey.frequency, s.survey.active, s.survey.busy)
	}
	if requested, active := rxSwitch(s.rxRequested), rxSwitch(s.rxActive); s.ext != nil && (requested >= 0 || active >= 0) {
		extra += fmt.Sprintf(" A %d %d", requested, active)
	}
	return fmt.Sprintf("STATS %d %d %d %d %d %d %d %d %d %d%s%s\n",
		s.rxRate, s.txRate, s.width, s.retries, s.failed, s.drop,
		s.rxBytes, s.txBytes, s.busy, s.total, mode, extra)
}

// Guest-wide counters include the virtual Ethernet transport and local
// traffic. They do not by themselves identify a fault or its physical cause.
type guestCounters struct {
	wlanDrop, wlanError, ethDrop, ethError        int64
	softDrop, timeSqueeze                         int64
	tcpIn, tcpOut, tcpRetrans, tcpOFO, tcpOFODrop int64
	irq, softIRQ, cores                           int64
	loads                                         [][2]int64
}

func (v *guestCounters) wire() string {
	if v == nil {
		return ""
	}
	var out strings.Builder
	fmt.Fprintf(&out, " X %d %d %d %d %d %d %d %d %d %d %d %d %d %d",
		v.wlanDrop, v.wlanError, v.ethDrop, v.ethError, v.softDrop, v.timeSqueeze,
		v.tcpIn, v.tcpOut, v.tcpRetrans, v.tcpOFO, v.tcpOFODrop,
		v.irq, v.softIRQ, v.cores)
	for _, pair := range v.loads {
		fmt.Fprintf(&out, " %d %d", pair[0], pair[1])
	}
	return out.String()
}

func count(text string) int64 {
	n, err := strconv.ParseUint(strings.TrimSpace(text), 10, 63)
	if err != nil {
		return -1
	}
	return int64(n)
}

// /proc/net/snmp and /proc/net/netstat use matching header and value rows.
// Resolve names, not fixed column numbers, as kernel versions add fields.
func protocolCounts(text, protocol string) map[string]int64 {
	rows := strings.Split(text, "\n")
	prefix := protocol + ":"
	for i, row := range rows {
		if !strings.HasPrefix(row, prefix) || i+1 >= len(rows) {
			continue
		}
		headers := strings.Fields(row)
		values := strings.Fields(rows[i+1])
		if len(headers) < 2 || len(headers) != len(values) || values[0] != prefix {
			return nil
		}
		out := make(map[string]int64, len(headers)-1)
		for i, name := range headers[1:] {
			out[name] = count(values[i+1])
		}
		return out
	}
	return nil
}

func (v *guestCounters) tcp(snmp, netstat string) {
	get := func(m map[string]int64, name string) int64 {
		if n, ok := m[name]; ok {
			return n
		}
		return -1
	}
	basic := protocolCounts(snmp, "Tcp")
	ext := protocolCounts(netstat, "TcpExt")
	v.tcpIn = get(basic, "InSegs")
	v.tcpOut = get(basic, "OutSegs")
	v.tcpRetrans = get(basic, "RetransSegs")
	v.tcpOFO = get(ext, "TCPOFOQueue")
	v.tcpOFODrop = get(ext, "TCPOFODrop")
}

// The first three softnet_stat fields are per-CPU hexadecimal counts of
// processed packets, backlog drops, and exhausted processing budgets.
func softnetCounts(text string) (int64, int64) {
	var drop, squeeze int64
	seen := false
	for _, row := range strings.Split(text, "\n") {
		fields := strings.Fields(row)
		if len(fields) == 0 {
			continue
		}
		if len(fields) < 3 {
			return -1, -1
		}
		x, e := strconv.ParseUint(fields[1], 16, 32)
		y, f := strconv.ParseUint(fields[2], 16, 32)
		if e != nil || f != nil {
			return -1, -1
		}
		drop += int64(x)
		squeeze += int64(y)
		seen = true
	}
	if !seen {
		return -1, -1
	}
	return drop, squeeze
}

// cpuN rows represent online guest CPUs. Keep the actual count but cap the
// wire payload at eight pairs of busy/total ticks. Android computes deltas.
func (v *guestCounters) cpu(text string) {
	v.irq, v.softIRQ, v.cores = -1, -1, 0
	v.loads = nil
	for _, row := range strings.Split(text, "\n") {
		if !strings.HasPrefix(row, "cpu") {
			continue
		}
		fields := strings.Fields(row)
		if fields[0] == "cpu" {
			if len(fields) >= 9 {
				v.irq, v.softIRQ = count(fields[6]), count(fields[7])
			}
			continue
		}
		if _, e := strconv.ParseUint(fields[0][3:], 10, 32); e != nil {
			continue
		}
		v.cores++
		if len(v.loads) < 8 {
			busy, total := cpuTicks(fields)
			v.loads = append(v.loads, [2]int64{busy, total})
		}
	}
	if v.cores == 0 {
		v.cores = -1
	}
}

func guestSample(stat string) *guestCounters {
	ethernet := "eth0"
	if _, err := os.Stat("/sys/class/net/vec0"); err == nil {
		ethernet = "vec0"
	}
	v := &guestCounters{
		wlanDrop: netCounter("wlan0", "rx_dropped"), wlanError: netCounter("wlan0", "rx_errors"),
		ethDrop: netCounter(ethernet, "rx_dropped"), ethError: netCounter(ethernet, "rx_errors"),
	}
	read := func(path string) string { b, _ := os.ReadFile(path); return string(b) }
	v.softDrop, v.timeSqueeze = softnetCounts(read("/proc/net/softnet_stat"))
	v.tcp(read("/proc/net/snmp"), read("/proc/net/netstat"))
	v.cpu(stat)
	return v
}

func cpuCounters(text string) (int64, int64) {
	first, _, _ := strings.Cut(text, "\n")
	fields := strings.Fields(first)
	if len(fields) == 0 || fields[0] != "cpu" {
		return -1, -1
	}
	return cpuTicks(fields)
}
func cpuTicks(fields []string) (int64, int64) {
	if len(fields) < 9 {
		return -1, -1
	}
	var total, idle int64
	// The last two guest fields are already counted under user/nice.
	for i, k := range fields[1:9] {
		v, e := strconv.ParseUint(k, 10, 60)
		if e != nil {
			return -1, -1
		}
		total += int64(v)
		if i == 3 || i == 4 {
			idle += int64(v)
		}
	}
	return total - idle, total
}

func netCounter(iface, file string) int64 {
	text, _ := os.ReadFile("/sys/class/net/" + iface + "/statistics/" + file)
	return count(string(text))
}

// Linux generic netlink attributes include four bytes of header, are aligned
// to four bytes and use native endianness. Ignore unrequested fields.
func wifiAttr(data []byte, want uint16) []byte {
	for len(data) >= 4 {
		n := int(binary.NativeEndian.Uint16(data))
		if n < 4 || n > len(data) {
			return nil
		}
		if binary.NativeEndian.Uint16(data[2:])&0x3fff == want {
			return data[4:n]
		}
		pad := (n + 3) &^ 3
		if pad > len(data) {
			return nil
		}
		data = data[pad:]
	}
	return nil
}

func wifiNumber(data []byte, typ uint16, size int) int64 {
	b := wifiAttr(data, typ)
	if len(b) != size {
		return -1
	}
	switch size {
	case 2:
		return int64(binary.NativeEndian.Uint16(b))
	case 4:
		return int64(binary.NativeEndian.Uint32(b))
	case 8:
		v := int64(binary.NativeEndian.Uint64(b))
		if v >= 0 {
			return v
		}
	}
	return -1
}
func bitRate(data []byte) int64 {
	rate := wifiNumber(data, unix.NL80211_RATE_INFO_BITRATE32, 4)
	if rate < 0 {
		rate = wifiNumber(data, unix.NL80211_RATE_INFO_BITRATE, 2)
	}
	if rate <= 0 {
		return -1
	}
	return rate
}
func channelMHz(attrs []byte) int64 {
	switch wifiNumber(attrs, unix.NL80211_ATTR_CHANNEL_WIDTH, 4) {
	case unix.NL80211_CHAN_WIDTH_20_NOHT, unix.NL80211_CHAN_WIDTH_20:
		return 20
	case unix.NL80211_CHAN_WIDTH_40:
		return 40
	case unix.NL80211_CHAN_WIDTH_80:
		return 80
	case unix.NL80211_CHAN_WIDTH_160:
		return 160
	case unix.NL80211_CHAN_WIDTH_320:
		return 320
	case -1:
		switch wifiNumber(attrs, unix.NL80211_ATTR_WIPHY_CHANNEL_TYPE, 4) {
		case unix.NL80211_CHAN_NO_HT, unix.NL80211_CHAN_HT20:
			return 20
		case unix.NL80211_CHAN_HT40PLUS, unix.NL80211_CHAN_HT40MINUS:
			return 40
		}
	}
	return -1
}
func (s *stationStats) parse(info []byte) {
	rx := wifiAttr(info, unix.NL80211_STA_INFO_RX_BITRATE)
	tx := wifiAttr(info, unix.NL80211_STA_INFO_TX_BITRATE)
	s.rxRate, s.txRate = bitRate(rx), bitRate(tx)
	ht := func(rate []byte) bool {
		mcs := wifiAttr(rate, unix.NL80211_RATE_INFO_MCS)
		return len(mcs) == 1 && mcs[0] <= 31
	}
	s.ht = (s.rxRate > 0 && ht(rx)) || (s.txRate > 0 && ht(tx))
	s.retries = wifiNumber(info, unix.NL80211_STA_INFO_TX_RETRIES, 4)
	s.failed = wifiNumber(info, unix.NL80211_STA_INFO_TX_FAILED, 4)
	s.drop = wifiNumber(info, unix.NL80211_STA_INFO_RX_DROP_MISC, 8)
}

// rt2800_get_survey marks every channel IN_USE when the radio is on-channel.
// Always require the actual primary frequency from GET_INTERFACE too.
// NL80211 TIME and TIME_BUSY are cumulative milliseconds (including the
// station's own airtime). Compare only nearby samples from the same channel.
type channelSurvey struct {
	frequency, active, busy int64
}

func (s channelSurvey) valid() bool {
	channel := s.frequency == 2484 || (s.frequency >= 2412 && s.frequency <= 2472 && (s.frequency-2412)%5 == 0)
	return channel && s.active > 0 && s.busy >= 0 && s.busy <= s.active
}

type surveyDump struct {
	family uint16
	seq    uint32
	index  int64
	freq   int64
	sample channelSurvey
}

// Validate the full multipart dump. Stop on truncation, kernel error,
// interrupted/incomplete dumps or a duplicate entry for the current channel.
func (d *surveyDump) consume(packet []byte) (done, ok bool) {
	endian := binary.NativeEndian
	for len(packet) > 0 {
		if len(packet) < unix.NLMSG_HDRLEN {
			return false, false
		}
		size := int(endian.Uint32(packet))
		step := (size + 3) &^ 3
		if size < unix.NLMSG_HDRLEN || step > len(packet) ||
			endian.Uint32(packet[8:]) != d.seq || endian.Uint16(packet[6:])&unix.NLM_F_DUMP_INTR != 0 {
			return false, false
		}
		kind := endian.Uint16(packet[4:])
		data := packet[unix.NLMSG_HDRLEN:size]
		packet = packet[step:]
		if kind == unix.NLMSG_DONE {
			return true, len(packet) == 0 && (len(data) == 0 || len(data) >= 4 && endian.Uint32(data) == 0)
		}
		if kind != d.family || len(data) < unix.GENL_HDRLEN || data[0] != unix.NL80211_CMD_NEW_SURVEY_RESULTS {
			return false, false
		}
		attrs := data[unix.GENL_HDRLEN:]
		if wifiNumber(attrs, unix.NL80211_ATTR_IFINDEX, 4) != d.index {
			return false, false
		}
		info := wifiAttr(attrs, unix.NL80211_ATTR_SURVEY_INFO)
		if wifiNumber(info, unix.NL80211_SURVEY_INFO_FREQUENCY, 4) != d.freq {
			continue
		}
		if d.sample.frequency != 0 || wifiAttr(info, unix.NL80211_SURVEY_INFO_IN_USE) == nil ||
			wifiNumber(info, unix.NL80211_SURVEY_INFO_FREQUENCY_OFFSET, 4) > 0 {
			return false, false
		}
		d.sample = channelSurvey{d.freq, wifiNumber(info, unix.NL80211_SURVEY_INFO_TIME, 8),
			wifiNumber(info, unix.NL80211_SURVEY_INFO_TIME_BUSY, 8)}
		if !d.sample.valid() {
			return false, false
		}
	}
	return false, true
}

// Isolate this optional dump from the GET_STATION multipart socket. This
// talks to the local kernel only and never initiates a wireless scan.
func currentSurvey(family uint16, index int, freq int64) channelSurvey {
	if freq < 2412 || freq > 2484 {
		return channelSurvey{}
	}
	fd, e := unix.Socket(unix.AF_NETLINK, unix.SOCK_RAW|unix.SOCK_CLOEXEC, unix.NETLINK_GENERIC)
	if e != nil {
		return channelSurvey{}
	}
	defer unix.Close(fd)
	limit := unix.NsecToTimeval(int64(350 * time.Millisecond))
	if unix.SetsockoptTimeval(fd, unix.SOL_SOCKET, unix.SO_RCVTIMEO, &limit) != nil ||
		unix.SetsockoptTimeval(fd, unix.SOL_SOCKET, unix.SO_SNDTIMEO, &limit) != nil {
		return channelSurvey{}
	}
	d := surveyDump{family: family, seq: 4, index: int64(index), freq: freq}
	idx := binary.NativeEndian.AppendUint32(nil, uint32(index))
	if !wifiSend(fd, d.seq, family, unix.NL80211_CMD_GET_SURVEY, unix.NL80211_ATTR_IFINDEX, idx) {
		return channelSurvey{}
	}
	buf := make([]byte, 32768)
	deadline := time.Now().Add(450 * time.Millisecond)
	for i := 0; i < 16 && time.Now().Before(deadline); i++ {
		n, from, e := unix.Recvfrom(fd, buf, unix.MSG_TRUNC)
		peer, ok := from.(*unix.SockaddrNetlink)
		if e != nil || !ok || peer.Pid != 0 || n <= 0 || n > len(buf) {
			break
		}
		done, ok := d.consume(buf[:n])
		if !ok {
			break
		}
		if done && d.sample.valid() {
			return d.sample
		}
		if done {
			break
		}
	}
	return channelSurvey{}
}

// A fresh socket per sample has no multicast subscriptions. The last request
// is GET_STATION scoped to the one associated client interface. Only read its
// current peer's STA_INFO, and close the socket without enumerating other peers.
func wifiSend(fd int, seq uint32, family uint16, cmd byte, typ uint16, arg []byte) bool {
	const header = unix.NLMSG_HDRLEN + unix.GENL_HDRLEN
	n := 4 + len(arg)
	msg := make([]byte, header+((n+3)&^3))
	order := binary.NativeEndian
	flags := uint16(unix.NLM_F_REQUEST)
	if cmd == unix.NL80211_CMD_GET_STATION || cmd == unix.NL80211_CMD_GET_SURVEY {
		flags |= unix.NLM_F_DUMP
	}
	order.PutUint32(msg, uint32(len(msg)))
	order.PutUint16(msg[4:], family)
	order.PutUint16(msg[6:], flags)
	order.PutUint32(msg[8:], seq)
	msg[unix.NLMSG_HDRLEN] = cmd
	msg[unix.NLMSG_HDRLEN+1] = 1
	order.PutUint16(msg[header:], uint16(n))
	order.PutUint16(msg[header+2:], typ)
	copy(msg[header+4:], arg)
	kernel := &unix.SockaddrNetlink{Family: unix.AF_NETLINK}
	return unix.Sendto(fd, msg, 0, kernel) == nil
}
func wifiQuery(fd int, seq uint32, family uint16, cmd byte, typ uint16, arg []byte) []byte {
	const header = unix.NLMSG_HDRLEN + unix.GENL_HDRLEN
	order := binary.NativeEndian
	if !wifiSend(fd, seq, family, cmd, typ, arg) {
		return nil
	}
	buf := make([]byte, 32768)
	n, from, e := unix.Recvfrom(fd, buf, 0)
	peer, ok := from.(*unix.SockaddrNetlink)
	if e != nil || !ok || peer.Pid != 0 || n < header {
		return nil
	}
	size := int(order.Uint32(buf))
	if size < header || size > n || order.Uint16(buf[4:]) != family || order.Uint32(buf[8:]) != seq {
		return nil
	}
	return buf[header:size]
}
func (s *stationStats) wireless() {
	iface, e := net.InterfaceByName("wlan0")
	if e != nil {
		return
	}
	fd, e := unix.Socket(unix.AF_NETLINK, unix.SOCK_RAW|unix.SOCK_CLOEXEC, unix.NETLINK_GENERIC)
	if e != nil {
		return
	}
	defer unix.Close(fd)
	limit := unix.NsecToTimeval(int64(350 * time.Millisecond))
	if unix.SetsockoptTimeval(fd, unix.SOL_SOCKET, unix.SO_RCVTIMEO, &limit) != nil ||
		unix.SetsockoptTimeval(fd, unix.SOL_SOCKET, unix.SO_SNDTIMEO, &limit) != nil {
		return
	}
	ctrl := wifiQuery(fd, 1, unix.GENL_ID_CTRL, unix.CTRL_CMD_GETFAMILY, unix.CTRL_ATTR_FAMILY_NAME, []byte("nl80211\x00"))
	family := wifiNumber(ctrl, unix.CTRL_ATTR_FAMILY_ID, 2)
	if family < unix.GENL_ID_CTRL {
		return
	}
	idx := binary.NativeEndian.AppendUint32(nil, uint32(iface.Index))
	get := func(seq uint32, cmd byte) []byte {
		attrs := wifiQuery(fd, seq, uint16(family), cmd, unix.NL80211_ATTR_IFINDEX, idx)
		if wifiNumber(attrs, unix.NL80211_ATTR_IFINDEX, 4) != int64(iface.Index) {
			return nil
		}
		return attrs
	}
	attrs := get(2, unix.NL80211_CMD_GET_INTERFACE)
	s.width = channelMHz(attrs)
	if wifiNumber(attrs, unix.NL80211_ATTR_WIPHY_FREQ_OFFSET, 4) <= 0 {
		s.survey = currentSurvey(uint16(family), iface.Index, wifiNumber(attrs, unix.NL80211_ATTR_WIPHY_FREQ, 4))
	}
	s.parse(wifiAttr(get(3, unix.NL80211_CMD_GET_STATION), unix.NL80211_ATTR_STA_INFO))
}
func stationSnapshot(ctx context.Context) {
	s := dial("DATA")
	if s == nil {
		return
	}
	defer s.Close()
	defer context.AfterFunc(ctx, func() { s.Close() })()
	s.SetWriteDeadline(time.Now().Add(3 * time.Second))
	st := stationStats{rxRate: -1, txRate: -1, width: -1, retries: -1, failed: -1, drop: -1}
	st.wireless()
	st.rxBytes = netCounter("wlan0", "rx_bytes")
	st.txBytes = netCounter("wlan0", "tx_bytes")
	data, _ := os.ReadFile("/proc/stat")
	stat := string(data)
	st.busy, st.total = cpuCounters(stat)
	st.ext = guestSample(stat)
	const params = "/sys/module/rt2800usb/parameters/"
	requested, _ := os.ReadFile(params + "n14_rxagg")
	active, _ := os.ReadFile(params + "n14_rx_active")
	st.rxRequested, st.rxActive = string(requested), string(active)
	io.WriteString(s, st.wire())
}

func station(c net.Conn, in *bufio.Scanner) string {
	defer os.Remove("/tmp/wpa.conf")
	job := exec.Command("/sbin/online")
	if job.Start() != nil {
		return "SUPPLICANT"
	}
	defer func() { job.Process.Kill() }()
	quit := make(chan error, 1)
	go func() { quit <- job.Wait() }()
	// Supplicant stays in the foreground until the control connection closes.
	start := time.Now()
	var w supplicant
	for {
		sock, e := net.DialUnix("unixgram", &net.UnixAddr{Name: "/run/station", Net: "unixgram"}, &net.UnixAddr{Name: "/run/wpa/wlan0", Net: "unixgram"})
		if e == nil {
			w.sock = sock
			break
		}
		os.Remove("/run/station")
		if time.Since(start) > 12*time.Second {
			return "SUPPLICANT"
		}
		select {
		case err := <-quit:
			if ex, ok := err.(*exec.ExitError); ok && ex.ExitCode() == 2 {
				return "RADIO"
			}
			return "SUPPLICANT"
		case <-time.After(100 * time.Millisecond):
		}
	}
	defer w.sock.Close()
	os.Remove("/tmp/wpa.conf")
	if !w.enabled() {
		return "SUPPLICANT"
	}

	requests := make(chan string)
	end := make(chan struct{})
	defer close(end)
	go func() {
		defer close(requests)
		for in.Scan() {
			select {
			case requests <- in.Text():
			case <-end:
				return
			}
		}
	}()
	var lease dhcp
	defer lease.stop()
	var epoch connectionEpoch
	defer epoch.stop()
	prior := false
	joined := false
	radioTry, leaseTry := 0, 0
	var nextRadio, nextLease time.Time
	tick := time.NewTicker(time.Second)
	defer tick.Stop()
	for {
		select {
		case <-quit:
			return "SUPPLICANT"
		case msg, ok := <-requests:
			if !ok {
				return ""
			}
			if msg != "V" && msg != "P" && msg != "B" && msg != "S" {
				continue
			}
			if epoch.ctx == nil {
				go func() {
					if s := dial("DATA"); s != nil {
						defer s.Close()
						fmt.Fprintln(s, "ERROR")
					}
				}()
			} else if msg == "S" {
				go stationSnapshot(epoch.ctx)
			} else if msg == "B" {
				signal, _ := w.command("SIGNAL_POLL")
				go bridgeTest(epoch.ctx, signal)
			} else if msg == "V" {
				go vpn(epoch.ctx)
			} else {
				go proxy(epoch.ctx)
			}
		case <-tick.C:
			now := time.Now()
			status, err := w.command("STATUS")
			if w.badKey {
				return "BADKEY"
			}
			if err != nil {
				return "SUPPLICANT"
			}
			state := field(status, "wpa_state")
			carrier, _ := os.ReadFile("/sys/class/net/wlan0/carrier")
			associated := state == "COMPLETED" && field(status, "id") == "0" && strings.TrimSpace(string(carrier)) == "1"
			if !prior && now.Sub(start) > 90*time.Second {
				if joined {
					return "NOIP"
				}
				return "ASSOC"
			}
			invalid := !associated || w.lost
			w.lost = false
			if lease.cmd != nil && (invalid || lease.exited() || epoch.ctx == nil && now.Sub(lease.started) > 25*time.Second) {
				lease.stop()
				if invalid {
					nextLease = time.Time{}
					leaseTry = 0
				} else {
					nextLease = now.Add(retryDelay(leaseTry))
					leaseTry++
				}
			}
			good := associated && lease.cmd != nil && validLease()
			if epoch.ctx != nil && !good {
				epoch.stop()
				if _, e := fmt.Fprintln(c, "DOWN"); e != nil {
					return ""
				}
				nextRadio = now.Add(retryDelay(0))
				radioTry = 0
				if lease.cmd != nil {
					lease.stop()
					nextLease = now.Add(retryDelay(0))
					leaseTry = 1
				}
			}
			if !associated {
				if nextRadio.IsZero() {
					nextRadio = now.Add(retryDelay(0))
				}
				if !now.Before(nextRadio) && (state == "DISCONNECTED" || state == "INACTIVE" || state == "SCANNING") {
					// Let wpa_supplicant manage scans and in-progress handshakes.
					// Explicit kicks back off and only target its one configured SSID.
					if _, e := w.command("REASSOCIATE"); e != nil {
						return "SUPPLICANT"
					}
					if w.badKey {
						return "BADKEY"
					}
					radioTry++
					nextRadio = now.Add(retryDelay(radioTry))
				}
				continue
			}
			joined = true
			if lease.cmd == nil && !now.Before(nextLease) {
				if !lease.start() {
					return "NOIP"
				}
				continue
			}
			if good && epoch.ctx == nil {
				epoch.start()
				msg := "READY"
				if prior {
					msg = "RESTORED"
				}
				if _, e := fmt.Fprintln(c, msg); e != nil {
					return ""
				}
				prior = true
				radioTry = 0
				leaseTry = 0
				nextRadio = time.Time{}
				nextLease = time.Time{}
			}
		}
	}
}
