// Package statistics ingests anonymous usage batches and aggregates reports.
package statistics

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"fmt"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"time"

	"nynu-campus/server-go/internal/apierr"
	"nynu-campus/server-go/internal/apputil"
)

var (
	uuidRe      = regexp.MustCompile(`^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[0-9a-f]{4}-[0-9a-f]{12}$`)
	versionRe   = regexp.MustCompile(`^\d+(?:\.\d+){1,3}(?:-[0-9A-Za-z.]{1,32})?$`)
	bindInstall = regexp.MustCompile(`^bind-[a-f0-9]{64}$`)
	dayRe       = regexp.MustCompile(`^\d{4}-\d{2}-\d{2}$`)
)

// Modules is the set of accepted module targets (sportsGrades is retired later).
var Modules = map[string]bool{
	"home": true, "grid": true, "tasks": true, "profile": true, "grades": true, "exams": true,
	"power": true, "library": true, "water": true, "ujing": true, "trajectory": true,
	"curriculum": true, "classroom": true, "ac": true, "cats": true, "sportsGrades": true,
}

// Endpoints is the set of login/sync targets.
var Endpoints = []string{"account", "chaoxing", "grades", "learning-cookie", "school-cookie"}

var endpointSet = map[string]bool{"account": true, "grades": true, "chaoxing": true, "school-cookie": true, "learning-cookie": true}

func allowedTargets(kind string) map[string]bool {
	switch kind {
	case "open":
		return map[string]bool{"app": true}
	case "module":
		return Modules
	case "login_ok", "login_fail", "sync_ok", "sync_fail":
		return endpointSet
	}
	return nil
}

func invalid(reason string) error { return apierr.InvalidRequest(reason) }

func asIntStrict(v any) (int64, bool) {
	switch n := v.(type) {
	case int:
		return int64(n), true
	case int64:
		return n, true
	case float64:
		if n != float64(int64(n)) {
			return 0, false
		}
		return int64(n), true
	case json.Number:
		s := n.String()
		if strings.ContainsAny(s, ".eE") {
			return 0, false
		}
		i, err := strconv.ParseInt(s, 10, 64)
		if err != nil {
			return 0, false
		}
		return i, true
	}
	return 0, false
}

