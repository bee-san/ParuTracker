package circles

import (
	"context"
	"errors"
	"fmt"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgconn"
	"github.com/jackc/pgx/v5/pgxpool"

	"github.com/bee-san/ParuTracker/server/internal/auth"
)

type PostgresRepository struct {
	pool *pgxpool.Pool
	now  func() time.Time
}

const maxCircleMembers = 100

func NewPostgresRepository(pool *pgxpool.Pool) *PostgresRepository {
	return &PostgresRepository{pool: pool, now: func() time.Time { return time.Now().UTC() }}
}

type scanner interface {
	Scan(...any) error
}

func scanCircle(row scanner) (Circle, error) {
	var circle Circle
	err := row.Scan(
		&circle.ID,
		&circle.Name,
		&circle.CreatedBy,
		&circle.CreatedAt,
		&circle.Membership.User.ID,
		&circle.Membership.User.DisplayName,
		&circle.Membership.Role,
		&circle.Membership.SharingEnabled,
		&circle.Membership.SharingStartedAt,
		&circle.Membership.JoinedAt,
		&circle.MemberCount,
	)
	return circle, err
}

const circleSelect = `
	SELECT
		c.id, c.name, COALESCE(c.created_by, own.user_id), c.created_at,
		u.id, u.display_name, own.role, own.sharing_enabled,
		own.sharing_started_at, own.joined_at,
		(SELECT count(*) FROM circle_memberships members
		 WHERE members.circle_id = c.id AND members.left_at IS NULL)
	FROM circles c
	JOIN circle_memberships own ON own.circle_id = c.id
	JOIN users u ON u.id = own.user_id
`

func (r *PostgresRepository) List(
	ctx context.Context,
	userID string,
	cursor *Cursor,
	limit int,
) (Page[Circle], error) {
	var cursorTime any
	var cursorID any
	if cursor != nil {
		cursorTime, cursorID = cursor.CreatedAt, cursor.ID
	}
	rows, err := r.pool.Query(ctx, circleSelect+`
		WHERE own.user_id = $1 AND own.left_at IS NULL
		  AND ($2::timestamptz IS NULL OR (c.created_at, c.id) > ($2, $3::uuid))
		ORDER BY c.created_at, c.id
		LIMIT $4
	`, userID, cursorTime, cursorID, limit+1)
	if err != nil {
		return Page[Circle]{}, fmt.Errorf("list circles: %w", err)
	}
	defer rows.Close()
	var values []Circle
	for rows.Next() {
		value, err := scanCircle(rows)
		if err != nil {
			return Page[Circle]{}, fmt.Errorf("scan circle: %w", err)
		}
		values = append(values, value)
	}
	if err := rows.Err(); err != nil {
		return Page[Circle]{}, err
	}
	return circlePage(values, limit), nil
}

func circlePage(values []Circle, limit int) Page[Circle] {
	page := Page[Circle]{Data: values}
	if len(values) > limit {
		page.HasMore = true
		page.Data = values[:limit]
		last := page.Data[len(page.Data)-1]
		page.NextCursor = &Cursor{CreatedAt: last.CreatedAt, ID: last.ID}
	}
	if page.Data == nil {
		page.Data = []Circle{}
	}
	return page
}

func (r *PostgresRepository) Get(ctx context.Context, userID, circleID string) (Circle, error) {
	circle, err := scanCircle(r.pool.QueryRow(ctx, circleSelect+`
		WHERE c.id = $1 AND own.user_id = $2 AND own.left_at IS NULL
	`, circleID, userID))
	if errors.Is(err, pgx.ErrNoRows) {
		return Circle{}, ErrNotFound
	}
	if err != nil {
		return Circle{}, fmt.Errorf("get circle: %w", err)
	}
	return circle, nil
}

