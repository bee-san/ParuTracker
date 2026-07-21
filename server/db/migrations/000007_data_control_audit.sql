-- +goose Up
CREATE TABLE export_jobs (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    requested_by_device_id uuid REFERENCES devices(id) ON DELETE SET NULL,
    format text NOT NULL CHECK (format IN ('geojson', 'gpx', 'json')),
    from_at timestamptz,
    to_at timestamptz,
    status text NOT NULL DEFAULT 'queued' CHECK (
        status IN ('queued', 'running', 'succeeded', 'failed', 'expired', 'cancelled')
    ),
    download_token_hash bytea UNIQUE CHECK (
        download_token_hash IS NULL OR octet_length(download_token_hash) = 32
    ),
    download_token_prefix text CHECK (
        download_token_prefix IS NULL
        OR (
            length(download_token_prefix) BETWEEN 6 AND 32
            AND download_token_prefix ~ '^[A-Za-z0-9_-]+$'
        )
    ),
    object_key text CHECK (object_key IS NULL OR length(object_key) <= 1000),
    content_sha256 bytea CHECK (
        content_sha256 IS NULL OR octet_length(content_sha256) = 32
    ),
    content_size_bytes bigint CHECK (content_size_bytes IS NULL OR content_size_bytes >= 0),
    expires_at timestamptz,
    error_code text CHECK (error_code IS NULL OR length(error_code) <= 100),
    created_at timestamptz NOT NULL DEFAULT now(),
    started_at timestamptz,
    completed_at timestamptz,
    updated_at timestamptz NOT NULL DEFAULT now(),
    CHECK (
        (from_at IS NULL AND to_at IS NULL)
        OR (from_at IS NOT NULL AND to_at IS NOT NULL AND to_at >= from_at)
    ),
    CHECK (
        (download_token_hash IS NULL) = (download_token_prefix IS NULL)
    ),
    CHECK (started_at IS NULL OR started_at >= created_at),
    CHECK (completed_at IS NULL OR completed_at >= COALESCE(started_at, created_at)),
    CHECK (expires_at IS NULL OR expires_at >= COALESCE(completed_at, created_at))
);

CREATE INDEX export_jobs_user_created_idx
    ON export_jobs (user_id, created_at DESC, id);
CREATE INDEX export_jobs_claim_idx
    ON export_jobs (created_at)
    WHERE status = 'queued';
CREATE INDEX export_jobs_expiry_idx
    ON export_jobs (expires_at)
    WHERE status = 'succeeded';
CREATE INDEX export_jobs_token_prefix_idx
    ON export_jobs (download_token_prefix)
    WHERE download_token_hash IS NOT NULL;

CREATE FUNCTION enforce_export_device_owner()
RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
    IF NEW.requested_by_device_id IS NOT NULL AND NOT EXISTS (
        SELECT 1
        FROM devices
        WHERE id = NEW.requested_by_device_id
          AND user_id = NEW.user_id
    ) THEN
        RAISE EXCEPTION 'export requester device must belong to the export owner'
            USING ERRCODE = 'check_violation';
    END IF;

    RETURN NEW;
END;
$$;

CREATE TRIGGER export_jobs_enforce_device_owner
BEFORE INSERT OR UPDATE OF user_id, requested_by_device_id ON export_jobs
FOR EACH ROW EXECUTE FUNCTION enforce_export_device_owner();

CREATE TRIGGER export_jobs_set_updated_at
BEFORE UPDATE ON export_jobs
FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE TABLE deletion_requests (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    requested_by_device_id uuid REFERENCES devices(id) ON DELETE SET NULL,
    kind text NOT NULL CHECK (
        kind IN ('range', 'device', 'all_location_data', 'account')
    ),
    -- Kept as an immutable identifier snapshot so a completed device deletion
    -- does not invalidate its own request record.
    target_device_id uuid,
    from_at timestamptz,
    to_at timestamptz,
    status text NOT NULL DEFAULT 'previewed' CHECK (
        status IN ('previewed', 'queued', 'running', 'succeeded', 'failed', 'cancelled')
    ),
    preview_counts jsonb NOT NULL DEFAULT '{}'::jsonb CHECK (
        jsonb_typeof(preview_counts) = 'object'
    ),
    error_code text CHECK (error_code IS NULL OR length(error_code) <= 100),
    created_at timestamptz NOT NULL DEFAULT now(),
    confirmed_at timestamptz,
    started_at timestamptz,
    completed_at timestamptz,
    updated_at timestamptz NOT NULL DEFAULT now(),
    CHECK (
        (kind = 'range'
            AND target_device_id IS NULL
            AND from_at IS NOT NULL
            AND to_at IS NOT NULL
            AND to_at >= from_at)
        OR (kind = 'device'
            AND target_device_id IS NOT NULL
            AND from_at IS NULL
            AND to_at IS NULL)
        OR (kind IN ('all_location_data', 'account')
            AND target_device_id IS NULL
            AND from_at IS NULL
            AND to_at IS NULL)
    ),
    CHECK (confirmed_at IS NULL OR confirmed_at >= created_at),
    CHECK (started_at IS NULL OR started_at >= COALESCE(confirmed_at, created_at)),
    CHECK (completed_at IS NULL OR completed_at >= COALESCE(started_at, created_at))
);

