-- name: CreatePlace :one
INSERT INTO places (
    id,
    user_id,
    name,
    category,
    center,
    radius_m,
    source,
    manually_edited_at
)
VALUES (
    sqlc.arg(id),
    sqlc.arg(user_id),
    sqlc.narg(name),
    sqlc.narg(category),
    ST_SetSRID(ST_MakePoint(sqlc.arg(longitude), sqlc.arg(latitude)), 4326)::geography,
    sqlc.arg(radius_m),
    'manual',
    clock_timestamp()
)
RETURNING id, user_id, name, category, radius_m, source, visit_count,
          first_seen_at, last_seen_at, manually_edited_at, created_at, updated_at;

-- name: UpsertDerivedPlace :one
INSERT INTO places (
    id,
    user_id,
    name,
    category,
    center,
    radius_m,
    source,
    geocoder_payload,
    visit_count,
    first_seen_at,
    last_seen_at
)
VALUES (
    sqlc.arg(id),
    sqlc.arg(user_id),
    sqlc.narg(name),
    sqlc.narg(category),
    ST_SetSRID(ST_MakePoint(sqlc.arg(longitude), sqlc.arg(latitude)), 4326)::geography,
    sqlc.arg(radius_m),
    sqlc.arg(source),
    sqlc.narg(geocoder_payload),
    sqlc.arg(visit_count),
    sqlc.narg(first_seen_at),
    sqlc.narg(last_seen_at)
)
ON CONFLICT (id) DO UPDATE
SET name = CASE
        WHEN places.manually_edited_at IS NULL THEN EXCLUDED.name
        ELSE places.name
    END,
    category = CASE
        WHEN places.manually_edited_at IS NULL THEN EXCLUDED.category
        ELSE places.category
    END,
    center = CASE
        WHEN places.manually_edited_at IS NULL THEN EXCLUDED.center
        ELSE places.center
    END,
    radius_m = CASE
        WHEN places.manually_edited_at IS NULL THEN EXCLUDED.radius_m
        ELSE places.radius_m
    END,
    source = CASE
        WHEN places.manually_edited_at IS NULL THEN EXCLUDED.source
        ELSE places.source
    END,
    geocoder_payload = CASE
        WHEN places.manually_edited_at IS NULL THEN EXCLUDED.geocoder_payload
        ELSE places.geocoder_payload
    END,
    visit_count = EXCLUDED.visit_count,
    first_seen_at = CASE
        WHEN places.first_seen_at IS NULL THEN EXCLUDED.first_seen_at
        WHEN EXCLUDED.first_seen_at IS NULL THEN places.first_seen_at
        ELSE LEAST(places.first_seen_at, EXCLUDED.first_seen_at)
    END,
    last_seen_at = CASE
        WHEN places.last_seen_at IS NULL THEN EXCLUDED.last_seen_at
        WHEN EXCLUDED.last_seen_at IS NULL THEN places.last_seen_at
        ELSE GREATEST(places.last_seen_at, EXCLUDED.last_seen_at)
    END
WHERE places.user_id = EXCLUDED.user_id
RETURNING id, user_id, name, category, radius_m, source, visit_count,
          first_seen_at, last_seen_at, manually_edited_at, created_at, updated_at;

-- name: FindNearbyPlaces :many
SELECT id,
       user_id,
       name,
       category,
       radius_m,
       source,
       visit_count,
       manually_edited_at,
       ST_X(center::geometry) AS longitude,
       ST_Y(center::geometry) AS latitude,
       ST_Distance(
           center,
           ST_SetSRID(
               ST_MakePoint(sqlc.arg(longitude), sqlc.arg(latitude)),
               4326
           )::geography
       ) AS distance_m
FROM places
WHERE user_id = sqlc.arg(user_id)
  AND ST_DWithin(
      center,
      ST_SetSRID(
          ST_MakePoint(sqlc.arg(longitude), sqlc.arg(latitude)),
          4326
      )::geography,
      GREATEST(radius_m, sqlc.arg(minimum_radius_m)::double precision)
  )
