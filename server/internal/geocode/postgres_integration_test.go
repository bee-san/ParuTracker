package geocode

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"net/http/httptest"
	"os"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"

	"github.com/bee-san/ParuTracker/server/internal/platform/migrations"
)

func TestPlaceGeocodingMigrationUpDownPostGIS(t *testing.T) {
	pool, ctx := geocodingIntegrationPool(t)
	up, down := placeGeocodingMigration(t)
	tx, err := pool.Begin(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer func() { _ = tx.Rollback(context.Background()) }()

	if _, err := tx.Exec(ctx, down); err != nil {
		t.Fatalf("execute down migration: %v", err)
	}
	var tableName *string
	if err := tx.QueryRow(
		ctx, `SELECT to_regclass('place_geocoding_jobs')::text`,
	).Scan(&tableName); err != nil {
		t.Fatal(err)
	}
	if tableName != nil {
		t.Fatalf("down migration left table %q", *tableName)
	}
	if _, err := tx.Exec(ctx, up); err != nil {
		t.Fatalf("execute up migration: %v", err)
	}
	var triggerCount int
	if err := tx.QueryRow(ctx, `
		SELECT count(*)
		FROM pg_trigger
		WHERE tgrelid = 'place_geocoding_jobs'::regclass
		  AND tgname = 'place_geocoding_jobs_set_updated_at'
		  AND NOT tgisinternal
	`).Scan(&triggerCount); err != nil {
		t.Fatal(err)
	}
	if triggerCount != 1 {
		t.Fatalf("up migration trigger count = %d", triggerCount)
	}
}

func TestPlaceGeocodingMigrationHasUpAndDown(t *testing.T) {
	up, down := placeGeocodingMigration(t)
	if !strings.Contains(up, "CREATE TABLE place_geocoding_jobs") ||
		!strings.Contains(down, "DROP TABLE IF EXISTS place_geocoding_jobs") {
		t.Fatal("migration directions do not create and remove the geocoding queue")
	}
}

func TestPostgresGeocodingEnqueueApplyAndCache(t *testing.T) {
	pool, ctx := geocodingIntegrationPool(t)
	userID := insertGeocodingUser(t, ctx, pool)
	defer deleteGeocodingUser(userID, pool)
	placeIDs := insertClusterPlaces(t, ctx, pool, userID, 2, 2.3522, 48.8566)

	queued, err := EnqueuePlaces(ctx, pool, placeIDs)
	if err != nil {
		t.Fatal(err)
	}
	duplicate, err := EnqueuePlaces(ctx, pool, placeIDs)
	if err != nil {
		t.Fatal(err)
	}
	if queued != 2 || duplicate != 0 {
		t.Fatalf("enqueue rows = %d then %d", queued, duplicate)
	}

	var providerCalls atomic.Int32
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		providerCalls.Add(1)
		w.Header().Set("Content-Type", "application/json")
		_, _ = w.Write([]byte(
			`{"features":[{"properties":{"name":"Cafe Central","city":"Paris","country":"France","osm_key":"amenity","osm_value":"cafe"}}]}`,
		))
	}))
	defer server.Close()
	provider, err := NewPhoton(server.URL, "ParuTracker integration", server.Client())
	if err != nil {
		t.Fatal(err)
	}
	worker := NewWorker(
		pool,
		NewService(provider, NewMemoryCache(time.Hour, 10), nil),
	)
	for range 2 {
		processed, err := worker.ProcessOne(ctx)
		if err != nil || !processed {
			t.Fatalf("ProcessOne() = %v, %v", processed, err)
		}
	}
	if providerCalls.Load() != 1 {
		t.Fatalf("provider calls = %d, want 1 cache miss", providerCalls.Load())
	}

	rows, err := pool.Query(ctx, `
		SELECT place.name,
		       place.category,
		       place.source,
		       place.geocoder_payload->>'provider',
		       place.geocoder_payload->>'attribution',
		       place.geocoder_payload->'payload'->'features'->0
		           ->'properties'->>'name',
		       job.status,
		       job.attempts
		FROM places place
		JOIN place_geocoding_jobs job ON job.place_id = place.id
		WHERE place.id = ANY($1::uuid[])
		ORDER BY place.id
	`, placeIDs)
	if err != nil {
		t.Fatal(err)
	}
	defer rows.Close()
	count := 0
	for rows.Next() {
		var name, category, source, providerName, attribution, payloadName, status string
		var attempts int
		if err := rows.Scan(
			&name, &category, &source, &providerName, &attribution,
			&payloadName, &status, &attempts,
		); err != nil {
			t.Fatal(err)
		}
		if name != "Cafe Central" || category != "food" ||
			source != "geocoder" || providerName != "photon" ||
			!strings.Contains(attribution, "OpenStreetMap") ||
			payloadName != "Cafe Central" || status != "succeeded" ||
			attempts != 1 {
			t.Fatalf(
				"applied row name=%q category=%q source=%q provider=%q attribution=%q payload=%q status=%q attempts=%d",
				name, category, source, providerName, attribution,
				payloadName, status, attempts,
			)
		}
		count++
	}
	if err := rows.Err(); err != nil {
		t.Fatal(err)
	}
	if count != 2 {
		t.Fatalf("applied place count = %d", count)
	}
}

