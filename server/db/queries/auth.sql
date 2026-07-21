-- name: CreateUser :one
INSERT INTO users (id, display_name, timezone)
VALUES (sqlc.arg(id), sqlc.arg(display_name), sqlc.arg(timezone))
RETURNING id, display_name, timezone, created_at, disabled_at;

-- name: GetUser :one
SELECT id, display_name, timezone, created_at, disabled_at
FROM users
WHERE id = sqlc.arg(id);

-- name: UpdateCurrentUser :one
UPDATE users
SET display_name = sqlc.arg(display_name),
    timezone = sqlc.arg(timezone)
WHERE id = sqlc.arg(user_id)
  AND disabled_at IS NULL
RETURNING id, display_name, timezone, created_at, disabled_at;

-- name: DisableUser :execrows
UPDATE users
SET disabled_at = COALESCE(disabled_at, clock_timestamp())
WHERE id = sqlc.arg(user_id)
  AND disabled_at IS NULL;

-- name: CreateEnrollmentCode :one
INSERT INTO enrollment_codes (
    id,
    code_hash,
    intended_user_id,
    expires_at,
    created_by
)
VALUES (
    sqlc.arg(id),
    sqlc.arg(code_hash),
    sqlc.narg(intended_user_id),
    sqlc.arg(expires_at),
    sqlc.narg(created_by)
)
RETURNING id, intended_user_id, expires_at, created_by, created_at;

-- name: ConsumeEnrollmentCode :one
UPDATE enrollment_codes
SET used_at = clock_timestamp()
WHERE code_hash = sqlc.arg(code_hash)
  AND used_at IS NULL
  AND revoked_at IS NULL
  AND expires_at > clock_timestamp()
RETURNING id, intended_user_id, used_at;

-- name: RevokeEnrollmentCode :execrows
UPDATE enrollment_codes
SET revoked_at = clock_timestamp()
WHERE id = sqlc.arg(id)
  AND used_at IS NULL
  AND revoked_at IS NULL;

-- name: DeleteExpiredEnrollmentCodes :execrows
DELETE FROM enrollment_codes
WHERE expires_at < sqlc.arg(cutoff)
  AND (used_at IS NOT NULL OR revoked_at IS NOT NULL);

-- name: CreateDevice :one
INSERT INTO devices (
    id,
    user_id,
    name,
    platform,
    token_hash,
    token_prefix,
    app_version
)
VALUES (
    sqlc.arg(id),
    sqlc.arg(user_id),
    sqlc.arg(name),
    sqlc.arg(platform),
    sqlc.arg(token_hash),
    sqlc.arg(token_prefix),
    sqlc.narg(app_version)
)
RETURNING id, user_id, name, platform, token_prefix, last_seen_at, revoked_at,
          app_version, created_at, updated_at;

-- name: FindActiveDevicesByTokenPrefix :many
SELECT d.id,
       d.user_id,
       d.token_hash,
       d.token_prefix,
       d.revoked_at,
       u.disabled_at
FROM devices d
JOIN users u ON u.id = d.user_id
WHERE d.token_prefix = sqlc.arg(token_prefix)
  AND d.revoked_at IS NULL
  AND u.disabled_at IS NULL
ORDER BY d.created_at DESC
LIMIT 20;

-- name: GetAuthenticatedDevice :one
SELECT d.id AS device_id,
       d.user_id,
       d.name AS device_name,
       d.platform,
       d.app_version,
       u.display_name,
       u.timezone
FROM devices d
JOIN users u ON u.id = d.user_id
WHERE d.id = sqlc.arg(device_id)
  AND d.token_hash = sqlc.arg(token_hash)
  AND d.revoked_at IS NULL
  AND u.disabled_at IS NULL;

-- name: GetDevice :one
SELECT id, user_id, name, platform, token_prefix, last_seen_at, revoked_at,
       app_version, created_at, updated_at
FROM devices
WHERE id = sqlc.arg(device_id)
  AND user_id = sqlc.arg(user_id);

-- name: ListUserDevices :many
SELECT id, user_id, name, platform, token_prefix, last_seen_at, revoked_at,
       app_version, created_at, updated_at
FROM devices
WHERE user_id = sqlc.arg(user_id)
ORDER BY created_at, id;

-- name: TouchDevice :execrows
UPDATE devices
SET last_seen_at = GREATEST(
        COALESCE(last_seen_at, '-infinity'::timestamptz),
        sqlc.arg(seen_at)
    ),
    app_version = COALESCE(sqlc.narg(app_version), app_version)
WHERE id = sqlc.arg(device_id)
  AND revoked_at IS NULL;

-- name: RevokeDevice :execrows
UPDATE devices
SET revoked_at = clock_timestamp()
WHERE id = sqlc.arg(device_id)
  AND user_id = sqlc.arg(user_id)
  AND revoked_at IS NULL;
