-- +goose Up
CREATE TABLE derivation_watermarks (
    user_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    pipeline text NOT NULL CHECK (
        pipeline IN ('anomaly', 'tracks', 'activity', 'visits', 'places')
    ),
    processed_through timestamptz NOT NULL,
    algorithm_version text NOT NULL CHECK (
        length(btrim(algorithm_version)) BETWEEN 1 AND 100
    ),
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, pipeline)
);

CREATE TABLE derivation_rebuilds (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    from_at timestamptz NOT NULL,
    to_at timestamptz NOT NULL,
    pipelines text[] NOT NULL DEFAULT ARRAY['anomaly', 'tracks', 'activity', 'visits']::text[],
    reason text NOT NULL CHECK (
        reason IN ('late_samples', 'deletion', 'algorithm_upgrade', 'manual_request', 'device_deletion')
    ),
    source_id uuid,
    status text NOT NULL DEFAULT 'queued' CHECK (
        status IN ('queued', 'running', 'succeeded', 'failed', 'cancelled')
    ),
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    available_at timestamptz NOT NULL DEFAULT now(),
    started_at timestamptz,
    completed_at timestamptz,
    error_code text CHECK (error_code IS NULL OR length(error_code) <= 100),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    CHECK (to_at >= from_at),
    CHECK (cardinality(pipelines) > 0),
    CHECK (
        pipelines <@ ARRAY['anomaly', 'tracks', 'activity', 'visits', 'places']::text[]
    ),
    CHECK (started_at IS NULL OR started_at >= created_at),
    CHECK (completed_at IS NULL OR completed_at >= COALESCE(started_at, created_at))
);

CREATE INDEX derivation_rebuilds_claim_idx
    ON derivation_rebuilds (available_at, created_at)
    WHERE status = 'queued';
CREATE INDEX derivation_rebuilds_user_range_gix
    ON derivation_rebuilds USING gist (user_id, tstzrange(from_at, to_at, '[]'));

CREATE TRIGGER derivation_rebuilds_set_updated_at
BEFORE UPDATE ON derivation_rebuilds
FOR EACH ROW EXECUTE FUNCTION set_updated_at();

-- +goose Down
DROP TRIGGER IF EXISTS derivation_rebuilds_set_updated_at ON derivation_rebuilds;
DROP TABLE IF EXISTS derivation_rebuilds;
DROP TABLE IF EXISTS derivation_watermarks;