func TestPostgresGeocodingRetryIsDelayed(t *testing.T) {
	pool, ctx := geocodingIntegrationPool(t)
	userID := insertGeocodingUser(t, ctx, pool)
	defer deleteGeocodingUser(userID, pool)
	placeIDs := insertClusterPlaces(t, ctx, pool, userID, 1, -0.1276, 51.5072)
	if _, err := EnqueuePlaces(ctx, pool, placeIDs); err != nil {
		t.Fatal(err)
	}

	var providerCalls atomic.Int32
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		if providerCalls.Add(1) == 1 {
			http.Error(w, "limited", http.StatusTooManyRequests)
			return
		}
		_, _ = w.Write([]byte(
			`{"features":[{"properties":{"name":"Recovered Place","osm_key":"place","osm_value":"house"}}]}`,
		))
	}))
	defer server.Close()
	provider, err := NewPhoton(server.URL, "ParuTracker integration", server.Client())
	if err != nil {
		t.Fatal(err)
	}
	config := DefaultWorkerConfig()
	config.RetryBase = 500 * time.Millisecond
	config.RetryMaximum = 500 * time.Millisecond
	worker := NewWorker(
		pool,
		NewService(provider, nil, nil),
		WithWorkerConfig(config),
	)
	before := time.Now().UTC()
	processed, err := worker.ProcessOne(ctx)
	if err != nil || !processed {
		t.Fatalf("first ProcessOne() = %v, %v", processed, err)
	}
	var status, code string
	var attempts int
	var availableAt time.Time
	if err := pool.QueryRow(ctx, `
		SELECT status, attempts, available_at, error_code
		FROM place_geocoding_jobs
		WHERE place_id = $1
	`, placeIDs[0]).Scan(&status, &attempts, &availableAt, &code); err != nil {
		t.Fatal(err)
	}
	if status != "queued" || attempts != 1 || code != "rate_limited" ||
		availableAt.Before(before.Add(400*time.Millisecond)) {
		t.Fatalf(
			"retry status=%q attempts=%d available=%v code=%q",
			status, attempts, availableAt, code,
		)
	}
	processed, err = worker.ProcessOne(ctx)
	if err != nil || processed {
		t.Fatalf("immediate ProcessOne() = %v, %v", processed, err)
	}
	if providerCalls.Load() != 1 {
		t.Fatalf("provider calls before retry availability = %d", providerCalls.Load())
	}
	timer := time.NewTimer(time.Until(availableAt) + 50*time.Millisecond)
	defer timer.Stop()
	select {
	case <-ctx.Done():
		t.Fatal(ctx.Err())
	case <-timer.C:
	}
	processed, err = worker.ProcessOne(ctx)
	if err != nil || !processed {
		t.Fatalf("retry ProcessOne() = %v, %v", processed, err)
	}
	if providerCalls.Load() != 2 {
		t.Fatalf("provider calls after retry = %d", providerCalls.Load())
	}
	if err := pool.QueryRow(ctx, `
		SELECT status, attempts
		FROM place_geocoding_jobs
		WHERE place_id = $1
	`, placeIDs[0]).Scan(&status, &attempts); err != nil {
		t.Fatal(err)
	}
	if status != "succeeded" || attempts != 2 {
		t.Fatalf("completed retry status=%q attempts=%d", status, attempts)
	}
}

