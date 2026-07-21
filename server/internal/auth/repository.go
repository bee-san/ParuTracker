package auth

import (
	"context"
	"errors"
	"fmt"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"
)

type PostgresRepository struct {
	pool *pgxpool.Pool
}

func NewPostgresRepository(pool *pgxpool.Pool) *PostgresRepository {
	return &PostgresRepository{pool: pool}
}

func (r *PostgresRepository) CreateEnrollment(
	ctx context.Context,
	displayName string,
	timezone string,
	codeHash []byte,
	expiresAt time.Time,
) (string, error) {
	tx, err := r.pool.BeginTx(ctx, pgx.TxOptions{IsoLevel: pgx.Serializable})
	if err != nil {
		return "", fmt.Errorf("begin create enrollment: %w", err)
	}
	defer func() { _ = tx.Rollback(ctx) }()

	var userID string
	if err := tx.QueryRow(ctx,
		`INSERT INTO users (display_name, timezone) VALUES ($1, $2) RETURNING id`,
		displayName, timezone,
	).Scan(&userID); err != nil {
		return "", fmt.Errorf("create enrollment user: %w", err)
	}
	var enrollmentID string
	if err := tx.QueryRow(ctx, `
		INSERT INTO enrollment_codes (code_hash, intended_user_id, expires_at)
		VALUES ($1, $2, $3)
		RETURNING id
	`, codeHash, userID, expiresAt).Scan(&enrollmentID); err != nil {
		return "", fmt.Errorf("create enrollment code: %w", err)
	}
	if _, err := tx.Exec(ctx, `
		INSERT INTO audit_events (action, subject_type, subject_id, metadata)
		VALUES ('enrollment.created', 'enrollment', $1, jsonb_build_object('user_id', $2::text))
	`, enrollmentID, userID); err != nil {
		return "", fmt.Errorf("audit enrollment creation: %w", err)
	}
	if err := tx.Commit(ctx); err != nil {
		return "", fmt.Errorf("commit create enrollment: %w", err)
	}
	return userID, nil
}

func (r *PostgresRepository) ExchangeEnrollment(ctx context.Context, params ExchangeParams) (ExchangeResult, error) {
	tx, err := r.pool.BeginTx(ctx, pgx.TxOptions{IsoLevel: pgx.Serializable})
	if err != nil {
		return ExchangeResult{}, fmt.Errorf("begin enrollment exchange: %w", err)
	}
	defer func() { _ = tx.Rollback(ctx) }()

	hash := credentialHash(params.Code)
	var enrollmentID string
	var userID *string
	var expiresAt time.Time
	var usedAt, revokedAt *time.Time
	err = tx.QueryRow(ctx, `
		SELECT id, intended_user_id, expires_at, used_at, revoked_at
		FROM enrollment_codes
		WHERE code_hash = $1
		FOR UPDATE
	`, hash[:]).Scan(&enrollmentID, &userID, &expiresAt, &usedAt, &revokedAt)
	if errors.Is(err, pgx.ErrNoRows) || revokedAt != nil || userID == nil {
		return ExchangeResult{}, ErrInvalidCode
	}
	if err != nil {
		return ExchangeResult{}, fmt.Errorf("select enrollment: %w", err)
	}
	if usedAt != nil {
		return ExchangeResult{}, ErrUsedCode
	}
	if !expiresAt.After(time.Now().UTC()) {
		return ExchangeResult{}, ErrExpiredCode
	}

	var result ExchangeResult
	err = tx.QueryRow(ctx, `
		INSERT INTO devices (
			user_id, name, platform, token_hash, token_prefix, last_seen_at, app_version
		)
		VALUES ($1, $2, $3, $4, $5, now(), NULLIF($6, ''))
		RETURNING id, name, platform, COALESCE(app_version, ''), last_seen_at, created_at
	`, *userID, params.DeviceName, params.Platform, params.TokenHash, params.TokenPrefix, params.AppVersion).Scan(
		&result.Device.ID,
		&result.Device.Name,
		&result.Device.Platform,
		&result.Device.AppVersion,
		&result.Device.LastSeenAt,
		&result.Device.CreatedAt,
	)
	if err != nil {
		return ExchangeResult{}, fmt.Errorf("create enrolled device: %w", err)
	}
	err = tx.QueryRow(ctx, `
		SELECT id, display_name, timezone, created_at
		FROM users
		WHERE id = $1 AND disabled_at IS NULL
	`, *userID).Scan(
		&result.Principal.UserID,
		&result.Principal.DisplayName,
		&result.Principal.Timezone,
		&result.Principal.UserCreatedAt,
	)
	if errors.Is(err, pgx.ErrNoRows) {
		return ExchangeResult{}, ErrDisabledUser
	}
	if err != nil {
		return ExchangeResult{}, fmt.Errorf("load enrolled user: %w", err)
	}
	result.Principal.DeviceID = result.Device.ID
	result.Device.IsCurrent = true

	if _, err := tx.Exec(ctx, `UPDATE enrollment_codes SET used_at = now() WHERE id = $1`, enrollmentID); err != nil {
		return ExchangeResult{}, fmt.Errorf("consume enrollment code: %w", err)
	}
	if _, err := tx.Exec(ctx, `
		INSERT INTO audit_events (
			actor_user_id, actor_device_id, action, subject_type, subject_id, metadata
		)
		VALUES ($1, $2, 'enrollment.exchanged', 'device', $2, '{}'::jsonb)
	`, result.Principal.UserID, result.Device.ID); err != nil {
		return ExchangeResult{}, fmt.Errorf("audit enrollment exchange: %w", err)
	}
	if err := tx.Commit(ctx); err != nil {
		return ExchangeResult{}, fmt.Errorf("commit enrollment exchange: %w", err)
	}
	return result, nil
}

