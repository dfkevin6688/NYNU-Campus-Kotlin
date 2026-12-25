// Package pathsafe validates filesystem paths before any maintenance script
// acts on them. The deployment scripts never run `rm -rf` on a variable: all
// removals go through SafeRemove with an explicit allow-listed root.
package pathsafe

import (
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
)

var (
	ErrEmpty      = errors.New("path is empty")
	ErrRelative   = errors.New("path must be absolute")
	ErrTraversal  = errors.New("path contains parent traversal")
	ErrRoot       = errors.New("refusing to operate on filesystem root")
	ErrOutside    = errors.New("path escapes allowed root")
	ErrSymlink    = errors.New("path is a symlink")
	ErrNotDir     = errors.New("path is not a directory")
	ErrBadRoot    = errors.New("invalid allowed root")
	ErrMissing    = errors.New("path does not exist")
	ErrUnexpected = errors.New("unexpected filesystem object")
)

// ValidateUnder checks that path is a non-root absolute path strictly inside
// root. Both arguments are cleaned; traversal segments in the raw input are
// rejected before cleaning so "/opt/app/../etc" never silently normalises.
func ValidateUnder(root, path string) (string, error) {
	if strings.TrimSpace(root) == "" || strings.TrimSpace(path) == "" {
		return "", ErrEmpty
	}
	if strings.ContainsRune(path, '\x00') || strings.ContainsRune(root, '\x00') {
		return "", ErrEmpty
	}
	if !filepath.IsAbs(root) || !filepath.IsAbs(path) {
		return "", ErrRelative
	}
	if hasTraversal(root) || hasTraversal(path) {
		return "", ErrTraversal
	}
	rootClean := filepath.Clean(root)
	pathClean := filepath.Clean(path)
	if isRoot(rootClean) || isRoot(pathClean) {
		return "", ErrRoot
	}
	if !filepath.IsAbs(rootClean) || !filepath.IsAbs(pathClean) {
		return "", ErrRelative
	}
	rel, err := filepath.Rel(rootClean, pathClean)
	if err != nil {
		return "", ErrOutside
	}
	if rel == "." || rel == ".." || strings.HasPrefix(rel, ".."+string(filepath.Separator)) {
		return "", ErrOutside
	}
	return pathClean, nil
}

func isRoot(p string) bool {
	return p == string(filepath.Separator) || filepath.Dir(p) == p
}

func hasTraversal(p string) bool {
	for _, part := range strings.Split(strings.ReplaceAll(p, "\\", "/"), "/") {
		if part == ".." {
			return true
		}
	}
	return false
}

// SafeRemove removes target only when it is a directory strictly below root,
// target itself is not a symlink, and root/target are valid absolute paths.
// It never follows symlinks (removing a tree containing symlinks deletes the
// links, not their targets).
func SafeRemove(root, target string) error {
	clean, err := ValidateUnder(root, target)
	if err != nil {
		return err
	}
	rootInfo, err := os.Lstat(filepath.Clean(root))
	if err != nil {
		if os.IsNotExist(err) {
			return ErrMissing
		}
		return err
	}
	if !rootInfo.IsDir() || rootInfo.Mode()&os.ModeSymlink != 0 {
		return ErrBadRoot
	}
	// Check every ancestor between root and target is a real directory, not a
	// symlink that could redirect the removal outside the allow-list.
	cur := filepath.Clean(root)
	rel, _ := filepath.Rel(cur, clean)
	for _, part := range strings.Split(rel, string(filepath.Separator)) {
		cur = filepath.Join(cur, part)
		st, serr := os.Lstat(cur)
		if os.IsNotExist(serr) {
			return ErrMissing
		}
		if serr != nil {
			return serr
		}
		if st.Mode()&os.ModeSymlink != 0 {
			return ErrSymlink
		}
		if !st.IsDir() {
			if cur == clean {
				return ErrNotDir
			}
			return ErrUnexpected
		}
	}
	// Pin the allowed root so a swapped intermediate link cannot escape it.
	handle, err := os.OpenRoot(filepath.Clean(root))
	if err != nil {
		return err
	}
	defer handle.Close()
	if err := handle.RemoveAll(rel); err != nil {
		return err
	}
	if _, err := os.Lstat(clean); !os.IsNotExist(err) {
		return fmt.Errorf("remove %s: path still exists", clean)
	}
	return nil
}

// SafeMkdir creates dir (and parents) only when dir is below root and no
// existing component of dir is a symlink.
func SafeMkdir(root, dir string, perm os.FileMode) error {
	clean, err := ValidateUnder(root, dir)
	if err != nil {
		return err
	}
	if st, serr := os.Lstat(filepath.Clean(root)); serr != nil {
		return serr
	} else if st.Mode()&os.ModeSymlink != 0 || !st.IsDir() {
		return ErrBadRoot
	}
	cur := filepath.Clean(root)
	rel, _ := filepath.Rel(cur, clean)
	for _, part := range strings.Split(rel, string(filepath.Separator)) {
		cur = filepath.Join(cur, part)
		st, serr := os.Lstat(cur)
		if os.IsNotExist(serr) {
			if err := os.Mkdir(cur, perm); err != nil {
				return err
			}
			continue
		}
		if serr != nil {
			return serr
		}
		if st.Mode()&os.ModeSymlink != 0 {
			return ErrSymlink
		}
		if !st.IsDir() {
			return ErrUnexpected
		}
	}
	return nil
}
