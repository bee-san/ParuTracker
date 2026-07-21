-- name: CreateTrackFromSamples :one
WITH ordered AS (
    SELECT s.id,
           s.captured_at,
           s.position::geometry AS point
    FROM location_samples s
    WHERE s.user_id = sqlc.arg(user_id)
      AND s.id = ANY(sqlc.arg(sample_ids)::uuid[])
      AND NOT s.excluded_from_derivation
    ORDER BY s.captured_at, s.id
),
built AS (
    SELECT min(captured_at) AS started_at,
           max(captured_at) AS ended_at,
           ST_MakeLine(point ORDER BY captured_at, id) AS path,
           count(*) AS point_count
    FROM ordered
)
INSERT INTO tracks (
    id,
    user_id,
    started_at,
    ended_at,
    path,
    distance_m,
    duration_s,
    dominant_activity,
    confidence,
    algorithm_version
)
SELECT sqlc.arg(id),
       sqlc.arg(user_id),
       started_at,
       ended_at,
       path,
       ST_Length(path::geography),
       EXTRACT(EPOCH FROM (ended_at - started_at))::bigint,
       sqlc.arg(dominant_activity),
       sqlc.arg(confidence),
       sqlc.arg(algorithm_version)
FROM built
WHERE point_count >= 2
RETURNING id, user_id, started_at, ended_at, distance_m, duration_s,
          dominant_activity, confidence, algorithm_version, created_at, updated_at;

-- name: AttachTrackSamples :execrows
INSERT INTO track_samples (track_id, sample_id, ordinal)
SELECT sqlc.arg(track_id),
       input.sample_id,
       (input.ordinal - 1)::integer
FROM unnest(sqlc.arg(sample_ids)::uuid[]) WITH ORDINALITY AS input(sample_id, ordinal)
JOIN tracks t ON t.id = sqlc.arg(track_id)
JOIN location_samples s
  ON s.id = input.sample_id
 AND s.user_id = t.user_id
ORDER BY input.ordinal
ON CONFLICT DO NOTHING;

-- name: CreateTrackSegmentFromSamples :one
WITH ordered AS (
    SELECT s.id,
           s.captured_at,
           s.position::geometry AS point
    FROM track_samples ts
    JOIN tracks t ON t.id = ts.track_id
    JOIN location_samples s ON s.id = ts.sample_id
    WHERE ts.track_id = sqlc.arg(track_id)
      AND s.id = ANY(sqlc.arg(sample_ids)::uuid[])
    ORDER BY s.captured_at, s.id
),
built AS (
    SELECT min(captured_at) AS started_at,
           max(captured_at) AS ended_at,
           ST_MakeLine(point ORDER BY captured_at, id) AS path,
           count(*) AS point_count
    FROM ordered
)
INSERT INTO track_segments (
    id,
    track_id,
    started_at,
    ended_at,
    path,
    distance_m,
    duration_s,
    activity,
    confidence,
    source,
    algorithm_version
)
SELECT sqlc.arg(id),
       sqlc.arg(track_id),
       started_at,
       ended_at,
       path,
       ST_Length(path::geography),
       EXTRACT(EPOCH FROM (ended_at - started_at))::bigint,
       sqlc.arg(activity),
       sqlc.arg(confidence),
       sqlc.arg(source),
       sqlc.arg(algorithm_version)
FROM built
WHERE point_count >= 2
RETURNING id, track_id, started_at, ended_at, distance_m, duration_s,
          activity, confidence, source, manual_override, algorithm_version,
          created_at, updated_at;

-- name: ListTracks :many
SELECT t.id,
       t.user_id,
       t.started_at,
       t.ended_at,
       t.distance_m,
       t.duration_s,
       t.dominant_activity,
       t.confidence,
       t.algorithm_version,
       ST_XMin(Box3D(t.path)) AS min_longitude,
       ST_YMin(Box3D(t.path)) AS min_latitude,
       ST_XMax(Box3D(t.path)) AS max_longitude,
       ST_YMax(Box3D(t.path)) AS max_latitude
FROM tracks t
WHERE t.user_id = sqlc.arg(subject_user_id)
  AND t.started_at < sqlc.arg(to_at)
  AND t.ended_at >= sqlc.arg(from_at)
  AND can_read_user_location(
      sqlc.arg(viewer_user_id),
      t.user_id,
      t.started_at
  )
  AND (
      sqlc.narg(cursor_started_at)::timestamptz IS NULL
      OR (t.started_at, t.id) > (
          sqlc.narg(cursor_started_at)::timestamptz,
          sqlc.narg(cursor_id)::uuid
      )
  )
