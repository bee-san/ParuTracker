package geocode

import (
	"context"
	"errors"
	"fmt"

	"github.com/jackc/pgx/v5/pgconn"
	"github.com/jackc/pgx/v5/pgtype"
)

type commandExecutor interface {
	Exec(context.Context, string, ...any) (pgconn.CommandTag, error)
}

// EnqueuePlaces records one immutable geocoding job for each new cluster
// place. The database uniqueness constraint makes repeated calls idempotent.
func EnqueuePlaces(
	ctx context.Context,
	executor commandExecutor,
	placeIDs []string,
) (int64, error) {
	if len(placeIDs) == 0 {
		return 0, nil
	}
	if executor == nil {
		return 0, ErrDatabase
	}
	ids := make([]pgtype.UUID, len(placeIDs))
	for i := range placeIDs {
		if err := ids[i].Scan(placeIDs[i]); err != nil {
			return 0, ErrInvalid
		}
	}
	tag, err := executor.Exec(ctx, `
		INSERT INTO place_geocoding_jobs (
			place_id,
			place_center,
			place_name,
			place_category,
			place_radius_m,
			place_source,
			place_updated_at
		)
		SELECT id,
		       center,
		       name,
		       category,
		       radius_m,
		       source,
		       updated_at
		FROM places
		WHERE id = ANY($1::uuid[])
		  AND source = 'cluster'
		  AND manually_edited_at IS NULL
		ON CONFLICT (place_id) DO NOTHING
	`, ids)
	if err != nil {
		return 0, databaseError("enqueue place geocoding", err)
	}
	return tag.RowsAffected(), nil
}

func databaseError(operation string, err error) error {
	switch {
	case errors.Is(err, context.Canceled):
		return errors.Join(fmt.Errorf("%s: %w", operation, ErrDatabase), context.Canceled)
	case errors.Is(err, context.DeadlineExceeded):
		return errors.Join(fmt.Errorf("%s: %w", operation, ErrDatabase), context.DeadlineExceeded)
	default:
		return fmt.Errorf("%s: %w", operation, ErrDatabase)
	}
}