func (r *PostgresRepository) TokenCandidates(ctx context.Context, prefix string) ([]TokenCandidate, error) {
	rows, err := r.pool.Query(ctx, `
		SELECT
			u.id, d.id, u.display_name, u.timezone, u.created_at,
			d.token_hash, d.revoked_at, u.disabled_at
		FROM devices d
		JOIN users u ON u.id = d.user_id
		WHERE d.token_prefix = $1
	`, prefix)
	if err != nil {
		return nil, fmt.Errorf("query token candidates: %w", err)
	}
	defer rows.Close()

	var candidates []TokenCandidate
	for rows.Next() {
		var candidate TokenCandidate
		if err := rows.Scan(
			&candidate.Principal.UserID,
			&candidate.Principal.DeviceID,
			&candidate.Principal.DisplayName,
			&candidate.Principal.Timezone,
			&candidate.Principal.UserCreatedAt,
			&candidate.TokenHash,
			&candidate.RevokedAt,
			&candidate.DisabledAt,
		); err != nil {
			return nil, fmt.Errorf("scan token candidate: %w", err)
		}
		candidates = append(candidates, candidate)
	}
	if err := rows.Err(); err != nil {
		return nil, fmt.Errorf("iterate token candidates: %w", err)
	}
	return candidates, nil
}

func (r *PostgresRepository) TouchDevice(ctx context.Context, deviceID string, observedAt time.Time) error {
	command, err := r.pool.Exec(ctx, `
		UPDATE devices
		SET last_seen_at = GREATEST(COALESCE(last_seen_at, $2), $2)
		WHERE id = $1 AND revoked_at IS NULL
	`, deviceID, observedAt)
	if err != nil {
		return err
	}
	if command.RowsAffected() != 1 {
		return ErrRevokedToken
	}
	return nil
}

