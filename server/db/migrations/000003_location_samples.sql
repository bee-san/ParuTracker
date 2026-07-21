-- +goose Up
CREATE TABLE location_samples (
    id uuid PRIMARY KEY,
    user_id uuid NOT NULL,
    device_id uuid NOT NULL,
    captured_at timestamptz NOT NULL,
    received_at timestamptz NOT NULL DEFAULT now(),
    position geography(Point, 4326) NOT NULL,
    accuracy_m double precision NOT NULL CHECK (accuracy_m >= 0 AND accuracy_m <= 100000),
    altitude_m double precision CHECK (altitude_m BETWEEN -15000 AND 100000),
    vertical_accuracy_m double precision CHECK (
        vertical_accuracy_m >= 0 AND vertical_accuracy_m <= 100000
    ),
    speed_mps double precision CHECK (speed_mps >= 0 AND speed_mps <= 10000),
    bearing_deg double precision CHECK (bearing_deg >= 0 AND bearing_deg < 360),
    bearing_accuracy_deg double precision CHECK (
        bearing_accuracy_deg >= 0 AND bearing_accuracy_deg <= 180
    ),
    activity_type text CHECK (
        activity_type IS NULL
        OR activity_type IN ('stationary', 'walking', 'running', 'cycling', 'driving', 'unknown')
    ),
    activity_confidence real CHECK (
        activity_confidence IS NULL
        OR activity_confidence BETWEEN 0 AND 1
    ),
    activity_source text CHECK (
        activity_source IS NULL
        OR activity_source IN (
            'client_transition',
            'client_activity',
            'provider',
            'server_inferred',
            'unknown'
        )
    ),
    battery_percent smallint CHECK (battery_percent BETWEEN 0 AND 100),
    is_charging boolean,
    is_mock boolean NOT NULL DEFAULT false,
    provider text CHECK (provider IS NULL OR length(provider) <= 100),
    sequence_number bigint CHECK (sequence_number >= 0),
    client_timezone text CHECK (
        client_timezone IS NULL OR length(btrim(client_timezone)) BETWEEN 1 AND 100
    ),
    metadata jsonb NOT NULL DEFAULT '{}'::jsonb CHECK (jsonb_typeof(metadata) = 'object'),
    anomaly_reason text CHECK (
        anomaly_reason IS NULL OR length(anomaly_reason) <= 200
    ),
    excluded_from_derivation boolean NOT NULL DEFAULT false,
    anomaly_checked_at timestamptz,
    derived_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (device_id, user_id)
        REFERENCES devices(id, user_id)
        ON DELETE CASCADE,
    CHECK (received_at >= created_at - interval '1 minute'),
    CHECK (created_at >= received_at - interval '1 minute'),
    CHECK (
        ST_SRID(position::geometry) = 4326
        AND GeometryType(position::geometry) = 'POINT'
        AND ST_X(position::geometry) BETWEEN -180 AND 180
        AND ST_Y(position::geometry) BETWEEN -90 AND 90
    ),
    CHECK (
        (excluded_from_derivation AND anomaly_reason IS NOT NULL)
        OR NOT excluded_from_derivation
    )
);

CREATE UNIQUE INDEX location_samples_device_sequence_uidx
    ON location_samples (device_id, sequence_number)
    WHERE sequence_number IS NOT NULL;
CREATE INDEX location_samples_user_captured_idx
    ON location_samples (user_id, captured_at, id);
CREATE INDEX location_samples_device_captured_idx
    ON location_samples (device_id, captured_at, id);
CREATE INDEX location_samples_anomaly_pending_idx
    ON location_samples (user_id, captured_at, id)
    WHERE anomaly_checked_at IS NULL;
CREATE INDEX location_samples_derivation_pending_idx
    ON location_samples (user_id, captured_at, id)
    WHERE NOT excluded_from_derivation AND derived_at IS NULL;
CREATE INDEX location_samples_position_gix
    ON location_samples USING gist (position);

CREATE FUNCTION protect_location_sample_source()
RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
    IF NEW.id IS DISTINCT FROM OLD.id
       OR NEW.user_id IS DISTINCT FROM OLD.user_id
       OR NEW.device_id IS DISTINCT FROM OLD.device_id
       OR NEW.captured_at IS DISTINCT FROM OLD.captured_at
       OR NEW.position IS DISTINCT FROM OLD.position THEN
        RAISE EXCEPTION
            'location sample identity, owner, device, captured_at, and position are immutable'
            USING ERRCODE = 'integrity_constraint_violation';
    END IF;

    RETURN NEW;
END;
$$;

CREATE TRIGGER location_samples_protect_source
BEFORE UPDATE ON location_samples
FOR EACH ROW EXECUTE FUNCTION protect_location_sample_source();

-- +goose Down
DROP TRIGGER IF EXISTS location_samples_protect_source ON location_samples;
DROP FUNCTION IF EXISTS protect_location_sample_source();
DROP TABLE IF EXISTS location_samples;
