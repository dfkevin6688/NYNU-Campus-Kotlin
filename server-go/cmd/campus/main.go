// Command campus runs the 南师一览 Go backend (HTTP API, admin console, HD map distribution).
package main

import (
	"context"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"log/slog"
	"net"
	"net/http"
	"os"
	"os/signal"
	"runtime/debug"
	"strings"
	"syscall"
	"time"

	"nynu-campus/server-go/internal/campusmap"
	"nynu-campus/server-go/internal/cats"
	"nynu-campus/server-go/internal/config"
	"nynu-campus/server-go/internal/database"
	"nynu-campus/server-go/internal/feedback"
	"nynu-campus/server-go/internal/httpapi"
	"nynu-campus/server-go/internal/media"
	"nynu-campus/server-go/internal/monitor"
	"nynu-campus/server-go/internal/update"
)

var version = "0.1.0-dev"
var buildTime = "unknown"

func main() {
	showVersion := flag.Bool("version", false, "print version and exit")
	showWebPInfo := flag.Bool("webp-info", false, "print the active WebP encoder backend as JSON and exit")
	migrate := flag.Bool("migrate", false, "apply pending database migrations before starting")
	flag.Parse()
	if *showVersion {
		fmt.Println("nynu-campus-go", version)
		return
	}
	webpInfo := media.WebPBackend()
	if *showWebPInfo {
		enc := json.NewEncoder(os.Stdout)
		enc.SetEscapeHTML(false)
		_ = enc.Encode(webpInfo)
		return
	}

	cfg, err := config.Load()
	if err != nil {
		fmt.Fprintln(os.Stderr, "configuration error:", err)
		os.Exit(2)
	}
	if cfg.MemoryLimitMB > 0 {
		debug.SetMemoryLimit(int64(cfg.MemoryLimitMB) << 20)
	}
	monitor.SetBuildInfo(version, buildTime)
	logger := newLogger(cfg)
	// Production always requires the native libwebp encoder. Any fallback
	// (including an accidentally packaged nodynamic build) is a hard startup
	// error so a low-memory host never silently uses the high-memory encoder.
	if cfg.IsProduction() && webpInfo.Fallback {
		logger.Error("native libwebp unavailable in production; refusing fallback to high-memory encoder",
			"build_tag", webpInfo.BuildTag, "dynamic_error", webpInfo.DynamicError)
		os.Exit(3)
	}
	if webpInfo.BuildTag == "dynamic-enabled" && webpInfo.Fallback {
		logger.Warn("native libwebp unavailable; fallback encoder limited to safe pixel cap",
			"build_tag", webpInfo.BuildTag, "dynamic_error", webpInfo.DynamicError,
			"fallback_safe_max_pixels", media.FallbackSafeMaxPixels)
	}

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()

	db, err := database.OpenOptions(ctx, cfg.DBPath, database.Options{
		ReadPoolMax: cfg.DBReadPoolMax, CacheKB: cfg.SQLiteCacheKB,
	})
	if err != nil {
		logger.Error("open database failed", "error", err)
		os.Exit(1)
	}
	defer db.Close()

	if *migrate {
		applied, merr := database.Migrate(ctx, db)
		if merr != nil {
			logger.Error("migrate failed", "error", merr)
			os.Exit(1)
		}
		if len(applied) > 0 {
			logger.Info("database migrated", "versions", applied)
		}
	}
	if err := database.VerifySchema(ctx, db); err != nil {
		logger.Error("database schema not ready; run the migrate command first", "error", err)
		os.Exit(1)
	}

	store := media.NewStore(cfg.CatDir, cfg.MediaBase, cfg.MediaWorkers, cfg.MaxDecodePixels)
	store.SetQueueLimit(cfg.MediaQueueLimit)
	catSvc := cats.NewService(db, store)
	fbSvc := feedback.NewService(db)
	updSvc := update.NewService(cfg.UpdateManifest, cfg.KotlinUpdateManifest)
	ident := campusmap.NewProvider(cfg.Env, cfg.HDIdentityProvider, cfg.HDTestMode, cfg.HDTestIdentityFile)

	srv := httpapi.NewServer(cfg, db, store, catSvc, fbSvc, updSvc, ident, logger)

	// Drain leftover media cleanup jobs after a restart (deferred deletion of
	// files from previously deleted photos).
	go func() {
		cctx, cancel := context.WithTimeout(ctx, 30*time.Second)
		defer cancel()
		if processed, next, derr := catSvc.DrainMediaCleanup(cctx); derr != nil {
			logger.Warn("media cleanup drain failed", "error", derr)
		} else if next > 0 {
			catSvc.ScheduleMediaCleanup(next)
		} else {
			_ = processed
		}
	}()

	httpSrv := &http.Server{
		Addr:              cfg.ListenAddr,
		Handler:           srv.Router(),
		ReadHeaderTimeout: cfg.ReadHeaderTimeout,
		ReadTimeout:       cfg.ReadTimeout,
		WriteTimeout:      cfg.WriteTimeout,
		IdleTimeout:       cfg.IdleTimeout,
		MaxHeaderBytes:    64 << 10,
		ErrorLog:          slog.NewLogLogger(logger.Handler(), slog.LevelWarn),
	}

	ln, err := net.Listen("tcp", cfg.ListenAddr)
	if err != nil {
		logger.Error("listen failed", "addr", cfg.ListenAddr, "error", err)
		os.Exit(1)
	}
	logger.Info("nynu-campus-go listening", "addr", ln.Addr().String(), "env", cfg.Env, "version", version,
		"db", cfg.DBPath, "cat_dir", cfg.CatDir, "rate_limit_disabled", cfg.RateLimitDisabled,
		"webp_backend", webpInfo.Mode, "webp_build_tag", webpInfo.BuildTag, "webp_fallback", webpInfo.Fallback,
		"media_workers", cfg.MediaWorkers, "max_decode_pixels", store.MaxDecodePixels(),
		"memory_limit_mb", cfg.MemoryLimitMB)
	if webpInfo.Fallback {
		logger.Warn("webp dynamic library unavailable; using transpiled Go encoder",
			"build_tag", webpInfo.BuildTag, "dynamic_error", webpInfo.DynamicError)
	}

	errCh := make(chan error, 1)
	go func() {
		if serr := httpSrv.Serve(ln); serr != nil && !errors.Is(serr, http.ErrServerClosed) {
			errCh <- serr
		}
		close(errCh)
	}()

	select {
	case <-ctx.Done():
		logger.Info("shutdown signal received")
	case serr := <-errCh:
		if serr != nil {
			logger.Error("http server error", "error", serr)
		}
	}

	catSvc.StopCleanup()
	shutdownCtx, cancel := context.WithTimeout(context.Background(), cfg.ShutdownTimeout)
	defer cancel()
	if err := httpSrv.Shutdown(shutdownCtx); err != nil {
		logger.Warn("graceful shutdown timed out", "error", err)
		_ = httpSrv.Close()
	}
	logger.Info("nynu-campus-go stopped")
}

func newLogger(cfg *config.Config) *slog.Logger {
	level := slog.LevelInfo
	switch strings.ToLower(cfg.LogLevel) {
	case "debug":
		level = slog.LevelDebug
	case "warn", "warning":
		level = slog.LevelWarn
	case "error":
		level = slog.LevelError
	}
	opts := &slog.HandlerOptions{Level: level}
	if cfg.IsProduction() {
		return slog.New(slog.NewJSONHandler(os.Stderr, opts))
	}
	return slog.New(slog.NewTextHandler(os.Stderr, opts))
}