ORDER BY (manually_edited_at IS NOT NULL) DESC, distance_m, id
LIMIT sqlc.arg(row_limit);

-- name: ListPlaces :many
SELECT id,
       user_id,
       name,
       category,
       radius_m,
       source,
       visit_count,
       first_seen_at,
       last_seen_at,
       manually_edited_at,
       ST_X(center::geometry) AS longitude,
       ST_Y(center::geometry) AS latitude,
       created_at,
       updated_at
FROM places
WHERE user_id = sqlc.arg(user_id)
ORDER BY COALESCE(name, ''), id
LIMIT sqlc.arg(row_limit)
OFFSET sqlc.arg(row_offset);

-- name: GetPlace :one
SELECT id,
       user_id,
       name,
       category,
       radius_m,
       source,
       visit_count,
       first_seen_at,
       last_seen_at,
       manually_edited_at,
       ST_X(center::geometry) AS longitude,
       ST_Y(center::geometry) AS latitude,
       geocoder_payload,
       created_at,
       updated_at
FROM places
WHERE id = sqlc.arg(id)
  AND user_id = sqlc.arg(user_id);

-- name: UpdatePlace :one
UPDATE places
SET name = sqlc.narg(name),
    category = sqlc.narg(category),
    center = ST_SetSRID(
        ST_MakePoint(sqlc.arg(longitude), sqlc.arg(latitude)),
        4326
    )::geography,
    radius_m = sqlc.arg(radius_m),
    source = 'manual',
    manually_edited_at = clock_timestamp()
WHERE id = sqlc.arg(id)
  AND user_id = sqlc.arg(user_id)
RETURNING id, user_id, name, category, radius_m, source, visit_count,
          first_seen_at, last_seen_at, manually_edited_at, created_at, updated_at;

-- name: EnqueuePlaceGeocoding :execrows
INSERT INTO place_geocoding_jobs (
    place_id,
    place_center,
    place_name,
    place_category,
    place_radius_m,
    place_source,
    place_updated_at
)
SELECT id,
       center,
       name,
       category,
       radius_m,
       source,
       updated_at
FROM places
WHERE id = ANY(sqlc.arg(place_ids)::uuid[])
  AND source = 'cluster'
  AND manually_edited_at IS NULL
ON CONFLICT (place_id) DO NOTHING;

-- name: ClaimPlaceGeocoding :one
WITH candidate AS (
    SELECT id
    FROM place_geocoding_jobs
    WHERE (
        status = 'queued'
        AND available_at <= clock_timestamp()
    ) OR (
        status = 'running'
        AND lease_expires_at <= clock_timestamp()
    )
    ORDER BY CASE
                 WHEN status = 'queued' THEN available_at
                 ELSE lease_expires_at
             END,
             created_at,
             id
    FOR UPDATE SKIP LOCKED
    LIMIT 1
),
claimed AS (
    UPDATE place_geocoding_jobs job
    SET status = 'running',
        attempts = job.attempts + 1,
        claim_token = gen_random_uuid(),
        lease_expires_at = clock_timestamp()
            + make_interval(secs => sqlc.arg(lease_seconds)::double precision),
        error_code = NULL,
        started_at = clock_timestamp(),
        completed_at = NULL
    FROM candidate
    WHERE job.id = candidate.id
    RETURNING job.*
)
SELECT claimed.id,
       claimed.claim_token,
       claimed.attempts,
       ST_X(claimed.place_center::geometry) AS longitude,
       ST_Y(claimed.place_center::geometry) AS latitude,
       EXISTS (
           SELECT 1
           FROM places place
           WHERE place.id = claimed.place_id
             AND place.manually_edited_at IS NULL
             AND place.source = claimed.place_source
             AND place.name IS NOT DISTINCT FROM claimed.place_name
             AND place.category IS NOT DISTINCT FROM claimed.place_category
             AND place.radius_m = claimed.place_radius_m
             AND place.updated_at = claimed.place_updated_at
             AND ST_Equals(
                 place.center::geometry,
                 claimed.place_center::geometry
             )
       ) AS applicable
