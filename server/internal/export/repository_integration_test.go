package exports

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"os"
	"testing"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"

	"github.com/bee-san/ParuTracker/server/internal/auth"
	"github.com/bee-san/ParuTracker/server/internal/platform/migrations"
)

func TestPostgresExportLifecycle(t *testing.T) {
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
	runner, err := migrations.New(pool, os.DirFS("../../db/migrations"), time.Minute)
	if err != nil {
		t.Fatal(err)
	}
	if err := runner.Run(ctx); err != nil {
		t.Fatal(err)
	}

	const (
		userID    = "018f5f8c-7f3b-7d1a-9a31-2b9979af3101"
		deviceID  = "018f5f8c-7f3b-7d1a-9a31-2b9979af3102"
		sampleID  = "018f5f8c-7f3b-7d1a-9a31-2b9979af3103"
		trackID   = "018f5f8c-7f3b-7d1a-9a31-2b9979af3104"
		segmentID = "018f5f8c-7f3b-7d1a-9a31-2b9979af3105"
		placeID   = "018f5f8c-7f3b-7d1a-9a31-2b9979af3106"
		visitID   = "018f5f8c-7f3b-7d1a-9a31-2b9979af3107"
	)
	batch := &pgx.Batch{}
	batch.Queue(`INSERT INTO users (id, display_name) VALUES ($1, 'Export owner')`, userID)
	batch.Queue(`
		INSERT INTO devices (
			id, user_id, name, platform, token_hash, token_prefix
		) VALUES (
			$2, $1, 'Phone', 'android', decode(repeat('11', 32), 'hex'), 'export01'
		)
	`, userID, deviceID)
	batch.Queue(`
		INSERT INTO location_samples (
			id, user_id, device_id, captured_at, position, accuracy_m, metadata
		) VALUES (
			$3, $1, $2, '2026-07-21T10:00:00Z',
			ST_SetSRID(ST_MakePoint(2.3522, 48.8566), 4326)::geography,
			5, '{"source":"integration"}'::jsonb
		)
	`, userID, deviceID, sampleID)
	batch.Queue(`
		INSERT INTO tracks (
			id, user_id, started_at, ended_at, path, distance_m, duration_s,
			algorithm_version
		) VALUES (
			$2, $1, '2026-07-21T09:55:00Z', '2026-07-21T10:05:00Z',
			ST_GeomFromText('LINESTRING(2.35 48.85,2.36 48.86)', 4326),
			1000, 600, 'integration'
		)
	`, userID, trackID)
	batch.Queue(`
		INSERT INTO track_segments (
			id, track_id, started_at, ended_at, path, distance_m, duration_s,
			activity, confidence, source, algorithm_version
		) VALUES (
			$2, $1, '2026-07-21T09:55:00Z', '2026-07-21T10:05:00Z',
			ST_GeomFromText('LINESTRING(2.35 48.85,2.36 48.86)', 4326),
			1000, 600, 'walking', 0.8, 'server_inferred', 'integration'
		)
	`, trackID, segmentID)
	batch.Queue(`
		INSERT INTO activity_corrections (
			track_segment_id, corrected_activity, user_id,
			segment_started_at, segment_ended_at
		) VALUES (
			$2, 'running', $1, '2026-07-21T09:55:00Z', '2026-07-21T10:05:00Z'
		)
	`, userID, segmentID)
	batch.Queue(`
		INSERT INTO places (id, user_id, name, center, source)
		VALUES (
			$2, $1, 'Cafe',
			ST_SetSRID(ST_MakePoint(2.3522, 48.8566), 4326)::geography,
			'manual'
		)
	`, userID, placeID)
	batch.Queue(`
		INSERT INTO visits (
			id, user_id, place_id, started_at, ended_at, duration_s,
			center, radius_m, confidence, algorithm_version
		) VALUES (
			$3, $1, $2, '2026-07-21T09:50:00Z', '2026-07-21T10:10:00Z',
			1200, ST_SetSRID(ST_MakePoint(2.3522, 48.8566), 4326)::geography,
			20, 0.9, 'integration'
		)
	`, userID, placeID, visitID)
	results := pool.SendBatch(ctx, batch)
	for range batch.Len() {
		if _, err := results.Exec(); err != nil {
			_ = results.Close()
			t.Fatal(err)
		}
	}
	if err := results.Close(); err != nil {
		t.Fatal(err)
	}

	repository := NewPostgresRepository(pool)
	store, err := NewDiskStore(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	service := NewService(repository, store)
	principal := auth.Principal{UserID: userID, DeviceID: deviceID}
	job, err := service.Create(ctx, principal, CreateRequest{
		Format: "geojson",
		Datasets: []string{
			"raw_samples", "tracks", "visits", "places", "corrections",
		},
	}, "integration-export-0001")
	if err != nil {
		t.Fatal(err)
	}
	if job.Status != "queued" {
		t.Fatalf("created status = %q", job.Status)
	}
	if _, err := service.Get(ctx, auth.Principal{
		UserID: "018f5f8c-7f3b-7d1a-9a31-2b9979af3199",
	}, job.ID); !errors.Is(err, ErrNotFound) {
		t.Fatalf("cross-owner get error = %v", err)
	}
	processed, err := NewWorker(repository, store, time.Hour).ProcessOne(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if !processed {
		t.Fatal("worker did not claim export")
	}
	job, err = service.Get(ctx, principal, job.ID)
	if err != nil {
		t.Fatal(err)
	}
	if job.Status != "completed" || job.Artifact == nil || len(job.Artifact.SHA256) != 64 {
		t.Fatalf("completed job = %#v", job)
	}
	download, err := service.Download(ctx, principal, job.ID)
	if err != nil {
		t.Fatal(err)
	}
	defer download.Body.Close()
	body, err := io.ReadAll(download.Body)
	if err != nil {
		t.Fatal(err)
	}
	var collection struct {
		Features []json.RawMessage `json:"features"`
	}
	if err := json.Unmarshal(body, &collection); err != nil || len(collection.Features) != 5 {
		t.Fatalf("artifact body invalid: %v, %s", err, body)
	}
	if _, err := pool.Exec(ctx,
		`UPDATE export_jobs SET expires_at = completed_at WHERE id = $1`,
		job.ID,
	); err != nil {
		t.Fatal(err)
	}
	if processed, err := NewWorker(repository, store, time.Hour).ProcessOne(ctx); err != nil || !processed {
		t.Fatalf("expiry process = %v, %v", processed, err)
	}
	if _, err := service.Download(ctx, principal, job.ID); !errors.Is(err, ErrExpired) {
		t.Fatalf("expired download error = %v", err)
	}
	if err := service.Delete(ctx, principal, job.ID, "integration-export-delete-0001"); err != nil {
		t.Fatal(err)
	}
}