func TestPostgresGeocodingWorkersClaimDifferentJobs(t *testing.T) {
	pool, ctx := geocodingIntegrationPool(t)
	userID := insertGeocodingUser(t, ctx, pool)
	defer deleteGeocodingUser(userID, pool)
	placeIDs := insertClusterPlaces(t, ctx, pool, userID, 2, 13.405, 52.52)
	if _, err := EnqueuePlaces(ctx, pool, placeIDs); err != nil {
		t.Fatal(err)
	}

	provider := &blockingProvider{
		entered: make(chan Point, 2),
		release: make(chan struct{}),
	}
	service := NewService(provider, nil, nil)
	workers := []*Worker{NewWorker(pool, service), NewWorker(pool, service)}
	type outcome struct {
		processed bool
		err       error
	}
	outcomes := make(chan outcome, 2)
	for _, worker := range workers {
		go func(current *Worker) {
			processed, err := current.ProcessOne(ctx)
			outcomes <- outcome{processed: processed, err: err}
		}(worker)
	}
	for range 2 {
		select {
		case <-provider.entered:
		case <-time.After(5 * time.Second):
			close(provider.release)
			t.Fatal("two workers did not reach separate provider calls")
		}
	}
	close(provider.release)
	for range 2 {
		result := <-outcomes
		if result.err != nil || !result.processed {
			t.Fatalf("worker outcome = %v, %v", result.processed, result.err)
		}
	}
	var succeeded, firstAttempt int
	if err := pool.QueryRow(ctx, `
		SELECT count(*) FILTER (WHERE status = 'succeeded'),
		       count(*) FILTER (WHERE attempts = 1)
		FROM place_geocoding_jobs
		WHERE place_id = ANY($1::uuid[])
	`, placeIDs).Scan(&succeeded, &firstAttempt); err != nil {
		t.Fatal(err)
	}
	if succeeded != 2 || firstAttempt != 2 {
		t.Fatalf("succeeded jobs = %d, first-attempt jobs = %d", succeeded, firstAttempt)
	}
}

func TestPostgresGeocodingManualEditWinsProviderRace(t *testing.T) {
	pool, ctx := geocodingIntegrationPool(t)
	userID := insertGeocodingUser(t, ctx, pool)
	defer deleteGeocodingUser(userID, pool)
	placeIDs := insertClusterPlaces(t, ctx, pool, userID, 1, 151.2093, -33.8688)
	if _, err := EnqueuePlaces(ctx, pool, placeIDs); err != nil {
		t.Fatal(err)
	}

	provider := &blockingProvider{
		entered: make(chan Point, 1),
		release: make(chan struct{}),
	}
	worker := NewWorker(pool, NewService(provider, nil, nil))
	result := make(chan error, 1)
	go func() {
		processed, err := worker.ProcessOne(ctx)
		if err == nil && !processed {
			err = errors.New("worker did not process a job")
		}
		result <- err
	}()
	select {
	case <-provider.entered:
	case <-time.After(5 * time.Second):
		close(provider.release)
		t.Fatal("provider call did not start")
	}
	if _, err := pool.Exec(ctx, `
		UPDATE places
		SET name = 'Manual name',
		    category = 'home',
		    radius_m = 75,
		    source = 'manual',
		    manually_edited_at = clock_timestamp()
		WHERE id = $1
	`, placeIDs[0]); err != nil {
		close(provider.release)
		t.Fatal(err)
	}
	close(provider.release)
	if err := <-result; err != nil {
		t.Fatal(err)
	}

	var name, category, source, status string
	var radius float64
	var edited bool
	var payload []byte
	if err := pool.QueryRow(ctx, `
		SELECT place.name,
		       place.category,
		       place.radius_m,
		       place.source,
		       place.manually_edited_at IS NOT NULL,
		       place.geocoder_payload,
		       job.status
		FROM places place
		JOIN place_geocoding_jobs job ON job.place_id = place.id
		WHERE place.id = $1
	`, placeIDs[0]).Scan(
		&name, &category, &radius, &source, &edited, &payload, &status,
	); err != nil {
		t.Fatal(err)
	}
	if name != "Manual name" || category != "home" || radius != 75 ||
		source != "manual" || !edited || payload != nil ||
		status != "superseded" {
		t.Fatalf(
			"manual race name=%q category=%q radius=%v source=%q edited=%v payload=%s status=%q",
			name, category, radius, source, edited, payload, status,
		)
	}
}

