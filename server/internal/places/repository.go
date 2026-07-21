package places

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

const placeColumns = `
	p.id,
	COALESCE(p.name, 'Unnamed place'),
	COALESCE(
		p.geocoder_payload->>'manual_category',
		CASE WHEN p.category = 'health' THEN 'other' ELSE p.category END,
		'other'
	),
	ST_Y(p.center::geometry),
	ST_X(p.center::geometry),
	p.radius_m,
	CASE
		WHEN p.source = 'manual' THEN 'manual'
		WHEN p.source = 'geocoder' THEN 'reverse_geocoder'
		ELSE 'visit_cluster'
	END,
	p.visit_count,
	p.first_seen_at,
	p.last_seen_at,
	p.manually_edited_at,
	p.created_at,
	p.updated_at
`

func scanPlace(row pgx.Row) (Place, error) {
	var place Place
	err := row.Scan(
		&place.ID, &place.Name, &place.Category,
		&place.Center.Latitude, &place.Center.Longitude,
		&place.RadiusM, &place.Source, &place.VisitCount,
		&place.FirstSeenAt, &place.LastSeenAt, &place.ManuallyEditedAt,
		&place.CreatedAt, &place.UpdatedAt,
	)
	return place, err
}

func (r *PostgresRepository) List(
	ctx context.Context,
	userID string,
	request ListRequest,
) ([]Place, error) {
	var cursorName, cursorID *string
	if request.Cursor != nil {
		cursorName, cursorID = &request.Cursor.Name, &request.Cursor.ID
	}
	rows, err := r.pool.Query(ctx, `
		SELECT `+placeColumns+`
		FROM places p
		WHERE p.user_id = $1
		  AND (
		      $2::text = ''
		      OR COALESCE(
		          p.geocoder_payload->>'manual_category',
		          CASE WHEN p.category = 'health' THEN 'other' ELSE p.category END,
		          'other'
		      ) = $2
		  )
		  AND (
		      $3::text IS NULL
		      OR (
		          lower(COALESCE(p.name, 'Unnamed place')),
		          p.id
		      ) > ($3, $4::uuid)
		  )
		ORDER BY lower(COALESCE(p.name, 'Unnamed place')), p.id
		LIMIT $5
	`, userID, request.Category, cursorName, cursorID, request.Limit)
	if err != nil {
		return nil, fmt.Errorf("list places: %w", err)
	}
	defer rows.Close()
	var result []Place
	for rows.Next() {
		place, err := scanPlace(rows)
		if err != nil {
			return nil, fmt.Errorf("scan place: %w", err)
		}
		result = append(result, place)
	}
	if err := rows.Err(); err != nil {
		return nil, fmt.Errorf("iterate places: %w", err)
	}
	return result, nil
}

func databaseCategory(category string) string {
	switch category {
	case "family", "recreation":
		return "other"
	default:
		return category
	}
}

func (r *PostgresRepository) Create(
	ctx context.Context,
	principal auth.Principal,
	input CreateInput,
	idempotencyKey string,
	requestHash string,
) (Place, error) {
	tx, err := r.pool.BeginTx(ctx, pgx.TxOptions{IsoLevel: pgx.Serializable})
	if err != nil {
		return Place{}, err
	}
	defer func() { _ = tx.Rollback(ctx) }()

	var priorID, priorHash string
	err = tx.QueryRow(ctx, `
		SELECT subject_id, metadata->>'request_hash'
		FROM audit_events
		WHERE actor_user_id = $1
		  AND action = 'place.created'
		  AND metadata->>'idempotency_key' = $2
		ORDER BY created_at DESC
		LIMIT 1
	`, principal.UserID, idempotencyKey).Scan(&priorID, &priorHash)
	if err == nil {
		if priorHash != requestHash {
			return Place{}, ErrConflict
		}
		return getPlace(ctx, tx, principal.UserID, priorID)
	}
	if !errors.Is(err, pgx.ErrNoRows) {
		return Place{}, fmt.Errorf("check place idempotency: %w", err)
	}

	place, err := scanPlace(tx.QueryRow(ctx, `
		INSERT INTO places AS p (
			user_id, name, category, center, radius_m, source,
			geocoder_payload, manually_edited_at
		)
		VALUES (
			$1, $2, $3,
			ST_SetSRID(ST_MakePoint($4, $5), 4326)::geography,
			$6, 'manual',
			jsonb_build_object('manual_category', $7::text),
			clock_timestamp()
		)
		RETURNING `+placeColumns+`
	`, principal.UserID, input.Name, databaseCategory(input.Category),
		input.Center.Longitude, input.Center.Latitude, input.RadiusM, input.Category))
	if err != nil {
		return Place{}, fmt.Errorf("create place: %w", err)
	}
	if _, err := tx.Exec(ctx, `
		INSERT INTO audit_events (
			actor_user_id, actor_device_id, action, subject_type, subject_id, metadata
		)
		VALUES (
			$1, $2, 'place.created', 'place', $3,
			jsonb_build_object(
				'idempotency_key', $4::text,
				'request_hash', $5::text
			)
		)
	`, principal.UserID, principal.DeviceID, place.ID, idempotencyKey, requestHash); err != nil {
		return Place{}, fmt.Errorf("audit place creation: %w", err)
	}
	if err := tx.Commit(ctx); err != nil {
		return Place{}, err
	}
	return place, nil
}

