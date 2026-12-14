package main

/*
#cgo LDFLAGS: -landroid
#include <android/multinetwork.h>
*/
import "C"

import (
	"syscall"
)

func bindAndroid(handle uint64, fd uintptr) error {
	if result, err := C.android_setsocknetwork(C.net_handle_t(handle), C.int(fd)); result != 0 {
		if err == nil {
			return syscall.ENETUNREACH
		}
		return err
	}
	return nil
}

//export PhoneRun
func PhoneRun(fd C.int, network C.uint64_t, dns *C.char) {
	runFD(int(fd), uint64(network), C.GoString(dns), bindAndroid)
}

func main() {}
