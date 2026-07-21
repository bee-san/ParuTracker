-- +goose Up
CREATE TABLE tracks (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    started_at timestamptz NOT NULL,
    ended_at timestamptz NOT NULL,
    path geometry(LineString, 4326) NOT NULL,
    distance_m double precision NOT NULL CHECK (
        distance_m >= 0 AND distance_m <= 100000000
    ),
    duration_s bigint NOT NULL CHECK (duration_s >= 0),
    dominant_activity text NOT NULL DEFAULT 'unknown' CHECK (
        dominant_activity IN ('stationary', 'walking', 'running', 'cycling', 'driving', 'unknown')
    ),
    confidence real NOT NULL DEFAULT 0 CHECK (confidence BETWEEN 0 AND 1),
    algorithm_version text NOT NULL CHECK (
        length(btrim(algorithm_version)) BETWEEN 1 AND 100
    ),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    CHECK (ended_at >= started_at),
    CHECK (
        ST_SRID(path) = 4326
        AND GeometryType(path) = 'LINESTRING'
        AND NOT ST_IsEmpty(path)
        AND ST_IsValid(path)
        AND ST_NPoints(path) >= 2
        AND ST_XMin(Box3D(path)) BETWEEN -180 AND 180
        AND ST_XMax(Box3D(path)) BETWEEN -180 AND 180
        AND ST_YMin(Box3D(path)) BETWEEN -90 AND 90
        AND ST_YMax(Box3D(path)) BETWEEN -90 AND 90
    )
);

CREATE INDEX tracks_user_started_idx
    ON tracks (user_id, started_at, id);
CREATE INDEX tracks_user_time_gix
    ON tracks USING gist (user_id, tstzrange(started_at, ended_at, '[]'));
CREATE INDEX tracks_path_gix
    ON tracks USING gist (path);

CREATE TRIGGER tracks_set_updated_at
BEFORE UPDATE ON tracks
FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE TABLE track_segments (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    track_id uuid NOT NULL REFERENCES tracks(id) ON DELETE CASCADE,
    started_at timestamptz NOT NULL,
    ended_at timestamptz NOT NULL,
    path geometry(LineString, 4326) NOT NULL,
    distance_m double precision NOT NULL CHECK (
        distance_m >= 0 AND distance_m <= 100000000
    ),
    duration_s bigint NOT NULL CHECK (duration_s >= 0),
    activity text NOT NULL CHECK (
        activity IN ('stationary', 'walking', 'running', 'cycling', 'driving', 'unknown')
    ),
    confidence real NOT NULL CHECK (confidence BETWEEN 0 AND 1),
    source text NOT NULL CHECK (
        source IN (
            'client_transition',
            'client_activity',
            'provider_speed',
            'server_inferred',
            'fused',
            'unknown'
        )
    ),
    manual_override boolean NOT NULL DEFAULT false,
    algorithm_version text NOT NULL CHECK (
        length(btrim(algorithm_version)) BETWEEN 1 AND 100
    ),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    CHECK (ended_at >= started_at),
    CHECK (
        ST_SRID(path) = 4326
        AND GeometryType(path) = 'LINESTRING'
        AND NOT ST_IsEmpty(path)
        AND ST_IsValid(path)
        AND ST_NPoints(path) >= 2
        AND ST_XMin(Box3D(path)) BETWEEN -180 AND 180
        AND ST_XMax(Box3D(path)) BETWEEN -180 AND 180
        AND ST_YMin(Box3D(path)) BETWEEN -90 AND 90
        AND ST_YMax(Box3D(path)) BETWEEN -90 AND 90
    )
);

CREATE INDEX track_segments_track_started_idx
    ON track_segments (track_id, started_at, id);
CREATE INDEX track_segments_path_gix
    ON track_segments USING gist (path);

CREATE FUNCTION enforce_track_segment_bounds()
RETURNS trigger
LANGUAGE plpgsql
AS $$
DECLARE
    track_start timestamptz;
    track_end timestamptz;
BEGIN
    SELECT started_at, ended_at
      INTO track_start, track_end
      FROM tracks
     WHERE id = NEW.track_id
     FOR KEY SHARE;

    IF NOT FOUND THEN
        RAISE EXCEPTION 'track % does not exist', NEW.track_id
            USING ERRCODE = 'foreign_key_violation';
    END IF;

    IF NEW.started_at < track_start OR NEW.ended_at > track_end THEN
        RAISE EXCEPTION 'track segment must be within its track time range'
            USING ERRCODE = 'check_violation';
    END IF;

    RETURN NEW;
END;
$$;

CREATE TRIGGER track_segments_enforce_bounds
BEFORE INSERT OR UPDATE OF track_id, started_at, ended_at ON track_segments
FOR EACH ROW EXECUTE FUNCTION enforce_track_segment_bounds();

CREATE TRIGGER track_segments_set_updated_at
BEFORE UPDATE ON track_segments
FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE TABLE track_samples (
    track_id uuid NOT NULL REFERENCES tracks(id) ON DELETE CASCADE,
    sample_id uuid NOT NULL REFERENCES location_samples(id) ON DELETE CASCADE,
    ordinal integer NOT NULL CHECK (ordinal >= 0),
    PRIMARY KEY (track_id, sample_id),
    UNIQUE (track_id, ordinal),
    UNIQUE (sample_id)
);

CREATE FUNCTION enforce_track_sample_owner()
RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM tracks t
        JOIN location_samples s ON s.id = NEW.sample_id
        WHERE t.id = NEW.track_id
          AND t.user_id = s.user_id
    ) THEN
        RAISE EXCEPTION 'track and sample owners must match'
            USING ERRCODE = 'check_violation';
    END IF;

    RETURN NEW;
END;
$$;

CREATE TRIGGER track_samples_enforce_owner
BEFORE INSERT OR UPDATE ON track_samples
FOR EACH ROW EXECUTE FUNCTION enforce_track_sample_owner();

-- +goose Down
DROP TRIGGER IF EXISTS track_samples_enforce_owner ON track_samples;
DROP FUNCTION IF EXISTS enforce_track_sample_owner();
DROP TABLE IF EXISTS track_samples;

DROP TRIGGER IF EXISTS track_segments_set_updated_at ON track_segments;
DROP TRIGGER IF EXISTS track_segments_enforce_bounds ON track_segments;
DROP FUNCTION IF EXISTS enforce_track_segment_bounds();
DROP TABLE IF EXISTS track_segments;

DROP TRIGGER IF EXISTS tracks_set_updated_at ON tracks;
DROP TABLE IF EXISTS tracks;
