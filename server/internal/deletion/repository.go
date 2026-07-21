package deletion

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

const rebuildOverlap = 10 * time.Minute

type PostgresRepository struct {
	pool *pgxpool.Pool
}

func NewPostgresRepository(pool *pgxpool.Pool) *PostgresRepository {
	return &PostgresRepository{pool: pool}
}

func (r *PostgresRepository) CreatePreview(
	ctx context.Context,
	principal auth.Principal,
	scope Scope,
	tokenHash string,
	scopeHash string,
	expiresAt time.Time,
) (PreviewRecord, error) {
	tx, err := r.pool.BeginTx(ctx, pgx.TxOptions{IsoLevel: pgx.RepeatableRead})
	if err != nil {
		return PreviewRecord{}, err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	if _, err := tx.Exec(ctx,
		`SELECT pg_advisory_xact_lock(hashtextextended($1, 17473))`,
		principal.UserID,
	); err != nil {
		return PreviewRecord{}, err
	}
	from, to, err := resolveBounds(ctx, tx, principal.UserID, scope)
	if err != nil {
		return PreviewRecord{}, err
	}
	counts, err := countAffected(ctx, tx, principal.UserID, scope, from, to)
	if err != nil {
		return PreviewRecord{}, err
	}
	revision, err := dataRevision(ctx, tx, principal.UserID)
	if err != nil {
		return PreviewRecord{}, err
	}
	id, err := deletionUUID()
	if err != nil {
		return PreviewRecord{}, err
	}
	if _, err := tx.Exec(ctx, `
		INSERT INTO deletion_requests (
			id, user_id, requested_by_device_id, kind, target_device_id,
			from_at, to_at, preview_counts
		)
		VALUES ($1, $2, $3, $4, $5, $6, $7, $8::jsonb)
	`, id, principal.UserID, principal.DeviceID, scope.Kind, scope.DeviceID,
		scope.From, scope.To, countsJSON(counts)); err != nil {
		return PreviewRecord{}, fmt.Errorf("insert deletion preview: %w", err)
	}
	if _, err := tx.Exec(ctx, `
		INSERT INTO audit_events (
			actor_user_id, actor_device_id, action, subject_type, subject_id, metadata
		)
		VALUES (
			$1, $2, 'deletion.previewed', 'deletion', $3,
			jsonb_build_object(
				'token_hash', $4::text,
				'scope_hash', $5::text,
				'data_revision', $6::text,
				'expires_at', $7::timestamptz
			)
		)
	`, principal.UserID, principal.DeviceID, id, tokenHash, scopeHash,
		revision, expiresAt); err != nil {
		return PreviewRecord{}, fmt.Errorf("audit deletion preview: %w", err)
	}
	var totalSamples int64
	if err := tx.QueryRow(ctx,
		`SELECT count(*) FROM location_samples WHERE user_id = $1`,
		principal.UserID,
	).Scan(&totalSamples); err != nil {
		return PreviewRecord{}, err
	}
	if err := tx.Commit(ctx); err != nil {
		return PreviewRecord{}, err
	}
	rebuild := (scope.Kind == "range" || scope.Kind == "device") &&
		totalSamples > counts.RawSamples &&
		(counts.RawSamples > 0 || counts.Tracks > 0 || counts.Visits > 0)
	return PreviewRecord{ID: id, Counts: counts, RebuildRequired: rebuild}, nil
}

func (r *PostgresRepository) Confirm(
	ctx context.Context,
	principal auth.Principal,
	scope Scope,
	tokenHash string,
	scopeHash string,
	idempotencyKey string,
	requestHash string,
	now time.Time,
) (Job, error) {
	tx, err := r.pool.BeginTx(ctx, pgx.TxOptions{IsoLevel: pgx.Serializable})
	if err != nil {
		return Job{}, err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	if _, err := tx.Exec(ctx,
		`SELECT pg_advisory_xact_lock(hashtextextended($1, 17473))`,
		principal.UserID,
	); err != nil {
		return Job{}, err
	}
	var priorID, priorHash string
	err = tx.QueryRow(ctx, `
		SELECT subject_id, metadata->>'request_hash'
		FROM audit_events
		WHERE actor_user_id = $1
		  AND action = 'deletion.confirmed'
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
		return Job{}, err
	}

	var (
		id              string
		status          string
		storedScopeHash string
		storedRevision  string
		expiresAt       time.Time
	)
	err = tx.QueryRow(ctx, `
		SELECT d.id, d.status, preview.metadata->>'scope_hash',
		       preview.metadata->>'data_revision',
		       (preview.metadata->>'expires_at')::timestamptz
		FROM deletion_requests d
		JOIN LATERAL (
			SELECT metadata
			FROM audit_events
			WHERE subject_type = 'deletion'
			  AND subject_id = d.id
			  AND action = 'deletion.previewed'
			  AND metadata->>'token_hash' = $2
			ORDER BY created_at
			LIMIT 1
		) preview ON true
		WHERE d.user_id = $1
		FOR UPDATE OF d
	`, principal.UserID, tokenHash).Scan(
		&id, &status, &storedScopeHash, &storedRevision, &expiresAt,
	)
	if errors.Is(err, pgx.ErrNoRows) || status != "previewed" {
		return Job{}, ErrExpired
	}
	if err != nil {
		return Job{}, err
	}
	if !expiresAt.After(now) {
		return Job{}, ErrExpired
	}
	if storedScopeHash != scopeHash {
		return Job{}, ErrConflict
	}
	currentRevision, err := dataRevision(ctx, tx, principal.UserID)
	if err != nil {
		return Job{}, err
	}
	if currentRevision != storedRevision {
		return Job{}, ErrStale
	}
	command, err := tx.Exec(ctx, `
		UPDATE deletion_requests
		SET status = 'queued', confirmed_at = clock_timestamp()
		WHERE id = $1 AND user_id = $2 AND status = 'previewed'
	`, id, principal.UserID)
	if err != nil {
		return Job{}, err
	}
	if command.RowsAffected() != 1 {
		return Job{}, ErrExpired
	}
	if _, err := tx.Exec(ctx, `
		INSERT INTO audit_events (
			actor_user_id, actor_device_id, action, subject_type, subject_id, metadata
		)
		VALUES (
			$1, $2, 'deletion.confirmed', 'deletion', $3,
			jsonb_build_object(
				'idempotency_key', $4::text,
				'request_hash', $5::text,
				'kind', $6::text
			)
		)
	`, principal.UserID, principal.DeviceID, id, idempotencyKey,
		requestHash, scope.Kind); err != nil {
		return Job{}, err
	}
	job, err := getJob(ctx, tx, principal.UserID, id)
	if err != nil {
		return Job{}, err
	}
	if err := tx.Commit(ctx); err != nil {
		return Job{}, err
	}
	return job, nil
}

type rowQuerier interface {
	QueryRow(context.Context, string, ...any) pgx.Row
}

func getJob(ctx context.Context, db rowQuerier, userID, id string) (Job, error) {
	var (
		job           Job
		targetDevice  *string
		from, to      *time.Time
		dbStatus      string
		countsBody    []byte
		errorCode     *string
		rebuildStatus *string
	)
	err := db.QueryRow(ctx, `
		SELECT d.id, d.kind, d.target_device_id, d.from_at, d.to_at,
		       d.status, d.preview_counts, d.error_code, d.created_at,
		       d.updated_at, d.completed_at, rebuild.status
		FROM deletion_requests d
		LEFT JOIN LATERAL (
			SELECT status
			FROM derivation_rebuilds
			WHERE source_id = d.id AND reason IN ('deletion', 'device_deletion')
			ORDER BY created_at DESC
			LIMIT 1
		) rebuild ON true
		WHERE d.id = $1 AND d.user_id = $2
	`, id, userID).Scan(
		&job.ID, &job.Scope.Kind, &targetDevice, &from, &to,
		&dbStatus, &countsBody, &errorCode, &job.CreatedAt,
		&job.UpdatedAt, &job.CompletedAt, &rebuildStatus,
	)
	if errors.Is(err, pgx.ErrNoRows) {
		return Job{}, ErrNotFound
	}
	if err != nil {
		return Job{}, fmt.Errorf("get deletion job: %w", err)
	}
	job.Scope.DeviceID, job.Scope.From, job.Scope.To = targetDevice, from, to
	if err := json.Unmarshal(countsBody, &job.DeletedCounts); err != nil {
		return Job{}, fmt.Errorf("decode deletion counts: %w", err)
	}
	if dbStatus == "queued" ||
		(dbStatus == "running" && rebuildStatus == nil) ||
		(dbStatus == "failed" && rebuildStatus == nil) {
		job.DeletedCounts = Counts{}
	}
	job.Status, job.ProgressPercent = apiDeletionStatus(dbStatus, rebuildStatus)
	if errorCode != nil {
		job.Error = &JobError{
			Code: *errorCode, Message: "The deletion could not be completed.",
		}
	}
	return job, nil
}

func (r *PostgresRepository) Get(ctx context.Context, userID, id string) (Job, error) {
	return getJob(ctx, r.pool, userID, id)
}

func (r *PostgresRepository) Claim(ctx context.Context) (ClaimedRequest, error) {
	var request ClaimedRequest
	err := r.pool.QueryRow(ctx, `
		WITH candidate AS (
			SELECT id
			FROM deletion_requests
			WHERE status = 'queued'
			ORDER BY confirmed_at, created_at, id
			FOR UPDATE SKIP LOCKED
			LIMIT 1
		)
		UPDATE deletion_requests d
		SET status = 'running', started_at = clock_timestamp()
		FROM candidate
		WHERE d.id = candidate.id
		RETURNING d.id, d.user_id, COALESCE(d.requested_by_device_id::text, ''),
		          d.kind, d.target_device_id, d.from_at, d.to_at
	`).Scan(
		&request.ID, &request.UserID, &request.DeviceID, &request.Scope.Kind,
		&request.Scope.DeviceID, &request.Scope.From, &request.Scope.To,
	)
	if err != nil {
		return ClaimedRequest{}, err
	}
	return request, nil
}

func (r *PostgresRepository) Execute(ctx context.Context, request ClaimedRequest) error {
	tx, err := r.pool.BeginTx(ctx, pgx.TxOptions{IsoLevel: pgx.Serializable})
	if err != nil {
		return err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	if _, err := tx.Exec(ctx,
		`SELECT pg_advisory_xact_lock(hashtextextended($1, 17473))`,
		request.UserID,
	); err != nil {
		return err
	}
	var status string
	if err := tx.QueryRow(ctx,
		`SELECT status FROM deletion_requests WHERE id = $1 FOR UPDATE`,
		request.ID,
	).Scan(&status); err != nil {
		return err
	}
	if status != "running" {
		return nil
	}
	from, to, err := resolveBounds(ctx, tx, request.UserID, request.Scope)
	if err != nil {
		return err
	}
	counts, err := countAffected(
		ctx, tx, request.UserID, request.Scope, from, to,
	)
	if err != nil {
		return err
	}

	if request.Scope.Kind == "account" {
		if err := insertExecutionAudit(ctx, tx, request, counts, true); err != nil {
			return err
		}
		if _, err := tx.Exec(ctx, `DELETE FROM users WHERE id = $1`, request.UserID); err != nil {
			return fmt.Errorf("delete account: %w", err)
		}
		return tx.Commit(ctx)
	}

	if request.Scope.Kind == "range" || request.Scope.Kind == "device" {
		if _, err := tx.Exec(ctx, `
			CREATE TEMPORARY TABLE deletion_affected_places (
				id uuid PRIMARY KEY
			) ON COMMIT DROP
		`); err != nil {
			return err
		}
		if from != nil && to != nil {
			if _, err := tx.Exec(ctx, `
				INSERT INTO deletion_affected_places (id)
				SELECT DISTINCT p.id
				FROM visits v
				JOIN places p ON p.id = v.place_id
				WHERE v.user_id = $1
				  AND v.started_at < $3
				  AND v.ended_at >= $2
				  AND p.source <> 'manual'
			`, request.UserID, from, to); err != nil {
				return fmt.Errorf("collect affected places: %w", err)
			}
		}
	}

	if request.Scope.Kind == "all_location_data" {
		statements := []string{
			`DELETE FROM activity_corrections WHERE user_id = $1`,
			`DELETE FROM tracks WHERE user_id = $1`,
			`DELETE FROM visits WHERE user_id = $1`,
			`DELETE FROM places WHERE user_id = $1`,
			`DELETE FROM location_samples WHERE user_id = $1`,
			`DELETE FROM derivation_rebuilds WHERE user_id = $1`,
			`DELETE FROM derivation_watermarks WHERE user_id = $1`,
		}
		for _, statement := range statements {
			if _, err := tx.Exec(ctx, statement, request.UserID); err != nil {
				return fmt.Errorf("delete all location data: %w", err)
			}
		}
	} else if from != nil && to != nil {
		if _, err := tx.Exec(ctx, `
			DELETE FROM activity_corrections
			WHERE user_id = $1 AND segment_started_at < $3 AND segment_ended_at >= $2
		`, request.UserID, from, to); err != nil {
			return fmt.Errorf("delete scoped activity corrections: %w", err)
		}
		if _, err := tx.Exec(ctx, `
			DELETE FROM tracks
			WHERE user_id = $1 AND started_at < $3 AND ended_at >= $2
		`, request.UserID, from, to); err != nil {
			return fmt.Errorf("delete scoped tracks: %w", err)
		}
		if _, err := tx.Exec(ctx, `
			DELETE FROM visits
			WHERE user_id = $1 AND started_at < $3 AND ended_at >= $2
		`, request.UserID, from, to); err != nil {
			return fmt.Errorf("delete scoped visits: %w", err)
		}
		if _, err := tx.Exec(ctx, `
			DELETE FROM places
			WHERE user_id = $1 AND id IN (SELECT id FROM deletion_affected_places)
		`, request.UserID); err != nil {
			return fmt.Errorf("delete affected generated places: %w", err)
		}
		if _, err := tx.Exec(ctx, `
			DELETE FROM location_samples
			WHERE user_id = $1 AND (
				($4 = 'range' AND captured_at >= $2 AND captured_at < $3)
				OR ($4 = 'device' AND device_id = $5)
			)
		`, request.UserID, from, to, request.Scope.Kind, request.Scope.DeviceID); err != nil {
			return fmt.Errorf("delete scoped samples: %w", err)
		}
		if _, err := tx.Exec(ctx, `
			DELETE FROM derivation_watermarks WHERE user_id = $1;
		`, request.UserID); err != nil {
			return fmt.Errorf("reset scoped derivation watermarks: %w", err)
		}
	}

	rebuild := false
	if (request.Scope.Kind == "range" || request.Scope.Kind == "device") &&
		from != nil && to != nil {
		if _, err := tx.Exec(ctx, `
			UPDATE derivation_rebuilds
			SET status = 'cancelled', completed_at = clock_timestamp()
			WHERE user_id = $1
			  AND status = 'queued'
			  AND tstzrange(from_at, to_at, '[]') &&
			      tstzrange($2::timestamptz, $3::timestamptz, '[)')
		`, request.UserID, from, to); err != nil {
			return fmt.Errorf("cancel superseded derivation rebuilds: %w", err)
		}
		var remaining int64
		if err := tx.QueryRow(ctx,
			`SELECT count(*) FROM location_samples WHERE user_id = $1`,
			request.UserID,
		).Scan(&remaining); err != nil {
			return err
		}
		rebuild = remaining > 0 &&
			(counts.RawSamples > 0 || counts.Tracks > 0 || counts.Visits > 0)
		if rebuild {
			reason := "deletion"
			if request.Scope.Kind == "device" {
				reason = "device_deletion"
			}
			if _, err := tx.Exec(ctx, `
				INSERT INTO derivation_rebuilds (
					user_id, from_at, to_at, pipelines, reason, source_id
				)
				VALUES (
					$1, $2, $3,
					ARRAY['anomaly', 'tracks', 'activity', 'visits', 'places']::text[],
					$4, $5
				)
			`, request.UserID, from.Add(-rebuildOverlap), to.Add(rebuildOverlap),
				reason, request.ID); err != nil {
				return fmt.Errorf("enqueue deletion rebuild: %w", err)
			}
		}
	}
	if _, err := tx.Exec(ctx, `
		UPDATE deletion_requests
		SET preview_counts = $2::jsonb,
		    status = CASE WHEN $3 THEN 'running' ELSE 'succeeded' END,
		    completed_at = CASE WHEN $3 THEN NULL ELSE clock_timestamp() END
		WHERE id = $1 AND status = 'running'
	`, request.ID, countsJSON(counts), rebuild); err != nil {
		return err
	}
	if err := insertExecutionAudit(ctx, tx, request, counts, !rebuild); err != nil {
		return err
	}
	return tx.Commit(ctx)
}

func insertExecutionAudit(
	ctx context.Context,
	tx pgx.Tx,
	request ClaimedRequest,
	counts Counts,
	completed bool,
) error {
	action := "deletion.executed"
	if completed {
		action = "deletion.completed"
	}
	_, err := tx.Exec(ctx, `
		INSERT INTO audit_events (
			actor_user_id, actor_device_id, action, subject_type, subject_id, metadata
		)
		VALUES (
			$1, NULLIF($2, '')::uuid, $3, 'deletion', $4,
			jsonb_build_object(
				'kind', $5::text,
				'deleted_counts', $6::jsonb,
				'backups_modified', false
			)
		)
	`, request.UserID, request.DeviceID, action, request.ID,
		request.Scope.Kind, countsJSON(counts))
	return err
}

func (r *PostgresRepository) ReconcileOne(ctx context.Context) (bool, error) {
	tx, err := r.pool.Begin(ctx)
	if err != nil {
		return false, err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	var id, userID, deviceID, rebuildStatus string
	err = tx.QueryRow(ctx, `
		SELECT d.id, d.user_id, COALESCE(d.requested_by_device_id::text, ''),
		       rebuild.status
		FROM deletion_requests d
		JOIN LATERAL (
			SELECT status
			FROM derivation_rebuilds
			WHERE source_id = d.id AND reason IN ('deletion', 'device_deletion')
			ORDER BY created_at DESC
			LIMIT 1
		) rebuild ON true
		WHERE d.status = 'running'
		  AND rebuild.status IN ('succeeded', 'failed', 'cancelled')
		ORDER BY d.started_at, d.id
		FOR UPDATE OF d SKIP LOCKED
		LIMIT 1
	`).Scan(&id, &userID, &deviceID, &rebuildStatus)
	if errors.Is(err, pgx.ErrNoRows) {
		return false, nil
	}
	if err != nil {
		return false, err
	}
	status, action := "failed", "deletion.failed"
	var errorCode *string
	if rebuildStatus == "succeeded" {
		status, action = "succeeded", "deletion.completed"
	} else {
		code := "rebuild_" + rebuildStatus
		errorCode = &code
	}
	if _, err := tx.Exec(ctx, `
		UPDATE deletion_requests
		SET status = $2, error_code = $3, completed_at = clock_timestamp()
		WHERE id = $1 AND status = 'running'
	`, id, status, errorCode); err != nil {
		return false, err
	}
	if _, err := tx.Exec(ctx, `
		INSERT INTO audit_events (
			actor_user_id, actor_device_id, action, subject_type, subject_id, metadata
		)
		VALUES (
			$1, NULLIF($2, '')::uuid, $3, 'deletion', $4,
			jsonb_build_object('rebuild_status', $5::text, 'backups_modified', false)
		)
	`, userID, deviceID, action, id, rebuildStatus); err != nil {
		return false, err
	}
	if err := tx.Commit(ctx); err != nil {
		return false, err
	}
	return true, nil
}

func (r *PostgresRepository) Fail(ctx context.Context, id, code string) error {
	_, err := r.pool.Exec(ctx, `
		WITH failed AS (
			UPDATE deletion_requests
			SET status = 'failed', error_code = $2, completed_at = clock_timestamp()
			WHERE id = $1 AND status = 'running'
			RETURNING id, user_id, requested_by_device_id
		)
		INSERT INTO audit_events (
			actor_user_id, actor_device_id, action, subject_type, subject_id, metadata
		)
		SELECT user_id, requested_by_device_id, 'deletion.failed',
		       'deletion', id,
		       jsonb_build_object('error_code', $2::text, 'backups_modified', false)
		FROM failed
	`, id, code)
	return err
}

func resolveBounds(
	ctx context.Context,
	db rowQuerier,
	userID string,
	scope Scope,
) (*time.Time, *time.Time, error) {
	if scope.Kind == "range" {
		return scope.From, scope.To, nil
	}
	if scope.Kind != "device" {
		return nil, nil, nil
	}
	var owned bool
	if err := db.QueryRow(ctx, `
		SELECT EXISTS (
			SELECT 1 FROM devices WHERE id = $2 AND user_id = $1
		)
	`, userID, scope.DeviceID).Scan(&owned); err != nil {
		return nil, nil, err
	}
	if !owned {
		return nil, nil, ErrValidation
	}
	var from, to *time.Time
	if err := db.QueryRow(ctx, `
		SELECT min(captured_at), max(captured_at) + interval '1 microsecond'
		FROM location_samples
		WHERE user_id = $1 AND device_id = $2
	`, userID, scope.DeviceID).Scan(&from, &to); err != nil {
		return nil, nil, err
	}
	return from, to, nil
}

func countAffected(
	ctx context.Context,
	db rowQuerier,
	userID string,
	scope Scope,
	from, to *time.Time,
) (Counts, error) {
	var counts Counts
	err := db.QueryRow(ctx, `
		WITH affected_tracks AS (
			SELECT id
			FROM tracks
			WHERE user_id = $1
			  AND (
				$2 IN ('all_location_data', 'account')
				OR ($3::timestamptz IS NOT NULL AND started_at < $4 AND ended_at >= $3)
			  )
		), affected_visits AS (
			SELECT id, place_id
			FROM visits
			WHERE user_id = $1
			  AND (
				$2 IN ('all_location_data', 'account')
				OR ($3::timestamptz IS NOT NULL AND started_at < $4 AND ended_at >= $3)
			  )
		)
		SELECT
			(SELECT count(*) FROM location_samples
			 WHERE user_id = $1 AND (
				$2 IN ('all_location_data', 'account')
				OR ($2 = 'range' AND captured_at >= $3 AND captured_at < $4)
				OR ($2 = 'device' AND device_id = $5)
			 )),
			(SELECT count(*) FROM affected_tracks),
			(SELECT count(*) FROM track_segments
			 WHERE track_id IN (SELECT id FROM affected_tracks)),
			(SELECT count(*) FROM affected_visits),
			(SELECT count(*) FROM places p
			 WHERE p.user_id = $1 AND (
				$2 IN ('all_location_data', 'account')
				OR (
					p.source <> 'manual'
					AND p.id IN (
						SELECT place_id FROM affected_visits WHERE place_id IS NOT NULL
					)
				)
			 )),
			(SELECT count(*) FROM activity_corrections
			 WHERE user_id = $1 AND (
				$2 IN ('all_location_data', 'account')
				OR ($3::timestamptz IS NOT NULL
					AND segment_started_at < $4 AND segment_ended_at >= $3)
			 ))
	`, userID, scope.Kind, from, to, scope.DeviceID).Scan(
		&counts.RawSamples, &counts.Tracks, &counts.TrackSegments,
		&counts.Visits, &counts.Places, &counts.ActivityCorrections,
	)
	if err != nil {
		return Counts{}, fmt.Errorf("count affected location data: %w", err)
	}
	return counts, nil
}

func dataRevision(ctx context.Context, db rowQuerier, userID string) (string, error) {
	var revision string
	err := db.QueryRow(ctx, `
		SELECT md5(concat_ws('|',
			(SELECT count(*) || ':' || COALESCE(max(xmin::text::bigint), 0)
			 FROM location_samples WHERE user_id = $1),
			(SELECT count(*) || ':' || COALESCE(max(xmin::text::bigint), 0)
			 FROM tracks WHERE user_id = $1),
			(SELECT count(*) || ':' || COALESCE(max(s.xmin::text::bigint), 0)
			 FROM track_segments s JOIN tracks t ON t.id = s.track_id
			 WHERE t.user_id = $1),
			(SELECT count(*) || ':' || COALESCE(max(xmin::text::bigint), 0)
			 FROM visits WHERE user_id = $1),
			(SELECT count(*) || ':' || COALESCE(max(xmin::text::bigint), 0)
			 FROM places WHERE user_id = $1),
			(SELECT count(*) || ':' || COALESCE(max(xmin::text::bigint), 0)
			 FROM activity_corrections WHERE user_id = $1)
		))
	`, userID).Scan(&revision)
	if err != nil {
		return "", fmt.Errorf("calculate data revision: %w", err)
	}
	return revision, nil
}

func apiDeletionStatus(dbStatus string, rebuildStatus *string) (string, int) {
	switch dbStatus {
	case "queued":
		return "queued", 0
	case "running":
		if rebuildStatus != nil {
			return "rebuilding", 75
		}
		return "deleting", 25
	case "succeeded":
		return "completed", 100
	default:
		return "failed", 100
	}
}

func countsJSON(counts Counts) []byte {
	body, _ := json.Marshal(counts)
	return body
}

func deletionUUID() (string, error) {
	var raw [16]byte
	if _, err := rand.Read(raw[:]); err != nil {
		return "", err
	}
	raw[6] = (raw[6] & 0x0f) | 0x40
	raw[8] = (raw[8] & 0x3f) | 0x80
	text := hex.EncodeToString(raw[:])
	return strings.Join([]string{text[:8], text[8:12], text[12:16], text[16:20], text[20:]}, "-"), nil
}
