-- name: InsertLocationSample :execrows
INSERT INTO location_samples (
    id,
    user_id,
    device_id,
    captured_at,
    received_at,
    position,
    accuracy_m,
    altitude_m,
    vertical_accuracy_m,
    speed_mps,
    bearing_deg,
    bearing_accuracy_deg,
    activity_type,
    activity_confidence,
    activity_source,
    battery_percent,
    is_charging,
    is_mock,
    provider,
    sequence_number,
    client_timezone,
    metadata
)
VALUES (
    sqlc.arg(id),
    sqlc.arg(user_id),
    sqlc.arg(device_id),
    sqlc.arg(captured_at),
    clock_timestamp(),
    ST_SetSRID(ST_MakePoint(sqlc.arg(longitude), sqlc.arg(latitude)), 4326)::geography,
    sqlc.arg(accuracy_m),
    sqlc.narg(altitude_m),
    sqlc.narg(vertical_accuracy_m),
    sqlc.narg(speed_mps),
    sqlc.narg(bearing_deg),
    sqlc.narg(bearing_accuracy_deg),
    sqlc.narg(activity_type),
    sqlc.narg(activity_confidence),
    sqlc.narg(activity_source),
    sqlc.narg(battery_percent),
    sqlc.narg(is_charging),
    sqlc.arg(is_mock),
    sqlc.narg(provider),
    sqlc.narg(sequence_number),
    sqlc.narg(client_timezone),
    sqlc.arg(metadata)
)
ON CONFLICT DO NOTHING;

-- name: GetSampleIngestionIdentity :one
SELECT id, user_id, device_id, sequence_number, captured_at
FROM location_samples
WHERE id = sqlc.arg(id);

-- name: ListExistingSampleIDs :many
SELECT id
FROM location_samples
WHERE user_id = sqlc.arg(user_id)
  AND id = ANY(sqlc.arg(ids)::uuid[])
ORDER BY id;

-- name: ListPendingAnomalySamples :many
SELECT id,
       user_id,
       device_id,
       captured_at,
       ST_X(position::geometry) AS longitude,
       ST_Y(position::geometry) AS latitude,
       accuracy_m,
       speed_mps,
       is_mock,
       provider
FROM location_samples
WHERE user_id = sqlc.arg(user_id)
  AND anomaly_checked_at IS NULL
  AND captured_at >= sqlc.arg(from_at)
  AND captured_at <= sqlc.arg(to_at)
ORDER BY captured_at, id
LIMIT sqlc.arg(row_limit);

-- name: MarkSampleAnomaly :execrows
UPDATE location_samples
SET anomaly_reason = sqlc.narg(anomaly_reason),
    excluded_from_derivation = sqlc.arg(excluded),
    anomaly_checked_at = clock_timestamp(),
    derived_at = CASE WHEN sqlc.arg(excluded)::boolean THEN derived_at ELSE NULL END
WHERE id = sqlc.arg(id)
  AND user_id = sqlc.arg(user_id);

-- name: ListSamplesForDerivation :many
SELECT id,
       device_id,
       captured_at,
       ST_X(position::geometry) AS longitude,
       ST_Y(position::geometry) AS latitude,
       accuracy_m,
       altitude_m,
       speed_mps,
       bearing_deg,
       activity_type,
       activity_confidence,
       activity_source
FROM location_samples
WHERE user_id = sqlc.arg(user_id)
  AND NOT excluded_from_derivation
  AND captured_at >= sqlc.arg(from_at)
  AND captured_at <= sqlc.arg(to_at)
ORDER BY captured_at, id
LIMIT sqlc.arg(row_limit);

-- name: MarkSamplesDerived :execrows
UPDATE location_samples
SET derived_at = clock_timestamp()
WHERE user_id = sqlc.arg(user_id)
  AND id = ANY(sqlc.arg(ids)::uuid[])
  AND NOT excluded_from_derivation;

-- name: UpsertDerivationWatermark :one
INSERT INTO derivation_watermarks (
    user_id,
    pipeline,
    processed_through,
    algorithm_version
)
VALUES (
    sqlc.arg(user_id),
    sqlc.arg(pipeline),
    sqlc.arg(processed_through),
    sqlc.arg(algorithm_version)
)
ON CONFLICT (user_id, pipeline) DO UPDATE
SET processed_through = EXCLUDED.processed_through,
    algorithm_version = EXCLUDED.algorithm_version,
    updated_at = clock_timestamp()
RETURNING user_id, pipeline, processed_through, algorithm_version, updated_at;

-- name: GetDerivationWatermark :one
SELECT user_id, pipeline, processed_through, algorithm_version, updated_at
FROM derivation_watermarks
WHERE user_id = sqlc.arg(user_id)
  AND pipeline = sqlc.arg(pipeline);

-- name: EnqueueDerivationRebuild :one
INSERT INTO derivation_rebuilds (
    id,
    user_id,
    from_at,
    to_at,
    pipelines,
    reason,
    source_id,
    available_at
)
VALUES (
    sqlc.arg(id),
    sqlc.arg(user_id),
    sqlc.arg(from_at),
    sqlc.arg(to_at),
    sqlc.arg(pipelines)::text[],
    sqlc.arg(reason),
    sqlc.narg(source_id),
    sqlc.arg(available_at)
)
RETURNING id, user_id, from_at, to_at, pipelines, reason, source_id, status,
          attempts, available_at, created_at;

-- name: ClaimDerivationRebuild :one
WITH candidate AS (
    SELECT id
    FROM derivation_rebuilds
    WHERE status = 'queued'
      AND available_at <= clock_timestamp()
    ORDER BY available_at, created_at
    FOR UPDATE SKIP LOCKED
    LIMIT 1
)
UPDATE derivation_rebuilds r
SET status = 'running',
    attempts = attempts + 1,
    started_at = clock_timestamp()
FROM candidate
WHERE r.id = candidate.id
RETURNING r.id, r.user_id, r.from_at, r.to_at, r.pipelines, r.reason,
          r.source_id, r.attempts, r.started_at;

-- name: FinishDerivationRebuild :execrows
UPDATE derivation_rebuilds
SET status = sqlc.arg(status),
    completed_at = clock_timestamp(),
    error_code = sqlc.narg(error_code)
WHERE id = sqlc.arg(id)
  AND status = 'running'
  AND sqlc.arg(status)::text IN ('succeeded', 'failed', 'cancelled');
