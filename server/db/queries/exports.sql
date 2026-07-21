-- name: CreateExportJob :one
INSERT INTO export_jobs (
    id,
    user_id,
    requested_by_device_id,
    format,
    from_at,
    to_at
)
VALUES (
    sqlc.arg(id),
    sqlc.arg(user_id),
    sqlc.arg(requested_by_device_id),
    sqlc.arg(format),
    sqlc.narg(from_at),
    sqlc.narg(to_at)
)
RETURNING id, user_id, requested_by_device_id, format, from_at, to_at,
          status, expires_at, error_code, created_at, started_at,
          completed_at, updated_at;

-- name: GetExportJob :one
SELECT id, user_id, requested_by_device_id, format, from_at, to_at,
       status, object_key, content_sha256, content_size_bytes, expires_at,
       error_code, created_at, started_at, completed_at, updated_at
FROM export_jobs
WHERE id = sqlc.arg(id)
  AND user_id = sqlc.arg(user_id);

-- name: ListExportJobs :many
SELECT id, format, from_at, to_at, status, content_size_bytes, expires_at,
       error_code, created_at, completed_at, updated_at
FROM export_jobs
WHERE user_id = sqlc.arg(user_id)
  AND (
      sqlc.narg(cursor_created_at)::timestamptz IS NULL
      OR (created_at, id) < (
          sqlc.narg(cursor_created_at)::timestamptz,
          sqlc.narg(cursor_id)::uuid
      )
  )
ORDER BY created_at DESC, id DESC
LIMIT sqlc.arg(row_limit);

-- name: ClaimExportJob :one
WITH candidate AS (
    SELECT id
    FROM export_jobs
    WHERE status = 'queued'
    ORDER BY created_at, id
    FOR UPDATE SKIP LOCKED
    LIMIT 1
)
UPDATE export_jobs job
SET status = 'running',
    started_at = clock_timestamp()
FROM candidate
WHERE job.id = candidate.id
RETURNING job.id, job.user_id, job.format, job.from_at, job.to_at,
          job.started_at;

-- name: CompleteExportJob :one
UPDATE export_jobs
SET status = 'succeeded',
    download_token_hash = sqlc.arg(download_token_hash),
    download_token_prefix = sqlc.arg(download_token_prefix),
    object_key = sqlc.arg(object_key),
    content_sha256 = sqlc.arg(content_sha256),
    content_size_bytes = sqlc.arg(content_size_bytes),
    expires_at = sqlc.arg(expires_at),
    completed_at = clock_timestamp(),
    error_code = NULL
WHERE id = sqlc.arg(id)
  AND status = 'running'
RETURNING id, user_id, status, object_key, content_sha256,
          content_size_bytes, expires_at, completed_at;

-- name: FailExportJob :execrows
UPDATE export_jobs
SET status = 'failed',
    error_code = sqlc.arg(error_code),
    completed_at = clock_timestamp()
WHERE id = sqlc.arg(id)
  AND status = 'running';

-- name: CancelExportJob :execrows
UPDATE export_jobs
SET status = 'cancelled',
    completed_at = clock_timestamp()
WHERE id = sqlc.arg(id)
  AND user_id = sqlc.arg(user_id)
  AND status = 'queued';

-- name: GetExportByDownloadToken :one
SELECT id, user_id, format, object_key, content_sha256, content_size_bytes,
       expires_at
FROM export_jobs
WHERE download_token_prefix = sqlc.arg(download_token_prefix)
  AND download_token_hash = sqlc.arg(download_token_hash)
  AND status = 'succeeded'
  AND expires_at > clock_timestamp();

-- name: ExpireExportJobs :many
UPDATE export_jobs
SET status = 'expired',
    download_token_hash = NULL,
    download_token_prefix = NULL
WHERE status = 'succeeded'
  AND expires_at <= sqlc.arg(cutoff)
RETURNING id, object_key;

-- name: ListSamplesForExport :many
SELECT id,
       device_id,
       captured_at,
       received_at,
       ST_X(position::geometry) AS longitude,
       ST_Y(position::geometry) AS latitude,
       accuracy_m,
       altitude_m,
       vertical_accuracy_m,
       speed_mps,
       bearing_deg,
       activity_type,
       activity_confidence,
       activity_source,
       battery_percent,
       is_charging,
       is_mock,
       provider,
       sequence_number,
       client_timezone,
       metadata,
       anomaly_reason,
       excluded_from_derivation
FROM location_samples
WHERE user_id = sqlc.arg(user_id)
  AND captured_at >= COALESCE(sqlc.narg(from_at)::timestamptz, '-infinity'::timestamptz)
  AND captured_at <= COALESCE(sqlc.narg(to_at)::timestamptz, 'infinity'::timestamptz)
ORDER BY captured_at, id;

-- name: ListTracksForExport :many
SELECT id,
       started_at,
       ended_at,
       distance_m,
       duration_s,
       dominant_activity,
       confidence,
       algorithm_version,
       ST_AsGeoJSON(path, 7)::text AS geojson
FROM tracks
WHERE user_id = sqlc.arg(user_id)
  AND started_at <= COALESCE(sqlc.narg(to_at)::timestamptz, 'infinity'::timestamptz)
  AND ended_at >= COALESCE(sqlc.narg(from_at)::timestamptz, '-infinity'::timestamptz)
ORDER BY started_at, id;

-- name: ListVisitsForExport :many
SELECT v.id,
       v.place_id,
       v.started_at,
       v.ended_at,
       v.duration_s,
       ST_X(v.center::geometry) AS longitude,
       ST_Y(v.center::geometry) AS latitude,
       v.radius_m,
       v.status,
       v.confidence,
       v.name_snapshot,
       v.manual_override,
       v.algorithm_version
FROM visits v
WHERE v.user_id = sqlc.arg(user_id)
  AND v.started_at <= COALESCE(sqlc.narg(to_at)::timestamptz, 'infinity'::timestamptz)
  AND v.ended_at >= COALESCE(sqlc.narg(from_at)::timestamptz, '-infinity'::timestamptz)
ORDER BY v.started_at, v.id;

-- name: ListPlacesForExport :many
SELECT id,
       name,
       category,
       ST_X(center::geometry) AS longitude,
       ST_Y(center::geometry) AS latitude,
       radius_m,
       source,
       visit_count,
       first_seen_at,
       last_seen_at,
       manually_edited_at
FROM places
WHERE user_id = sqlc.arg(user_id)
ORDER BY created_at, id;
