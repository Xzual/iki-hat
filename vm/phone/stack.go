// Package main implements a per-session IPv4 tunnel. It never changes the
// process network, and all egress is by literal IPv4 through the supplied
// network handle. The transport wire format matches ../vpn.go.
package main

import (
	"context"
	"encoding/binary"
	"io"
	"net"
	"net/netip"
	"os"
	"sync"
	"syscall"
	"time"

	"github.com/xjasonlyu/tun2socks/v2/core"
	"github.com/xjasonlyu/tun2socks/v2/core/adapter"
	"github.com/xjasonlyu/tun2socks/v2/core/device/iobased"
)

const (
	mtu        = 1400
	maxFlows   = 128
	virtualDNS = "192.0.2.53"
)

type binder func(uint64, uintptr) error
type dialFunc func(context.Context, string, string) (net.Conn, error)

func boundDial(handle uint64, bind binder) dialFunc {
	dialer := net.Dialer{Timeout: 12 * time.Second}
	dialer.Control = func(_, _ string, c syscall.RawConn) error {
		if handle == 0 || bind == nil {
			return syscall.ENETUNREACH
		}
		err := error(syscall.ENETUNREACH)
		if e := c.Control(func(fd uintptr) { err = bind(handle, fd) }); e != nil {
			return e
		}
		return err // binding failure is fatal, never retry on default network
	}
	return dialer.DialContext
}

// net.FileConn duplicates the detached Android FD and creates a pollable
// connection. Release the original immediately, even on setup failures.
func runFD(fd int, handle uint64, dns string, bind binder) {
	if fd < 0 {
		return
	}
	owned := os.NewFile(uintptr(fd), "phone-vpn")
	if owned == nil {
		return
	}
	wire, err := net.FileConn(owned)
	owned.Close()
	if err != nil {
		return
	}
	defer wire.Close()
	if handle == 0 || bind == nil || wire.LocalAddr().Network() != "unix" {
		return
	}
	run(wire, dns, boundDial(handle, bind))
}

type framed struct{ net.Conn }

func (p framed) Read(b []byte) (n int, err error) {
	// If the peer has stopped, release a potential blocked outbound writer.
	defer func() {
		if err != nil {
			p.Close()
		}
	}()
	var h [2]byte
	if _, err = io.ReadFull(p.Conn, h[:]); err != nil {
		return
	}
	n = int(binary.BigEndian.Uint16(h[:]))
	if n < 20 || n > mtu || n > len(b) {
		return 0, io.ErrUnexpectedEOF
	}
	if _, err = io.ReadFull(p.Conn, b[:n]); err != nil {
		return 0, err
	}
	if b[0]>>4 != 4 {
		return 0, nil
	}
	return n, nil
}
func (p framed) Write(b []byte) (int, error) {
	if len(b) < 20 || len(b) > mtu || b[0]>>4 != 4 {
		return 0, io.ErrShortBuffer
	}
	packet := make([]byte, len(b)+2)
	binary.BigEndian.PutUint16(packet, uint16(len(b)))
	copy(packet[2:], b)
	if _, err := p.Conn.Write(packet); err != nil {
		p.Close()
		return 0, err
	}
	return len(b), nil
}

type sessions struct {
	ctx     context.Context
	cancel  context.CancelFunc
	dns     netip.Addr
	dial    dialFunc
	mu      sync.Mutex
	workers sync.WaitGroup
	limit   chan struct{}
}

func (s *sessions) HandleTCP(c adapter.TCPConn) {
	s.start(c, c.ID().LocalAddress.String(), c.ID().LocalPort, "tcp4")
}
func (s *sessions) HandleUDP(c adapter.UDPConn) {
	s.start(c, c.ID().LocalAddress.String(), c.ID().LocalPort, "udp4")
}

func usable(addr netip.Addr) bool {
	return addr.Is4() && addr.IsGlobalUnicast() && addr.As4()[0] != 0 && addr.As4()[0] < 224
}

func (s *sessions) start(c net.Conn, ip string, port uint16, kind string) {
	addr, err := netip.ParseAddr(ip)
	if ip == virtualDNS && port == 53 {
		addr = s.dns
	}
	if err != nil || !usable(addr) || port == 0 {
		c.Close()
		return
	}
	// The shutdown lock prevents a concurrent Add after Wait has started.
	s.mu.Lock()
	if s.ctx.Err() == nil {
		select {
		case s.limit <- struct{}{}:
			s.workers.Add(1)
			s.mu.Unlock()
			go s.forward(c, netip.AddrPortFrom(addr, port).String(), kind)
			return
		default:
		}
	}
	s.mu.Unlock()
	c.Close()
}

func (s *sessions) forward(local net.Conn, peer, kind string) {
	defer func() { <-s.limit; s.workers.Done() }()
	remote, err := s.dial(s.ctx, kind, peer)
	if err != nil {
		local.Close()
		return
	}
	done := make(chan struct{}, 2)
	relay := func(dst, src net.Conn) {
		defer func() { done <- struct{}{} }()
		if kind == "tcp4" {
			io.Copy(dst, src)
			if half, ok := dst.(interface{ CloseWrite() error }); ok {
				half.CloseWrite()
			}
			return
		}
		// Keep datagram boundaries, including zero-sized UDP payloads.
		buf := make([]byte, 65535)
		for {
			src.SetReadDeadline(time.Now().Add(time.Minute))
			n, err := src.Read(buf)
			if err != nil {
				return
			}
			if _, err = dst.Write(buf[:n]); err != nil {
				return
			}
		}
	}
	go relay(local, remote)
	go relay(remote, local)
	pending := 2
	select {
	case <-s.ctx.Done():
	case <-done:
		pending--
		if kind == "tcp4" {
			timer := time.NewTimer(45 * time.Second)
			select {
			case <-done:
				pending--
			case <-s.ctx.Done():
			case <-timer.C:
			}
			timer.Stop()
		}
	}
	remote.Close()
	local.Close()
	for ; pending > 0; pending-- {
		<-done
	}
}

func run(wire net.Conn, dns string, dial dialFunc) {
	resolver, err := netip.ParseAddr(dns)
	if err != nil || !usable(resolver) || dns == virtualDNS {
		return
	}
	ep, err := iobased.New(framed{wire}, mtu, 0)
	if err != nil {
		return
	}
	ctx, cancel := context.WithCancel(context.Background())
	s := &sessions{ctx: ctx, cancel: cancel, dns: resolver, dial: dial, limit: make(chan struct{}, maxFlows)}
	st, err := core.CreateStack(&core.Config{LinkEndpoint: ep, TransportHandler: s})
	if err != nil {
		cancel()
		wire.Close()
		ep.Wait()
		return
	}
	if _, err = io.WriteString(wire, "OK\n"); err != nil {
		wire.Close()
	}
	ep.Wait()
	s.mu.Lock()
	s.cancel()
	s.mu.Unlock()
	s.workers.Wait()
	st.Close()
	st.Wait()
}
