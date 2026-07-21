package visits

import (
	"context"
	"errors"
	"fmt"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"

	"github.com/bee-san/ParuTracker/server/internal/auth"
)

type PostgresRepository struct {
	pool *pgxpool.Pool
}

func NewPostgresRepository(pool *pgxpool.Pool) *PostgresRepository {
	return &PostgresRepository{pool: pool}
}

type rowScanner interface {
	Scan(...any) error
}

func scanVisit(row rowScanner) (Visit, error) {
	var visit Visit
	err := row.Scan(
		&visit.ID, &visit.UserID, &visit.PlaceID,
		&visit.StartedAt, &visit.EndedAt, &visit.DurationS,
		&visit.Center.Latitude, &visit.Center.Longitude, &visit.RadiusM,
		&visit.Status, &visit.Confidence, &visit.Name,
		&visit.ManualOverride, &visit.AlgorithmVersion, &visit.UpdatedAt,
	)
	visit.ConfidenceFactors = confidenceFactors(visit.Confidence)
	return visit, err
}

const visitColumns = `
	v.id,
	v.user_id,
	v.place_id,
	GREATEST(v.started_at, COALESCE(scope.share_start, v.started_at)),
	v.ended_at,
	EXTRACT(EPOCH FROM (
		v.ended_at - GREATEST(v.started_at, COALESCE(scope.share_start, v.started_at))
	))::bigint,
	ST_Y(v.center::geometry),
	ST_X(v.center::geometry),
	v.radius_m,
	v.status,
	v.confidence,
	COALESCE(v.name_snapshot, p.name),
	v.manual_override,
	v.algorithm_version,
	v.updated_at
`

func (r *PostgresRepository) Get(
	ctx context.Context,
	viewerID string,
	visitID string,
) (Visit, error) {
	visit, err := scanVisit(r.pool.QueryRow(ctx, `
		SELECT `+visitColumns+`
		FROM visits v
		JOIN users owner
		  ON owner.id = v.user_id
		 AND owner.disabled_at IS NULL
		LEFT JOIN places p ON p.id = v.place_id
		CROSS JOIN LATERAL (
			SELECT CASE
				WHEN v.user_id = $1 THEN NULL::timestamptz
				ELSE (
					SELECT min(subject.sharing_started_at)
					FROM circle_memberships viewer
					JOIN circle_memberships subject
					  ON subject.circle_id = viewer.circle_id
					WHERE viewer.user_id = $1
					  AND viewer.left_at IS NULL
					  AND subject.user_id = v.user_id
					  AND subject.left_at IS NULL
					  AND subject.sharing_enabled
				)
			END AS share_start
		) scope
		WHERE v.id = $2
		  AND (
		      v.user_id = $1
		      OR (
		          scope.share_start IS NOT NULL
		          AND v.started_at >= scope.share_start
		          AND v.status <> 'declined'
		      )
		  )
	`, viewerID, visitID))
	if err == nil {
		return visit, nil
	}
	if !errors.Is(err, pgx.ErrNoRows) {
		return Visit{}, fmt.Errorf("get visit: %w", err)
	}
	var ownerID string
	if queryErr := r.pool.QueryRow(ctx, `
		SELECT user_id
		FROM visits
		WHERE id = $1
	`, visitID).Scan(&ownerID); errors.Is(queryErr, pgx.ErrNoRows) {
		return Visit{}, ErrNotFound
	} else if queryErr != nil {
		return Visit{}, fmt.Errorf("check visit ownership: %w", queryErr)
	}
	if ownerID == viewerID {
		return Visit{}, ErrForbidden
	}
	var commonCircle bool
	if queryErr := r.pool.QueryRow(ctx, `
		SELECT EXISTS (
			SELECT 1
			FROM circle_memberships viewer
			JOIN circle_memberships subject
			  ON subject.circle_id = viewer.circle_id
			JOIN users viewer_user
			  ON viewer_user.id = viewer.user_id
			 AND viewer_user.disabled_at IS NULL
			JOIN users subject_user
			  ON subject_user.id = subject.user_id
			 AND subject_user.disabled_at IS NULL
			WHERE viewer.user_id = $1
			  AND viewer.left_at IS NULL
			  AND subject.user_id = $2
			  AND subject.left_at IS NULL
		)
	`, viewerID, ownerID).Scan(&commonCircle); queryErr != nil {
		return Visit{}, fmt.Errorf("check visit circle access: %w", queryErr)
	}
	if commonCircle {
		return Visit{}, ErrForbidden
	}
	return Visit{}, ErrNotFound
}

