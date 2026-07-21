-- name: ListCircleMembersLatest :many
SELECT member.user_id,
       u.display_name,
       latest.sample_id,
       latest.device_id,
       latest.captured_at,
       latest.longitude,
       latest.latitude,
       latest.accuracy_m,
       latest.activity_type,
       latest.activity_confidence,
       latest.battery_percent,
       latest.is_charging,
       EXTRACT(EPOCH FROM (clock_timestamp() - latest.captured_at))::bigint AS age_seconds
FROM circle_memberships viewer
JOIN circle_memberships member
  ON member.circle_id = viewer.circle_id
 AND member.left_at IS NULL
 AND member.sharing_enabled
JOIN users u
  ON u.id = member.user_id
 AND u.disabled_at IS NULL
LEFT JOIN LATERAL (
    SELECT s.id AS sample_id,
           s.device_id,
           s.captured_at,
           ST_X(s.position::geometry) AS longitude,
           ST_Y(s.position::geometry) AS latitude,
           s.accuracy_m,
           s.activity_type,
           s.activity_confidence,
           s.battery_percent,
           s.is_charging
    FROM location_samples s
    WHERE s.user_id = member.user_id
      AND s.captured_at >= member.sharing_started_at
      AND NOT s.excluded_from_derivation
    ORDER BY s.captured_at DESC, s.id DESC
    LIMIT 1
) latest ON true
WHERE viewer.circle_id = sqlc.arg(circle_id)
  AND viewer.user_id = sqlc.arg(viewer_user_id)
  AND viewer.left_at IS NULL
ORDER BY u.display_name, member.user_id;

-- name: GetCircleMemberLatest :one
SELECT s.id AS sample_id,
       s.user_id,
       s.device_id,
       s.captured_at,
       ST_X(s.position::geometry) AS longitude,
       ST_Y(s.position::geometry) AS latitude,
       s.accuracy_m,
       s.activity_type,
       s.activity_confidence,
       s.battery_percent,
       s.is_charging,
       EXTRACT(EPOCH FROM (clock_timestamp() - s.captured_at))::bigint AS age_seconds
FROM circle_memberships viewer
JOIN circle_memberships member
  ON member.circle_id = viewer.circle_id
 AND member.user_id = sqlc.arg(subject_user_id)
 AND member.left_at IS NULL
 AND member.sharing_enabled
JOIN LATERAL (
    SELECT sample.*
    FROM location_samples sample
    WHERE sample.user_id = member.user_id
      AND sample.captured_at >= member.sharing_started_at
      AND NOT sample.excluded_from_derivation
    ORDER BY sample.captured_at DESC, sample.id DESC
    LIMIT 1
) s ON true
WHERE viewer.circle_id = sqlc.arg(circle_id)
  AND viewer.user_id = sqlc.arg(viewer_user_id)
  AND viewer.left_at IS NULL;

-- name: GetOwnLatestSample :one
SELECT s.id AS sample_id,
       s.device_id,
       s.captured_at,
       ST_X(s.position::geometry) AS longitude,
       ST_Y(s.position::geometry) AS latitude,
       s.accuracy_m,
       s.activity_type,
       s.activity_confidence,
       s.battery_percent,
       s.is_charging,
       s.excluded_from_derivation,
       s.anomaly_reason
FROM location_samples s
WHERE s.user_id = sqlc.arg(user_id)
ORDER BY s.captured_at DESC, s.id DESC
LIMIT 1;