func (r *PostgresRepository) Create(
	ctx context.Context,
	principal auth.Principal,
	name string,
) (Circle, error) {
	tx, err := r.pool.BeginTx(ctx, pgx.TxOptions{})
	if err != nil {
		return Circle{}, err
	}
	defer func() { _ = tx.Rollback(ctx) }()

	var circle Circle
	err = tx.QueryRow(ctx, `
		INSERT INTO circles (name, created_by)
		VALUES ($1, $2)
		RETURNING id, name, created_by, created_at
	`, name, principal.UserID).Scan(
		&circle.ID, &circle.Name, &circle.CreatedBy, &circle.CreatedAt,
	)
	if err != nil {
		return Circle{}, fmt.Errorf("create circle: %w", err)
	}
	err = tx.QueryRow(ctx, `
		INSERT INTO circle_memberships (circle_id, user_id, role)
		VALUES ($1, $2, 'owner')
		RETURNING role, sharing_enabled, sharing_started_at, joined_at
	`, circle.ID, principal.UserID).Scan(
		&circle.Membership.Role,
		&circle.Membership.SharingEnabled,
		&circle.Membership.SharingStartedAt,
		&circle.Membership.JoinedAt,
	)
	if err != nil {
		return Circle{}, fmt.Errorf("create owner membership: %w", err)
	}
	circle.Membership.User = UserSummary{ID: principal.UserID, DisplayName: principal.DisplayName}
	circle.MemberCount = 1
	if err := audit(
		ctx, tx, principal, "circle.created", "circle", circle.ID, "{}",
	); err != nil {
		return Circle{}, err
	}
	if err := tx.Commit(ctx); err != nil {
		return Circle{}, err
	}
	return circle, nil
}

func (r *PostgresRepository) Update(
	ctx context.Context,
	principal auth.Principal,
	circleID, name string,
) (Circle, error) {
	command, err := r.pool.Exec(ctx, `
		UPDATE circles c
		SET name = $3
		FROM circle_memberships owner
		WHERE c.id = $1
		  AND owner.circle_id = c.id
		  AND owner.user_id = $2
		  AND owner.role = 'owner'
		  AND owner.left_at IS NULL
	`, circleID, principal.UserID, name)
	if err != nil {
		return Circle{}, fmt.Errorf("rename circle: %w", err)
	}
	if command.RowsAffected() == 0 {
		return Circle{}, ErrForbidden
	}
	if _, err := r.pool.Exec(ctx, `
		INSERT INTO audit_events (
			actor_user_id, actor_device_id, action, subject_type, subject_id, metadata
		)
		VALUES ($1, $2, 'circle.renamed', 'circle', $3, '{}'::jsonb)
	`, principal.UserID, principal.DeviceID, circleID); err != nil {
		return Circle{}, fmt.Errorf("audit circle rename: %w", err)
	}
	return r.Get(ctx, principal.UserID, circleID)
}

