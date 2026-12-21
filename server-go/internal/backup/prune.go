package backup

import (
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"sort"

	"nynu-campus/server-go/internal/pathsafe"
)

var backupDirName = regexp.MustCompile(`^backup-[0-9]{8}-[0-9]{6}(-[0-9]+)?$`)

// Prune keeps the newest keep completed backup directories and safely removes
// older ones. It only considers direct children of outDir whose names match
// backup-<timestamp>, refuses symlinks/regular files, and never touches any
// other entry. keep < 1 is rejected.
func Prune(outDir string, keep int) ([]string, error) {
	if keep < 1 {
		return nil, errors.New("keep must be >= 1")
	}
	if outDir == "" || !filepath.IsAbs(outDir) || filepath.Clean(outDir) == string(filepath.Separator) {
		return nil, errors.New("out dir must be a non-root absolute path")
	}
	st, err := os.Lstat(outDir)
	if err != nil {
		return nil, err
	}
	if st.Mode()&os.ModeSymlink != 0 || !st.IsDir() {
		return nil, fmt.Errorf("backup root is not a real directory: %s", outDir)
	}
	entries, err := os.ReadDir(outDir)
	if err != nil {
		return nil, err
	}
	type cand struct{ name, path string }
	var cands []cand
	for _, e := range entries {
		name := e.Name()
		if !backupDirName.MatchString(name) {
			continue
		}
		p := filepath.Join(outDir, name)
		fi, lerr := os.Lstat(p)
		if lerr != nil {
			return nil, lerr
		}
		if fi.Mode()&os.ModeSymlink != 0 || !fi.IsDir() {
			continue
		}
		cands = append(cands, cand{name: name, path: p})
	}
	sort.Slice(cands, func(i, j int) bool { return cands[i].name > cands[j].name })
	if len(cands) <= keep {
		return []string{}, nil
	}
	var removed []string
	for _, c := range cands[keep:] {
		if err := pathsafe.SafeRemove(outDir, c.path); err != nil {
			return removed, fmt.Errorf("prune %s: %w", c.name, err)
		}
		removed = append(removed, c.name)
	}
	return removed, nil
}
