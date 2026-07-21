package deletion

import (
	"context"
	"errors"
	"os"
	"testing"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"

	"github.com/bee-san/ParuTracker/server/internal/auth"
	"github.com/bee-san/ParuTracker/server/internal/platform/migrations"
)

func TestPostgresRangeDeletionAndRebuildLifecycle(t *testing.T) {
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
		userID      = "018f5f8c-7f3b-7d1a-9a31-2b9979af3201"
		deviceID    = "018f5f8c-7f3b-7d1a-9a31-2b9979af3202"
		sampleIn    = "018f5f8c-7f3b-7d1a-9a31-2b9979af3203"
		sampleOut   = "018f5f8c-7f3b-7d1a-9a31-2b9979af3204"
		trackID     = "018f5f8c-7f3b-7d1a-9a31-2b9979af3205"
		segmentID   = "018f5f8c-7f3b-7d1a-9a31-2b9979af3206"
		placeID     = "018f5f8c-7f3b-7d1a-9a31-2b9979af3207"
		manualPlace = "018f5f8c-7f3b-7d1a-9a31-2b9979af3208"
		visitID     = "018f5f8c-7f3b-7d1a-9a31-2b9979af3209"
	)
	batch := &pgx.Batch{}
	batch.Queue(`INSERT INTO users (id, display_name) VALUES ($1, 'Deletion owner')`, userID)
	batch.Queue(`
		INSERT INTO devices (
			id, user_id, name, platform, token_hash, token_prefix
		) VALUES (
			$2, $1, 'Phone', 'android', decode(repeat('22', 32), 'hex'), 'delete01'
		)
	`, userID, deviceID)
	batch.Queue(`
		INSERT INTO location_samples (
			id, user_id, device_id, captured_at, position, accuracy_m
		) VALUES
			($3, $1, $2, '2026-07-21T10:00:00Z',
			 ST_SetSRID(ST_MakePoint(2.35, 48.85), 4326)::geography, 5),
			($4, $1, $2, '2026-07-22T10:00:00Z',
			 ST_SetSRID(ST_MakePoint(2.36, 48.86), 4326)::geography, 5)
	`, userID, deviceID, sampleIn, sampleOut)
	batch.Queue(`
		INSERT INTO tracks (
			id, user_id, started_at, ended_at, path, distance_m, duration_s,
			algorithm_version
		) VALUES (
			$2, $1, '2026-07-21T09:55:00Z', '2026-07-21T10:05:00Z',
			ST_GeomFromText('LINESTRING(2.35 48.85,2.351 48.851)', 4326),
			100, 600, 'integration'
		)
	`, userID, trackID)
	batch.Queue(`
		INSERT INTO track_segments (
			id, track_id, started_at, ended_at, path, distance_m, duration_s,
			activity, confidence, source, algorithm_version
		) VALUES (
			$2, $1, '2026-07-21T09:55:00Z', '2026-07-21T10:05:00Z',
			ST_GeomFromText('LINESTRING(2.35 48.85,2.351 48.851)', 4326),
			100, 600, 'walking', 0.9, 'server_inferred', 'integration'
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
		INSERT INTO places (
			id, user_id, name, center, source
		) VALUES
			($2, $1, 'Generated',
			 ST_SetSRID(ST_MakePoint(2.35, 48.85), 4326)::geography, 'geocoder'),
			($3, $1, 'Manual',
			 ST_SetSRID(ST_MakePoint(2.40, 48.90), 4326)::geography, 'manual')
	`, userID, placeID, manualPlace)
	batch.Queue(`
		INSERT INTO visits (
			id, user_id, place_id, started_at, ended_at, duration_s,
			center, radius_m, confidence, algorithm_version
		) VALUES (
			$3, $1, $2, '2026-07-21T09:50:00Z', '2026-07-21T10:10:00Z',
			1200, ST_SetSRID(ST_MakePoint(2.35, 48.85), 4326)::geography,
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
	service := NewService(repository)
	principal := auth.Principal{UserID: userID, DeviceID: deviceID}
	from := time.Date(2026, 7, 21, 9, 0, 0, 0, time.UTC)
	to := time.Date(2026, 7, 21, 11, 0, 0, 0, time.UTC)
	preview, err := service.Preview(
		ctx, principal, Scope{Kind: "range", From: &from, To: &to},
	)
	if err != nil {
		t.Fatal(err)
	}
	if preview.Counts.RawSamples != 1 || preview.Counts.Tracks != 1 ||
		preview.Counts.TrackSegments != 1 || preview.Counts.Visits != 1 ||
		preview.Counts.Places != 1 || preview.Counts.ActivityCorrections != 1 ||
		!preview.RebuildRequired {
		t.Fatalf("preview = %#v", preview)
	}
	job, err := service.Execute(ctx, principal, ExecuteRequest{
		PreviewToken: preview.PreviewToken,
		Scope:        Scope{Kind: "range", From: &from, To: &to},
		Confirmation: "DELETE",
	}, "integration-deletion-0001")
	if err != nil {
		t.Fatal(err)
	}
	if job.Status != "queued" || job.DeletedCounts.RawSamples != 0 {
		t.Fatalf("queued job exposed undeleted counts: %#v", job)
	}
	if _, err := service.Get(ctx, auth.Principal{
		UserID: "018f5f8c-7f3b-7d1a-9a31-2b9979af3299",
	}, job.ID); !errors.Is(err, ErrNotFound) {
		t.Fatalf("cross-owner get error = %v", err)
	}
	worker := NewWorker(repository)
	if processed, err := worker.ProcessOne(ctx); err != nil || !processed {
		t.Fatalf("delete process = %v, %v", processed, err)
	}
	job, err = service.Get(ctx, principal, job.ID)
	if err != nil {
		t.Fatal(err)
	}
	if job.Status != "rebuilding" {
		t.Fatalf("status after deletion = %#v", job)
	}
	if _, err := pool.Exec(ctx, `
		UPDATE derivation_rebuilds
		SET status = 'succeeded', started_at = created_at, completed_at = clock_timestamp()
		WHERE source_id = $1
	`, job.ID); err != nil {
		t.Fatal(err)
	}
	if processed, err := worker.ProcessOne(ctx); err != nil || !processed {
		t.Fatalf("reconcile process = %v, %v", processed, err)
	}
	job, err = service.Get(ctx, principal, job.ID)
	if err != nil {
		t.Fatal(err)
	}
	if job.Status != "completed" || job.CompletedAt == nil {
		t.Fatalf("completed job = %#v", job)
	}
	var samples, generatedPlaces, manualPlaces int
	if err := pool.QueryRow(ctx, `
		SELECT
			(SELECT count(*) FROM location_samples WHERE user_id = $1),
			(SELECT count(*) FROM places WHERE id = $2),
			(SELECT count(*) FROM places WHERE id = $3)
	`, userID, placeID, manualPlace).Scan(
		&samples, &generatedPlaces, &manualPlaces,
	); err != nil {
		t.Fatal(err)
	}
	if samples != 1 || generatedPlaces != 0 || manualPlaces != 1 {
		t.Fatalf("remaining samples/generated/manual = %d/%d/%d", samples, generatedPlaces, manualPlaces)
	}
}

func TestPostgresDeviceAllAndAccountDeletion(t *testing.T) {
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
	repository := NewPostgresRepository(pool)
	service := NewService(repository)
	worker := NewWorker(repository)

	const (
		deviceUser = "018f5f8c-7f3b-7d1a-9a31-2b9979af3301"
		deviceA    = "018f5f8c-7f3b-7d1a-9a31-2b9979af3302"
		deviceB    = "018f5f8c-7f3b-7d1a-9a31-2b9979af3303"
	)
	if _, err := pool.Exec(ctx,
		`INSERT INTO users (id, display_name) VALUES ($1, 'Device scope')`,
		deviceUser,
	); err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, `
		INSERT INTO devices (
			id, user_id, name, platform, token_hash, token_prefix
		) VALUES
			($2, $1, 'A', 'android', decode(repeat('31', 32), 'hex'), 'device31'),
			($3, $1, 'B', 'android', decode(repeat('32', 32), 'hex'), 'device32')
	`, deviceUser, deviceA, deviceB); err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, `
		INSERT INTO location_samples (
			id, user_id, device_id, captured_at, position, accuracy_m
		) VALUES
			('018f5f8c-7f3b-7d1a-9a31-2b9979af3304', $1, $2, '2026-07-20T10:00:00Z',
			 ST_SetSRID(ST_MakePoint(1, 1), 4326)::geography, 5),
			('018f5f8c-7f3b-7d1a-9a31-2b9979af3305', $1, $3, '2026-07-21T10:00:00Z',
			 ST_SetSRID(ST_MakePoint(2, 2), 4326)::geography, 5)
	`, deviceUser, deviceA, deviceB); err != nil {
		t.Fatal(err)
	}
	devicePreview, err := service.Preview(ctx, auth.Principal{
		UserID: deviceUser, DeviceID: deviceA,
	}, Scope{Kind: "device", DeviceID: stringPointer(deviceA)})
	if err != nil {
		t.Fatal(err)
	}
	if devicePreview.Counts.RawSamples != 1 || !devicePreview.RebuildRequired {
		t.Fatalf("device preview = %#v", devicePreview)
	}
	deviceJob, err := service.Execute(ctx, auth.Principal{
		UserID: deviceUser, DeviceID: deviceA,
	}, ExecuteRequest{
		PreviewToken: devicePreview.PreviewToken,
		Scope:        Scope{Kind: "device", DeviceID: stringPointer(deviceA)},
		Confirmation: "DELETE",
	}, "integration-device-deletion-0001")
	if err != nil {
		t.Fatal(err)
	}
	if processed, err := worker.ProcessOne(ctx); err != nil || !processed {
		t.Fatalf("device deletion = %v, %v", processed, err)
	}
	var remaining int
	if err := pool.QueryRow(ctx,
		`SELECT count(*) FROM location_samples WHERE user_id = $1`,
		deviceUser,
	).Scan(&remaining); err != nil || remaining != 1 {
		t.Fatalf("device remaining = %d, %v", remaining, err)
	}
	if _, err := pool.Exec(ctx, `
		UPDATE derivation_rebuilds
		SET status = 'succeeded', started_at = created_at, completed_at = clock_timestamp()
		WHERE source_id = $1
	`, deviceJob.ID); err != nil {
		t.Fatal(err)
	}
	if processed, err := worker.ProcessOne(ctx); err != nil || !processed {
		t.Fatalf("device reconciliation = %v, %v", processed, err)
	}

	const (
		allUser   = "018f5f8c-7f3b-7d1a-9a31-2b9979af3401"
		allDevice = "018f5f8c-7f3b-7d1a-9a31-2b9979af3402"
	)
	seedDeletionOwner(t, ctx, pool, allUser, allDevice, "41")
	if _, err := pool.Exec(ctx, `
		INSERT INTO places (user_id, name, center, source)
		VALUES (
			$1, 'Manual',
			ST_SetSRID(ST_MakePoint(3, 3), 4326)::geography, 'manual'
		)
	`, allUser); err != nil {
		t.Fatal(err)
	}
	allPrincipal := auth.Principal{UserID: allUser, DeviceID: allDevice}
	allPreview, err := service.Preview(
		ctx, allPrincipal, Scope{Kind: "all_location_data"},
	)
	if err != nil {
		t.Fatal(err)
	}
	if allPreview.Counts.RawSamples != 1 || allPreview.Counts.Places != 1 ||
		allPreview.RebuildRequired {
		t.Fatalf("all-location preview = %#v", allPreview)
	}
	allJob, err := service.Execute(ctx, allPrincipal, ExecuteRequest{
		PreviewToken: allPreview.PreviewToken,
		Scope:        Scope{Kind: "all_location_data"}, Confirmation: "DELETE",
	}, "integration-all-deletion-0001")
	if err != nil {
		t.Fatal(err)
	}
	if processed, err := worker.ProcessOne(ctx); err != nil || !processed {
		t.Fatalf("all-location deletion = %v, %v", processed, err)
	}
	allJob, err = service.Get(ctx, allPrincipal, allJob.ID)
	if err != nil || allJob.Status != "completed" {
		t.Fatalf("all-location job = %#v, %v", allJob, err)
	}

	const (
		accountUser   = "018f5f8c-7f3b-7d1a-9a31-2b9979af3501"
		accountDevice = "018f5f8c-7f3b-7d1a-9a31-2b9979af3502"
	)
	seedDeletionOwner(t, ctx, pool, accountUser, accountDevice, "51")
	accountPrincipal := auth.Principal{UserID: accountUser, DeviceID: accountDevice}
	accountPreview, err := service.Preview(
		ctx, accountPrincipal, Scope{Kind: "account"},
	)
	if err != nil {
		t.Fatal(err)
	}
	_, err = service.Execute(ctx, accountPrincipal, ExecuteRequest{
		PreviewToken: accountPreview.PreviewToken,
		Scope:        Scope{Kind: "account"}, Confirmation: "DELETE",
	}, "integration-account-deletion-0001")
	if err != nil {
		t.Fatal(err)
	}
	if processed, err := worker.ProcessOne(ctx); err != nil || !processed {
		t.Fatalf("account deletion = %v, %v", processed, err)
	}
	var users int
	if err := pool.QueryRow(ctx,
		`SELECT count(*) FROM users WHERE id = $1`,
		accountUser,
	).Scan(&users); err != nil || users != 0 {
		t.Fatalf("account users = %d, %v", users, err)
	}
}

func seedDeletionOwner(
	t *testing.T,
	ctx context.Context,
	pool *pgxpool.Pool,
	userID, deviceID, hashByte string,
) {
	t.Helper()
	if _, err := pool.Exec(ctx,
		`INSERT INTO users (id, display_name) VALUES ($1, 'Deletion scope')`,
		userID,
	); err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, `
		INSERT INTO devices (
			id, user_id, name, platform, token_hash, token_prefix
		) VALUES (
			$2, $1, 'Phone', 'android',
			decode(repeat($3, 32), 'hex'), 'scope' || $3
		)
	`, userID, deviceID, hashByte); err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, `
		INSERT INTO location_samples (
			id, user_id, device_id, captured_at, position, accuracy_m
		) VALUES (
			gen_random_uuid(), $1, $2, '2026-07-21T10:00:00Z',
			ST_SetSRID(ST_MakePoint(4, 4), 4326)::geography, 5
		)
	`, userID, deviceID); err != nil {
		t.Fatal(err)
	}
}

func stringPointer(value string) *string {
	return &value
}
