// Command seed validates and imports a cat seed JSON file into a fresh Go database.
package main

import (
	"context"
	"encoding/json"
	"flag"
	"fmt"
	"os"
	"time"

	"nynu-campus/server-go/internal/catsseed"
	"nynu-campus/server-go/internal/database"
)

func printJSON(v any) {
	raw, _ := json.MarshalIndent(v, "", " ")
	fmt.Println(string(raw))
}

func main() {
	dbPath := flag.String("db", envOr("NYNU_DB", "data/service.sqlite3"), "SQLite database path")
	seedPath := flag.String("seed", "", "path to the cat seed JSON file")
	expected := flag.Int("expected-count", 0, "require the seed to contain exactly N cats")
	statusOnly := flag.Bool("status", false, "print seed/import status for the database and exit")
	flag.Parse()

	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Minute)
	defer cancel()
	db, err := database.Open(ctx, *dbPath)
	if err != nil {
		fmt.Fprintln(os.Stderr, "open database:", err)
		os.Exit(1)
	}
	defer db.Close()

	if *statusOnly {
		rep, serr := catsseed.Status(ctx, db)
		if serr != nil {
			fmt.Fprintln(os.Stderr, "seed status failed:", serr)
			os.Exit(1)
		}
		printJSON(rep)
		if rep.Cats == 0 {
			os.Exit(2)
		}
		return
	}
	if *seedPath == "" {
		fmt.Fprintln(os.Stderr, "usage: nynu-campus-seed --db <path> --seed <seed.json> [--expected-count N] | --status")
		os.Exit(2)
	}
	if _, merr := database.Migrate(ctx, db); merr != nil {
		fmt.Fprintln(os.Stderr, "migrate failed:", merr)
		os.Exit(1)
	}
	seed, fileSHA, err := catsseed.ParseFile(*seedPath)
	if err != nil {
		fmt.Fprintln(os.Stderr, "seed validation failed:", err)
		os.Exit(1)
	}
	rep, err := catsseed.Import(ctx, db, seed, fileSHA, catsseed.ImportOptions{
		ExpectedCount: *expected,
		Now:           time.Now().Format("2006-01-02T15:04:05-07:00"),
	})
	if err != nil {
		fmt.Fprintln(os.Stderr, "seed import failed:", err)
		os.Exit(1)
	}
	printJSON(rep)
	if rep.AlreadyApplied {
		fmt.Fprintln(os.Stderr, "seed already applied; no rows were modified")
	}
}

func envOr(key, fallback string) string {
	if v := os.Getenv(key); v != "" {
		return v
	}
	return fallback
}
