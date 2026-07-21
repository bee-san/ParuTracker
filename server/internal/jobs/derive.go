package jobs

import (
	"context"
	"errors"
	"fmt"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"
)

var ErrInvalidRange = errors.New("invalid derive job range")

type DeriveRequest struct {
	UserID string
	From   time.Time
	To     time.Time
}

type DeriveEnqueuer interface {
	EnqueueDerive(context.Context, DeriveRequest) error
}

// PostgresDeriveQueue coalesces nearby queued rebuilds while serializing
// enqueue decisions per user.
type PostgresDeriveQueue struct {
	pool           *pgxpool.Pool
	coalesceWindow time.Duration
}

func NewPostgresDeriveQueue(pool *pgxpool.Pool) *PostgresDeriveQueue {
	return &PostgresDeriveQueue{pool: pool, coalesceWindow: 10 * time.Minute}
}

func (q *PostgresDeriveQueue) EnqueueDerive(ctx context.Context, request DeriveRequest) error {
	if request.UserID == "" || request.From.IsZero() || request.To.IsZero() || request.To.Before(request.From) {
		return ErrInvalidRange
	}
	tx, err := q.pool.BeginTx(ctx, pgx.TxOptions{})
	if err != nil {
		return fmt.Errorf("begin derive enqueue: %w", err)
	}
	defer func() { _ = tx.Rollback(ctx) }()

	if _, err := tx.Exec(ctx,
		`SELECT pg_advisory_xact_lock(hashtextextended($1, 67291))`,
		request.UserID,
	); err != nil {
		return fmt.Errorf("lock derive queue: %w", err)
	}

	var id string
	err = tx.QueryRow(ctx, `
		UPDATE derivation_rebuilds
		SET from_at = LEAST(from_at, $2),
		    to_at = GREATEST(to_at, $3),
		    available_at = LEAST(available_at, clock_timestamp())
		WHERE id = (
		    SELECT id
		    FROM derivation_rebuilds
		    WHERE user_id = $1
		      AND status = 'queued'
		      AND tstzrange(from_at, to_at, '[]') &&
		          tstzrange(
		              $2::timestamptz - $4::interval,
		              $3::timestamptz + $4::interval,
		              '[]'
		          )
		    ORDER BY created_at, id
		    LIMIT 1
		    FOR UPDATE
		)
		RETURNING id
	`, request.UserID, request.From, request.To, q.coalesceWindow).Scan(&id)
	if errors.Is(err, pgx.ErrNoRows) {
		err = tx.QueryRow(ctx, `
			INSERT INTO derivation_rebuilds (
			    user_id, from_at, to_at, pipelines, reason, available_at
			)
			VALUES (
			    $1, $2, $3,
			    ARRAY['anomaly', 'tracks', 'activity', 'visits', 'places']::text[],
			    'late_samples',
			    clock_timestamp()
			)
			RETURNING id
		`, request.UserID, request.From, request.To).Scan(&id)
	}
	if err != nil {
		return fmt.Errorf("coalesce derive job: %w", err)
	}
	if err := tx.Commit(ctx); err != nil {
		return fmt.Errorf("commit derive enqueue: %w", err)
	}
	return nil
}