func getPlace(ctx context.Context, db interface {
	QueryRow(context.Context, string, ...any) pgx.Row
}, userID, placeID string) (Place, error) {
	place, err := scanPlace(db.QueryRow(ctx, `
		SELECT `+placeColumns+`
		FROM places p
		WHERE p.user_id = $1 AND p.id = $2
	`, userID, placeID))
	if errors.Is(err, pgx.ErrNoRows) {
		return Place{}, ErrNotFound
	}
	if err != nil {
		return Place{}, fmt.Errorf("get place: %w", err)
	}
	return place, nil
}

func (r *PostgresRepository) Get(
	ctx context.Context,
	userID string,
	placeID string,
) (Place, error) {
	return getPlace(ctx, r.pool, userID, placeID)
}

func (r *PostgresRepository) Update(
	ctx context.Context,
	principal auth.Principal,
	placeID string,
	input CreateInput,
) (Place, error) {
	tx, err := r.pool.Begin(ctx)
	if err != nil {
		return Place{}, err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	place, err := scanPlace(tx.QueryRow(ctx, `
		UPDATE places p
		SET name = $3,
		    category = $4,
		    center = ST_SetSRID(ST_MakePoint($5, $6), 4326)::geography,
		    radius_m = $7,
		    source = 'manual',
		    geocoder_payload = jsonb_set(
		        COALESCE(p.geocoder_payload, '{}'::jsonb),
		        '{manual_category}',
		        to_jsonb($8::text),
		        true
		    ),
		    manually_edited_at = clock_timestamp()
		WHERE p.user_id = $1 AND p.id = $2
		RETURNING `+placeColumns+`
	`, principal.UserID, placeID, input.Name, databaseCategory(input.Category),
		input.Center.Longitude, input.Center.Latitude, input.RadiusM, input.Category))
	if errors.Is(err, pgx.ErrNoRows) {
		return Place{}, ErrNotFound
	}
	if err != nil {
		return Place{}, fmt.Errorf("update place: %w", err)
	}
	if _, err := tx.Exec(ctx, `
		INSERT INTO audit_events (
			actor_user_id, actor_device_id, action, subject_type, subject_id, metadata
		)
		VALUES ($1, $2, 'place.updated', 'place', $3, '{}'::jsonb)
	`, principal.UserID, principal.DeviceID, placeID); err != nil {
		return Place{}, fmt.Errorf("audit place update: %w", err)
	}
	if err := tx.Commit(ctx); err != nil {
		return Place{}, err
	}
	return place, nil
}

func (r *PostgresRepository) Delete(
	ctx context.Context,
	principal auth.Principal,
	placeID string,
	idempotencyKey string,
) error {
	tx, err := r.pool.BeginTx(ctx, pgx.TxOptions{IsoLevel: pgx.Serializable})
	if err != nil {
		return err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	var priorPlaceID string
	err = tx.QueryRow(ctx, `
		SELECT metadata->>'place_id'
		FROM audit_events
		WHERE actor_user_id = $1
		  AND action = 'place.deleted'
		  AND metadata->>'idempotency_key' = $2
		ORDER BY created_at DESC
		LIMIT 1
	`, principal.UserID, idempotencyKey).Scan(&priorPlaceID)
	if err == nil {
		if priorPlaceID != placeID {
			return ErrConflict
		}
		return nil
	}
	if !errors.Is(err, pgx.ErrNoRows) {
		return fmt.Errorf("check delete idempotency: %w", err)
	}
	command, err := tx.Exec(ctx, `
		UPDATE visits v
		SET name_snapshot = COALESCE(v.name_snapshot, p.name)
		FROM places p
		WHERE p.id = $1 AND p.user_id = $2
		  AND v.place_id = p.id
	`, placeID, principal.UserID)
	if err != nil {
		return fmt.Errorf("snapshot deleted place name: %w", err)
	}
	_ = command
	command, err = tx.Exec(ctx, `
		DELETE FROM places WHERE id = $1 AND user_id = $2
	`, placeID, principal.UserID)
	if err != nil {
		return fmt.Errorf("delete place: %w", err)
	}
	if command.RowsAffected() == 0 {
		return ErrNotFound
	}
	if _, err := tx.Exec(ctx, `
		INSERT INTO audit_events (
			actor_user_id, actor_device_id, action, subject_type, subject_id, metadata
		)
		VALUES (
			$1, $2, 'place.deleted', 'place', $3::uuid,
			jsonb_build_object(
				'idempotency_key', $4::text,
				'place_id', $3::uuid::text
			)
		)
	`, principal.UserID, principal.DeviceID, placeID, idempotencyKey); err != nil {
		return fmt.Errorf("audit place deletion: %w", err)
	}
	return tx.Commit(ctx)
}
