-- name: UpsertDerivedVisit :one
INSERT INTO visits (
    id,
    user_id,
    place_id,
    derivation_key,
    started_at,
    ended_at,
    duration_s,
    center,
    radius_m,
    status,
    confidence,
    name_snapshot,
    algorithm_version
)
VALUES (
    sqlc.arg(id),
    sqlc.arg(user_id),
    sqlc.narg(place_id),
    sqlc.arg(derivation_key),
    sqlc.arg(started_at),
    sqlc.arg(ended_at),
    sqlc.arg(duration_s),
    ST_SetSRID(ST_MakePoint(sqlc.arg(longitude), sqlc.arg(latitude)), 4326)::geography,
    sqlc.arg(radius_m),
    'suggested',
    sqlc.arg(confidence),
    sqlc.narg(name_snapshot),
    sqlc.arg(algorithm_version)
)
ON CONFLICT (user_id, derivation_key) WHERE derivation_key IS NOT NULL DO UPDATE
SET place_id = CASE
        WHEN visits.manual_override THEN visits.place_id
        ELSE EXCLUDED.place_id
    END,
    started_at = EXCLUDED.started_at,
    ended_at = EXCLUDED.ended_at,
    duration_s = EXCLUDED.duration_s,
    center = EXCLUDED.center,
    radius_m = EXCLUDED.radius_m,
    status = CASE
        WHEN visits.manual_override THEN visits.status
        ELSE EXCLUDED.status
    END,
    confidence = EXCLUDED.confidence,
    name_snapshot = CASE
        WHEN visits.manual_override THEN visits.name_snapshot
        ELSE EXCLUDED.name_snapshot
    END,
    algorithm_version = EXCLUDED.algorithm_version
RETURNING id, user_id, place_id, derivation_key, started_at, ended_at,
          duration_s, radius_m, status, confidence, name_snapshot,
          manual_override, manually_edited_at, algorithm_version, created_at, updated_at;

-- name: AttachVisitSamples :execrows
INSERT INTO visit_samples (visit_id, sample_id)
SELECT sqlc.arg(visit_id), input.sample_id
FROM unnest(sqlc.arg(sample_ids)::uuid[]) AS input(sample_id)
JOIN visits v ON v.id = sqlc.arg(visit_id)
JOIN location_samples s
  ON s.id = input.sample_id
 AND s.user_id = v.user_id
ON CONFLICT DO NOTHING;

-- name: ListVisits :many
SELECT v.id,
       v.user_id,
       v.place_id,
       v.started_at,
       v.ended_at,
       v.duration_s,
       v.radius_m,
       v.status,
       v.confidence,
       COALESCE(v.name_snapshot, p.name) AS display_name,
       p.category,
       v.manual_override,
       v.algorithm_version,
       ST_X(v.center::geometry) AS longitude,
       ST_Y(v.center::geometry) AS latitude
FROM visits v
LEFT JOIN places p ON p.id = v.place_id
WHERE v.user_id = sqlc.arg(subject_user_id)
  AND v.started_at < sqlc.arg(to_at)
  AND v.ended_at >= sqlc.arg(from_at)
  AND v.status <> 'declined'
  AND can_read_user_location(
      sqlc.arg(viewer_user_id),
      v.user_id,
      v.started_at
  )
ORDER BY v.started_at, v.id
LIMIT sqlc.arg(row_limit);

-- name: ListVisitSuggestions :many
SELECT id,
       user_id,
       place_id,
       started_at,
       ended_at,
       duration_s,
       radius_m,
       confidence,
       name_snapshot,
       algorithm_version,
       ST_X(center::geometry) AS longitude,
       ST_Y(center::geometry) AS latitude
FROM visits
WHERE user_id = sqlc.arg(user_id)
  AND status = 'suggested'
  AND NOT manual_override
ORDER BY started_at DESC, id
LIMIT sqlc.arg(row_limit);

-- name: GetVisit :one
SELECT v.id,
       v.user_id,
       v.place_id,
       v.started_at,
       v.ended_at,
       v.duration_s,
       v.radius_m,
       v.status,
       v.confidence,
       COALESCE(v.name_snapshot, p.name) AS display_name,
       p.category,
       v.manual_override,
       v.manually_edited_at,
       v.algorithm_version,
       ST_X(v.center::geometry) AS longitude,
       ST_Y(v.center::geometry) AS latitude
FROM visits v
LEFT JOIN places p ON p.id = v.place_id
WHERE v.id = sqlc.arg(visit_id)
  AND can_read_user_location(
      sqlc.arg(viewer_user_id),
      v.user_id,
      v.started_at
  );

-- name: UpdateVisitReview :one
UPDATE visits
SET status = sqlc.arg(status),
    place_id = sqlc.narg(place_id),
    name_snapshot = sqlc.narg(name_snapshot),
    manual_override = true,
    manually_edited_at = clock_timestamp()
WHERE id = sqlc.arg(visit_id)
  AND user_id = sqlc.arg(user_id)
  AND sqlc.arg(status)::text IN ('confirmed', 'declined', 'suggested')
RETURNING id, user_id, place_id, started_at, ended_at, duration_s, radius_m,
          status, confidence, name_snapshot, manual_override,
          manually_edited_at, algorithm_version, updated_at;

-- name: ClearVisitReview :one
UPDATE visits
SET status = 'suggested',
    manual_override = false,
    manually_edited_at = NULL
WHERE id = sqlc.arg(visit_id)
  AND user_id = sqlc.arg(user_id)
RETURNING id, user_id, place_id, started_at, ended_at, status,
          manual_override, manually_edited_at, updated_at;

-- name: DeleteRebuildableVisits :execrows
DELETE FROM visits
WHERE user_id = sqlc.arg(user_id)
  AND started_at <= sqlc.arg(to_at)
  AND ended_at >= sqlc.arg(from_at)
  AND NOT manual_override;

-- name: ListVisitSamples :many
SELECT s.id,
       s.captured_at,
       ST_X(s.position::geometry) AS longitude,
       ST_Y(s.position::geometry) AS latitude,
       s.accuracy_m
FROM visit_samples vs
JOIN visits v ON v.id = vs.visit_id
JOIN location_samples s ON s.id = vs.sample_id
WHERE vs.visit_id = sqlc.arg(visit_id)
  AND v.user_id = sqlc.arg(user_id)
ORDER BY s.captured_at, s.id;
