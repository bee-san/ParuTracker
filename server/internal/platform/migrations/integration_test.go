package migrations

import (
	"context"
	"os"
	"testing"
	"time"

	"github.com/jackc/pgx/v5/pgxpool"
)

func TestRunnerAgainstPostGIS(t *testing.T) {
	databaseURL := os.Getenv("PARUTRACKER_TEST_DATABASE_URL")
	if databaseURL == "" {
		t.Skip("PARUTRACKER_TEST_DATABASE_URL is not set")
	}
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Minute)
	defer cancel()
	pool, err := pgxpool.New(ctx, databaseURL)
	if err != nil {
		t.Fatal(err)
	}
	defer pool.Close()
	runner, err := New(pool, os.DirFS("../../../db/migrations"), time.Minute)
	if err != nil {
		t.Fatal(err)
	}
	if err := runner.Run(ctx); err != nil {
		t.Fatalf("first Run() error = %v", err)
	}
	if err := runner.Run(ctx); err != nil {
		t.Fatalf("idempotent Run() error = %v", err)
	}
	if err := runner.Check(ctx); err != nil {
		t.Fatalf("Check() error = %v", err)
	}
	var applied int
	if err := pool.QueryRow(ctx, "SELECT count(*) FROM parutracker_schema_migrations").Scan(&applied); err != nil {
		t.Fatal(err)
	}
	if applied != len(runner.migrations) {
		t.Fatalf("applied migrations = %d, want %d", applied, len(runner.migrations))
	}
}
