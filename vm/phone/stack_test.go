//go:build linux && !android

package main

import (
	"context"
	"encoding/binary"
	"errors"
	"io"
	"net"
	"os"
	"sync/atomic"
	"syscall"
	"testing"
	"time"
)

// The real stack receives IPv4 frames over a Unix socket pair. All server
// fixtures are test-owned loopback sockets. No IP packet ever leaves the host.
var be = binary.BigEndian

const testHandle uint64 = 0x83543210cafecafe

func pair(t *testing.T) (net.Conn, int) {
	t.Helper()
	fd, err := syscall.Socketpair(syscall.AF_UNIX, syscall.SOCK_STREAM|syscall.SOCK_CLOEXEC, 0)
	if err != nil {
		t.Fatal(err)
	}
	f := os.NewFile(uintptr(fd[0]), "peer")
	peer, err := net.FileConn(f)
	f.Close()
	if err != nil {
		t.Fatal(err)
	}
	peer.SetDeadline(time.Now().Add(5 * time.Second))
	t.Cleanup(func() { peer.Close() })
	return peer, fd[1]
}
func ready(t *testing.T, wire net.Conn) {
	t.Helper()
	b := make([]byte, 3)
	if _, err := io.ReadFull(wire, b); err != nil || string(b) != "OK\n" {
		t.Fatalf("ready: %x %v", b, err)
	}
}
func stop(t *testing.T, peer net.Conn, done chan struct{}) {
	t.Helper()
	peer.Close()
	select {
	case <-done:
	case <-time.After(3 * time.Second):
		t.Fatal("stack did not stop")
	}
}
func checksum(b []byte) uint16 {
	sum := uint32(0)
	for len(b) > 1 {
		sum += uint32(be.Uint16(b))
		b = b[2:]
	}
	if len(b) == 1 {
		sum += uint32(b[0]) << 8
	}
	for sum > 0xffff {
		sum = (sum & 0xffff) + (sum >> 16)
	}
	return ^uint16(sum)
}
func frame(dst string, port uint16, packet []byte, proto byte) []byte {
	b := make([]byte, 20+len(packet))
	b[0] = 0x45
	b[8] = 64
	b[9] = proto
	be.PutUint16(b[2:], uint16(len(b)))
	copy(b[12:], net.ParseIP("192.0.2.2").To4())
	copy(b[16:], net.ParseIP(dst).To4())
	be.PutUint16(b[10:], checksum(b[:20]))
	copy(b[20:], packet)
	be.PutUint16(b[20:], 49155)
	be.PutUint16(b[22:], port)
	if proto == 6 {
		pseudo := append([]byte{}, b[12:20]...)
		pseudo = append(pseudo, 0, 6, byte(len(packet)>>8), byte(len(packet)))
		be.PutUint16(b[36:], checksum(append(pseudo, b[20:]...)))
	} else {
		be.PutUint16(b[24:], uint16(len(packet)))
	}
	return b
}
func tcp(seq, ack uint32, flags byte, payload string) []byte {
	b := make([]byte, 20)
	b[12] = 5 << 4
	b[13] = flags
	be.PutUint16(b[14:], 65535)
	be.PutUint32(b[4:], seq)
	be.PutUint32(b[8:], ack)
	return frame("203.0.113.17", 443, append(b, payload...), 6)
}
func tx(t *testing.T, peer net.Conn, pkt []byte) {
	t.Helper()
	if _, err := (framed{peer}).Write(pkt); err != nil {
		t.Fatal(err)
	}
}
func rx(t *testing.T, peer net.Conn) []byte {
	t.Helper()
	b := make([]byte, 1400)
	n, err := (framed{peer}).Read(b)
	if err != nil || n < 20 || int(be.Uint16(b[2:])) != n {
		t.Fatalf("frame length %d %v", n, err)
	}
	return b[:n]
}

