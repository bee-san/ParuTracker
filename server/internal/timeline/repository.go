package timeline

import (
	"context"
	"fmt"
	"time"

	"github.com/jackc/pgx/v5/pgxpool"

	"github.com/bee-san/ParuTracker/server/internal/tracks"
	"github.com/bee-san/ParuTracker/server/internal/visits"
)

type PostgresRepository struct {
	pool *pgxpool.Pool
}

func NewPostgresRepository(pool *pgxpool.Pool) *PostgresRepository {
	return &PostgresRepository{pool: pool}
}

func (r *PostgresRepository) Access(
	ctx context.Context,
	viewerID string,
	subjectID string,
) (Access, error) {
	var viewerExists, subjectExists, owner, commonCircle bool
	var shareStart *time.Time
	err := r.pool.QueryRow(ctx, `
		SELECT
			EXISTS (SELECT 1 FROM users WHERE id = $1 AND disabled_at IS NULL),
			EXISTS (SELECT 1 FROM users WHERE id = $2 AND disabled_at IS NULL),
			$1::uuid = $2::uuid,
			EXISTS (
				SELECT 1
				FROM circle_memberships viewer
				JOIN circle_memberships subject ON subject.circle_id = viewer.circle_id
				WHERE viewer.user_id = $1
				  AND viewer.left_at IS NULL
				  AND subject.user_id = $2
				  AND subject.left_at IS NULL
			),
			(
				SELECT min(subject.sharing_started_at)
				FROM circle_memberships viewer
				JOIN circle_memberships subject ON subject.circle_id = viewer.circle_id
				WHERE viewer.user_id = $1
				  AND viewer.left_at IS NULL
				  AND subject.user_id = $2
				  AND subject.left_at IS NULL
				  AND subject.sharing_enabled
			)
	`, viewerID, subjectID).Scan(
		&viewerExists,
		&subjectExists,
		&owner,
		&commonCircle,
		&shareStart,
	)
	if err != nil {
		return Access{}, fmt.Errorf("resolve timeline access: %w", err)
	}
	if !viewerExists || !subjectExists {
		return Access{}, ErrNotFound
	}
	if !owner && !commonCircle {
		return Access{}, ErrNotFound
	}
	if !owner && shareStart == nil {
		return Access{}, ErrForbidden
	}
	if owner {
		shareStart = nil
	}
	return Access{
		Owner: owner, ShareStart: shareStart,
		ViewerID: viewerID, SubjectID: subjectID,
	}, nil
}

func (r *PostgresRepository) LoadDay(
	ctx context.Context,
	subjectID string,
	access Access,
	dayStart time.Time,
	dayEnd time.Time,
) ([]TrackRecord, []VisitRecord, error) {
	tracksResult, err := r.loadTracks(
		ctx, subjectID, access.ViewerID, access.ShareStart, dayStart, dayEnd,
	)
	if err != nil {
		return nil, nil, err
	}
	visitsResult, err := r.loadVisits(
		ctx, subjectID, access.ViewerID, access.ShareStart, dayStart, dayEnd,
	)
	if err != nil {
		return nil, nil, err
	}
	return tracksResult, visitsResult, nil
}

func (r *PostgresRepository) loadTracks(
	ctx context.Context,
	subjectID string,
	viewerID string,
	shareStart *time.Time,
	dayStart time.Time,
	dayEnd time.Time,
) ([]TrackRecord, error) {
	rows, err := r.pool.Query(ctx, `
		WITH visible AS (
			SELECT t.*,
			       GREATEST(t.started_at, COALESCE($2, t.started_at)) AS visible_start,
			       GREATEST(t.started_at, COALESCE($2, t.started_at), $3) AS slice_start,
			       LEAST(t.ended_at, $4) AS slice_end
			FROM tracks t
			WHERE t.user_id = $1
			  AND t.started_at < $4
			  AND t.ended_at >= GREATEST($3, COALESCE($2, $3))
			  AND (
			      $5::uuid = $1::uuid
			      OR EXISTS (
			          SELECT 1
			          FROM circle_memberships viewer
			          JOIN circle_memberships subject
			            ON subject.circle_id = viewer.circle_id
			          WHERE viewer.user_id = $5
			            AND viewer.left_at IS NULL
			            AND subject.user_id = $1
			            AND subject.left_at IS NULL
			            AND subject.sharing_enabled
			            AND subject.sharing_started_at <= $2
			      )
			  )
		),
		sliced AS (
			SELECT visible.*,
			       ST_LineSubstring(
			           visible.path,
			           LEAST(1, GREATEST(0,
			               EXTRACT(EPOCH FROM (slice_start - started_at)) /
			               NULLIF(EXTRACT(EPOCH FROM (ended_at - started_at)), 0)
			           )),
			           LEAST(1, GREATEST(0,
			               EXTRACT(EPOCH FROM (slice_end - started_at)) /
			               NULLIF(EXTRACT(EPOCH FROM (ended_at - started_at)), 0)
			           ))
			       ) AS slice_path
			FROM visible
			WHERE slice_end > slice_start
		)
		SELECT id, user_id, visible_start, ended_at,
		       CASE
		           WHEN ended_at = started_at THEN 0
		           ELSE distance_m * EXTRACT(EPOCH FROM (ended_at - visible_start)) /
		                EXTRACT(EPOCH FROM (ended_at - started_at))
		       END,
		       EXTRACT(EPOCH FROM (ended_at - visible_start))::bigint,
		       dominant_activity, confidence, algorithm_version, updated_at,
		       slice_start, slice_end,
		       ST_XMin(Box2D(slice_path)), ST_YMin(Box2D(slice_path)),
		       ST_XMax(Box2D(slice_path)), ST_YMax(Box2D(slice_path))
		FROM sliced
		ORDER BY slice_start, id
		LIMIT 501
	`, subjectID, shareStart, dayStart, dayEnd, viewerID)
	if err != nil {
		return nil, fmt.Errorf("load timeline tracks: %w", err)
	}
	defer rows.Close()
	var result []TrackRecord
	for rows.Next() {
		var record TrackRecord
		var west, south, east, north *float64
		if err := rows.Scan(
			&record.Track.ID, &record.Track.UserID,
			&record.Track.StartedAt, &record.Track.EndedAt,
			&record.Track.DistanceM, &record.Track.DurationS,
			&record.Track.DominantActivity, &record.Track.Confidence,
			&record.Track.AlgorithmVersion, &record.Track.UpdatedAt,
			&record.PresentationStarted, &record.PresentationEnded,
			&west, &south, &east, &north,
		); err != nil {
			return nil, fmt.Errorf("scan timeline track: %w", err)
		}
		if west != nil && south != nil && east != nil && north != nil {
			record.PresentationBounds = &tracks.Bounds{
				West: *west, South: *south, East: *east, North: *north,
			}
			record.Track.Bounds = record.PresentationBounds
		}
		result = append(result, record)
	}
	return result, rows.Err()
}

