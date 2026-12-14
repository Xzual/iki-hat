// Test-only peer for guest_transport_test.py. Linked only into the temporary
// initramfs. The production proxy, bridge benchmark and VPN run unchanged.
package main

import (
	"bytes"
	"encoding/binary"
	"fmt"
	"io"
	"net"
	"os"
	"os/exec"
	"syscall"
	"time"

	"golang.org/x/sys/unix"
)

// Create the AP outside the station's network namespace. Leaving the two
// addresses in one namespace silently routes the test over loopback.
func fixtureAttach() bool {
	ap := exec.Command("/bin/sh", "/test/ap")
	ap.SysProcAttr = &syscall.SysProcAttr{Cloneflags: syscall.CLONE_NEWNET}
	ap.Stdout, ap.Stderr = os.Stdout, os.Stderr
	if err := ap.Start(); err != nil {
		panic(err)
	}

	fd, err := unix.Socket(unix.AF_NETLINK, unix.SOCK_RAW|unix.SOCK_CLOEXEC, unix.NETLINK_GENERIC)
	if err != nil {
		panic(err)
	}
	defer unix.Close(fd)
	family := wifiNumber(wifiQuery(fd, 1, unix.GENL_ID_CTRL, unix.CTRL_CMD_GETFAMILY,
		unix.CTRL_ATTR_FAMILY_NAME, []byte("nl80211\x00")), unix.CTRL_ATTR_FAMILY_ID, 2)
	if family < unix.GENL_ID_CTRL {
		panic("nl80211 unavailable")
	}

	// The fixture loads only two hwsim radios. Move phy1 into the AP process.
	msg := make([]byte, unix.NLMSG_HDRLEN+unix.GENL_HDRLEN+2*8)
	order := binary.NativeEndian
	order.PutUint32(msg, uint32(len(msg)))
	order.PutUint16(msg[4:], uint16(family))
	order.PutUint16(msg[6:], unix.NLM_F_REQUEST|unix.NLM_F_ACK)
	order.PutUint32(msg[8:], 2)
	msg[16], msg[17] = unix.NL80211_CMD_SET_WIPHY_NETNS, 1
	attr := func(off int, kind uint16, value uint32) {
		order.PutUint16(msg[off:], 8)
		order.PutUint16(msg[off+2:], kind)
		order.PutUint32(msg[off+4:], value)
	}
	attr(20, unix.NL80211_ATTR_WIPHY, 1)
	attr(28, unix.NL80211_ATTR_PID, uint32(ap.Process.Pid))
	if err := unix.Sendto(fd, msg, 0, &unix.SockaddrNetlink{Family: unix.AF_NETLINK}); err != nil {
		panic(err)
	}
	reply := make([]byte, 4096)
	n, _, err := unix.Recvfrom(fd, reply, 0)
	if err != nil || n < 20 || order.Uint16(reply[4:]) != unix.NLMSG_ERROR ||
		order.Uint32(reply[8:]) != 2 || order.Uint32(reply[16:]) != 0 {
		panic("cannot isolate AP radio")
	}
	if err := os.WriteFile("/tmp/radio-ready", nil, 0600); err != nil {
		panic(err)
	}
	for i := 0; i < 100; i++ {
		if _, err := os.Stat("/tmp/ap-ready"); err == nil {
			return true
		}
		time.Sleep(100 * time.Millisecond)
	}
	panic("AP startup timeout")
}

// A fixed-length test stream on the proxy's destination port. Keep TLS and
// disk I/O out of the timed interval. No listener exists outside the test AP.
func init() {
	if len(os.Args) != 2 || os.Args[1] != "fixture-ap" {
		return
	}
	data, err := os.ReadFile("/test/payload")
	if err != nil {
		panic(err)
	}
	ln, err := net.Listen("tcp4", "192.168.201.1:443")
	if err != nil {
		panic(err)
	}
	if err := os.WriteFile("/tmp/ap-ready", nil, 0600); err != nil {
		panic(err)
	}
	for {
		c, err := ln.Accept()
		if err != nil {
			panic(err)
		}
		go func() {
			defer c.Close()
			c.SetDeadline(time.Now().Add(30 * time.Second))
			var op [1]byte
			if _, err := io.ReadFull(c, op[:]); err != nil {
				return
			}
			switch op[0] {
			case 'G':
				c.Write(data)
			case 'P':
				got := make([]byte, len(data))
				if _, err := io.ReadFull(c, got); err == nil && bytes.Equal(got, data) {
					fmt.Fprintln(c, "OK")
				}
			}
		}()
	}
}
