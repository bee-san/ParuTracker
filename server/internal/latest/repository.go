package latest

import (
	"context"
	"fmt"

	"github.com/jackc/pgx/v5/pgxpool"
)

type PostgresRepository struct {
	pool *pgxpool.Pool
}

func NewPostgresRepository(pool *pgxpool.Pool) *PostgresRepository {
	return &PostgresRepository{pool: pool}
}

func (r *PostgresRepository) ListCircleMembers(
	ctx context.Context,
	viewerUserID string,
	circleID string,
) ([]MemberRecord, error) {
	var circleExists, viewerActive bool
	if err := r.pool.QueryRow(ctx, `
		SELECT
		    EXISTS (SELECT 1 FROM circles WHERE id = $1),
		    EXISTS (
		        SELECT 1
		        FROM circle_memberships viewer
		        JOIN users u ON u.id = viewer.user_id AND u.disabled_at IS NULL
		        WHERE viewer.circle_id = $1
		          AND viewer.user_id = $2
		          AND viewer.left_at IS NULL
		    )
	`, circleID, viewerUserID).Scan(&circleExists, &viewerActive); err != nil {
		return nil, fmt.Errorf("authorize latest members: %w", err)
	}
	if !circleExists {
		return nil, ErrNotFound
	}
	if !viewerActive {
		return nil, ErrNotFound
	}

	rows, err := r.pool.Query(ctx, `
		SELECT member.user_id,
		       u.display_name,
		       member.sharing_enabled,
		       location.id,
		       location.captured_at,
		       location.received_at,
		       ST_Y(location.position::geometry),
		       ST_X(location.position::geometry),
		       location.accuracy_m,
		       location.activity_type,
		       location.activity_confidence::double precision,
		       location.activity_source,
		       location.battery_percent::integer,
		       location.is_charging
		FROM circle_memberships member
		JOIN users u
		  ON u.id = member.user_id
		 AND u.disabled_at IS NULL
		LEFT JOIN LATERAL (
		    SELECT sample.*
		    FROM location_samples sample
		    WHERE member.sharing_enabled
		      AND sample.user_id = member.user_id
		      AND sample.captured_at >= member.sharing_started_at
		      AND NOT sample.excluded_from_derivation
		    ORDER BY sample.captured_at DESC, sample.id DESC
		    LIMIT 1
		) location ON true
		WHERE member.circle_id = $1
		  AND member.left_at IS NULL
		ORDER BY u.display_name, member.user_id
		LIMIT 100
	`, circleID)
	if err != nil {
		return nil, fmt.Errorf("list latest members: %w", err)
	}
	defer rows.Close()

	result := make([]MemberRecord, 0)
	for rows.Next() {
		var record MemberRecord
		if err := rows.Scan(
			&record.UserID, &record.DisplayName, &record.SharingEnabled,
			&record.SampleID, &record.CapturedAt, &record.ReceivedAt,
			&record.Latitude, &record.Longitude, &record.AccuracyM,
			&record.ActivityType, &record.ActivityConfidence,
			&record.ActivitySource, &record.BatteryPercent, &record.IsCharging,
		); err != nil {
			return nil, fmt.Errorf("scan latest member: %w", err)
		}
		result = append(result, record)
	}
	if err := rows.Err(); err != nil {
		return nil, fmt.Errorf("iterate latest members: %w", err)
	}
	return result, nil
}
