// Test-only RISC-V guest for a private virtual USB device. No real radio.
package main

import (
	"bytes"
	"encoding/binary"
	"fmt"
	"net"
	"os"
	"path/filepath"
	"runtime"
	"strconv"
	"strings"
	"syscall"
	"time"
	"unsafe"

	"golang.org/x/sys/unix"
)

func check(e error) {
	if e != nil {
		panic(e)
	}
}
func read(path string) string {
	b, e := os.ReadFile(path)
	check(e)
	return strings.TrimSpace(string(b))
}
func number(s string) int { i, e := strconv.Atoi(s); check(e); return i }
func dial(cfg map[string]string, name string) *os.File {
	var f *os.File
	if cfg["ikvsock"] == "1" {
		// Test the kernel transport directly. No TCP fallback is allowed,
		// even if the virtual Ethernet interface is also available.
		fd, e := unix.Socket(unix.AF_VSOCK, unix.SOCK_STREAM|unix.SOCK_CLOEXEC, 0)
		check(e)
		check(unix.Connect(fd, &unix.SockaddrVM{CID: unix.VMADDR_CID_HOST, Port: uint32(number(cfg["ikport"]))}))
		if name == "CTL" {
			name = "VCTL"
			check(unix.SetNonblock(fd, true)) // allow the final read deadline
		}
		f = os.NewFile(uintptr(fd), "vsock")
	} else {
		c, e := net.DialTimeout("tcp4", "10.245.77.1:"+cfg["ikport"], 5*time.Second)
		check(e)
		defer c.Close()
		t := c.(*net.TCPConn)
		check(t.SetNoDelay(true))
		f, e = t.File()
		check(e)
	}
	_, e := fmt.Fprintf(f, "%s %s\n", cfg["ikkey"], name)
	check(e)
	return f
}
func device() int {
	for i := 0; i < 200; i++ {
		candidates, _ := filepath.Glob("/sys/bus/usb/devices/*/idVendor")
		for _, candidate := range candidates {
			dir := filepath.Dir(candidate)
			if read(candidate) != "f00d" || read(dir+"/idProduct") != "babe" {
				continue
			}
			path := fmt.Sprintf("/dev/bus/usb/%03d/%03d", number(read(dir+"/busnum")), number(read(dir+"/devnum")))
			fd, e := syscall.Open(path, syscall.O_RDWR, 0)
			if e == nil {
				return fd
			}
			if i%10 == 0 {
				fmt.Printf("open %s: %v\n", path, e)
			}
		}
		time.Sleep(50 * time.Millisecond)
	}
	panic("usbfs test device did not appear")
}

// RISC-V LP64, Linux uapi/linux/usbdevice_fs.h
const (
	claim  = 0x8004550f
	submit = 0x8038550a
	reap   = 0x4008550c
)

type urb struct {
	kind, ep                              uint8
	status                                int32
	flags                                 uint32
	buf                                   unsafe.Pointer
	length, actual, start, stream, errors int32
	signal                                uint32
	context                               uintptr
}

func ioctl(fd int, op uintptr, ptr unsafe.Pointer) {
	for {
		_, _, e := syscall.Syscall(syscall.SYS_IOCTL, uintptr(fd), op, uintptr(ptr))
		if e == syscall.EINTR {
			continue
		}
		if e != 0 {
			panic(fmt.Sprintf("ioctl %x: %v", op, e))
		}
		return
	}
}
func run(cfg map[string]string, ctl *os.File) {
	attach, _ := filepath.Glob("/sys/devices/platform/vhci_hcd*/attach")
	f := dial(cfg, "USB")
	defer f.Close()
	// vhci's workers require blocking reads regardless of socket family.
	usb := f.Fd()
	check(unix.SetNonblock(int(usb), false))
	check(os.WriteFile(attach[0], []byte(fmt.Sprintf("0 %d 65538 3", usb)), 0600))
	fd := device()
	defer syscall.Close(fd)
	var iface uint32
	ioctl(fd, claim, unsafe.Pointer(&iface))
	if unsafe.Sizeof(urb{}) != 56 || unsafe.Offsetof(urb{}.buf) != 16 {
		panic("wrong usbfs ABI")
	}
	depth := number(cfg["depth"])
	size := number(cfg["size"])
	limit := number(cfg["limit"])
	rounds := number(cfg["rounds"])
	frames := number(cfg["frames"])
	memory := make([]byte, depth*limit)
	slots := make([]urb, depth)
	var pinned runtime.Pinner
	pinned.Pin(&slots[0])
	pinned.Pin(&memory[0])
	defer pinned.Unpin()
	for i := range slots {
		slots[i] = urb{kind: 3, ep: 129, buf: unsafe.Pointer(&memory[i*limit]), length: int32(limit)}
	}
	// Verify all payload bytes via a sequence counter and a deterministic suffix.
	expect := make([]byte, size)
	for j := 4; j < size; j++ {
		expect[j] = byte(j*17 + 23)
	}
	transport := "vsock"
	if cfg["ikvsock"] != "1" {
		transport = read("/sys/class/net/eth0/mtu")
	}
	fmt.Fprintf(ctl, "BEGIN %s\n", transport)
	total := 0
	for r := 0; r <= rounds; r++ {
		count := frames
		if r == 0 {
			count = depth * 4
		}
		for i := range slots {
			ioctl(fd, submit, unsafe.Pointer(&slots[i]))
		}
		for i := 0; i < count; i++ {
			var done uintptr
			ioctl(fd, reap, unsafe.Pointer(&done))
			idx := i % depth
			u := &slots[idx]
			if done != uintptr(unsafe.Pointer(u)) {
				panic(fmt.Sprintf("unexpected URB at %d", i))
			}
			if u.status != 0 || u.actual != int32(size) {
				panic(fmt.Sprintf("bad URB status %d length %d", u.status, u.actual))
			}
			data := memory[idx*limit : idx*limit+size]
			if int(binary.LittleEndian.Uint32(data)) != total || !bytes.Equal(data[4:], expect[4:]) {
				panic(fmt.Sprintf("corrupt or reordered packet %d", total))
			}
			total++
			if i+depth < count {
				ioctl(fd, submit, unsafe.Pointer(u))
			}
		}
		fmt.Fprintf(ctl, "DONE %d %d\n", r, total)
	}
	// Keep interface claimed until the parent has processed the completion.
	ctl.SetReadDeadline(time.Now().Add(5 * time.Second))
	var b [1]byte
	ctl.Read(b[:])
}
func main() {
	cfg := map[string]string{}
	for _, s := range strings.Fields(read("/proc/cmdline")) {
		if k, v, ok := strings.Cut(s, "="); ok {
			cfg[k] = v
		}
	}
	ctl := dial(cfg, "CTL")
	defer ctl.Close()
	defer func() {
		if p := recover(); p != nil {
			fmt.Fprintf(ctl, "ERROR %v\n", p)
			fmt.Println(p)
		}
	}()
	run(cfg, ctl)
}