func (r *PostgresRepository) GetMe(ctx context.Context, userID, currentDeviceID string) (Me, error) {
	var me Me
	err := r.pool.QueryRow(ctx, `
		SELECT
			u.id, u.display_name, u.timezone, u.created_at,
			d.id, d.name, d.platform, COALESCE(d.app_version, ''),
			d.last_seen_at, d.revoked_at, d.created_at
		FROM users u
		JOIN devices d ON d.user_id = u.id AND d.id = $2
		WHERE u.id = $1 AND u.disabled_at IS NULL
	`, userID, currentDeviceID).Scan(
		&me.User.ID,
		&me.User.DisplayName,
		&me.User.Timezone,
		&me.User.CreatedAt,
		&me.Device.ID,
		&me.Device.Name,
		&me.Device.Platform,
		&me.Device.AppVersion,
		&me.Device.LastSeenAt,
		&me.Device.RevokedAt,
		&me.Device.CreatedAt,
	)
	if errors.Is(err, pgx.ErrNoRows) {
		return Me{}, ErrNotFound
	}
	if err != nil {
		return Me{}, fmt.Errorf("load current user: %w", err)
	}
	me.Device.IsCurrent = true
	return me, nil
}

func (r *PostgresRepository) ListDevices(
	ctx context.Context,
	userID, currentDeviceID string,
) ([]Device, error) {
	rows, err := r.pool.Query(ctx, `
		SELECT id, name, platform, COALESCE(app_version, ''), last_seen_at, revoked_at, created_at
		FROM devices
		WHERE user_id = $1
		ORDER BY created_at, id
	`, userID)
	if err != nil {
		return nil, fmt.Errorf("load current user's devices: %w", err)
	}
	defer rows.Close()
	var devices []Device
	for rows.Next() {
		var device Device
		if err := rows.Scan(
			&device.ID,
			&device.Name,
			&device.Platform,
			&device.AppVersion,
			&device.LastSeenAt,
			&device.RevokedAt,
			&device.CreatedAt,
		); err != nil {
			return nil, fmt.Errorf("scan current user's device: %w", err)
		}
		device.IsCurrent = device.ID == currentDeviceID
		devices = append(devices, device)
	}
	return devices, rows.Err()
}

func (r *PostgresRepository) UpdateMe(
	ctx context.Context,
	userID, currentDeviceID string,
	displayName, timezone *string,
) (Me, error) {
	command, err := r.pool.Exec(ctx, `
		UPDATE users
		SET display_name = COALESCE($2, display_name),
		    timezone = COALESCE($3, timezone)
		WHERE id = $1 AND disabled_at IS NULL
	`, userID, displayName, timezone)
	if err != nil {
		return Me{}, fmt.Errorf("update current user: %w", err)
	}
	if command.RowsAffected() == 0 {
		return Me{}, ErrNotFound
	}
	return r.GetMe(ctx, userID, currentDeviceID)
}

func (r *PostgresRepository) RevokeDevice(ctx context.Context, userID, actorDeviceID, targetDeviceID string) error {
	tx, err := r.pool.BeginTx(ctx, pgx.TxOptions{IsoLevel: pgx.Serializable})
	if err != nil {
		return err
	}
	defer func() { _ = tx.Rollback(ctx) }()

	var exists bool
	if err := tx.QueryRow(ctx, `
		SELECT EXISTS (SELECT 1 FROM devices WHERE id = $1 AND user_id = $2)
	`, targetDeviceID, userID).Scan(&exists); err != nil {
		return fmt.Errorf("find device for revocation: %w", err)
	}
	if !exists {
		return ErrNotFound
	}
	_, err = tx.Exec(ctx, `
		UPDATE devices
		SET revoked_at = COALESCE(revoked_at, now())
		WHERE id = $1 AND user_id = $2
	`, targetDeviceID, userID)
	if err != nil {
		return fmt.Errorf("revoke device: %w", err)
	}
	if _, err := tx.Exec(ctx, `
		INSERT INTO audit_events (
			actor_user_id, actor_device_id, action, subject_type, subject_id, metadata
		)
		VALUES ($1, $2, 'device.revoked', 'device', $3, '{}'::jsonb)
	`, userID, actorDeviceID, targetDeviceID); err != nil {
		return fmt.Errorf("audit device revocation: %w", err)
	}
	return tx.Commit(ctx)
}
