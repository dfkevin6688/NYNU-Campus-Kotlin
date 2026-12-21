// Command migrate applies the versioned SQL schema migrations to the Go database.
package main

import (
	"context"
	"flag"
	"fmt"
	"os"
	"time"

	"nynu-campus/server-go/internal/database"
)

func main() {
	dbPath := flag.String("db", envOr("NYNU_DB", "data/service.sqlite3"), "SQLite database path")
	statusOnly := flag.Bool("status", false, "print schema version and exit")
	flag.Parse()

	ctx, cancel := context.WithTimeout(context.Background(), 60*time.Second)
	defer cancel()
	db, err := database.Open(ctx, *dbPath)
	if err != nil {
		fmt.Fprintln(os.Stderr, "open database:", err)
		os.Exit(1)
	}
	defer db.Close()

	latest, err := database.LatestVersion()
	if err != nil {
		fmt.Fprintln(os.Stderr, "load migrations:", err)
		os.Exit(1)
	}
	if *statusOnly {
		cur, err := db.CurrentVersion(ctx)
		if err != nil {
			fmt.Fprintln(os.Stderr, "read schema version:", err)
			os.Exit(1)
		}
		fmt.Printf("database %s: schema version %d (latest %d)\n", *dbPath, cur, latest)
		return
	}
	applied, err := database.Migrate(ctx, db)
	if err != nil {
		fmt.Fprintln(os.Stderr, "migrate failed:", err)
		os.Exit(1)
	}
	if len(applied) == 0 {
		fmt.Printf("database %s already at schema version %d\n", *dbPath, latest)
		return
	}
	fmt.Printf("database %s migrated to schema version %d (applied %v)\n", *dbPath, latest, applied)
}

func envOr(key, fallback string) string {
	if v := os.Getenv(key); v != "" {
		return v
	}
	return fallback
}