type blockingProvider struct {
	entered chan Point
	release chan struct{}
}

func (*blockingProvider) Name() string {
	return "blocking"
}

func (p *blockingProvider) Reverse(ctx context.Context, point Point) (Result, error) {
	select {
	case p.entered <- point:
	case <-ctx.Done():
		return Result{}, ctx.Err()
	}
	select {
	case <-p.release:
	case <-ctx.Done():
		return Result{}, ctx.Err()
	}
	return Result{
		Name: "Provider name", Category: "other", Provider: "blocking",
		Attribution: "Integration provider", Payload: json.RawMessage(`{"ok":true}`),
	}, nil
}

func geocodingIntegrationPool(t *testing.T) (*pgxpool.Pool, context.Context) {
	t.Helper()
	databaseURL := os.Getenv("PARUTRACKER_TEST_DATABASE_URL")
	if databaseURL == "" {
		t.Skip("PARUTRACKER_TEST_DATABASE_URL is not set")
	}
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Minute)
	t.Cleanup(cancel)
	pool, err := pgxpool.New(ctx, databaseURL)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(pool.Close)
	runner, err := migrations.New(pool, os.DirFS("../../db/migrations"), time.Minute)
	if err != nil {
		t.Fatal(err)
	}
	if err := runner.Run(ctx); err != nil {
		t.Fatal(err)
	}
	return pool, ctx
}

func insertGeocodingUser(
	t *testing.T,
	ctx context.Context,
	pool *pgxpool.Pool,
) string {
	t.Helper()
	var userID string
	if err := pool.QueryRow(ctx, `
		INSERT INTO users (display_name, timezone)
		VALUES ('geocoding integration', 'UTC')
		RETURNING id
	`).Scan(&userID); err != nil {
		t.Fatal(err)
	}
	return userID
}

func deleteGeocodingUser(userID string, pool *pgxpool.Pool) {
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	_, _ = pool.Exec(ctx, `DELETE FROM users WHERE id = $1`, userID)
}

func insertClusterPlaces(
	t *testing.T,
	ctx context.Context,
	pool *pgxpool.Pool,
	userID string,
	count int,
	longitude, latitude float64,
) []string {
	t.Helper()
	result := make([]string, 0, count)
	for range count {
		var placeID string
		if err := pool.QueryRow(ctx, `
			INSERT INTO places (
				user_id, center, radius_m, source
			)
			VALUES (
				$1,
				ST_SetSRID(ST_MakePoint($2, $3), 4326)::geography,
				50,
				'cluster'
			)
			RETURNING id
		`, userID, longitude, latitude).Scan(&placeID); err != nil {
			t.Fatal(err)
		}
		result = append(result, placeID)
	}
	return result
}

func placeGeocodingMigration(t *testing.T) (string, string) {
	t.Helper()
	body, err := os.ReadFile("../../db/migrations/000008_place_geocoding.sql")
	if err != nil {
		t.Fatal(err)
	}
	const upMarker = "-- +goose Up"
	const downMarker = "-- +goose Down"
	text := string(body)
	upStart := strings.Index(text, upMarker)
	downStart := strings.Index(text, downMarker)
	if upStart < 0 || downStart < 0 || downStart <= upStart {
		t.Fatal("migration must contain ordered up and down sections")
	}
	up := strings.TrimSpace(text[upStart+len(upMarker) : downStart])
	down := strings.TrimSpace(text[downStart+len(downMarker):])
	if up == "" || down == "" {
		t.Fatal("migration up and down sections must not be empty")
	}
	return up, down
}

var _ jobStore = (*postgresJobStore)(nil)
var _ commandExecutor = (pgx.Tx)(nil)
