-- name: LockUserForDeletion :exec
SELECT pg_advisory_xact_lock(hashtextextended(sqlc.arg(user_id)::text, 17473));

-- name: PreviewLocationDeletion :one
SELECT (
           SELECT count(*)
           FROM location_samples s
           WHERE s.user_id = sqlc.arg(user_id)
             AND s.captured_at >= sqlc.arg(from_at)
             AND s.captured_at <= sqlc.arg(to_at)
       )::bigint AS sample_count,
       (
           SELECT count(*)
           FROM tracks t
           WHERE t.user_id = sqlc.arg(user_id)
             AND t.started_at <= sqlc.arg(to_at)
             AND t.ended_at >= sqlc.arg(from_at)
       )::bigint AS track_count,
       (
           SELECT count(*)
           FROM visits v
           WHERE v.user_id = sqlc.arg(user_id)
             AND v.started_at <= sqlc.arg(to_at)
             AND v.ended_at >= sqlc.arg(from_at)
       )::bigint AS visit_count;

-- name: GetDeviceSampleBounds :one
SELECT min(captured_at) AS from_at,
       max(captured_at) AS to_at,
       count(*)::bigint AS sample_count
FROM location_samples
WHERE user_id = sqlc.arg(user_id)
  AND device_id = sqlc.arg(device_id);

-- name: CreateDeletionRequest :one
INSERT INTO deletion_requests (
    id,
    user_id,
    requested_by_device_id,
    kind,
    target_device_id,
    from_at,
    to_at,
    preview_counts
)
VALUES (
    sqlc.arg(id),
    sqlc.arg(user_id),
    sqlc.arg(requested_by_device_id),
    sqlc.arg(kind),
    sqlc.narg(target_device_id),
    sqlc.narg(from_at),
    sqlc.narg(to_at),
    sqlc.arg(preview_counts)
)
RETURNING id, user_id, kind, target_device_id, from_at, to_at, status,
          preview_counts, created_at;

-- name: ConfirmDeletionRequest :one
UPDATE deletion_requests
SET status = 'queued',
    confirmed_at = clock_timestamp()
WHERE id = sqlc.arg(id)
  AND user_id = sqlc.arg(user_id)
  AND status = 'previewed'
RETURNING id, user_id, kind, target_device_id, from_at, to_at, status,
          confirmed_at;

-- name: ClaimDeletionRequest :one
WITH candidate AS (
    SELECT id
    FROM deletion_requests
    WHERE status = 'queued'
    ORDER BY confirmed_at, created_at
    FOR UPDATE SKIP LOCKED
    LIMIT 1
)
UPDATE deletion_requests request
SET status = 'running',
    started_at = clock_timestamp()
FROM candidate
WHERE request.id = candidate.id
RETURNING request.id, request.user_id, request.kind,
          request.target_device_id, request.from_at, request.to_at,
          request.started_at;

-- name: DeleteActivityCorrectionsInRange :execrows
DELETE FROM activity_corrections
WHERE user_id = sqlc.arg(user_id)
  AND segment_started_at <= sqlc.arg(to_at)
  AND segment_ended_at >= sqlc.arg(from_at);

-- name: DeleteVisitsInRange :execrows
DELETE FROM visits
WHERE user_id = sqlc.arg(user_id)
  AND started_at <= sqlc.arg(to_at)
  AND ended_at >= sqlc.arg(from_at);

-- name: DeleteTracksInRange :execrows
DELETE FROM tracks
WHERE user_id = sqlc.arg(user_id)
  AND started_at <= sqlc.arg(to_at)
  AND ended_at >= sqlc.arg(from_at);

-- name: DeleteSamplesInRange :execrows
DELETE FROM location_samples
WHERE user_id = sqlc.arg(user_id)
  AND captured_at >= sqlc.arg(from_at)
  AND captured_at <= sqlc.arg(to_at);

-- name: DeleteDeviceSamples :execrows
DELETE FROM location_samples
WHERE user_id = sqlc.arg(user_id)
  AND device_id = sqlc.arg(device_id);

-- name: DeleteAllDerivedLocationData :exec
WITH deleted_corrections AS (
    DELETE FROM activity_corrections
    WHERE user_id = sqlc.arg(owner_id)
),
deleted_tracks AS (
    DELETE FROM tracks
    WHERE user_id = sqlc.arg(owner_id)
),
deleted_visits AS (
    DELETE FROM visits
    WHERE user_id = sqlc.arg(owner_id)
),
deleted_places AS (
    DELETE FROM places
    WHERE user_id = sqlc.arg(owner_id)
)
DELETE FROM derivation_watermarks watermark
WHERE watermark.user_id = sqlc.arg(owner_id);

-- name: DeleteAllLocationSamples :execrows
DELETE FROM location_samples
WHERE user_id = sqlc.arg(user_id);

-- name: ResetDerivationWatermarks :execrows
DELETE FROM derivation_watermarks
WHERE user_id = sqlc.arg(user_id);

-- name: CompleteDeletionRequest :execrows
UPDATE deletion_requests
SET status = 'succeeded',
    completed_at = clock_timestamp(),
    error_code = NULL
WHERE id = sqlc.arg(id)
  AND status = 'running';

-- name: FailDeletionRequest :execrows
UPDATE deletion_requests
SET status = 'failed',
    completed_at = clock_timestamp(),
    error_code = sqlc.arg(error_code)
WHERE id = sqlc.arg(id)
  AND status = 'running';

-- name: DeleteUserAccount :execrows
DELETE FROM users
WHERE id = sqlc.arg(user_id);

-- name: InsertAuditEvent :one
INSERT INTO audit_events (
    id,
    actor_user_id,
    actor_device_id,
    action,
    subject_type,
    subject_id,
    metadata
)
VALUES (
    sqlc.arg(id),
    sqlc.narg(actor_user_id),
    sqlc.narg(actor_device_id),
    sqlc.arg(action),
    sqlc.arg(subject_type),
    sqlc.narg(subject_id),
    sqlc.arg(metadata)
)
RETURNING id, actor_user_id, actor_device_id, action, subject_type,
          subject_id, metadata, created_at;

-- name: ListAuditEventsForActor :many
SELECT id, actor_user_id, actor_device_id, action, subject_type,
       subject_id, metadata, created_at
FROM audit_events
WHERE actor_user_id = sqlc.arg(actor_user_id)
  AND (
      sqlc.narg(cursor_created_at)::timestamptz IS NULL
      OR (created_at, id) < (
          sqlc.narg(cursor_created_at)::timestamptz,
          sqlc.narg(cursor_id)::uuid
      )
  )
ORDER BY created_at DESC, id DESC
LIMIT sqlc.arg(row_limit);
