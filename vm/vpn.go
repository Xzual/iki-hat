package main

import (
	"bufio"
	"context"
	"encoding/binary"
	"github.com/xjasonlyu/tun2socks/v2/core"
	"github.com/xjasonlyu/tun2socks/v2/core/adapter"
	"github.com/xjasonlyu/tun2socks/v2/core/device/iobased"
	"io"
	"net"
	"os"
	"strconv"
	"strings"
	"sync"
	"time"
)

// iobased has one reader and one writer. Flush the last frame of each burst
// immediately, including sparse interactive traffic, without a batching timer.
type packets struct {
	in  *bufio.Reader
	out *bufio.Writer
	ep  *iobased.Endpoint
}

func (p *packets) Read(b []byte) (int, error) {
	var h [2]byte
	if _, e := io.ReadFull(p.in, h[:]); e != nil {
		return 0, e
	}
	n := int(binary.BigEndian.Uint16(h[:]))
	if n < 20 || n > len(b) {
		return 0, io.ErrUnexpectedEOF
	}
	return io.ReadFull(p.in, b[:n])
}
func (p *packets) Write(b []byte) (int, error) {
	if len(b) < 20 || len(b) > 1400 {
		return 0, io.ErrShortBuffer
	}
	if p.out.Available() < len(b)+2 {
		if err := p.out.Flush(); err != nil {
			return 0, err
		}
	}
	frame := p.out.AvailableBuffer()
	frame = binary.BigEndian.AppendUint16(frame, uint16(len(b)))
	frame = append(frame, b...)
	if _, err := p.out.Write(frame); err != nil {
		return 0, err
	}
	if p.ep.NumQueued() == 0 || p.out.Buffered() >= 12*1024 {
		if err := p.out.Flush(); err != nil {
			return 0, err
		}
	}
	return len(b), nil
}

type sessions struct {
	limit  chan struct{}
	ctx    context.Context
	dialer net.Dialer
}

func (s *sessions) HandleTCP(c adapter.TCPConn) {
	go s.forward(c, c.ID().LocalAddress.String(), int(c.ID().LocalPort), "tcp4")
}
func (s *sessions) HandleUDP(c adapter.UDPConn) {
	go s.forward(c, c.ID().LocalAddress.String(), int(c.ID().LocalPort), "udp4")
}
func (s *sessions) forward(c net.Conn, ip string, port int, kind string) {
	defer c.Close()
	select {
	case s.limit <- struct{}{}:
		defer func() { <-s.limit }()
	default:
		return
	}
	if ip == "192.0.2.53" && port == 53 {
		data, _ := os.ReadFile("/etc/resolv.conf")
		fields := strings.Fields(string(data))
		if len(fields) < 2 {
			return
		}
		ip = fields[1]
	}
	addr := net.ParseIP(ip)
	if addr.To4() == nil || !addr.IsGlobalUnicast() || strings.HasPrefix(ip, "10.245.77.") || port == 0 {
		return
	}
	r, e := s.dialer.DialContext(s.ctx, kind, net.JoinHostPort(ip, strconv.Itoa(port)))
	if e != nil {
		return
	}
	defer r.Close()
	wait := make(chan bool, 2)
	relay := func(dst, src net.Conn) {
		defer func() { wait <- true }()
		if kind == "tcp4" {
			io.Copy(dst, src)
			if w, ok := dst.(interface{ CloseWrite() error }); ok {
				w.CloseWrite()
			}
			return
		}
		buf := make([]byte, 65535)
		for {
			src.SetReadDeadline(time.Now().Add(60 * time.Second))
			n, e := src.Read(buf)
			if e != nil {
				return
			}
			if _, e = dst.Write(buf[:n]); e != nil {
				return
			}
		}
	}
	go relay(c, r)
	go relay(r, c)
	select {
	case <-s.ctx.Done():
		return
	case <-wait:
	}
	if kind == "tcp4" {
		select {
		case <-s.ctx.Done():
		case <-wait:
		case <-time.After(45 * time.Second):
		}
	}
}

var vpnLock sync.Mutex

func vpn(ctx context.Context) {
	c := dial("DATA")
	if c == nil {
		return
	}
	defer c.Close()
	defer context.AfterFunc(ctx, func() { c.Close() })()
	if !vpnLock.TryLock() {
		io.WriteString(c, "BUSY\n")
		return
	}
	defer vpnLock.Unlock()
	pipe := &packets{in: bufio.NewReaderSize(c, 32768), out: bufio.NewWriterSize(c, 16384)}
	ep, e := iobased.New(pipe, 1400, 0)
	pipe.ep = ep
	if e != nil {
		return
	}
	// Cancel pending dials when either the radio epoch or this pipe ends.
	sessionCtx, cancel := context.WithCancel(ctx)
	defer cancel()
	h := &sessions{limit: make(chan struct{}, 128), ctx: sessionCtx, dialer: net.Dialer{Timeout: 12 * time.Second}}
	st, e := core.CreateStack(&core.Config{LinkEndpoint: ep, TransportHandler: h})
	if e != nil {
		return
	}
	io.WriteString(c, "OK\n")
	ep.Wait()
	cancel()
	st.Close()
	st.Wait()
}
