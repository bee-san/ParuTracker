-- name: CreateCircle :one
INSERT INTO circles (id, name, created_by)
VALUES (sqlc.arg(id), sqlc.arg(name), sqlc.arg(created_by))
RETURNING id, name, created_by, created_at, updated_at;

-- name: AddCircleOwner :one
INSERT INTO circle_memberships (circle_id, user_id, role)
VALUES (sqlc.arg(circle_id), sqlc.arg(user_id), 'owner')
ON CONFLICT (circle_id, user_id) DO UPDATE
SET role = 'owner',
    joined_at = CASE
        WHEN circle_memberships.left_at IS NULL THEN circle_memberships.joined_at
        ELSE clock_timestamp()
    END,
    left_at = NULL
RETURNING circle_id, user_id, role, sharing_enabled, sharing_started_at,
          joined_at, left_at, updated_at;

-- name: ListCirclesForUser :many
SELECT c.id,
       c.name,
       c.created_by,
       c.created_at,
       m.role,
       m.sharing_enabled,
       m.sharing_started_at,
       m.joined_at
FROM circle_memberships m
JOIN circles c ON c.id = m.circle_id
WHERE m.user_id = sqlc.arg(user_id)
  AND m.left_at IS NULL
ORDER BY c.name, c.id;

-- name: GetActiveCircleMembership :one
SELECT circle_id, user_id, role, sharing_enabled, sharing_started_at,
       joined_at, left_at, updated_at
FROM circle_memberships
WHERE circle_id = sqlc.arg(circle_id)
  AND user_id = sqlc.arg(user_id)
  AND left_at IS NULL;

-- name: ListCircleMembers :many
SELECT u.id AS user_id,
       u.display_name,
       m.role,
       m.sharing_enabled,
       m.sharing_started_at,
       m.joined_at
FROM circle_memberships viewer
JOIN circle_memberships m ON m.circle_id = viewer.circle_id
JOIN users u ON u.id = m.user_id
WHERE viewer.circle_id = sqlc.arg(circle_id)
  AND viewer.user_id = sqlc.arg(viewer_user_id)
  AND viewer.left_at IS NULL
  AND m.left_at IS NULL
  AND u.disabled_at IS NULL
ORDER BY u.display_name, u.id;

-- name: UpdateCircleName :one
UPDATE circles c
SET name = sqlc.arg(name)
WHERE c.id = sqlc.arg(circle_id)
  AND EXISTS (
      SELECT 1
      FROM circle_memberships m
      WHERE m.circle_id = c.id
        AND m.user_id = sqlc.arg(actor_user_id)
        AND m.left_at IS NULL
        AND m.role IN ('owner', 'admin')
  )
RETURNING c.id, c.name, c.created_by, c.created_at, c.updated_at;

-- name: CreateCircleInvitation :one
INSERT INTO circle_invitations (
    id,
    circle_id,
    token_hash,
    token_prefix,
    expires_at,
    max_uses,
    created_by
)
SELECT sqlc.arg(id),
       sqlc.arg(circle_id),
       sqlc.arg(token_hash),
       sqlc.arg(token_prefix),
       sqlc.arg(expires_at),
       sqlc.arg(max_uses),
       sqlc.arg(created_by)
WHERE EXISTS (
    SELECT 1
    FROM circle_memberships m
    WHERE m.circle_id = sqlc.arg(circle_id)
      AND m.user_id = sqlc.arg(created_by)
      AND m.left_at IS NULL
      AND m.role IN ('owner', 'admin')
)
RETURNING id, circle_id, token_prefix, expires_at, max_uses, use_count,
          created_by, revoked_at, created_at;

-- name: FindActiveInvitationsByPrefix :many
SELECT id, circle_id, token_hash, token_prefix, expires_at, max_uses,
       use_count, created_by
FROM circle_invitations
WHERE token_prefix = sqlc.arg(token_prefix)
  AND revoked_at IS NULL
  AND expires_at > clock_timestamp()
  AND use_count < max_uses
ORDER BY created_at DESC
LIMIT 20;

-- name: ConsumeCircleInvitation :one
UPDATE circle_invitations
SET use_count = use_count + 1
WHERE id = sqlc.arg(invitation_id)
  AND token_hash = sqlc.arg(token_hash)
  AND revoked_at IS NULL
  AND expires_at > clock_timestamp()
  AND use_count < max_uses
RETURNING id, circle_id, use_count, max_uses;

-- name: JoinCircle :one
INSERT INTO circle_memberships (circle_id, user_id, role, joined_at)
VALUES (sqlc.arg(circle_id), sqlc.arg(user_id), 'member', clock_timestamp())
ON CONFLICT (circle_id, user_id) DO UPDATE
SET role = CASE
        WHEN circle_memberships.left_at IS NULL THEN circle_memberships.role
        ELSE 'member'
    END,
    joined_at = CASE
        WHEN circle_memberships.left_at IS NULL THEN circle_memberships.joined_at
        ELSE clock_timestamp()
    END,
    left_at = NULL
RETURNING circle_id, user_id, role, sharing_enabled, sharing_started_at,
          joined_at, left_at, updated_at;

-- name: SetCircleSharing :one
UPDATE circle_memberships
SET sharing_enabled = sqlc.arg(sharing_enabled)
WHERE circle_id = sqlc.arg(circle_id)
  AND user_id = sqlc.arg(user_id)
  AND left_at IS NULL
RETURNING circle_id, user_id, sharing_enabled, sharing_started_at, updated_at;

-- name: LeaveCircle :execrows
UPDATE circle_memberships
SET left_at = clock_timestamp(),
    sharing_enabled = false
WHERE circle_id = sqlc.arg(circle_id)
  AND user_id = sqlc.arg(user_id)
  AND left_at IS NULL;

-- name: RevokeCircleInvitation :execrows
UPDATE circle_invitations i
SET revoked_at = clock_timestamp()
WHERE i.id = sqlc.arg(invitation_id)
  AND i.revoked_at IS NULL
  AND EXISTS (
      SELECT 1
      FROM circle_memberships m
      WHERE m.circle_id = i.circle_id
        AND m.user_id = sqlc.arg(actor_user_id)
        AND m.left_at IS NULL
        AND m.role IN ('owner', 'admin')
  );

-- name: DeleteCircle :execrows
DELETE FROM circles c
WHERE c.id = sqlc.arg(circle_id)
  AND EXISTS (
      SELECT 1
      FROM circle_memberships m
      WHERE m.circle_id = c.id
        AND m.user_id = sqlc.arg(actor_user_id)
        AND m.left_at IS NULL
        AND m.role = 'owner'
  );
