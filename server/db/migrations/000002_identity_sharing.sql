-- +goose Up
CREATE TABLE users (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    display_name text NOT NULL CHECK (
        length(btrim(display_name)) BETWEEN 1 AND 200
    ),
    timezone text NOT NULL DEFAULT 'UTC' CHECK (
        length(btrim(timezone)) BETWEEN 1 AND 100
    ),
    created_at timestamptz NOT NULL DEFAULT now(),
    disabled_at timestamptz,
    CHECK (disabled_at IS NULL OR disabled_at >= created_at)
);

CREATE FUNCTION enforce_valid_user_timezone()
RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM pg_timezone_names
        WHERE name = NEW.timezone
    ) THEN
        RAISE EXCEPTION 'unknown timezone: %', NEW.timezone
            USING ERRCODE = 'check_violation';
    END IF;

    RETURN NEW;
END;
$$;

CREATE TRIGGER users_enforce_valid_timezone
BEFORE INSERT OR UPDATE OF timezone ON users
FOR EACH ROW EXECUTE FUNCTION enforce_valid_user_timezone();

CREATE TABLE devices (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    name text NOT NULL CHECK (length(btrim(name)) BETWEEN 1 AND 200),
    platform text NOT NULL CHECK (platform IN ('android', 'ios', 'web', 'other')),
    token_hash bytea NOT NULL UNIQUE CHECK (octet_length(token_hash) = 32),
    token_prefix text NOT NULL CHECK (
        length(token_prefix) BETWEEN 6 AND 32
        AND token_prefix ~ '^[A-Za-z0-9_-]+$'
    ),
    last_seen_at timestamptz,
    revoked_at timestamptz,
    app_version text CHECK (app_version IS NULL OR length(app_version) <= 100),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (id, user_id),
    CHECK (last_seen_at IS NULL OR last_seen_at >= created_at),
    CHECK (revoked_at IS NULL OR revoked_at >= created_at)
);

CREATE INDEX devices_user_active_idx
    ON devices (user_id, created_at)
    WHERE revoked_at IS NULL;
CREATE INDEX devices_token_prefix_idx
    ON devices (token_prefix)
    WHERE revoked_at IS NULL;

CREATE TRIGGER devices_set_updated_at
BEFORE UPDATE ON devices
FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE TABLE enrollment_codes (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    code_hash bytea NOT NULL UNIQUE CHECK (octet_length(code_hash) = 32),
    intended_user_id uuid REFERENCES users(id) ON DELETE CASCADE,
    expires_at timestamptz NOT NULL,
    used_at timestamptz,
    revoked_at timestamptz,
    created_by uuid REFERENCES users(id) ON DELETE SET NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    CHECK (expires_at > created_at),
    CHECK (used_at IS NULL OR used_at >= created_at),
    CHECK (revoked_at IS NULL OR revoked_at >= created_at),
    CHECK (used_at IS NULL OR revoked_at IS NULL)
);

CREATE INDEX enrollment_codes_active_idx
    ON enrollment_codes (expires_at)
    WHERE used_at IS NULL AND revoked_at IS NULL;

CREATE TABLE circles (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    name text NOT NULL CHECK (length(btrim(name)) BETWEEN 1 AND 200),
    created_by uuid REFERENCES users(id) ON DELETE SET NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now()
);

CREATE TRIGGER circles_set_updated_at
BEFORE UPDATE ON circles
FOR EACH ROW EXECUTE FUNCTION set_updated_at();

CREATE TABLE circle_memberships (
    circle_id uuid NOT NULL REFERENCES circles(id) ON DELETE CASCADE,
    user_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    role text NOT NULL DEFAULT 'member' CHECK (role IN ('owner', 'admin', 'member')),
    sharing_enabled boolean NOT NULL DEFAULT false,
    sharing_started_at timestamptz,
    joined_at timestamptz NOT NULL DEFAULT now(),
    left_at timestamptz,
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (circle_id, user_id),
    CHECK (left_at IS NULL OR left_at >= joined_at),
    CHECK (
        (sharing_enabled AND sharing_started_at IS NOT NULL AND left_at IS NULL)
        OR (NOT sharing_enabled AND sharing_started_at IS NULL)
    ),
    CHECK (sharing_started_at IS NULL OR sharing_started_at >= joined_at)
);