// Ingest mirrors campus_service.stats.
func Ingest(ctx context.Context, tx *sql.Tx, data map[string]any, client string) (map[string]any, error) {
	if data == nil || len(data) != 4 {
		return nil, invalid("format")
	}
	batch, _ := data["batch"].(string)
	version, _ := data["version"].(string)
	install, _ := data["install"].(string)
	events, isList := data["events"].([]any)
	if _, ok := data["batch"]; !ok {
		return nil, invalid("format")
	}
	if _, ok := data["install"]; !ok {
		return nil, invalid("format")
	}
	if _, ok := data["version"]; !ok {
		return nil, invalid("format")
	}
	if _, ok := data["events"]; !ok {
		return nil, invalid("format")
	}
	if !uuidRe.MatchString(batch) || !versionRe.MatchString(version) {
		return nil, invalid("format")
	}
	if !uuidRe.MatchString(install) && !bindInstall.MatchString(install) {
		return nil, invalid("format")
	}
	if !isList || len(events) < 1 || len(events) > 150 {
		return nil, invalid("events")
	}
	end := apputil.Today()
	endT, _ := apputil.ParseDay(end)
	earliest := endT.AddDate(0, 0, -31)
	type row struct {
		day, install, version, event, target string
		n                                    int64
	}
	var rows []row
	for _, raw := range events {
		ev, ok := raw.(map[string]any)
		if !ok || len(ev) != 4 {
			return nil, invalid("event")
		}
		day, ok1 := ev["day"].(string)
		kind, ok2 := ev["event"].(string)
		target, ok3 := ev["target"].(string)
		if _, ok := ev["day"]; !ok {
			return nil, invalid("event")
		}
		if _, ok := ev["event"]; !ok {
			return nil, invalid("event")
		}
		if _, ok := ev["target"]; !ok {
			return nil, invalid("event")
		}
		nRaw, ok4 := ev["n"]
		if !ok4 || !ok1 || !ok2 || !ok3 {
			return nil, invalid("event")
		}
		if !dayRe.MatchString(day) {
			return nil, invalid("event")
		}
		stamp, err := time.ParseInLocation("2006-01-02", day, apputil.Beijing)
		if err != nil {
			return nil, invalid("event")
		}
		allowed := allowedTargets(kind)
		if allowed == nil || !allowed[target] {
			return nil, invalid("event")
		}
		n, nok := asIntStrict(nRaw)
		if stamp.Before(earliest) || stamp.After(endT) || !nok || n < 1 || n > 500 {
			return nil, invalid("count")
		}
		if kind == "module" && target == "sportsGrades" {
			continue // retired module: ignore without rejecting old clients' batches
		}
		rows = append(rows, row{day, install, version, kind, target, n})
	}
	if client != "kotlin" {
		client = ""
	}
	if _, err := tx.ExecContext(ctx, "DELETE FROM batches WHERE received < ?", apputil.AddDays(end, -33)); err != nil {
		return nil, err
	}
	res, err := tx.ExecContext(ctx, "INSERT OR IGNORE INTO batches(id,received) VALUES (?,?)", batch, end)
	if err != nil {
		return nil, err
	}
	affected, _ := res.RowsAffected()
	inserted := affected > 0
	if inserted {
		for _, r := range rows {
			if _, err := tx.ExecContext(ctx,
				"INSERT OR IGNORE INTO activity(day,install,version,event,target,n,client) VALUES (?,?,?,?,?,0,?)",
				r.day, r.install, r.version, r.event, r.target, client); err != nil {
				return nil, err
			}
			if _, err := tx.ExecContext(ctx,
				"UPDATE activity SET n = n + ?, client = CASE WHEN ? <> '' THEN ? ELSE client END "+
					"WHERE day = ? AND install = ? AND version = ? AND event = ? AND target = ?",
				r.n, client, client, r.day, r.install, r.version, r.event, r.target); err != nil {
				return nil, err
			}
		}
	}
	return map[string]any{"accepted": true, "duplicate": !inserted}, nil
}

// TrendRow is one day of activity.
type TrendRow struct {
	Day      string
	Installs int64
	Opens    int64
}

// CountRow is one aggregated event/target count.
type CountRow struct {
	Event  string
	Target string
	N      int64
}

// VersionRow is one app version family distribution entry.
type VersionRow struct {
	Version  string
	Family   string // "kotlin" or "java"
	Installs int
}

// RateRow is one endpoint login/sync summary.
type RateRow struct {
	Endpoint  string
	LoginOK   int64
	LoginFail int64
	SyncOK    int64
	SyncFail  int64
	Rate      string
}

// Report is the dashboard statistics snapshot.
type Report struct {
	Installs               int64
	Daily, Weekly, Monthly int64
	Trend                  []TrendRow
	Counts                 []CountRow
	Versions               []VersionRow
	Rates                  []RateRow
}

// ErrRange indicates an invalid report date range.
var ErrRange = errors.New("range")