func (r *PostgresRepository) Delete(
	ctx context.Context,
	principal auth.Principal,
	circleID string,
) error {
	tx, err := r.pool.Begin(ctx)
	if err != nil {
		return err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	var permitted bool
	if err := tx.QueryRow(ctx, `
		SELECT EXISTS (
			SELECT 1 FROM circle_memberships
			WHERE circle_id = $1 AND user_id = $2
			  AND role = 'owner' AND left_at IS NULL
		)
	`, circleID, principal.UserID).Scan(&permitted); err != nil {
		return err
	}
	if !permitted {
		return ErrForbidden
	}
	if err := audit(ctx, tx, principal, "circle.deleted", "circle", circleID, "{}"); err != nil {
		return err
	}
	if _, err := tx.Exec(ctx, `DELETE FROM circles WHERE id = $1`, circleID); err != nil {
		return err
	}
	return tx.Commit(ctx)
}

func (r *PostgresRepository) Members(
	ctx context.Context,
	principal auth.Principal,
	circleID string,
	cursor *Cursor,
	limit int,
) (Page[Member], error) {
	var cursorTime any
	var cursorID any
	if cursor != nil {
		cursorTime, cursorID = cursor.CreatedAt, cursor.ID
	}
	rows, err := r.pool.Query(ctx, `
		SELECT
			member.user_id, users.display_name, member.role, member.sharing_enabled,
			member.sharing_started_at, member.joined_at
		FROM circle_memberships viewer
		JOIN circle_memberships member ON member.circle_id = viewer.circle_id
		JOIN users ON users.id = member.user_id
		WHERE viewer.circle_id = $1
		  AND viewer.user_id = $2
		  AND viewer.left_at IS NULL
		  AND member.left_at IS NULL
		  AND ($3::timestamptz IS NULL OR (member.joined_at, member.user_id) > ($3, $4::uuid))
		ORDER BY member.joined_at, member.user_id
		LIMIT $5
	`, circleID, principal.UserID, cursorTime, cursorID, limit+1)
	if err != nil {
		return Page[Member]{}, fmt.Errorf("list circle members: %w", err)
	}
	defer rows.Close()
	var members []Member
	for rows.Next() {
		var member Member
		if err := rows.Scan(
			&member.User.ID, &member.User.DisplayName, &member.Role,
			&member.SharingEnabled, &member.SharingStartedAt, &member.JoinedAt,
		); err != nil {
			return Page[Member]{}, err
		}
		members = append(members, member)
	}
	if len(members) == 0 {
		if _, err := r.Get(ctx, principal.UserID, circleID); err != nil {
			return Page[Member]{}, err
		}
	}
	page := Page[Member]{Data: members}
	if len(members) > limit {
		page.HasMore = true
		page.Data = members[:limit]
		last := page.Data[len(page.Data)-1]
		page.NextCursor = &Cursor{CreatedAt: last.JoinedAt, ID: last.User.ID}
	}
	if page.Data == nil {
		page.Data = []Member{}
	}
	return page, nil
}

func (r *PostgresRepository) UpdateMember(
	ctx context.Context,
	principal auth.Principal,
	circleID, userID, role string,
) (Member, error) {
	tx, err := r.pool.BeginTx(ctx, pgx.TxOptions{IsoLevel: pgx.Serializable})
	if err != nil {
		return Member{}, err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	if err := requireOwner(ctx, tx, circleID, principal.UserID); err != nil {
		return Member{}, err
	}
	var oldRole string
	if err := tx.QueryRow(ctx, `
		SELECT role FROM circle_memberships
		WHERE circle_id = $1 AND user_id = $2 AND left_at IS NULL
		FOR UPDATE
	`, circleID, userID).Scan(&oldRole); errors.Is(err, pgx.ErrNoRows) {
		return Member{}, ErrNotFound
	} else if err != nil {
		return Member{}, err
	}
	if oldRole == "owner" && role == "member" {
		var ownerCount int
		if err := tx.QueryRow(ctx, `
			SELECT count(*) FROM circle_memberships
			WHERE circle_id = $1 AND role = 'owner' AND left_at IS NULL
		`, circleID).Scan(&ownerCount); err != nil {
			return Member{}, err
		}
		if ownerCount <= 1 {
			return Member{}, ErrLastOwner
		}
	}
	var member Member
	err = tx.QueryRow(ctx, `
		UPDATE circle_memberships membership
		SET role = $3
		FROM users
		WHERE membership.circle_id = $1 AND membership.user_id = $2
		  AND membership.left_at IS NULL AND users.id = membership.user_id
		RETURNING membership.user_id, users.display_name, membership.role,
		          membership.sharing_enabled, membership.sharing_started_at,
		          membership.joined_at
	`, circleID, userID, role).Scan(
		&member.User.ID, &member.User.DisplayName, &member.Role,
		&member.SharingEnabled, &member.SharingStartedAt, &member.JoinedAt,
	)
	if err != nil {
		return Member{}, err
	}
	if err := audit(
		ctx, tx, principal, "circle.member_role_changed", "user", userID,
		fmt.Sprintf(`{"circle_id":%q,"role":%q}`, circleID, role),
	); err != nil {
		return Member{}, err
	}
	if err := tx.Commit(ctx); err != nil {
		return Member{}, err
	}
	return member, nil
}

func (r *PostgresRepository) RemoveMember(
	ctx context.Context,
	principal auth.Principal,
	circleID, userID string,
) error {
	if userID == principal.UserID {
		return ErrForbidden
	}
	tx, err := r.pool.BeginTx(ctx, pgx.TxOptions{IsoLevel: pgx.Serializable})
	if err != nil {
		return err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	if err := requireOwner(ctx, tx, circleID, principal.UserID); err != nil {
		return err
	}
	var role string
	err = tx.QueryRow(ctx, `
		SELECT role FROM circle_memberships
		WHERE circle_id = $1 AND user_id = $2 AND left_at IS NULL
		FOR UPDATE
	`, circleID, userID).Scan(&role)
	if errors.Is(err, pgx.ErrNoRows) {
		return tx.Commit(ctx)
	}
	if err != nil {
		return err
	}
	if role == "owner" {
		var ownerCount int
		if err := tx.QueryRow(ctx, `
			SELECT count(*) FROM circle_memberships
			WHERE circle_id = $1 AND role = 'owner' AND left_at IS NULL
		`, circleID).Scan(&ownerCount); err != nil {
			return err
		}
		if ownerCount <= 1 {
			return ErrLastOwner
		}
	}
	if _, err := tx.Exec(ctx, `
		UPDATE circle_memberships
		SET left_at = now(), sharing_enabled = false, sharing_started_at = NULL
		WHERE circle_id = $1 AND user_id = $2
	`, circleID, userID); err != nil {
		return err
	}
	if err := audit(ctx, tx, principal, "circle.member_removed", "user", userID,
		fmt.Sprintf(`{"circle_id":%q}`, circleID)); err != nil {
		return err
	}
	return tx.Commit(ctx)
}

func (r *PostgresRepository) CreateInvitation(
	ctx context.Context,
	principal auth.Principal,
	circleID string,
	hash []byte,
	prefix string,
	expiresAt time.Time,
	maxUses int,
) (Invitation, error) {
	tx, err := r.pool.Begin(ctx)
	if err != nil {
		return Invitation{}, err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	if err := requireOwner(ctx, tx, circleID, principal.UserID); err != nil {
		return Invitation{}, err
	}
	var invitation Invitation
	err = tx.QueryRow(ctx, `
		INSERT INTO circle_invitations (
			circle_id, token_hash, token_prefix, expires_at, max_uses, created_by
		)
		VALUES ($1, $2, $3, $4, $5, $6)
		RETURNING id, circle_id, expires_at, max_uses, use_count, created_at, created_by
	`, circleID, hash, prefix, expiresAt, maxUses, principal.UserID).Scan(
		&invitation.ID, &invitation.CircleID, &invitation.ExpiresAt,
		&invitation.MaxUses, &invitation.UseCount, &invitation.CreatedAt,
		&invitation.CreatedBy,
	)
	if err != nil {
		return Invitation{}, fmt.Errorf("create circle invitation: %w", err)
	}
	invitation.Status = "active"
	if err := audit(
		ctx, tx, principal, "circle.invitation_created", "circle_invitation",
		invitation.ID, fmt.Sprintf(`{"circle_id":%q,"max_uses":%d}`, circleID, maxUses),
	); err != nil {
		return Invitation{}, err
	}
	if err := tx.Commit(ctx); err != nil {
		return Invitation{}, err
	}
	return invitation, nil
}

const invitationSelect = `
	SELECT id, circle_id, expires_at, max_uses, use_count,
	       CASE
	         WHEN revoked_at IS NOT NULL THEN 'revoked'
	         WHEN use_count >= max_uses THEN 'exhausted'
	         WHEN expires_at <= now() THEN 'expired'
	         ELSE 'active'
	       END,
	       created_at, created_by
	FROM circle_invitations
`

func scanInvitation(row scanner) (Invitation, error) {
	var invitation Invitation
	err := row.Scan(
		&invitation.ID, &invitation.CircleID, &invitation.ExpiresAt,
		&invitation.MaxUses, &invitation.UseCount, &invitation.Status,
		&invitation.CreatedAt, &invitation.CreatedBy,
	)
	return invitation, err
}

func (r *PostgresRepository) Invitations(
	ctx context.Context,
	principal auth.Principal,
	circleID string,
	cursor *Cursor,
	limit int,
) (Page[Invitation], error) {
	if err := requireOwner(ctx, r.pool, circleID, principal.UserID); err != nil {
		return Page[Invitation]{}, err
	}
	var cursorTime any
	var cursorID any
	if cursor != nil {
		cursorTime, cursorID = cursor.CreatedAt, cursor.ID
	}
	rows, err := r.pool.Query(ctx, invitationSelect+`
		WHERE circle_id = $1
		  AND ($2::timestamptz IS NULL OR (created_at, id) > ($2, $3::uuid))
		ORDER BY created_at, id
		LIMIT $4
	`, circleID, cursorTime, cursorID, limit+1)
	if err != nil {
		return Page[Invitation]{}, err
	}
	defer rows.Close()
	var invitations []Invitation
	for rows.Next() {
		invitation, err := scanInvitation(rows)
		if err != nil {
			return Page[Invitation]{}, err
		}
		invitations = append(invitations, invitation)
	}
	page := Page[Invitation]{Data: invitations}
	if len(invitations) > limit {
		page.HasMore = true
		page.Data = invitations[:limit]
		last := page.Data[len(page.Data)-1]
		page.NextCursor = &Cursor{CreatedAt: last.CreatedAt, ID: last.ID}
	}
	if page.Data == nil {
		page.Data = []Invitation{}
	}
	return page, rows.Err()
}

func (r *PostgresRepository) Invitation(
	ctx context.Context,
	principal auth.Principal,
	circleID, invitationID string,
) (Invitation, error) {
	if err := requireOwner(ctx, r.pool, circleID, principal.UserID); err != nil {
		return Invitation{}, err
	}
	invitation, err := scanInvitation(r.pool.QueryRow(ctx, invitationSelect+`
		WHERE id = $1 AND circle_id = $2
	`, invitationID, circleID))
	if errors.Is(err, pgx.ErrNoRows) {
		return Invitation{}, ErrNotFound
	}
	return invitation, err
}

func (r *PostgresRepository) RevokeInvitation(
	ctx context.Context,
	principal auth.Principal,
	circleID, invitationID string,
) error {
	tx, err := r.pool.Begin(ctx)
	if err != nil {
		return err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	if err := requireOwner(ctx, tx, circleID, principal.UserID); err != nil {
		return err
	}
	command, err := tx.Exec(ctx, `
		UPDATE circle_invitations
		SET revoked_at = COALESCE(revoked_at, now())
		WHERE id = $1 AND circle_id = $2
	`, invitationID, circleID)
	if err != nil {
		return err
	}
	if command.RowsAffected() == 0 {
		return ErrNotFound
	}
	if err := audit(
		ctx, tx, principal, "circle.invitation_revoked", "circle_invitation",
		invitationID, fmt.Sprintf(`{"circle_id":%q}`, circleID),
	); err != nil {
		return err
	}
	return tx.Commit(ctx)
}

func (r *PostgresRepository) Preview(
	ctx context.Context,
	hash []byte,
) (InvitationPreview, error) {
	var preview InvitationPreview
	err := r.pool.QueryRow(ctx, `
		SELECT c.id, c.name,
		       (SELECT count(*) FROM circle_memberships m
		        WHERE m.circle_id = c.id AND m.left_at IS NULL),
		       invitation.expires_at
		FROM circle_invitations invitation
		JOIN circles c ON c.id = invitation.circle_id
		WHERE invitation.token_hash = $1
		  AND invitation.revoked_at IS NULL
		  AND invitation.expires_at > now()
		  AND invitation.use_count < invitation.max_uses
	`, hash).Scan(
		&preview.CircleID, &preview.CircleName, &preview.MemberCount, &preview.ExpiresAt,
	)
	if errors.Is(err, pgx.ErrNoRows) {
		return InvitationPreview{}, ErrInvitationInvalid
	}
	return preview, err
}

func (r *PostgresRepository) Join(
	ctx context.Context,
	principal auth.Principal,
	hash []byte,
	sharingEnabled bool,
) (Circle, error) {
	tx, err := r.pool.BeginTx(ctx, pgx.TxOptions{IsoLevel: pgx.Serializable})
	if err != nil {
		return Circle{}, err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	var invitationID, circleID string
	var expiresAt time.Time
	var maxUses, useCount int
	var revokedAt *time.Time
	err = tx.QueryRow(ctx, `
		SELECT id, circle_id, expires_at, max_uses, use_count, revoked_at
		FROM circle_invitations
		WHERE token_hash = $1
		FOR UPDATE
	`, hash).Scan(
		&invitationID, &circleID, &expiresAt, &maxUses, &useCount, &revokedAt,
	)
	if errors.Is(err, pgx.ErrNoRows) || revokedAt != nil {
		return Circle{}, ErrInvitationInvalid
	}
	if err != nil {
		return Circle{}, err
	}
	if !expiresAt.After(r.now()) {
		return Circle{}, ErrInvitationExpired
	}
	if useCount >= maxUses {
		return Circle{}, ErrInvitationUsed
	}
	if _, err := tx.Exec(ctx, `SELECT 1 FROM circles WHERE id = $1 FOR UPDATE`, circleID); err != nil {
		return Circle{}, err
	}
	var alreadyMember bool
	if err := tx.QueryRow(ctx, `
		SELECT EXISTS (
			SELECT 1
			FROM circle_memberships
			WHERE circle_id = $1 AND user_id = $2 AND left_at IS NULL
		)
	`, circleID, principal.UserID).Scan(&alreadyMember); err != nil {
		return Circle{}, err
	}
	if alreadyMember {
		return Circle{}, ErrAlreadyMember
	}
	var memberCount int
	if err := tx.QueryRow(ctx, `
		SELECT count(*)
		FROM circle_memberships
		WHERE circle_id = $1 AND left_at IS NULL
	`, circleID).Scan(&memberCount); err != nil {
		return Circle{}, err
	}
	if memberCount >= maxCircleMembers {
		return Circle{}, ErrCircleFull
	}
	command, err := tx.Exec(ctx, `
		INSERT INTO circle_memberships (
			circle_id, user_id, role, sharing_enabled, joined_at, left_at
		)
		VALUES ($1, $2, 'member', $3, now(), NULL)
		ON CONFLICT (circle_id, user_id) DO UPDATE
		SET role = 'member',
		    sharing_enabled = EXCLUDED.sharing_enabled,
		    sharing_started_at = NULL,
		    joined_at = now(),
		    left_at = NULL
		WHERE circle_memberships.left_at IS NOT NULL
	`, circleID, principal.UserID, sharingEnabled)
	if err != nil {
		return Circle{}, fmt.Errorf("join circle: %w", err)
	}
	if command.RowsAffected() == 0 {
		return Circle{}, ErrAlreadyMember
	}
	if _, err := tx.Exec(ctx, `
		UPDATE circle_invitations SET use_count = use_count + 1 WHERE id = $1
	`, invitationID); err != nil {
		return Circle{}, err
	}
	if err := audit(
		ctx, tx, principal, "circle.joined", "circle", circleID,
		fmt.Sprintf(`{"sharing_enabled":%t}`, sharingEnabled),
	); err != nil {
		return Circle{}, err
	}
	if err := tx.Commit(ctx); err != nil {
		return Circle{}, err
	}
	return r.Get(ctx, principal.UserID, circleID)
}

func (r *PostgresRepository) Leave(
	ctx context.Context,
	principal auth.Principal,
	circleID string,
) error {
	tx, err := r.pool.BeginTx(ctx, pgx.TxOptions{IsoLevel: pgx.Serializable})
	if err != nil {
		return err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	var role string
	err = tx.QueryRow(ctx, `
		SELECT role FROM circle_memberships
		WHERE circle_id = $1 AND user_id = $2 AND left_at IS NULL
		FOR UPDATE
	`, circleID, principal.UserID).Scan(&role)
	if errors.Is(err, pgx.ErrNoRows) {
		return ErrNotFound
	}
	if err != nil {
		return err
	}
	if role == "owner" {
		var owners int
		if err := tx.QueryRow(ctx, `
			SELECT count(*) FROM circle_memberships
			WHERE circle_id = $1 AND user_id <> $2
			  AND role = 'owner' AND left_at IS NULL
		`, circleID, principal.UserID).Scan(&owners); err != nil {
			return err
		}
		if owners == 0 {
			return ErrOwnerMustTransfer
		}
	}
	if _, err := tx.Exec(ctx, `
		UPDATE circle_memberships
		SET left_at = now(), sharing_enabled = false, sharing_started_at = NULL
		WHERE circle_id = $1 AND user_id = $2
	`, circleID, principal.UserID); err != nil {
		return err
	}
	if err := audit(ctx, tx, principal, "circle.left", "circle", circleID, "{}"); err != nil {
		return err
	}
	return tx.Commit(ctx)
}

func (r *PostgresRepository) SetSharing(
	ctx context.Context,
	principal auth.Principal,
	circleID string,
	enabled bool,
) (Member, error) {
	tx, err := r.pool.Begin(ctx)
	if err != nil {
		return Member{}, err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	var member Member
	err = tx.QueryRow(ctx, `
		UPDATE circle_memberships membership
		SET sharing_enabled = $3
		FROM users
		WHERE membership.circle_id = $1
		  AND membership.user_id = $2
		  AND membership.left_at IS NULL
		  AND users.id = membership.user_id
		RETURNING membership.user_id, users.display_name, membership.role,
		          membership.sharing_enabled, membership.sharing_started_at,
		          membership.joined_at
	`, circleID, principal.UserID, enabled).Scan(
		&member.User.ID, &member.User.DisplayName, &member.Role,
		&member.SharingEnabled, &member.SharingStartedAt, &member.JoinedAt,
	)
	if errors.Is(err, pgx.ErrNoRows) {
		return Member{}, ErrNotFound
	}
	if err != nil {
		return Member{}, err
	}
	action := "sharing.paused"
	if enabled {
		action = "sharing.enabled"
	}
	if err := audit(
		ctx, tx, principal, action, "circle", circleID,
		fmt.Sprintf(`{"enabled":%t}`, enabled),
	); err != nil {
		return Member{}, err
	}
	if err := tx.Commit(ctx); err != nil {
		return Member{}, err
	}
	return member, nil
}

type queryer interface {
	QueryRow(context.Context, string, ...any) pgx.Row
}

func requireOwner(ctx context.Context, queryer queryer, circleID, userID string) error {
	var permitted bool
	if err := queryer.QueryRow(ctx, `
		SELECT EXISTS (
			SELECT 1 FROM circle_memberships
			WHERE circle_id = $1 AND user_id = $2
			  AND role = 'owner' AND left_at IS NULL
		)
	`, circleID, userID).Scan(&permitted); err != nil {
		return err
	}
	if !permitted {
		return ErrForbidden
	}
	return nil
}

func audit(
	ctx context.Context,
	execer interface {
		Exec(context.Context, string, ...any) (pgconn.CommandTag, error)
	},
	principal auth.Principal,
	action, subjectType, subjectID, metadata string,
) error {
	_, err := execer.Exec(ctx, `
		INSERT INTO audit_events (
			actor_user_id, actor_device_id, action, subject_type, subject_id, metadata
		)
		VALUES ($1, $2, $3, $4, $5, $6::jsonb)
	`, principal.UserID, principal.DeviceID, action, subjectType, subjectID, metadata)
	if err != nil {
		return fmt.Errorf("write audit event: %w", err)
	}
	return nil
}