func TestOwnedFDAndRestart(t *testing.T) {
	for i := 0; i < 10; i++ {
		peer, fd := pair(t)
		done := make(chan struct{})
		go func() {
			runFD(fd, testHandle, "192.0.2.1", func(uint64, uintptr) error { return syscall.EPERM })
			close(done)
		}()
		ready(t, peer)
		if i%2 == 0 {
			// A pending TCP handshake must not keep the stack alive.
			tx(t, peer, tcp(100, 0, 2, ""))
			if b := rx(t, peer); b[33]&0x12 != 0x12 {
				t.Fatal("expected SYN ACK")
			}
		} else {
			peer.Write([]byte{0xff, 0xff})
		}
		stop(t, peer, done)
	}
}
func TestRefuseInvalidSetup(t *testing.T) {
	for _, v := range []struct {
		handle uint64
		dns    string
	}{{0, "192.0.2.1"}, {42, "dns.invalid"}, {42, "::1"}, {42, "127.0.0.1"}, {42, virtualDNS}} {
		peer, fd := pair(t)
		runFD(fd, v.handle, v.dns, func(uint64, uintptr) error { return nil })
		if n, err := peer.Read(make([]byte, 3)); n != 0 || err != io.EOF {
			t.Fatal("did not close invalid socket")
		}
	}
}
func TestRejectFailedBind(t *testing.T) {
	var count atomic.Int32
	for _, kind := range []string{"tcp4", "udp4"} {
		r, err := boundDial(testHandle, func(h uint64, fd uintptr) error {
			count.Add(1)
			if h != testHandle {
				t.Fatalf("truncated handle %x", h)
			}
			if _, err := syscall.Getpeername(int(fd)); err != syscall.ENOTCONN {
				t.Fatalf("socket already connected: %v", err)
			}
			return syscall.EACCES
		})(context.Background(), kind, "127.0.0.1:12345")
		if r != nil || !errors.Is(err, syscall.EACCES) {
			t.Fatalf("unexpected fallback %v %v", r, err)
		}
	}
	if count.Load() != 2 {
		t.Fatal("missing binder")
	}
}

func session(t *testing.T, kind, expected, local string) (net.Conn, chan struct{}) {
	t.Helper()
	peer, fd := pair(t)
	f := os.NewFile(uintptr(fd), "stack")
	wire, err := net.FileConn(f)
	f.Close()
	if err != nil {
		t.Fatal(err)
	}
	done := make(chan struct{})
	dial := boundDial(testHandle, func(h uint64, fd uintptr) error {
		if h != testHandle {
			return syscall.EINVAL
		}
		if _, err := syscall.Getpeername(int(fd)); err != syscall.ENOTCONN {
			return syscall.EISCONN
		}
		return nil
	})
	go func() {
		run(wire, "198.51.100.13", func(ctx context.Context, k, peer string) (net.Conn, error) {
			if k != kind || peer != expected {
				t.Errorf("got %s %s", k, peer)
				return nil, syscall.EPERM
			}
			return dial(ctx, k, local)
		})
		wire.Close()
		close(done)
	}()
	ready(t, peer)
	return peer, done
}
func TestUDPVirtualDNS(t *testing.T) {
	server, err := net.ListenPacket("udp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer server.Close()
	server.SetDeadline(time.Now().Add(5 * time.Second))
	peer, done := session(t, "udp4", "198.51.100.13:53", server.LocalAddr().String())
	tx(t, peer, frame(virtualDNS, 53, append(make([]byte, 8), "request"...), 17))
	b := make([]byte, 120)
	n, client, err := server.ReadFrom(b)
	if err != nil || string(b[:n]) != "request" {
		t.Fatalf("DNS request %q %v", b[:n], err)
	}
	if _, err = server.WriteTo([]byte("reply"), client); err != nil {
		t.Fatal(err)
	}
	pkt := rx(t, peer)
	if net.IP(pkt[12:16]).String() != virtualDNS || be.Uint16(pkt[20:]) != 53 || string(pkt[28:]) != "reply" {
		t.Fatalf("DNS %x", pkt)
	}
	stop(t, peer, done)
}
func TestTCPDuplexAndStop(t *testing.T) {
	l, err := net.ListenTCP("tcp4", &net.TCPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		t.Fatal(err)
	}
	defer l.Close()
	l.SetDeadline(time.Now().Add(5 * time.Second))
	peer, done := session(t, "tcp4", "203.0.113.17:443", l.Addr().String())
	tx(t, peer, tcp(100, 0, 2, ""))
	syn := rx(t, peer)
	if syn[33]&0x12 != 0x12 || be.Uint32(syn[28:]) != 101 {
		t.Fatalf("SYN ACK %x", syn)
	}
	ack := be.Uint32(syn[24:]) + 1
	tx(t, peer, tcp(101, ack, 16, ""))
	server, err := l.AcceptTCP()
	if err != nil {
		t.Fatal(err)
	}
	defer server.Close()
	server.SetDeadline(time.Now().Add(5 * time.Second))
	tx(t, peer, tcp(101, ack, 24, "hello"))
	b := make([]byte, 5)
	if _, err = io.ReadFull(server, b); err != nil || string(b) != "hello" {
		t.Fatalf("upstream %q %v", b, err)
	}
	if _, err = server.Write([]byte("world")); err != nil {
		t.Fatal(err)
	}
	for {
		pkt := rx(t, peer)
		n := 20 + int(pkt[32]>>4)*4
		if n == len(pkt) {
			continue
		}
		if string(pkt[n:]) != "world" {
			t.Fatalf("response %x", pkt)
		}
		break
	}
	stop(t, peer, done)
	if n, err := server.Read(b); n != 0 || err != io.EOF {
		t.Fatalf("active flow not closed %d %v", n, err)
	}
}
