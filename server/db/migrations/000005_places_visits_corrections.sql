-- +goose Up
CREATE TABLE places (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    name text CHECK (name IS NULL OR length(btrim(name)) BETWEEN 1 AND 300),
    category text CHECK (
        category IS NULL
        OR category IN ('home', 'work', 'school', 'food', 'shopping', 'health', 'travel', 'other')
    ),
    center geography(Point, 4326) NOT NULL,
    radius_m double precision NOT NULL DEFAULT 50 CHECK (radius_m BETWEEN 1 AND 100000),
    source text NOT NULL CHECK (
        source IN ('manual', 'cluster', 'geocoder', 'import')
    ),
    geocoder_payload jsonb CHECK (
        geocoder_payload IS NULL OR jsonb_typeof(geocoder_payload) = 'object'
    ),
    visit_count integer NOT NULL DEFAULT 0 CHECK (visit_count >= 0),
    first_seen_at timestamptz,
    last_seen_at timestamptz,
    manually_edited_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (id, user_id),
    CHECK (
        first_seen_at IS NULL
        OR last_seen_at IS NULL
        OR last_seen_at >= first_seen_at
    ),
    CHECK (
        ST_SRID(center::geometry) = 4326
        AND GeometryType(center::geometry) = 'POINT'
        AND ST_X(center::geometry) BETWEEN -180 AND 180
        AND ST_Y(center::geometry) BETWEEN -90 AND 90
    )
);

CREATE INDEX places_user_name_idx
    ON places (user_id, lower(name))
    WHERE name IS NOT NULL;
CREATE INDEX places_center_gix
    ON places USING gist (center);

CREATE TRIGGER places_set_updated_at
BEFORE UPDATE ON places
FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE TABLE visits (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    place_id uuid REFERENCES places(id) ON DELETE SET NULL,
    derivation_key text,
    started_at timestamptz NOT NULL,
    ended_at timestamptz NOT NULL,
    duration_s bigint NOT NULL CHECK (duration_s >= 0),
    center geography(Point, 4326) NOT NULL,
    radius_m double precision NOT NULL CHECK (radius_m BETWEEN 0 AND 100000),
    status text NOT NULL DEFAULT 'suggested' CHECK (
        status IN ('suggested', 'confirmed', 'declined')
    ),
    confidence real NOT NULL CHECK (confidence BETWEEN 0 AND 1),
    name_snapshot text CHECK (
        name_snapshot IS NULL OR length(btrim(name_snapshot)) BETWEEN 1 AND 300
    ),
    manual_override boolean NOT NULL DEFAULT false,
    manually_edited_at timestamptz,
    algorithm_version text NOT NULL CHECK (
        length(btrim(algorithm_version)) BETWEEN 1 AND 100
    ),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    CHECK (ended_at >= started_at),
    CHECK (
        (manual_override AND manually_edited_at IS NOT NULL)
        OR (NOT manual_override AND manually_edited_at IS NULL)
    ),
    CHECK (
        ST_SRID(center::geometry) = 4326
        AND GeometryType(center::geometry) = 'POINT'
        AND ST_X(center::geometry) BETWEEN -180 AND 180
        AND ST_Y(center::geometry) BETWEEN -90 AND 90
    ),
    CHECK (derivation_key IS NULL OR length(derivation_key) BETWEEN 1 AND 200)
);

CREATE UNIQUE INDEX visits_user_derivation_key_uidx
    ON visits (user_id, derivation_key)
    WHERE derivation_key IS NOT NULL;
CREATE INDEX visits_user_started_idx
    ON visits (user_id, started_at, id);
CREATE INDEX visits_user_time_gix
    ON visits USING gist (user_id, tstzrange(started_at, ended_at, '[]'));
CREATE INDEX visits_place_started_idx
    ON visits (place_id, started_at)
    WHERE place_id IS NOT NULL;
CREATE INDEX visits_center_gix
    ON visits USING gist (center);
CREATE INDEX visits_suggestions_idx
    ON visits (user_id, started_at)
    WHERE status = 'suggested' AND NOT manual_override;

CREATE FUNCTION enforce_visit_place_owner()
RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
    IF NEW.place_id IS NOT NULL AND NOT EXISTS (
        SELECT 1
        FROM places
        WHERE id = NEW.place_id
          AND user_id = NEW.user_id
    ) THEN
        RAISE EXCEPTION 'visit and place owners must match'
            USING ERRCODE = 'check_violation';
    END IF;

    RETURN NEW;
END;
$$;

CREATE TRIGGER visits_enforce_place_owner
BEFORE INSERT OR UPDATE OF user_id, place_id ON visits
FOR EACH ROW EXECUTE FUNCTION enforce_visit_place_owner();

CREATE TRIGGER visits_set_updated_at
BEFORE UPDATE ON visits
FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE TABLE visit_samples (
    visit_id uuid NOT NULL REFERENCES visits(id) ON DELETE CASCADE,
    sample_id uuid NOT NULL REFERENCES location_samples(id) ON DELETE CASCADE,
    PRIMARY KEY (visit_id, sample_id),
    UNIQUE (sample_id)
);

