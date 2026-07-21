package exports

import (
	"context"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"strings"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"

	"github.com/bee-san/ParuTracker/server/internal/auth"
)

type PostgresRepository struct {
	pool *pgxpool.Pool
}

func NewPostgresRepository(pool *pgxpool.Pool) *PostgresRepository {
	return &PostgresRepository{pool: pool}
}

func (r *PostgresRepository) Create(
	ctx context.Context,
	principal auth.Principal,
	request CreateRequest,
	idempotencyKey string,
	requestHash string,
) (Job, error) {
	tx, err := r.pool.BeginTx(ctx, pgx.TxOptions{IsoLevel: pgx.Serializable})
	if err != nil {
		return Job{}, fmt.Errorf("begin export creation: %w", err)
	}
	defer func() { _ = tx.Rollback(ctx) }()
	if _, err := tx.Exec(ctx,
		`SELECT pg_advisory_xact_lock(hashtextextended($1, 48031))`,
		principal.UserID,
	); err != nil {
		return Job{}, fmt.Errorf("lock export creation: %w", err)
	}

	var priorID, priorHash string
	err = tx.QueryRow(ctx, `
		SELECT subject_id, metadata->>'request_hash'
		FROM audit_events
		WHERE actor_user_id = $1
		  AND action = 'export.requested'
		  AND metadata->>'idempotency_key' = $2
		ORDER BY created_at DESC
		LIMIT 1
	`, principal.UserID, idempotencyKey).Scan(&priorID, &priorHash)
	if err == nil {
		if priorHash != requestHash {
			return Job{}, ErrConflict
		}
		return getJob(ctx, tx, principal.UserID, priorID)
	}
	if !errors.Is(err, pgx.ErrNoRows) {
		return Job{}, fmt.Errorf("check export idempotency: %w", err)
	}

	var userActive, deviceActive int
	if err := tx.QueryRow(ctx, `
		SELECT count(*)::int,
		       count(*) FILTER (WHERE requested_by_device_id = $2)::int
		FROM export_jobs
		WHERE user_id = $1 AND status IN ('queued', 'running')
	`, principal.UserID, principal.DeviceID).Scan(&userActive, &deviceActive); err != nil {
		return Job{}, fmt.Errorf("count active exports: %w", err)
	}
	if userActive >= 3 || deviceActive >= 1 {
		return Job{}, ErrRateLimit
	}

	id, err := randomUUID()
	if err != nil {
		return Job{}, err
	}
	if _, err := tx.Exec(ctx, `
		INSERT INTO export_jobs (
			id, user_id, requested_by_device_id, format, from_at, to_at
		)
		VALUES ($1, $2, $3, $4, $5, $6)
	`, id, principal.UserID, principal.DeviceID, request.Format, request.From, request.To); err != nil {
		return Job{}, fmt.Errorf("insert export job: %w", err)
	}
	if _, err := tx.Exec(ctx, `
		INSERT INTO audit_events (
			actor_user_id, actor_device_id, action, subject_type, subject_id, metadata
		)
		VALUES (
			$1, $2, 'export.requested', 'export', $3,
			jsonb_build_object(
				'idempotency_key', $4::text,
				'request_hash', $5::text,
				'datasets', $6::jsonb
			)
		)
	`, principal.UserID, principal.DeviceID, id, idempotencyKey, requestHash, mustJSON(request.Datasets)); err != nil {
		return Job{}, fmt.Errorf("audit export request: %w", err)
	}
	job, err := getJob(ctx, tx, principal.UserID, id)
	if err != nil {
		return Job{}, err
	}
	if err := tx.Commit(ctx); err != nil {
		return Job{}, fmt.Errorf("commit export creation: %w", err)
	}
	return job, nil
}

type rowQuerier interface {
	QueryRow(context.Context, string, ...any) pgx.Row
}

