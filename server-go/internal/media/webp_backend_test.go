package media

import (
	"strings"
	"testing"
)

func TestParseMappedWebPLibs(t *testing.T) {
	sample := strings.Join([]string{
		"00400000-00401000 r--p 00000000 08:01 1234 /usr/bin/nynu-campus",
		"7f0000000000-7f0000001000 r-xp 00000000 08:01 5678 /usr/lib/x86_64-linux-gnu/libwebp.so.7.1.9",
		"7f0000002000-7f0000003000 r--p 00000000 08:01 5679 /usr/lib/x86_64-linux-gnu/libwebp.so.7.1.9",
		"7f0000004000-7f0000005000 r-xp 00000000 08:01 5680 /usr/lib/x86_64-linux-gnu/libwebpdemux.so.2.0.15",
		"7f0000006000-7f0000007000 r-xp 00000000 08:01 5681 /usr/lib/x86_64-linux-gnu/libz.so.1.3",
		"",
		"malformed line",
	}, "\n")
	got := parseMappedWebPLibs(sample)
	want := []string{"libwebp.so.7.1.9", "libwebpdemux.so.2.0.15"}
	if len(got) != len(want) {
		t.Fatalf("parseMappedWebPLibs = %v, want %v", got, want)
	}
	for i := range want {
		if got[i] != want[i] {
			t.Fatalf("parseMappedWebPLibs[%d] = %q, want %q (all=%v)", i, got[i], want[i], got)
		}
	}
	if got := parseMappedWebPLibs(""); len(got) != 0 {
		t.Fatalf("empty maps should yield no libs, got %v", got)
	}
	// Paths with spaces are still recovered from the 6th column onwards.
	withSpace := "7f00-7f10 r-xp 00000000 08:01 1 /opt/some dir/libwebp.so.7"
	if got := parseMappedWebPLibs(withSpace); len(got) != 1 || got[0] != "libwebp.so.7" {
		t.Fatalf("path with spaces: got %v", got)
	}
}

func TestWebPBackendInfoConsistency(t *testing.T) {
	info := WebPBackend()
	if info.BuildTag != "dynamic-enabled" && info.BuildTag != "nodynamic" {
		t.Fatalf("unexpected build tag %q", info.BuildTag)
	}
	switch info.Mode {
	case "libwebp-dynamic":
		if info.Fallback || info.DynamicError != "" {
			t.Fatalf("dynamic mode must not report fallback or error: %+v", info)
		}
		if info.BuildTag == "nodynamic" {
			t.Fatalf("nodynamic build cannot use libwebp: %+v", info)
		}
		if info.OS == "linux" && info.LibsSource == "proc_maps" {
			foundWebP, foundDemux := false, false
			for _, lib := range info.LoadedLibs {
				if strings.HasPrefix(lib, "libwebp.so") {
					foundWebP = true
				}
				if strings.HasPrefix(lib, "libwebpdemux.so") {
					foundDemux = true
				}
			}
			if !foundWebP || !foundDemux {
				t.Fatalf("dynamic mode must map libwebp and libwebpdemux: %+v", info)
			}
		}
	case "fallback-transpiled-go":
		if !info.Fallback || strings.TrimSpace(info.DynamicError) == "" {
			t.Fatalf("fallback mode must expose an explicit reason: %+v", info)
		}
		if info.BuildTag == "nodynamic" && !strings.Contains(info.DynamicError, "dynamic disabled") {
			t.Fatalf("nodynamic fallback reason should say dynamic disabled: %q", info.DynamicError)
		}
	default:
		t.Fatalf("unexpected mode %q", info.Mode)
	}
	if info.OS != "linux" && info.LibsSource != "unavailable" {
		t.Fatalf("non-linux LibsSource should be unavailable: %+v", info)
	}
	if info.LoadedLibs == nil {
		t.Fatalf("LoadedLibs must be an empty slice, not nil, for stable JSON")
	}
}