// BuildReport mirrors campus_service.report. start and end are YYYY-MM-DD.
func BuildReport(ctx context.Context, tx *sql.Tx, start, end string) (*Report, error) {
	startT, ok1 := apputil.ParseDay(start)
	endT, ok2 := apputil.ParseDay(end)
	todayT, _ := apputil.ParseDay(apputil.Today())
	if !ok1 || !ok2 || startT.After(endT) || endT.After(todayT) || int(endT.Sub(startT).Hours()/24) > 365 {
		return nil, ErrRange
	}
	rep := &Report{}
	if err := tx.QueryRowContext(ctx, "SELECT COUNT(DISTINCT install) FROM activity").Scan(&rep.Installs); err != nil {
		return nil, err
	}
	active := make([]int64, 3)
	for i, days := range []int{1, 7, 30} {
		from := endT.AddDate(0, 0, -(days - 1)).Format("2006-01-02")
		if err := tx.QueryRowContext(ctx,
			"SELECT COUNT(DISTINCT install) FROM activity WHERE day BETWEEN ? AND ?", from, end).Scan(&active[i]); err != nil {
			return nil, err
		}
	}
	rep.Daily, rep.Weekly, rep.Monthly = active[0], active[1], active[2]

	trows, err := tx.QueryContext(ctx,
		`SELECT day, COUNT(DISTINCT install), SUM(CASE WHEN event = 'open' THEN n ELSE 0 END)
		 FROM activity WHERE day BETWEEN ? AND ? GROUP BY day ORDER BY day`, start, end)
	if err != nil {
		return nil, err
	}
	for trows.Next() {
		var t TrendRow
		var opens sql.NullInt64
		if err := trows.Scan(&t.Day, &t.Installs, &opens); err != nil {
			trows.Close()
			return nil, err
		}
		t.Opens = opens.Int64
		rep.Trend = append(rep.Trend, t)
	}
	if err := trows.Err(); err != nil {
		trows.Close()
		return nil, err
	}
	trows.Close()

	crows, err := tx.QueryContext(ctx,
		`SELECT event,target,SUM(n) FROM activity WHERE day BETWEEN ? AND ?
		 GROUP BY event,target ORDER BY event,SUM(n) DESC`, start, end)
	if err != nil {
		return nil, err
	}
	for crows.Next() {
		var c CountRow
		if err := crows.Scan(&c.Event, &c.Target, &c.N); err != nil {
			crows.Close()
			return nil, err
		}
		rep.Counts = append(rep.Counts, c)
	}
	if err := crows.Err(); err != nil {
		crows.Close()
		return nil, err
	}
	crows.Close()

	vrows, err := tx.QueryContext(ctx,
		"SELECT DISTINCT version, client, install FROM activity WHERE day BETWEEN ? AND ?", start, end)
	if err != nil {
		return nil, err
	}
	type vkey struct{ version, family string }
	grouped := map[vkey]map[string]struct{}{}
	var order []vkey
	for vrows.Next() {
		var version, client, install string
		if err := vrows.Scan(&version, &client, &install); err != nil {
			vrows.Close()
			return nil, err
		}
		if strings.Contains(strings.ToLower(version), "beta") {
			continue
		}
		family := "java"
		if client == "kotlin" {
			family = "kotlin"
		} else if client == "" && apputil.CompareVersionKeys(apputil.VersionKey(version), apputil.VersionKey("0.7.0")) >= 0 {
			family = "kotlin"
		}
		k := vkey{version, family}
		if grouped[k] == nil {
			grouped[k] = map[string]struct{}{}
			order = append(order, k)
		}
		grouped[k][install] = struct{}{}
	}
	if err := vrows.Err(); err != nil {
		vrows.Close()
		return nil, err
	}
	vrows.Close()
	sort.SliceStable(order, func(i, j int) bool {
		// newest first: (version_key, family=="kotlin") descending
		cmp := apputil.CompareVersionKeys(apputil.VersionKey(order[i].version), apputil.VersionKey(order[j].version))
		if cmp != 0 {
			return cmp > 0
		}
		return (order[i].family == "kotlin") && (order[j].family != "kotlin")
	})
	for _, k := range order {
		rep.Versions = append(rep.Versions, VersionRow{Version: k.version, Family: k.family, Installs: len(grouped[k])})
	}

	buckets := map[string]map[string]int64{}
	for _, c := range rep.Counts {
		if buckets[c.Target] == nil {
			buckets[c.Target] = map[string]int64{}
		}
		buckets[c.Target][c.Event] = c.N
	}
	eps := append([]string(nil), Endpoints...)
	sort.Strings(eps)
	for _, ep := range eps {
		b := buckets[ep]
		success, failed := b["sync_ok"], b["sync_fail"]
		rate := "—"
		if success+failed > 0 {
			rate = fmt.Sprintf("%.1f%%", 100*float64(success)/float64(success+failed))
		}
		rep.Rates = append(rep.Rates, RateRow{
			Endpoint: ep, LoginOK: b["login_ok"], LoginFail: b["login_fail"],
			SyncOK: success, SyncFail: failed, Rate: rate,
		})
	}
	return rep, nil
}
