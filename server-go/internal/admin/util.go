package admin

import (
	"database/sql"
	"os"
	"regexp"

	"nynu-campus/server-go/internal/apputil"
)

type dbTx = sql.Tx

var photoIDRe = regexp.MustCompile(`^[a-f0-9]{32}$`)

func readFileLimited(p string, max int64) ([]byte, error) {
	info, err := os.Stat(p)
	if err != nil || !info.Mode().IsRegular() || info.Size() > max {
		return nil, os.ErrNotExist
	}
	return os.ReadFile(p)
}

func regexpMust(s string) *regexp.Regexp { return regexp.MustCompile(s) }

func apputilNow() string                  { return apputil.IsoNow() }
func apputilTrunc(s string, n int) string { return apputil.TruncRunes(s, n) }
func randHex(n int) string                { return apputil.RandomHex(n) }
