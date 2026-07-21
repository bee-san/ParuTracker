package main

import (
	"context"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"net/url"
	"os"
	"os/signal"
	"path/filepath"
	"syscall"
	"time"

	"github.com/jackc/pgx/v5/pgxpool"

	"github.com/bee-san/ParuTracker/server/internal/auth"
	"github.com/bee-san/ParuTracker/server/internal/platform/backup"
	"github.com/bee-san/ParuTracker/server/internal/platform/config"
	"github.com/bee-san/ParuTracker/server/internal/platform/database"
	"github.com/bee-san/ParuTracker/server/internal/platform/httpserver"
	"github.com/bee-san/ParuTracker/server/internal/platform/logging"
	"github.com/bee-san/ParuTracker/server/internal/platform/metrics"
	"github.com/bee-san/ParuTracker/server/internal/platform/migrations"
)

var version = "dev"

type command struct {
	stdout io.Writer
	stderr io.Writer
}

func main() {
	cmd := command{stdout: os.Stdout, stderr: os.Stderr}
	if err := cmd.run(os.Args[1:]); err != nil {
		_, _ = fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
}

func (c command) run(args []string) error {
	if len(args) == 0 {
		return errors.New("usage: parutracker <serve|admin|healthcheck|version>")
	}
	switch args[0] {
	case "serve":
		return c.serve()
	case "admin":
		return c.admin(args[1:])
	case "healthcheck":
		return c.healthcheck(args[1:])
	case "version":
		_, err := fmt.Fprintln(c.stdout, version)
		return err
	default:
		return fmt.Errorf("unknown command %q", args[0])
	}
}

func (c command) serve() error {
	cfg, err := config.Load()
	if err != nil {
		return fmt.Errorf("configuration: %w", err)
	}
	logger := logging.New(c.stderr, cfg.LogLevel)
	slog.SetDefault(logger)
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()

	pool, runner, err := openDatabase(ctx, cfg)
	if err != nil {
		return err
	}
	defer pool.Close()
	httpMetrics := metrics.New(pool)
	domain, err := newDomainRuntime(pool, cfg, httpMetrics)
	if err != nil {
		return err
	}
	domain.Start(ctx, logger)
	server := httpserver.New(httpserver.Dependencies{
		Config:    cfg,
		Logger:    logger,
		Readiness: runner,
		Metrics:   httpMetrics,
		Routes:    domain,
	})
	logger.Info("server starting",
		"listen_addr", cfg.ListenAddr,
		"public_url", cfg.PublicURL.String(),
		"version", version,
	)
	if err := server.ListenAndServe(ctx); err != nil {
		return fmt.Errorf("serve HTTP: %w", err)
	}
	logger.Info("server stopped")
	return nil
}

func (c command) admin(args []string) error {
	if len(args) == 0 {
		return errors.New("usage: parutracker admin <enrollment|backup|restore>")
	}
	switch args[0] {
	case "enrollment":
		return c.adminEnrollment(args[1:])
	case "backup":
		return c.adminBackup(args[1:])
	case "restore":
		return c.adminRestore(args[1:])
	default:
		return fmt.Errorf("unknown admin command %q", args[0])
	}
}

func (c command) adminEnrollment(args []string) error {
	if len(args) == 0 || args[0] != "create" {
		return errors.New("usage: parutracker admin enrollment create --display-name NAME [--timezone UTC] [--ttl 15m]")
	}
	flags := flag.NewFlagSet("admin enrollment create", flag.ContinueOnError)
	flags.SetOutput(c.stderr)
	displayName := flags.String("display-name", "", "display name for the user being enrolled")
	timezone := flags.String("timezone", "UTC", "IANA timezone for the user")
	ttl := flags.Duration("ttl", 15*time.Minute, "code validity period")
	if err := flags.Parse(args[1:]); err != nil {
		return err
	}
	if *displayName == "" || flags.NArg() != 0 {
		return errors.New("usage: parutracker admin enrollment create --display-name NAME [--timezone UTC] [--ttl 15m]")
	}
	cfg, err := config.Load()
	if err != nil {
		return fmt.Errorf("configuration: %w", err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), cfg.DBConnectTimeout+cfg.MigrationLockTimeout)
	defer cancel()
	pool, _, err := openDatabase(ctx, cfg)
	if err != nil {
		return err
	}
	defer pool.Close()
	enrollment, err := auth.NewService(auth.NewPostgresRepository(pool)).
		CreateEnrollment(ctx, *displayName, *timezone, *ttl)
	if err != nil {
		return err
	}
	output := struct {
		auth.Enrollment
		ServerURL     string `json:"server_url"`
		EnrollmentURI string `json:"enrollment_uri"`
	}{
		Enrollment:    enrollment,
		ServerURL:     cfg.PublicURL.String(),
		EnrollmentURI: enrollmentURI(cfg.PublicURL, enrollment.Code),
	}
	encoder := json.NewEncoder(c.stdout)
	encoder.SetIndent("", "  ")
	return encoder.Encode(output)
}

func enrollmentURI(serverURL *url.URL, code string) string {
	query := make(url.Values, 3)
	query.Set("v", "1")
	query.Set("server", serverURL.String())
	query.Set("code", code)
	return (&url.URL{
		Scheme:   "parutracker",
		Host:     "enroll",
		RawQuery: query.Encode(),
	}).String()
}

func (c command) adminBackup(args []string) error {
	flags := flag.NewFlagSet("admin backup", flag.ContinueOnError)
	flags.SetOutput(c.stderr)
	output := flags.String("output", "", "path for the PostgreSQL custom-format backup")
	if err := flags.Parse(args); err != nil {
		return err
	}
	if *output == "" || flags.NArg() != 0 {
		return errors.New("usage: parutracker admin backup --output PATH")
	}
	cfg, err := config.Load()
	if err != nil {
		return fmt.Errorf("configuration: %w", err)
	}
	ctx, cancel := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer cancel()
	manifest, err := backup.Create(ctx, cfg.DatabaseURL, filepath.Clean(*output), version)
	if err != nil {
		return err
	}
	return json.NewEncoder(c.stdout).Encode(manifest)
}

func (c command) adminRestore(args []string) error {
	flags := flag.NewFlagSet("admin restore", flag.ContinueOnError)
	flags.SetOutput(c.stderr)
	input := flags.String("input", "", "path to the PostgreSQL custom-format backup")
	confirm := flags.Bool("confirm-fresh-database", false, "confirm that the target is a fresh empty database")
	if err := flags.Parse(args); err != nil {
		return err
	}
	if *input == "" || !*confirm || flags.NArg() != 0 {
		return errors.New("usage: parutracker admin restore --input PATH --confirm-fresh-database")
	}
	cfg, err := config.Load()
	if err != nil {
		return fmt.Errorf("configuration: %w", err)
	}
	ctx, cancel := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer cancel()
	return backup.Restore(ctx, cfg.DatabaseURL, filepath.Clean(*input))
}

func (c command) healthcheck(args []string) error {
	flags := flag.NewFlagSet("healthcheck", flag.ContinueOnError)
	flags.SetOutput(c.stderr)
	rawURL := flags.String("url", "http://127.0.0.1:8080/healthz", "probe URL")
	timeout := flags.Duration("timeout", 3*time.Second, "probe timeout")
	if err := flags.Parse(args); err != nil {
		return err
	}
	client := &http.Client{Timeout: *timeout}
	request, err := http.NewRequestWithContext(context.Background(), http.MethodGet, *rawURL, nil)
	if err != nil {
		return fmt.Errorf("create health request: %w", err)
	}
	response, err := client.Do(request)
	if err != nil {
		return fmt.Errorf("health request failed: %w", err)
	}
	defer response.Body.Close()
	_, _ = io.Copy(io.Discard, io.LimitReader(response.Body, 64<<10))
	if response.StatusCode < 200 || response.StatusCode >= 300 {
		return fmt.Errorf("health request returned HTTP %d", response.StatusCode)
	}
	return nil
}

func openDatabase(ctx context.Context, cfg config.Config) (*pgxpool.Pool, *migrations.Runner, error) {
	pool, err := database.Open(ctx, cfg)
	if err != nil {
		return nil, nil, err
	}
	runner, err := migrations.New(pool, os.DirFS(cfg.MigrationsDir), cfg.MigrationLockTimeout)
	if err != nil {
		pool.Close()
		return nil, nil, fmt.Errorf("load migrations: %w", err)
	}
	if err := runner.Run(ctx); err != nil {
		pool.Close()
		return nil, nil, fmt.Errorf("run migrations: %w", err)
	}
	return pool, runner, nil
}
