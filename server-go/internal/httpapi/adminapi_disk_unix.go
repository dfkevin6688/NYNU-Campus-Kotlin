//go:build !windows

package httpapi

import "syscall"

func adminDiskUsage(path string) map[string]any {
	if path == "" {
		return nil
	}
	var st syscall.Statfs_t
	if err := syscall.Statfs(path, &st); err != nil {
		return nil
	}
	total := uint64(st.Blocks) * uint64(st.Bsize)
	free := uint64(st.Bavail) * uint64(st.Bsize)
	return map[string]any{"path": path, "total_bytes": total, "free_bytes": free, "used_bytes": total - free}
}
