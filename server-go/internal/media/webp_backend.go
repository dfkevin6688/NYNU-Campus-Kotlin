package media

import (
	"os"
	"runtime"
	"sort"
	"strings"
	"sync"

	"github.com/gen2brain/webp"
)

// WebPBackendInfo describes which WebP encoder is actually active at runtime.
// It is derived from the gen2brain/webp runtime probe (webp.Dynamic()) and,
// on Linux, from the shared objects mapped into the current process, so it
// never relies on CGO_ENABLED alone.
type WebPBackendInfo struct {
	// BuildTag is "dynamic-enabled" or "nodynamic" (compile-time selection).
	BuildTag string `json:"build_tag"`
	// Mode is "libwebp-dynamic" when the system libwebp was loaded and
	// "fallback-transpiled-go" otherwise.
	Mode string `json:"mode"`
	// Fallback is true whenever the transpiled pure-Go encoder is in use.
	Fallback bool `json:"fallback"`
	// DynamicError is the explicit reason reported by webp.Dynamic() when the
	// dynamic backend is unavailable (e.g. "webp: dynamic disabled" for
	// -tags nodynamic or the dlopen/ELF linkage error otherwise).
	DynamicError string `json:"dynamic_error,omitempty"`
	// OS is runtime.GOOS.
	OS string `json:"os"`
	// LoadedLibs lists mapped WebP shared objects found in /proc/self/maps
	// (Linux only; basenames are kept for compact logs, full paths are not
	// required to identify the loaded library).
	LoadedLibs []string `json:"loaded_libs"`
	// LibsSource is "proc_maps" when /proc/self/maps was readable, otherwise
	// "unavailable".
	LibsSource string `json:"libs_source"`
}

var (
	webpBackendOnce   sync.Once
	webpBackendCached WebPBackendInfo
)

// WebPBackend returns the runtime WebP encoder status. The returned struct is
// safe to log and to expose through the local -webp-info diagnostic flag.
// The probe result is cached because the process cannot change its loaded
// encoder backend after startup.
func WebPBackend() WebPBackendInfo {
	webpBackendOnce.Do(func() { webpBackendCached = detectWebPBackend() })
	return webpBackendCached
}

func detectWebPBackend() WebPBackendInfo {
	info := WebPBackendInfo{
		BuildTag:   webpBuildTag,
		OS:         runtime.GOOS,
		Mode:       "fallback-transpiled-go",
		Fallback:   true,
		LoadedLibs: []string{},
		LibsSource: "unavailable",
	}
	if err := webp.Dynamic(); err != nil {
		info.DynamicError = err.Error()
	} else {
		info.Mode = "libwebp-dynamic"
		info.Fallback = false
	}
	if runtime.GOOS == "linux" {
		if libs, err := webpMappedLibs("/proc/self/maps"); err == nil {
			info.LoadedLibs = libs
			info.LibsSource = "proc_maps"
		}
	}
	return info
}

// webpMappedLibs extracts mapped shared objects whose basename contains
// "libwebp" from a /proc/<pid>/maps style listing.
func webpMappedLibs(mapsPath string) ([]string, error) {
	raw, err := os.ReadFile(mapsPath)
	if err != nil {
		return nil, err
	}
	return parseMappedWebPLibs(string(raw)), nil
}

// parseMappedWebPLibs parses /proc/self/maps content and returns sorted unique
// basenames of mapped libwebp shared objects (libwebp.so.*, libwebpdemux.so.*).
func parseMappedWebPLibs(content string) []string {
	seen := map[string]struct{}{}
	for _, line := range strings.Split(content, "\n") {
		fields := strings.Fields(line)
		if len(fields) < 6 {
			continue
		}
		// Pathnames may contain spaces; the mapping columns are the first five.
		path := strings.Join(fields[5:], " ")
		if !strings.HasPrefix(path, "/") {
			continue
		}
		base := path
		if idx := strings.LastIndex(path, "/"); idx >= 0 {
			base = path[idx+1:]
		}
		if strings.Contains(base, "libwebp") {
			seen[base] = struct{}{}
		}
	}
	out := make([]string, 0, len(seen))
	for name := range seen {
		out = append(out, name)
	}
	sort.Strings(out)
	return out
}