func getJob(ctx context.Context, db rowQuerier, userID, id string) (Job, error) {
	var (
		job          Job
		datasetsJSON []byte
		dbStatus     string
		objectKey    *string
		checksum     []byte
		size         *int64
		expiresAt    *time.Time
		errorCode    *string
	)
	err := db.QueryRow(ctx, `
		SELECT j.id, j.status, j.format,
		       COALESCE(request.metadata->'datasets', '[]'::jsonb),
		       j.object_key, j.content_sha256, j.content_size_bytes,
		       j.expires_at, j.error_code, j.created_at, j.updated_at
		FROM export_jobs j
		LEFT JOIN LATERAL (
			SELECT metadata
			FROM audit_events
			WHERE subject_type = 'export'
			  AND subject_id = j.id
			  AND action = 'export.requested'
			ORDER BY created_at
			LIMIT 1
		) request ON true
		WHERE j.id = $1 AND j.user_id = $2
	`, id, userID).Scan(
		&job.ID, &dbStatus, &job.Format, &datasetsJSON,
		&objectKey, &checksum, &size, &expiresAt, &errorCode,
		&job.CreatedAt, &job.UpdatedAt,
	)
	if errors.Is(err, pgx.ErrNoRows) {
		return Job{}, ErrNotFound
	}
	if err != nil {
		return Job{}, fmt.Errorf("get export job: %w", err)
	}
	if err := json.Unmarshal(datasetsJSON, &job.Datasets); err != nil {
		return Job{}, fmt.Errorf("decode export datasets: %w", err)
	}
	job.Status, job.ProgressPercent = apiExportStatus(dbStatus)
	job.Expired = dbStatus == "expired"
	if dbStatus == "succeeded" && objectKey != nil && size != nil && expiresAt != nil && len(checksum) == 32 {
		job.Artifact = &Artifact{
			DownloadPath: "/api/v1/exports/" + job.ID + "/download",
			ContentType:  contentType(job.Format),
			Filename:     exportFilename(job.ID, job.Format),
			SizeBytes:    *size,
			SHA256:       hex.EncodeToString(checksum),
			ExpiresAt:    expiresAt.UTC(),
		}
	}
	if errorCode != nil {
		job.Error = &JobError{
			Code: *errorCode, Message: "The export could not be generated.",
		}
	}
	return job, nil
}

func (r *PostgresRepository) Get(ctx context.Context, userID, id string) (Job, error) {
	return getJob(ctx, r.pool, userID, id)
}