FROM claimed;

-- name: RetryPlaceGeocoding :execrows
UPDATE place_geocoding_jobs
SET status = 'queued',
    available_at = sqlc.arg(available_at),
    claim_token = NULL,
    lease_expires_at = NULL,
    error_code = sqlc.arg(error_code),
    started_at = NULL,
    completed_at = NULL
WHERE id = sqlc.arg(id)
  AND status = 'running'
  AND claim_token = sqlc.arg(claim_token);

-- name: FailPlaceGeocoding :execrows
UPDATE place_geocoding_jobs
SET status = 'failed',
    claim_token = NULL,
    lease_expires_at = NULL,
    error_code = sqlc.arg(error_code),
    completed_at = clock_timestamp()
WHERE id = sqlc.arg(id)
  AND status = 'running'
  AND claim_token = sqlc.arg(claim_token);

-- name: SupersedePlaceGeocoding :execrows
UPDATE place_geocoding_jobs
SET status = 'superseded',
    claim_token = NULL,
    lease_expires_at = NULL,
    error_code = NULL,
    completed_at = clock_timestamp()
WHERE id = sqlc.arg(id)
  AND status = 'running'
  AND claim_token = sqlc.arg(claim_token);

-- name: ApplyPlaceGeocoderResult :one
WITH active AS (
    SELECT job.*
    FROM place_geocoding_jobs job
    WHERE job.id = sqlc.arg(id)
      AND job.status = 'running'
      AND job.claim_token = sqlc.arg(claim_token)
    FOR UPDATE
),
applied AS (
    UPDATE places place
    SET name = COALESCE(place.name, sqlc.narg(name)),
        category = COALESCE(place.category, sqlc.narg(category)),
        geocoder_payload = sqlc.arg(geocoder_payload)::jsonb,
        source = 'geocoder'
    FROM active job
    WHERE place.id = job.place_id
      AND place.manually_edited_at IS NULL
      AND place.source = job.place_source
      AND place.name IS NOT DISTINCT FROM job.place_name
      AND place.category IS NOT DISTINCT FROM job.place_category
      AND place.radius_m = job.place_radius_m
      AND place.updated_at = job.place_updated_at
      AND ST_Equals(place.center::geometry, job.place_center::geometry)
    RETURNING place.id
),
finished AS (
    UPDATE place_geocoding_jobs job
    SET status = CASE
            WHEN EXISTS (SELECT 1 FROM applied) THEN 'succeeded'
            ELSE 'superseded'
        END,
        claim_token = NULL,
        lease_expires_at = NULL,
        error_code = NULL,
        completed_at = clock_timestamp()
    FROM active
    WHERE job.id = active.id
    RETURNING job.status
)
SELECT status
FROM finished;

-- name: RecountPlaceVisits :execrows
UPDATE places p
SET visit_count = aggregate.visit_count,
    first_seen_at = aggregate.first_seen_at,
    last_seen_at = aggregate.last_seen_at
FROM (
    SELECT place_id,
           count(*)::integer AS visit_count,
           min(started_at) AS first_seen_at,
           max(ended_at) AS last_seen_at
    FROM visits
    WHERE user_id = sqlc.arg(user_id)
      AND place_id IS NOT NULL
      AND status <> 'declined'
    GROUP BY place_id
) aggregate
WHERE p.id = aggregate.place_id
  AND p.user_id = sqlc.arg(user_id);

-- name: DeletePlace :execrows
DELETE FROM places
WHERE id = sqlc.arg(id)
  AND user_id = sqlc.arg(user_id);
