package processor

import (
	"context"
	"crypto/sha256"
	"os"
	"testing"
	"time"

	"github.com/jackc/pgx/v5/pgxpool"

	"github.com/bee-san/ParuTracker/server/internal/platform/migrations"
)

func TestPostgresProcessorRebuildAndManualPreservation(t *testing.T) {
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

	var userID, deviceID string
	if err := pool.QueryRow(ctx, `
		INSERT INTO users (display_name, timezone)
		VALUES ('processor integration', 'UTC')
		RETURNING id
	`).Scan(&userID); err != nil {
		t.Fatal(err)
	}
	cleanupCtx := context.Background()
	defer func() { _, _ = pool.Exec(cleanupCtx, `DELETE FROM users WHERE id = $1`, userID) }()
	tokenHash := sha256.Sum256([]byte(userID))
	if err := pool.QueryRow(ctx, `
		INSERT INTO devices (
			user_id, name, platform, token_hash, token_prefix
		)
		VALUES ($1, 'integration phone', 'android', $2, 'ptest_1234')
		RETURNING id
	`, userID, tokenHash[:]).Scan(&deviceID); err != nil {
		t.Fatal(err)
	}

	base := time.Now().UTC().Add(-2 * time.Hour).Truncate(time.Second)
	for i, longitude := range []float64{0, .00001, -.00001} {
		capturedAt := base.Add(time.Duration(i) * 5 * time.Minute)
		if _, err := pool.Exec(ctx, `
			INSERT INTO location_samples (
				id, user_id, device_id, captured_at, position, accuracy_m,
				activity_type, activity_confidence, activity_source
			)
			VALUES (
				gen_random_uuid(), $1, $2, $3,
				ST_SetSRID(ST_MakePoint($4, 52), 4326)::geography,
				5, 'stationary', .9, 'client_activity'
			)
		`, userID, deviceID, capturedAt, longitude); err != nil {
			t.Fatal(err)
		}
	}

	firstJob := enqueueIntegrationRebuild(t, ctx, pool, userID, base, base.Add(10*time.Minute))
	worker := New(pool)
	processed, err := worker.ProcessOne(ctx)
	if err != nil || !processed {
		t.Fatalf("first ProcessOne() = %v, %v", processed, err)
	}
	assertJobStatus(t, ctx, pool, firstJob, "succeeded", 1)

	var rawCount, trackCount, segmentCount, visitCount, watermarkCount int
	for query, target := range map[string]*int{
		`SELECT count(*) FROM location_samples WHERE user_id = $1`:                                      &rawCount,
		`SELECT count(*) FROM tracks WHERE user_id = $1`:                                                &trackCount,
		`SELECT count(*) FROM track_segments s JOIN tracks t ON t.id = s.track_id WHERE t.user_id = $1`: &segmentCount,
		`SELECT count(*) FROM visits WHERE user_id = $1`:                                                &visitCount,
		`SELECT count(*) FROM derivation_watermarks WHERE user_id = $1`:                                 &watermarkCount,
	} {
		if err := pool.QueryRow(ctx, query, userID).Scan(target); err != nil {
			t.Fatal(err)
		}
	}
	if rawCount != 3 || trackCount != 1 || segmentCount < 1 || visitCount != 1 || watermarkCount != 5 {
		t.Fatalf(
			"counts raw=%d tracks=%d segments=%d visits=%d watermarks=%d",
			rawCount, trackCount, segmentCount, visitCount, watermarkCount,
		)
	}

	var segmentID, visitID string
	if err := pool.QueryRow(ctx, `
		SELECT segment.id
		FROM track_segments segment
		JOIN tracks track ON track.id = segment.track_id
		WHERE track.user_id = $1
		ORDER BY segment.started_at
		LIMIT 1
	`, userID).Scan(&segmentID); err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, `
		INSERT INTO activity_corrections (
			track_segment_id, corrected_activity, user_id
		)
		VALUES ($1, 'walking', $2)
	`, segmentID, userID); err != nil {
		t.Fatal(err)
	}
	if err := pool.QueryRow(ctx, `
		UPDATE visits
		SET status = 'confirmed',
		    manual_override = true,
		    manually_edited_at = clock_timestamp()
		WHERE user_id = $1
		RETURNING id
	`, userID).Scan(&visitID); err != nil {
		t.Fatal(err)
	}

	secondJob := enqueueIntegrationRebuild(t, ctx, pool, userID, base, base.Add(10*time.Minute))
	processed, err = worker.ProcessOne(ctx)
	if err != nil || !processed {
		t.Fatalf("second ProcessOne() = %v, %v", processed, err)
	}
	assertJobStatus(t, ctx, pool, secondJob, "succeeded", 1)

	var correctedActivity, visitStatus string
	var correctionAttached, manualOverride bool
	if err := pool.QueryRow(ctx, `
		SELECT correction.track_segment_id IS NOT NULL,
		       correction.corrected_activity
		FROM activity_corrections correction
		WHERE correction.user_id = $1
		  AND correction.reverted_at IS NULL
	`, userID).Scan(&correctionAttached, &correctedActivity); err != nil {
		t.Fatal(err)
	}
	if err := pool.QueryRow(ctx, `
		SELECT status, manual_override
		FROM visits
		WHERE id = $1
	`, visitID).Scan(&visitStatus, &manualOverride); err != nil {
		t.Fatal(err)
	}
	if !correctionAttached || correctedActivity != "walking" {
		t.Fatalf("correction attached=%v activity=%q", correctionAttached, correctedActivity)
	}
	if visitStatus != "confirmed" || !manualOverride {
		t.Fatalf("visit status=%q manual=%v", visitStatus, manualOverride)
	}
	if err := pool.QueryRow(ctx,
		`SELECT count(*) FROM location_samples WHERE user_id = $1`,
		userID,
	).Scan(&rawCount); err != nil {
		t.Fatal(err)
	}
	if rawCount != 3 {
		t.Fatalf("raw samples after rebuild = %d", rawCount)
	}

	retryJob := enqueueIntegrationRebuild(t, ctx, pool, userID, base, base)
	store := NewPostgresStore(pool)
	claimed, err := store.Claim(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if claimed.ID != retryJob || claimed.Attempts != 1 {
		t.Fatalf("claimed retry job = %#v", claimed)
	}
	retryAt := time.Now().UTC().Add(time.Minute).Truncate(time.Microsecond)
	if err := store.Retry(ctx, claimed, retryAt, "integration_retry"); err != nil {
		t.Fatal(err)
	}
	var retryStatus, retryCode string
	var attempts int
	var availableAt time.Time
	if err := pool.QueryRow(ctx, `
		SELECT status, attempts, available_at, error_code
		FROM derivation_rebuilds
		WHERE id = $1
	`, retryJob).Scan(&retryStatus, &attempts, &availableAt, &retryCode); err != nil {
		t.Fatal(err)
	}
	if retryStatus != "queued" || attempts != 1 || retryCode != "integration_retry" ||
		!availableAt.Equal(retryAt) {
		t.Fatalf(
			"retry status=%q attempts=%d available=%v code=%q",
			retryStatus, attempts, availableAt, retryCode,
		)
	}
	if _, err := pool.Exec(ctx,
		`UPDATE derivation_rebuilds SET available_at = clock_timestamp() WHERE id = $1`,
		retryJob,
	); err != nil {
		t.Fatal(err)
	}
	claimed, err = store.Claim(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if claimed.ID != retryJob || claimed.Attempts != 2 {
		t.Fatalf("reclaimed retry job = %#v", claimed)
	}
	if err := store.Fail(ctx, claimed, "integration_failure"); err != nil {
		t.Fatal(err)
	}
	assertJobStatus(t, ctx, pool, retryJob, "failed", 2)
}

func enqueueIntegrationRebuild(
	t *testing.T,
	ctx context.Context,
	pool *pgxpool.Pool,
	userID string,
	from, to time.Time,
) string {
	t.Helper()
	var id string
	if err := pool.QueryRow(ctx, `
		INSERT INTO derivation_rebuilds (
			user_id, from_at, to_at, pipelines, reason
		)
		VALUES (
			$1, $2, $3,
			ARRAY['anomaly', 'tracks', 'activity', 'visits', 'places']::text[],
			'manual_request'
		)
		RETURNING id
	`, userID, from, to).Scan(&id); err != nil {
		t.Fatal(err)
	}
	return id
}

func assertJobStatus(
	t *testing.T,
	ctx context.Context,
	pool *pgxpool.Pool,
	id, expected string,
	expectedAttempts int,
) {
	t.Helper()
	var status string
	var attempts int
	if err := pool.QueryRow(ctx, `
		SELECT status, attempts
		FROM derivation_rebuilds
		WHERE id = $1
	`, id).Scan(&status, &attempts); err != nil {
		t.Fatal(err)
	}
	if status != expected || attempts != expectedAttempts {
		t.Fatalf("job %s status=%q attempts=%d", id, status, attempts)
	}
}