func (r *PostgresRepository) Cancel(
	ctx context.Context,
	principal auth.Principal,
	id string,
	idempotencyKey string,
) (string, error) {
	tx, err := r.pool.BeginTx(ctx, pgx.TxOptions{IsoLevel: pgx.Serializable})
	if err != nil {
		return "", err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	var priorID string
	err = tx.QueryRow(ctx, `
		SELECT metadata->>'export_id'
		FROM audit_events
		WHERE actor_user_id = $1
		  AND action = 'export.deleted'
		  AND metadata->>'idempotency_key' = $2
		ORDER BY created_at DESC
		LIMIT 1
	`, principal.UserID, idempotencyKey).Scan(&priorID)
	if err == nil {
		if priorID != id {
			return "", ErrConflict
		}
		var objectKey *string
		err := tx.QueryRow(ctx, `
			SELECT object_key
			FROM export_jobs
			WHERE id = $1 AND user_id = $2
		`, id, principal.UserID).Scan(&objectKey)
		if errors.Is(err, pgx.ErrNoRows) {
			return "", ErrNotFound
		}
		if err != nil || objectKey == nil {
			return "", err
		}
		return *objectKey, nil
	}
	if !errors.Is(err, pgx.ErrNoRows) {
		return "", err
	}
	var objectKey *string
	err = tx.QueryRow(ctx, `
		SELECT object_key
		FROM export_jobs
		WHERE id = $1 AND user_id = $2
		FOR UPDATE
	`, id, principal.UserID).Scan(&objectKey)
	if errors.Is(err, pgx.ErrNoRows) {
		return "", ErrNotFound
	}
	if err != nil {
		return "", fmt.Errorf("lock export for deletion: %w", err)
	}
	if _, err := tx.Exec(ctx, `
		UPDATE export_jobs
		SET status = 'cancelled',
		    download_token_hash = NULL,
		    download_token_prefix = NULL,
		    expires_at = NULL,
		    completed_at = COALESCE(completed_at, clock_timestamp())
		WHERE id = $1 AND user_id = $2
	`, id, principal.UserID); err != nil {
		return "", fmt.Errorf("cancel export: %w", err)
	}
	if _, err := tx.Exec(ctx, `
		INSERT INTO audit_events (
			actor_user_id, actor_device_id, action, subject_type, subject_id, metadata
		)
		VALUES (
			$1, $2, 'export.deleted', 'export', $3::uuid,
			jsonb_build_object(
				'idempotency_key', $4::text,
				'export_id', $3::uuid::text
			)
		)
	`, principal.UserID, principal.DeviceID, id, idempotencyKey); err != nil {
		return "", fmt.Errorf("audit export deletion: %w", err)
	}
	if err := tx.Commit(ctx); err != nil {
		return "", err
	}
	if objectKey == nil {
		return "", nil
	}
	return *objectKey, nil
}

func (r *PostgresRepository) Claim(ctx context.Context) (ClaimedJob, error) {
	tx, err := r.pool.Begin(ctx)
	if err != nil {
		return ClaimedJob{}, err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	var job ClaimedJob
	var datasetsJSON []byte
	err = tx.QueryRow(ctx, `
		WITH candidate AS (
			SELECT id
			FROM export_jobs
			WHERE status = 'queued'
			ORDER BY created_at, id
			FOR UPDATE SKIP LOCKED
			LIMIT 1
		), claimed AS (
			UPDATE export_jobs j
			SET status = 'running', started_at = clock_timestamp()
			FROM candidate
			WHERE j.id = candidate.id
			RETURNING j.id, j.user_id, j.format, j.from_at, j.to_at
		)
		SELECT c.id, c.user_id, c.format, c.from_at, c.to_at,
		       request.metadata->'datasets'
		FROM claimed c
		JOIN LATERAL (
			SELECT metadata
			FROM audit_events
			WHERE subject_type = 'export'
			  AND subject_id = c.id
			  AND action = 'export.requested'
			ORDER BY created_at
			LIMIT 1
		) request ON true
	`).Scan(&job.ID, &job.UserID, &job.Format, &job.From, &job.To, &datasetsJSON)
	if errors.Is(err, pgx.ErrNoRows) {
		return ClaimedJob{}, pgx.ErrNoRows
	}
	if err != nil {
		return ClaimedJob{}, fmt.Errorf("claim export: %w", err)
	}
	if err := json.Unmarshal(datasetsJSON, &job.Datasets); err != nil {
		return ClaimedJob{}, fmt.Errorf("decode claimed datasets: %w", err)
	}
	if err := tx.Commit(ctx); err != nil {
		return ClaimedJob{}, err
	}
	return job, nil
}

func (r *PostgresRepository) LoadData(ctx context.Context, job ClaimedJob) (Data, error) {
	var data Data
	for _, dataset := range job.Datasets {
		var err error
		switch dataset {
		case "raw_samples":
			data.Samples, err = r.samples(ctx, job)
		case "tracks":
			data.Tracks, err = r.tracks(ctx, job)
		case "visits":
			data.Visits, err = r.visits(ctx, job)
		case "places":
			data.Places, err = r.places(ctx, job)
		case "corrections":
			data.Corrections, err = r.corrections(ctx, job)
		}
		if err != nil {
			return Data{}, err
		}
	}
	return data, nil
}

func (r *PostgresRepository) samples(ctx context.Context, job ClaimedJob) ([]Sample, error) {
	rows, err := r.pool.Query(ctx, `
		SELECT id, device_id, captured_at, received_at,
		       ST_X(position::geometry), ST_Y(position::geometry), accuracy_m,
		       altitude_m, vertical_accuracy_m, speed_mps, bearing_deg,
		       activity_type, activity_confidence::float8, activity_source,
		       battery_percent, is_charging, is_mock, provider, sequence_number,
		       client_timezone, metadata, anomaly_reason, excluded_from_derivation
		FROM location_samples
		WHERE user_id = $1
		  AND ($2::timestamptz IS NULL OR captured_at >= $2)
		  AND ($3::timestamptz IS NULL OR captured_at < $3)
		ORDER BY captured_at, id
	`, job.UserID, job.From, job.To)
	if err != nil {
		return nil, fmt.Errorf("query export samples: %w", err)
	}
	defer rows.Close()
	var result []Sample
	for rows.Next() {
		var item Sample
		if err := rows.Scan(
			&item.ID, &item.DeviceID, &item.CapturedAt, &item.ReceivedAt,
			&item.Longitude, &item.Latitude, &item.AccuracyM,
			&item.AltitudeM, &item.VerticalAccuracyM, &item.SpeedMPS,
			&item.BearingDeg, &item.ActivityType, &item.ActivityConfidence,
			&item.ActivitySource, &item.BatteryPercent, &item.IsCharging,
			&item.IsMock, &item.Provider, &item.SequenceNumber,
			&item.ClientTimezone, &item.Metadata, &item.AnomalyReason,
			&item.ExcludedFromDerivation,
		); err != nil {
			return nil, fmt.Errorf("scan export sample: %w", err)
		}
		result = append(result, item)
	}
	return result, rows.Err()
}

func (r *PostgresRepository) tracks(ctx context.Context, job ClaimedJob) ([]Track, error) {
	rows, err := r.pool.Query(ctx, `
		SELECT id, started_at, ended_at, distance_m, duration_s,
		       dominant_activity, confidence::float8, algorithm_version,
		       ST_AsGeoJSON(path, 7)
		FROM tracks
		WHERE user_id = $1
		  AND ($2::timestamptz IS NULL OR ended_at >= $2)
		  AND ($3::timestamptz IS NULL OR started_at < $3)
		ORDER BY started_at, id
	`, job.UserID, job.From, job.To)
	if err != nil {
		return nil, fmt.Errorf("query export tracks: %w", err)
	}
	defer rows.Close()
	var result []Track
	for rows.Next() {
		var item Track
		if err := rows.Scan(
			&item.ID, &item.StartedAt, &item.EndedAt, &item.DistanceM,
			&item.DurationS, &item.DominantActivity, &item.Confidence,
			&item.AlgorithmVersion, &item.Geometry,
		); err != nil {
			return nil, fmt.Errorf("scan export track: %w", err)
		}
		result = append(result, item)
	}
	return result, rows.Err()
}

func (r *PostgresRepository) visits(ctx context.Context, job ClaimedJob) ([]Visit, error) {
	rows, err := r.pool.Query(ctx, `
		SELECT id, place_id, started_at, ended_at, duration_s,
		       ST_X(center::geometry), ST_Y(center::geometry), radius_m,
		       status, confidence::float8, name_snapshot, manual_override,
		       algorithm_version
		FROM visits
		WHERE user_id = $1
		  AND ($2::timestamptz IS NULL OR ended_at >= $2)
		  AND ($3::timestamptz IS NULL OR started_at < $3)
		ORDER BY started_at, id
	`, job.UserID, job.From, job.To)
	if err != nil {
		return nil, fmt.Errorf("query export visits: %w", err)
	}
	defer rows.Close()
	var result []Visit
	for rows.Next() {
		var item Visit
		if err := rows.Scan(
			&item.ID, &item.PlaceID, &item.StartedAt, &item.EndedAt,
			&item.DurationS, &item.Longitude, &item.Latitude, &item.RadiusM,
			&item.Status, &item.Confidence, &item.Name, &item.ManualOverride,
			&item.AlgorithmVersion,
		); err != nil {
			return nil, fmt.Errorf("scan export visit: %w", err)
		}
		result = append(result, item)
	}
	return result, rows.Err()
}

func (r *PostgresRepository) places(ctx context.Context, job ClaimedJob) ([]Place, error) {
	rows, err := r.pool.Query(ctx, `
		SELECT id, name, category, ST_X(center::geometry),
		       ST_Y(center::geometry), radius_m, source, visit_count,
		       first_seen_at, last_seen_at, manually_edited_at
		FROM places
		WHERE user_id = $1
		  AND ($2::timestamptz IS NULL OR last_seen_at IS NULL OR last_seen_at >= $2)
		  AND ($3::timestamptz IS NULL OR first_seen_at IS NULL OR first_seen_at < $3)
		ORDER BY created_at, id
	`, job.UserID, job.From, job.To)
	if err != nil {
		return nil, fmt.Errorf("query export places: %w", err)
	}
	defer rows.Close()
	var result []Place
	for rows.Next() {
		var item Place
		if err := rows.Scan(
			&item.ID, &item.Name, &item.Category, &item.Longitude,
			&item.Latitude, &item.RadiusM, &item.Source, &item.VisitCount,
			&item.FirstSeenAt, &item.LastSeenAt, &item.ManuallyEditedAt,
		); err != nil {
			return nil, fmt.Errorf("scan export place: %w", err)
		}
		result = append(result, item)
	}
	return result, rows.Err()
}

func (r *PostgresRepository) corrections(ctx context.Context, job ClaimedJob) ([]Correction, error) {
	rows, err := r.pool.Query(ctx, `
		SELECT id, track_segment_id, corrected_activity, segment_started_at,
		       segment_ended_at, created_at, reverted_at
		FROM activity_corrections
		WHERE user_id = $1
		  AND ($2::timestamptz IS NULL OR segment_ended_at >= $2)
		  AND ($3::timestamptz IS NULL OR segment_started_at < $3)
		ORDER BY segment_started_at, id
	`, job.UserID, job.From, job.To)
	if err != nil {
		return nil, fmt.Errorf("query export corrections: %w", err)
	}
	defer rows.Close()
	var result []Correction
	for rows.Next() {
		var item Correction
		if err := rows.Scan(
			&item.ID, &item.TrackSegmentID, &item.CorrectedActivity,
			&item.SegmentStartedAt, &item.SegmentEndedAt, &item.CreatedAt,
			&item.RevertedAt,
		); err != nil {
			return nil, fmt.Errorf("scan export correction: %w", err)
		}
		result = append(result, item)
	}
	return result, rows.Err()
}

func (r *PostgresRepository) Complete(
	ctx context.Context,
	id string,
	artifact StoredArtifact,
) (bool, error) {
	command, err := r.pool.Exec(ctx, `
		UPDATE export_jobs
		SET status = 'succeeded',
		    object_key = $2,
		    content_sha256 = $3,
		    content_size_bytes = $4,
		    expires_at = $5,
		    completed_at = clock_timestamp(),
		    error_code = NULL
		WHERE id = $1 AND status = 'running'
	`, id, artifact.ObjectKey, artifact.SHA256, artifact.SizeBytes, artifact.ExpiresAt)
	if err != nil {
		return false, fmt.Errorf("complete export: %w", err)
	}
	return command.RowsAffected() == 1, nil
}

func (r *PostgresRepository) Fail(ctx context.Context, id, code string) error {
	_, err := r.pool.Exec(ctx, `
		UPDATE export_jobs
		SET status = 'failed', error_code = $2, completed_at = clock_timestamp()
		WHERE id = $1 AND status = 'running'
	`, id, code)
	return err
}

func (r *PostgresRepository) Expire(ctx context.Context, cutoff time.Time) ([]string, error) {
	rows, err := r.pool.Query(ctx, `
		UPDATE export_jobs
		SET status = 'expired',
		    download_token_hash = NULL,
		    download_token_prefix = NULL
		WHERE object_key IS NOT NULL
		  AND (
			(status = 'succeeded' AND expires_at <= $1)
			OR status = 'expired'
		  )
		RETURNING object_key
	`, cutoff)
	if err != nil {
		return nil, fmt.Errorf("expire exports: %w", err)
	}
	defer rows.Close()
	var keys []string
	for rows.Next() {
		var key string
		if err := rows.Scan(&key); err != nil {
			return nil, err
		}
		keys = append(keys, key)
	}
	return keys, rows.Err()
}

func (r *PostgresRepository) ClearArtifact(ctx context.Context, id string) error {
	_, err := r.pool.Exec(ctx, `
		UPDATE export_jobs
		SET object_key = NULL, content_sha256 = NULL, content_size_bytes = NULL
		WHERE id = $1 AND status IN ('expired', 'cancelled')
	`, id)
	return err
}

func apiExportStatus(status string) (string, int) {
	switch status {
	case "queued":
		return "queued", 0
	case "running":
		return "running", 25
	case "succeeded":
		return "completed", 100
	case "failed":
		return "failed", 100
	default:
		return "canceled", 100
	}
}

func contentType(format string) string {
	switch format {
	case "geojson":
		return "application/geo+json"
	case "gpx":
		return "application/gpx+xml"
	default:
		return "application/json"
	}
}

func exportFilename(id, format string) string {
	extension := format
	if format == "geojson" {
		extension = "geojson"
	}
	return "parutracker-export-" + id + "." + extension
}

func randomUUID() (string, error) {
	var raw [16]byte
	if _, err := rand.Read(raw[:]); err != nil {
		return "", fmt.Errorf("generate UUID: %w", err)
	}
	raw[6] = (raw[6] & 0x0f) | 0x40
	raw[8] = (raw[8] & 0x3f) | 0x80
	text := hex.EncodeToString(raw[:])
	return strings.Join([]string{text[:8], text[8:12], text[12:16], text[16:20], text[20:]}, "-"), nil
}

func mustJSON(value any) []byte {
	encoded, _ := json.Marshal(value)
	return encoded
}