CREATE FUNCTION enforce_visit_sample_owner()
RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM visits v
        JOIN location_samples s ON s.id = NEW.sample_id
        WHERE v.id = NEW.visit_id
          AND v.user_id = s.user_id
    ) THEN
        RAISE EXCEPTION 'visit and sample owners must match'
            USING ERRCODE = 'check_violation';
    END IF;

    RETURN NEW;
END;
$$;

CREATE TRIGGER visit_samples_enforce_owner
BEFORE INSERT OR UPDATE ON visit_samples
FOR EACH ROW EXECUTE FUNCTION enforce_visit_sample_owner();

CREATE TABLE activity_corrections (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    track_segment_id uuid REFERENCES track_segments(id) ON DELETE SET NULL,
    corrected_activity text NOT NULL CHECK (
        corrected_activity IN ('stationary', 'walking', 'running', 'cycling', 'driving', 'unknown')
    ),
    user_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    segment_started_at timestamptz NOT NULL,
    segment_ended_at timestamptz NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    reverted_at timestamptz,
    CHECK (segment_ended_at >= segment_started_at),
    CHECK (reverted_at IS NULL OR reverted_at >= created_at)
);

CREATE UNIQUE INDEX activity_corrections_active_segment_uidx
    ON activity_corrections (track_segment_id)
    WHERE track_segment_id IS NOT NULL AND reverted_at IS NULL;
CREATE INDEX activity_corrections_user_time_idx
    ON activity_corrections (user_id, segment_started_at, segment_ended_at)
    WHERE reverted_at IS NULL;

CREATE FUNCTION prepare_activity_correction()
RETURNS trigger
LANGUAGE plpgsql
AS $$
DECLARE
    segment_user_id uuid;
    segment_start timestamptz;
    segment_end timestamptz;
BEGIN
    IF NEW.track_segment_id IS NULL THEN
        IF TG_OP = 'INSERT' THEN
            RAISE EXCEPTION 'new activity correction requires a track segment'
                USING ERRCODE = 'not_null_violation';
        END IF;
        RETURN NEW;
    END IF;

    SELECT t.user_id, s.started_at, s.ended_at
      INTO segment_user_id, segment_start, segment_end
      FROM track_segments s
      JOIN tracks t ON t.id = s.track_id
     WHERE s.id = NEW.track_segment_id
     FOR KEY SHARE OF s;

    IF NOT FOUND THEN
        RAISE EXCEPTION 'track segment % does not exist', NEW.track_segment_id
            USING ERRCODE = 'foreign_key_violation';
    END IF;

    IF segment_user_id <> NEW.user_id THEN
        RAISE EXCEPTION 'activity correction and segment owners must match'
            USING ERRCODE = 'check_violation';
    END IF;

    NEW.segment_started_at := segment_start;
    NEW.segment_ended_at := segment_end;
    RETURN NEW;
END;
$$;

CREATE TRIGGER activity_corrections_prepare
BEFORE INSERT OR UPDATE OF track_segment_id, user_id ON activity_corrections
FOR EACH ROW EXECUTE FUNCTION prepare_activity_correction();

CREATE FUNCTION sync_track_segment_manual_override()
RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
    IF TG_OP <> 'INSERT'
       AND OLD.track_segment_id IS NOT NULL
       AND (
           TG_OP = 'DELETE'
           OR NEW.track_segment_id IS DISTINCT FROM OLD.track_segment_id
           OR NEW.reverted_at IS DISTINCT FROM OLD.reverted_at
       ) THEN
        UPDATE track_segments
           SET manual_override = EXISTS (
               SELECT 1
                 FROM activity_corrections
                WHERE track_segment_id = OLD.track_segment_id
                  AND reverted_at IS NULL
           )
         WHERE id = OLD.track_segment_id;
    END IF;

    IF TG_OP <> 'DELETE' AND NEW.track_segment_id IS NOT NULL THEN
        UPDATE track_segments
           SET manual_override = EXISTS (
               SELECT 1
                 FROM activity_corrections
                WHERE track_segment_id = NEW.track_segment_id
                  AND reverted_at IS NULL
           )
         WHERE id = NEW.track_segment_id;
    END IF;

    RETURN NULL;
END;
$$;

CREATE TRIGGER activity_corrections_sync_override
AFTER INSERT OR UPDATE OR DELETE ON activity_corrections
FOR EACH ROW EXECUTE FUNCTION sync_track_segment_manual_override();

-- +goose Down
DROP TRIGGER IF EXISTS activity_corrections_sync_override ON activity_corrections;
DROP FUNCTION IF EXISTS sync_track_segment_manual_override();
DROP TRIGGER IF EXISTS activity_corrections_prepare ON activity_corrections;
DROP FUNCTION IF EXISTS prepare_activity_correction();
DROP TABLE IF EXISTS activity_corrections;

DROP TRIGGER IF EXISTS visit_samples_enforce_owner ON visit_samples;
DROP FUNCTION IF EXISTS enforce_visit_sample_owner();
DROP TABLE IF EXISTS visit_samples;

DROP TRIGGER IF EXISTS visits_set_updated_at ON visits;
DROP TRIGGER IF EXISTS visits_enforce_place_owner ON visits;
DROP FUNCTION IF EXISTS enforce_visit_place_owner();
DROP TABLE IF EXISTS visits;

DROP TRIGGER IF EXISTS places_set_updated_at ON places;
DROP TABLE IF EXISTS places;