func (r *PostgresRepository) loadVisits(
	ctx context.Context,
	subjectID string,
	viewerID string,
	shareStart *time.Time,
	dayStart time.Time,
	dayEnd time.Time,
) ([]VisitRecord, error) {
	rows, err := r.pool.Query(ctx, `
		SELECT v.id, v.user_id, v.place_id,
		       GREATEST(v.started_at, COALESCE($2, v.started_at)),
		       v.ended_at,
		       EXTRACT(EPOCH FROM (
		           v.ended_at - GREATEST(v.started_at, COALESCE($2, v.started_at))
		       ))::bigint,
		       ST_Y(v.center::geometry), ST_X(v.center::geometry), v.radius_m,
		       v.status, v.confidence, COALESCE(v.name_snapshot, p.name),
		       v.manual_override, v.algorithm_version, v.updated_at,
		       GREATEST(v.started_at, COALESCE($2, v.started_at), $3),
		       LEAST(v.ended_at, $4)
		FROM visits v
		LEFT JOIN places p ON p.id = v.place_id
		WHERE v.user_id = $1
		  AND v.status <> 'declined'
		  AND v.started_at >= COALESCE($2, v.started_at)
		  AND v.started_at < $4
		  AND v.ended_at >= GREATEST($3, COALESCE($2, $3))
		  AND (
		      $5::uuid = $1::uuid
		      OR EXISTS (
		          SELECT 1
		          FROM circle_memberships viewer
		          JOIN circle_memberships subject
		            ON subject.circle_id = viewer.circle_id
		          WHERE viewer.user_id = $5
		            AND viewer.left_at IS NULL
		            AND subject.user_id = $1
		            AND subject.left_at IS NULL
		            AND subject.sharing_enabled
		            AND subject.sharing_started_at <= $2
		      )
		  )
		ORDER BY GREATEST(v.started_at, COALESCE($2, v.started_at), $3), v.id
		LIMIT 501
	`, subjectID, shareStart, dayStart, dayEnd, viewerID)
	if err != nil {
		return nil, fmt.Errorf("load timeline visits: %w", err)
	}
	defer rows.Close()
	var result []VisitRecord
	for rows.Next() {
		var record VisitRecord
		if err := rows.Scan(
			&record.Visit.ID, &record.Visit.UserID, &record.Visit.PlaceID,
			&record.Visit.StartedAt, &record.Visit.EndedAt, &record.Visit.DurationS,
			&record.Visit.Center.Latitude, &record.Visit.Center.Longitude,
			&record.Visit.RadiusM, &record.Visit.Status, &record.Visit.Confidence,
			&record.Visit.Name, &record.Visit.ManualOverride,
			&record.Visit.AlgorithmVersion, &record.Visit.UpdatedAt,
			&record.PresentationStarted, &record.PresentationEnded,
		); err != nil {
			return nil, fmt.Errorf("scan timeline visit: %w", err)
		}
		record.Visit.ConfidenceFactors = []visits.ConfidenceFactor{
			{Name: "dwell", Score: record.Visit.Confidence},
		}
		result = append(result, record)
	}
	if err := rows.Err(); err != nil {
		return nil, fmt.Errorf("iterate timeline visits: %w", err)
	}
	return result, nil
}