ORDER BY t.started_at, t.id
LIMIT sqlc.arg(row_limit);

-- name: GetTrack :one
SELECT t.id,
       t.user_id,
       t.started_at,
       t.ended_at,
       t.distance_m,
       t.duration_s,
       t.dominant_activity,
       t.confidence,
       t.algorithm_version,
       t.created_at,
       t.updated_at
FROM tracks t
WHERE t.id = sqlc.arg(track_id)
  AND can_read_user_location(
      sqlc.arg(viewer_user_id),
      t.user_id,
      t.started_at
  );

-- name: GetTrackGeoJSON :one
SELECT t.id,
       ST_AsGeoJSON(
           CASE
               WHEN sqlc.arg(tolerance_degrees)::double precision > 0
               THEN ST_SimplifyPreserveTopology(
                   t.path,
                   sqlc.arg(tolerance_degrees)::double precision
               )
               ELSE t.path
           END,
           7
       )::text AS geojson
FROM tracks t
WHERE t.id = sqlc.arg(track_id)
  AND can_read_user_location(
      sqlc.arg(viewer_user_id),
      t.user_id,
      t.started_at
  );

-- name: ListTrackSegments :many
SELECT s.id,
       s.track_id,
       s.started_at,
       s.ended_at,
       s.distance_m,
       s.duration_s,
       COALESCE(c.corrected_activity, s.activity) AS activity,
       s.activity AS inferred_activity,
       s.confidence,
       CASE WHEN c.id IS NULL THEN s.source ELSE 'manual' END AS source,
       (c.id IS NOT NULL) AS manual_override,
       s.algorithm_version,
       ST_AsGeoJSON(s.path, 7)::text AS geojson
FROM track_segments s
JOIN tracks t ON t.id = s.track_id
LEFT JOIN LATERAL (
    SELECT correction.id, correction.corrected_activity
    FROM activity_corrections correction
    WHERE correction.track_segment_id = s.id
      AND correction.reverted_at IS NULL
    ORDER BY correction.created_at DESC
    LIMIT 1
) c ON true
WHERE s.track_id = sqlc.arg(track_id)
  AND can_read_user_location(
      sqlc.arg(viewer_user_id),
      t.user_id,
      t.started_at
  )
ORDER BY s.started_at, s.id;

-- name: DeleteTracksForRebuild :execrows
DELETE FROM tracks
WHERE user_id = sqlc.arg(user_id)
  AND started_at <= sqlc.arg(to_at)
  AND ended_at >= sqlc.arg(from_at);

-- name: CreateActivityCorrection :one
INSERT INTO activity_corrections (
    id,
    track_segment_id,
    corrected_activity,
    user_id
)
SELECT sqlc.arg(id),
       s.id,
       sqlc.arg(corrected_activity),
       t.user_id
FROM track_segments s
JOIN tracks t ON t.id = s.track_id
WHERE s.id = sqlc.arg(track_segment_id)
  AND t.user_id = sqlc.arg(user_id)
RETURNING id, track_segment_id, corrected_activity, user_id,
          segment_started_at, segment_ended_at, created_at, reverted_at;

-- name: RevertActivityCorrection :execrows
UPDATE activity_corrections
SET reverted_at = clock_timestamp()
WHERE id = sqlc.arg(id)
  AND user_id = sqlc.arg(user_id)
  AND reverted_at IS NULL;

-- name: ListUnattachedActivityCorrections :many
SELECT id, corrected_activity, user_id, segment_started_at, segment_ended_at,
       created_at
FROM activity_corrections
WHERE user_id = sqlc.arg(user_id)
  AND track_segment_id IS NULL
  AND reverted_at IS NULL
  AND segment_started_at <= sqlc.arg(to_at)
  AND segment_ended_at >= sqlc.arg(from_at)
ORDER BY segment_started_at, id;

-- name: ReattachActivityCorrection :execrows
UPDATE activity_corrections correction
SET track_segment_id = sqlc.arg(track_segment_id)
FROM track_segments segment
JOIN tracks track ON track.id = segment.track_id
WHERE correction.id = sqlc.arg(correction_id)
  AND correction.user_id = sqlc.arg(user_id)
  AND correction.track_segment_id IS NULL
  AND correction.reverted_at IS NULL
  AND segment.id = sqlc.arg(track_segment_id)
  AND track.user_id = correction.user_id
  AND segment.started_at <= correction.segment_ended_at
  AND segment.ended_at >= correction.segment_started_at;