func (r *PostgresRepository) Review(
	ctx context.Context,
	principal auth.Principal,
	visitID string,
	review Review,
) (Visit, error) {
	tx, err := r.pool.BeginTx(ctx, pgx.TxOptions{IsoLevel: pgx.Serializable})
	if err != nil {
		return Visit{}, err
	}
	defer func() { _ = tx.Rollback(ctx) }()

	var ownerID string
	var currentPlaceID *string
	err = tx.QueryRow(ctx, `
		SELECT user_id, place_id
		FROM visits
		WHERE id = $1
		FOR UPDATE
	`, visitID).Scan(&ownerID, &currentPlaceID)
	if errors.Is(err, pgx.ErrNoRows) {
		return Visit{}, ErrNotFound
	}
	if err != nil {
		return Visit{}, fmt.Errorf("lock visit: %w", err)
	}
	if ownerID != principal.UserID {
		return Visit{}, ErrNotFound
	}

	if review.SetPlaceID && review.PlaceID != nil {
		var owned bool
		if err := tx.QueryRow(ctx, `
			SELECT EXISTS (
				SELECT 1 FROM places WHERE id = $1 AND user_id = $2
			)
		`, *review.PlaceID, principal.UserID).Scan(&owned); err != nil {
			return Visit{}, fmt.Errorf("check visit place ownership: %w", err)
		}
		if !owned {
			return Visit{}, ErrNotFound
		}
	}

	changed := review.SetStatus || review.SetName || review.SetPlaceID
	var name any
	if review.Name != nil {
		name = *review.Name
	}
	var placeID any
	if review.PlaceID != nil {
		placeID = *review.PlaceID
	}
	if changed {
		_, err = tx.Exec(ctx, `
			UPDATE visits
			SET status = CASE WHEN $3 THEN $4 ELSE status END,
			    name_snapshot = CASE
			        WHEN $5 THEN $6::text
			        ELSE name_snapshot
			    END,
			    place_id = CASE
			        WHEN $7 THEN $8::uuid
			        ELSE place_id
			    END,
			    manual_override = true,
			    manually_edited_at = clock_timestamp()
			WHERE id = $1 AND user_id = $2
		`, visitID, principal.UserID,
			review.SetStatus, review.Status,
			review.SetName, name,
			review.SetPlaceID, placeID)
		if err != nil {
			return Visit{}, fmt.Errorf("update visit review: %w", err)
		}
	}

	effectivePlaceID := currentPlaceID
	if review.SetPlaceID {
		effectivePlaceID = review.PlaceID
	}
	if review.ApplyPlaceToSimilarVisits {
		if effectivePlaceID == nil {
			return Visit{}, ErrValidation
		}
		command, err := tx.Exec(ctx, `
			UPDATE visits candidate
			SET place_id = place.id,
			    manual_override = true,
			    manually_edited_at = clock_timestamp()
			FROM places place, visits reviewed
			WHERE reviewed.id = $1
			  AND reviewed.user_id = $2
			  AND place.id = $3
			  AND place.user_id = $2
			  AND candidate.user_id = $2
			  AND candidate.id <> reviewed.id
			  AND candidate.status <> 'declined'
			  AND NOT candidate.manual_override
			  AND ST_Distance(candidate.center, place.center) <=
			      GREATEST(place.radius_m, candidate.radius_m)
		`, visitID, principal.UserID, *effectivePlaceID)
		if err != nil {
			return Visit{}, fmt.Errorf("link similar visits: %w", err)
		}
		_ = command
	}

	if _, err := tx.Exec(ctx, `
		INSERT INTO audit_events (
			actor_user_id, actor_device_id, action, subject_type, subject_id, metadata
		)
		VALUES (
			$1, $2, 'visit.reviewed', 'visit', $3,
			jsonb_strip_nulls(jsonb_build_object(
				'status', CASE WHEN $4 THEN $5::text ELSE NULL END,
				'place_id', CASE WHEN $6 THEN $7::text ELSE NULL END,
				'apply_to_similar', $8::boolean
			))
		)
	`, principal.UserID, principal.DeviceID, visitID,
		review.SetStatus, review.Status,
		review.SetPlaceID, placeID,
		review.ApplyPlaceToSimilarVisits); err != nil {
		return Visit{}, fmt.Errorf("audit visit review: %w", err)
	}

	if err := recountPlaces(ctx, tx, principal.UserID); err != nil {
		return Visit{}, err
	}
	visit, err := getOwnedVisit(ctx, tx, principal.UserID, visitID)
	if err != nil {
		return Visit{}, err
	}
	if err := tx.Commit(ctx); err != nil {
		return Visit{}, err
	}
	return visit, nil
}

func getOwnedVisit(
	ctx context.Context,
	db interface {
		QueryRow(context.Context, string, ...any) pgx.Row
	},
	userID string,
	visitID string,
) (Visit, error) {
	visit, err := scanVisit(db.QueryRow(ctx, `
		SELECT
			v.id, v.user_id, v.place_id, v.started_at, v.ended_at, v.duration_s,
			ST_Y(v.center::geometry), ST_X(v.center::geometry), v.radius_m,
			v.status, v.confidence, COALESCE(v.name_snapshot, p.name),
			v.manual_override, v.algorithm_version, v.updated_at
		FROM visits v
		LEFT JOIN places p ON p.id = v.place_id
		WHERE v.id = $1 AND v.user_id = $2
	`, visitID, userID))
	if errors.Is(err, pgx.ErrNoRows) {
		return Visit{}, ErrNotFound
	}
	if err != nil {
		return Visit{}, fmt.Errorf("get reviewed visit: %w", err)
	}
	return visit, nil
}

func recountPlaces(
	ctx context.Context,
	tx pgx.Tx,
	userID string,
) error {
	if _, err := tx.Exec(ctx, `
		UPDATE places p
		SET visit_count = (
		        SELECT count(v.id)::integer
		        FROM visits v
		        WHERE v.user_id = p.user_id
		          AND v.place_id = p.id
		          AND v.status <> 'declined'
		    ),
		    first_seen_at = (
		        SELECT min(v.started_at)
		        FROM visits v
		        WHERE v.user_id = p.user_id
		          AND v.place_id = p.id
		          AND v.status <> 'declined'
		    ),
		    last_seen_at = (
		        SELECT max(v.ended_at)
		        FROM visits v
		        WHERE v.user_id = p.user_id
		          AND v.place_id = p.id
		          AND v.status <> 'declined'
		    )
		WHERE p.user_id = $1
	`, userID); err != nil {
		return fmt.Errorf("recount place visits: %w", err)
	}
	return nil
}
