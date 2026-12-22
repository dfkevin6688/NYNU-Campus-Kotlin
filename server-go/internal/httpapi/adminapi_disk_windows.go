//go:build windows

package httpapi

import (
	"syscall"
	"unsafe"
)

var (
	kernel32                = syscall.NewLazyDLL("kernel32.dll")
	getDiskFreeSpaceExWProc = kernel32.NewProc("GetDiskFreeSpaceExW")
)

func adminDiskUsage(path string) map[string]any {
	if path == "" {
		return nil
	}
	p, err := syscall.UTF16PtrFromString(path)
	if err != nil {
		return nil
	}
	var freeAvail, total, totalFree uint64
	r1, _, _ := getDiskFreeSpaceExWProc.Call(
		uintptr(unsafe.Pointer(p)),
		uintptr(unsafe.Pointer(&freeAvail)),
		uintptr(unsafe.Pointer(&total)),
		uintptr(unsafe.Pointer(&totalFree)),
	)
	if r1 == 0 || total == 0 {
		return nil
	}
	return map[string]any{"path": path, "total_bytes": total, "free_bytes": freeAvail, "used_bytes": total - freeAvail}
}