CREATE INDEX deletion_requests_user_created_idx
    ON deletion_requests (user_id, created_at DESC, id);
CREATE INDEX deletion_requests_claim_idx
    ON deletion_requests (confirmed_at, created_at)
    WHERE status = 'queued';

CREATE FUNCTION enforce_deletion_device_owners()
RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
    IF NEW.requested_by_device_id IS NOT NULL AND NOT EXISTS (
        SELECT 1
        FROM devices
        WHERE id = NEW.requested_by_device_id
          AND user_id = NEW.user_id
    ) THEN
        RAISE EXCEPTION 'deletion requester device must belong to the data owner'
            USING ERRCODE = 'check_violation';
    END IF;

    IF NEW.kind = 'device' AND NOT EXISTS (
        SELECT 1
        FROM devices
        WHERE id = NEW.target_device_id
          AND user_id = NEW.user_id
    ) THEN
        RAISE EXCEPTION 'deletion target device must belong to the data owner'
            USING ERRCODE = 'check_violation';
    END IF;

    RETURN NEW;
END;
$$;

CREATE TRIGGER deletion_requests_enforce_device_owners
BEFORE INSERT OR UPDATE OF user_id, requested_by_device_id, target_device_id, kind
ON deletion_requests
FOR EACH ROW EXECUTE FUNCTION enforce_deletion_device_owners();

CREATE TRIGGER deletion_requests_set_updated_at
BEFORE UPDATE ON deletion_requests
FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE TABLE audit_events (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    actor_user_id uuid,
    actor_device_id uuid,
    action text NOT NULL CHECK (length(btrim(action)) BETWEEN 1 AND 100),
    subject_type text NOT NULL CHECK (length(btrim(subject_type)) BETWEEN 1 AND 100),
    subject_id uuid,
    metadata jsonb NOT NULL DEFAULT '{}'::jsonb CHECK (
        jsonb_typeof(metadata) = 'object'
        AND NOT metadata ?| ARRAY[
            'latitude',
            'longitude',
            'lat',
            'lon',
            'position',
            'coordinates'
        ]
    ),
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX audit_events_actor_created_idx
    ON audit_events (actor_user_id, created_at DESC, id)
    WHERE actor_user_id IS NOT NULL;
CREATE INDEX audit_events_subject_created_idx
    ON audit_events (subject_type, subject_id, created_at DESC, id);
CREATE INDEX audit_events_action_created_idx
    ON audit_events (action, created_at DESC, id);

CREATE FUNCTION prevent_audit_event_mutation()
RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
    RAISE EXCEPTION 'audit events are append-only'
        USING ERRCODE = 'integrity_constraint_violation';
END;
$$;

CREATE TRIGGER audit_events_no_update
BEFORE UPDATE ON audit_events
FOR EACH ROW EXECUTE FUNCTION prevent_audit_event_mutation();

CREATE TRIGGER audit_events_no_delete
BEFORE DELETE ON audit_events
FOR EACH ROW EXECUTE FUNCTION prevent_audit_event_mutation();

-- +goose Down
DROP TRIGGER IF EXISTS audit_events_no_delete ON audit_events;
DROP TRIGGER IF EXISTS audit_events_no_update ON audit_events;
DROP FUNCTION IF EXISTS prevent_audit_event_mutation();
DROP TABLE IF EXISTS audit_events;

DROP TRIGGER IF EXISTS deletion_requests_set_updated_at ON deletion_requests;
DROP TRIGGER IF EXISTS deletion_requests_enforce_device_owners ON deletion_requests;
DROP FUNCTION IF EXISTS enforce_deletion_device_owners();
DROP TABLE IF EXISTS deletion_requests;

DROP TRIGGER IF EXISTS export_jobs_set_updated_at ON export_jobs;
DROP TRIGGER IF EXISTS export_jobs_enforce_device_owner ON export_jobs;
DROP FUNCTION IF EXISTS enforce_export_device_owner();
DROP TABLE IF EXISTS export_jobs;
