-- +goose Up
CREATE TABLE place_geocoding_jobs (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    place_id uuid NOT NULL UNIQUE REFERENCES places(id) ON DELETE CASCADE,
    place_center geography(Point, 4326) NOT NULL,
    place_name text CHECK (
        place_name IS NULL OR length(btrim(place_name)) BETWEEN 1 AND 300
    ),
    place_category text CHECK (
        place_category IS NULL
        OR place_category IN (
            'home', 'work', 'school', 'food', 'shopping', 'health', 'travel', 'other'
        )
    ),
    place_radius_m double precision NOT NULL CHECK (
        place_radius_m BETWEEN 1 AND 100000
    ),
    place_source text NOT NULL CHECK (place_source = 'cluster'),
    place_updated_at timestamptz NOT NULL,
    status text NOT NULL DEFAULT 'queued' CHECK (
        status IN ('queued', 'running', 'succeeded', 'failed', 'superseded')
    ),
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    available_at timestamptz NOT NULL DEFAULT now(),
    claim_token uuid,
    lease_expires_at timestamptz,
    error_code text CHECK (
        error_code IS NULL OR length(error_code) BETWEEN 1 AND 100
    ),
    started_at timestamptz,
    completed_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    CHECK (
        ST_SRID(place_center::geometry) = 4326
        AND GeometryType(place_center::geometry) = 'POINT'
        AND ST_X(place_center::geometry) BETWEEN -180 AND 180
        AND ST_Y(place_center::geometry) BETWEEN -90 AND 90
    ),
    CHECK (
        (status = 'queued'
            AND claim_token IS NULL
            AND lease_expires_at IS NULL
            AND started_at IS NULL
            AND completed_at IS NULL)
        OR (status = 'running'
            AND claim_token IS NOT NULL
            AND lease_expires_at IS NOT NULL
            AND started_at IS NOT NULL
            AND completed_at IS NULL)
        OR (status IN ('succeeded', 'failed', 'superseded')
            AND claim_token IS NULL
            AND lease_expires_at IS NULL
            AND started_at IS NOT NULL
            AND completed_at IS NOT NULL)
    )
);

CREATE INDEX place_geocoding_jobs_queued_claim_idx
    ON place_geocoding_jobs (available_at, created_at, id)
    WHERE status = 'queued';
CREATE INDEX place_geocoding_jobs_running_lease_idx
    ON place_geocoding_jobs (lease_expires_at, created_at, id)
    WHERE status = 'running';

CREATE TRIGGER place_geocoding_jobs_set_updated_at
BEFORE UPDATE ON place_geocoding_jobs
FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- +goose Down
DROP TRIGGER IF EXISTS place_geocoding_jobs_set_updated_at
    ON place_geocoding_jobs;
DROP TABLE IF EXISTS place_geocoding_jobs;
