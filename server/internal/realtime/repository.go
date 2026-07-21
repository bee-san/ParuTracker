package realtime

import (
	"context"
	"errors"
	"fmt"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"

	"github.com/bee-san/ParuTracker/server/internal/auth"
)

type PostgresAuthorizer struct {
	pool *pgxpool.Pool
}

func NewPostgresAuthorizer(pool *pgxpool.Pool) *PostgresAuthorizer {
	return &PostgresAuthorizer{pool: pool}
}

func (a *PostgresAuthorizer) AuthorizeConnect(
	ctx context.Context,
	principal auth.Principal,
	circleID string,
) error {
	var allowed bool
	err := a.pool.QueryRow(ctx, `
		SELECT true
		FROM devices d
		JOIN users u
		  ON u.id = d.user_id
		 AND u.disabled_at IS NULL
		JOIN circle_memberships member
		  ON member.user_id = u.id
		 AND member.circle_id = $3
		 AND member.left_at IS NULL
		WHERE d.id = $1
		  AND d.user_id = $2
		  AND d.revoked_at IS NULL
	`, principal.DeviceID, principal.UserID, circleID).Scan(&allowed)
	if errors.Is(err, pgx.ErrNoRows) {
		return ErrForbidden
	}
	if err != nil {
		return fmt.Errorf("authorize realtime connection: %w", err)
	}
	return nil
}

func (a *PostgresAuthorizer) AuthorizeEvent(
	ctx context.Context,
	principal auth.Principal,
	event Event,
) (bool, error) {
	var allowed bool
	err := a.pool.QueryRow(ctx, `
		SELECT EXISTS (
		    SELECT 1
		    FROM devices d
		    JOIN users viewer_user
		      ON viewer_user.id = d.user_id
		     AND viewer_user.disabled_at IS NULL
		    JOIN circle_memberships viewer
		      ON viewer.user_id = viewer_user.id
		     AND viewer.circle_id = $3
		     AND viewer.left_at IS NULL
		    JOIN circle_memberships subject
		      ON subject.circle_id = viewer.circle_id
		     AND subject.user_id = $4
		     AND subject.left_at IS NULL
		    JOIN users subject_user
		      ON subject_user.id = subject.user_id
		     AND subject_user.disabled_at IS NULL
		    WHERE d.id = $1
		      AND d.user_id = $2
		      AND d.revoked_at IS NULL
		      AND (
		          $5 <> 'location.updated'
		          OR (
		              subject.sharing_enabled
		              AND $6::timestamptz >= subject.sharing_started_at
		          )
		      )
		)
	`, principal.DeviceID, principal.UserID, event.CircleID, event.MemberID,
		event.Type, event.CapturedAt).Scan(&allowed)
	if err != nil {
		return false, fmt.Errorf("authorize realtime publication: %w", err)
	}
	return allowed, nil
}

func (a *PostgresAuthorizer) CirclesForSample(
	ctx context.Context,
	userID string,
	capturedAt time.Time,
) ([]string, error) {
	rows, err := a.pool.Query(ctx, `
		SELECT circle_id
		FROM circle_memberships
		WHERE user_id = $1
		  AND left_at IS NULL
		  AND sharing_enabled
		  AND sharing_started_at <= $2
		ORDER BY circle_id
	`, userID, capturedAt)
	if err != nil {
		return nil, fmt.Errorf("list sample publication circles: %w", err)
	}
	defer rows.Close()
	var circleIDs []string
	for rows.Next() {
		var circleID string
		if err := rows.Scan(&circleID); err != nil {
			return nil, fmt.Errorf("scan sample publication circle: %w", err)
		}
		circleIDs = append(circleIDs, circleID)
	}
	if err := rows.Err(); err != nil {
		return nil, fmt.Errorf("iterate sample publication circles: %w", err)
	}
	return circleIDs, nil
}
