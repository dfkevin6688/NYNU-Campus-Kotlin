package database

import (
	"database/sql"
	"errors"
	"strings"

	sqlite "modernc.org/sqlite"
	sqlite3 "modernc.org/sqlite/lib"
)

// PoolStats is a JSON-safe snapshot of one database/sql connection pool.
type PoolStats struct {
	MaxOpen           int     `json:"max_open"`
	Open              int     `json:"open"`
	InUse             int     `json:"in_use"`
	Idle              int     `json:"idle"`
	WaitCount         int64   `json:"wait_count"`
	WaitDurationMs    float64 `json:"wait_duration_ms"`
	MaxIdleClosed     int64   `json:"max_idle_closed"`
	MaxIdleTimeClosed int64   `json:"max_idle_time_closed"`
	MaxLifetimeClosed int64   `json:"max_lifetime_closed"`
}

// Stats holds read/write pool statistics for the SQLite database.
type Stats struct {
	Read  PoolStats `json:"read"`
	Write PoolStats `json:"write"`
}

func poolStats(s sql.DBStats) PoolStats {
	return PoolStats{
		MaxOpen: s.MaxOpenConnections, Open: s.OpenConnections, InUse: s.InUse, Idle: s.Idle,
		WaitCount: s.WaitCount, WaitDurationMs: float64(s.WaitDuration.Microseconds()) / 1000.0,
		MaxIdleClosed: s.MaxIdleClosed, MaxIdleTimeClosed: s.MaxIdleTimeClosed, MaxLifetimeClosed: s.MaxLifetimeClosed,
	}
}

// PoolStats returns read/write connection pool usage from database/sql.
func (d *DB) PoolStats() Stats {
	return Stats{Read: poolStats(d.read.Stats()), Write: poolStats(d.write.Stats())}
}

// ConflictCounts returns SQLITE_BUSY and SQLITE_LOCKED error totals observed
// by the read/write transaction wrappers since process start.
func (d *DB) ConflictCounts() (busy, locked int64) {
	return d.busyCount.Load(), d.lockedCount.Load()
}

func (d *DB) noteErr(err error) {
	if err == nil {
		return
	}
	var se *sqlite.Error
	if errors.As(err, &se) {
		code := se.Code() & 0xff
		switch code {
		case sqlite3.SQLITE_BUSY:
			d.busyCount.Add(1)
			return
		case sqlite3.SQLITE_LOCKED:
			d.lockedCount.Add(1)
			return
		}
	}
	msg := strings.ToLower(err.Error())
	switch {
	case strings.Contains(msg, "sqlite_locked"):
		d.lockedCount.Add(1)
	case strings.Contains(msg, "sqlite_busy"), strings.Contains(msg, "database is locked"),
		strings.Contains(msg, "database table is locked"), strings.Contains(msg, "database schema is locked"):
		d.busyCount.Add(1)
	}
}
