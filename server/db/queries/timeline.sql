-- name: ListTimelineVisits :many
SELECT v.id,
       v.started_at,
       v.ended_at,
       v.duration_s,
       v.place_id,
       COALESCE(v.name_snapshot, p.name) AS display_name,
       p.category,
       v.status,
       v.confidence,
       v.manual_override,
       ST_X(v.center::geometry) AS longitude,
       ST_Y(v.center::geometry) AS latitude,
       v.radius_m
FROM visits v
LEFT JOIN places p ON p.id = v.place_id
WHERE v.user_id = sqlc.arg(subject_user_id)
  AND v.started_at < sqlc.arg(day_end)
  AND v.ended_at >= sqlc.arg(day_start)
  AND v.status <> 'declined'
  AND can_read_user_location(
      sqlc.arg(viewer_user_id),
      v.user_id,
      v.started_at
  )
ORDER BY v.started_at, v.id;

-- name: ListTimelineTracks :many
SELECT t.id,
       t.started_at,
       t.ended_at,
       t.distance_m,
       t.duration_s,
       t.dominant_activity,
       t.confidence,
       t.algorithm_version
FROM tracks t
WHERE t.user_id = sqlc.arg(subject_user_id)
  AND t.started_at < sqlc.arg(day_end)
  AND t.ended_at >= sqlc.arg(day_start)
  AND can_read_user_location(
      sqlc.arg(viewer_user_id),
      t.user_id,
      t.started_at
  )
ORDER BY t.started_at, t.id;

-- name: GetTimelineSummary :one
WITH authorized_tracks AS (
    SELECT t.distance_m, t.duration_s
    FROM tracks t
    WHERE t.user_id = sqlc.arg(subject_user_id)
      AND t.started_at < sqlc.arg(day_end)
      AND t.ended_at >= sqlc.arg(day_start)
      AND can_read_user_location(
          sqlc.arg(viewer_user_id),
          t.user_id,
          t.started_at
      )
),
authorized_visits AS (
    SELECT v.duration_s, v.place_id
    FROM visits v
    WHERE v.user_id = sqlc.arg(subject_user_id)
      AND v.started_at < sqlc.arg(day_end)
      AND v.ended_at >= sqlc.arg(day_start)
      AND v.status <> 'declined'
      AND can_read_user_location(
          sqlc.arg(viewer_user_id),
          v.user_id,
          v.started_at
      )
)
SELECT COALESCE((SELECT sum(distance_m) FROM authorized_tracks), 0)::double precision
           AS distance_m,
       COALESCE((SELECT sum(duration_s) FROM authorized_tracks), 0)::bigint
           AS moving_duration_s,
       COALESCE((SELECT sum(duration_s) FROM authorized_visits), 0)::bigint
           AS stationary_duration_s,
       (SELECT count(DISTINCT place_id)
        FROM authorized_visits
        WHERE place_id IS NOT NULL)::bigint AS distinct_places;

-- name: GetTimelineBounds :one
WITH timeline_geometry AS (
    SELECT t.path AS geom
    FROM tracks t
    WHERE t.user_id = sqlc.arg(subject_user_id)
      AND t.started_at < sqlc.arg(day_end)
      AND t.ended_at >= sqlc.arg(day_start)
      AND can_read_user_location(
          sqlc.arg(viewer_user_id),
          t.user_id,
          t.started_at
      )
    UNION ALL
    SELECT v.center::geometry AS geom
    FROM visits v
    WHERE v.user_id = sqlc.arg(subject_user_id)
      AND v.started_at < sqlc.arg(day_end)
      AND v.ended_at >= sqlc.arg(day_start)
      AND v.status <> 'declined'
      AND can_read_user_location(
          sqlc.arg(viewer_user_id),
          v.user_id,
          v.started_at
      )
),
bounds AS (
    SELECT ST_Extent(geom) AS box
    FROM timeline_geometry
)
SELECT ST_XMin(box) AS min_longitude,
       ST_YMin(box) AS min_latitude,
       ST_XMax(box) AS max_longitude,
       ST_YMax(box) AS max_latitude
FROM bounds;