CREATE INDEX circle_memberships_active_user_idx
    ON circle_memberships (user_id, circle_id)
    WHERE left_at IS NULL;
CREATE INDEX circle_memberships_sharing_idx
    ON circle_memberships (circle_id, user_id, sharing_started_at)
    WHERE left_at IS NULL AND sharing_enabled;

CREATE FUNCTION enforce_circle_sharing_transition()
RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
    IF NEW.left_at IS NOT NULL OR NOT NEW.sharing_enabled THEN
        NEW.sharing_enabled := false;
        NEW.sharing_started_at := NULL;
    ELSIF TG_OP = 'INSERT'
       OR NOT OLD.sharing_enabled
       OR OLD.sharing_started_at IS NULL THEN
        NEW.sharing_started_at := GREATEST(clock_timestamp(), NEW.joined_at);
    ELSE
        NEW.sharing_started_at := OLD.sharing_started_at;
    END IF;

    NEW.updated_at := clock_timestamp();
    RETURN NEW;
END;
$$;

CREATE TRIGGER circle_memberships_sharing_transition
BEFORE INSERT OR UPDATE ON circle_memberships
FOR EACH ROW EXECUTE FUNCTION enforce_circle_sharing_transition();

CREATE TABLE circle_invitations (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    circle_id uuid NOT NULL REFERENCES circles(id) ON DELETE CASCADE,
    token_hash bytea NOT NULL UNIQUE CHECK (octet_length(token_hash) = 32),
    token_prefix text NOT NULL CHECK (
        length(token_prefix) BETWEEN 6 AND 32
        AND token_prefix ~ '^[A-Za-z0-9_-]+$'
    ),
    expires_at timestamptz NOT NULL,
    max_uses integer NOT NULL DEFAULT 1 CHECK (max_uses BETWEEN 1 AND 1000),
    use_count integer NOT NULL DEFAULT 0 CHECK (use_count >= 0),
    created_by uuid REFERENCES users(id) ON DELETE SET NULL,
    revoked_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    CHECK (expires_at > created_at),
    CHECK (use_count <= max_uses),
    CHECK (revoked_at IS NULL OR revoked_at >= created_at)
);

CREATE INDEX circle_invitations_prefix_idx
    ON circle_invitations (token_prefix)
    WHERE revoked_at IS NULL;
CREATE INDEX circle_invitations_active_idx
    ON circle_invitations (expires_at)
    WHERE revoked_at IS NULL;

CREATE FUNCTION can_read_user_location(
    viewer_id uuid,
    subject_id uuid,
    observed_at timestamptz
)
RETURNS boolean
LANGUAGE sql
STABLE
PARALLEL SAFE
AS $$
    SELECT viewer_id = subject_id
        OR EXISTS (
            SELECT 1
            FROM circle_memberships viewer
            JOIN circle_memberships subject
              ON subject.circle_id = viewer.circle_id
            WHERE viewer.user_id = viewer_id
              AND viewer.left_at IS NULL
              AND subject.user_id = subject_id
              AND subject.left_at IS NULL
              AND subject.sharing_enabled
              AND observed_at >= subject.sharing_started_at
        );
$$;

-- +goose Down
DROP FUNCTION IF EXISTS can_read_user_location(uuid, uuid, timestamptz);

DROP TABLE IF EXISTS circle_invitations;

DROP TRIGGER IF EXISTS circle_memberships_sharing_transition ON circle_memberships;
DROP FUNCTION IF EXISTS enforce_circle_sharing_transition();
DROP TABLE IF EXISTS circle_memberships;

DROP TRIGGER IF EXISTS circles_set_updated_at ON circles;
DROP TABLE IF EXISTS circles;

DROP TABLE IF EXISTS enrollment_codes;

DROP TRIGGER IF EXISTS devices_set_updated_at ON devices;
DROP TABLE IF EXISTS devices;

DROP TRIGGER IF EXISTS users_enforce_valid_timezone ON users;
DROP FUNCTION IF EXISTS enforce_valid_user_timezone();
DROP TABLE IF EXISTS users;
