package tracks

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"math"
	"time"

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
		return Access{}, fmt.Errorf("resolve track access: %w", err)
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

func (r *PostgresRepository) TrackOwner(ctx context.Context, trackID string) (string, error) {
	var ownerID string
	err := r.pool.QueryRow(ctx, `SELECT user_id FROM tracks WHERE id = $1`, trackID).Scan(&ownerID)
	if errors.Is(err, pgx.ErrNoRows) {
		return "", ErrNotFound
	}
	if err != nil {
		return "", fmt.Errorf("load track owner: %w", err)
	}
	return ownerID, nil
}

func (r *PostgresRepository) List(
	ctx context.Context,
	subjectID string,
	access Access,
	request PageRequest,
) ([]Summary, error) {
	var cursorTime *time.Time
	var cursorID *string
	if request.Cursor != nil {
		cursorTime, cursorID = &request.Cursor.StartedAt, &request.Cursor.ID
	}
	rows, err := r.pool.Query(ctx, `
		WITH visible AS (
			SELECT t.*,
			       CASE
			           WHEN $2::timestamptz IS NULL OR t.started_at >= $2 THEN t.path
			           ELSE ST_LineSubstring(
			               t.path,
			               LEAST(1, GREATEST(0,
			                   EXTRACT(EPOCH FROM ($2 - t.started_at)) /
			                   NULLIF(EXTRACT(EPOCH FROM (t.ended_at - t.started_at)), 0)
			               )),
			               1
			           )
			       END AS visible_path,
			       GREATEST(t.started_at, COALESCE($2, t.started_at)) AS visible_start
			FROM tracks t
			WHERE t.user_id = $1
			  AND t.started_at < $4
			  AND t.ended_at >= GREATEST($3, COALESCE($2, $3))
			  AND (
			      $8::uuid = $1::uuid
			      OR EXISTS (
			          SELECT 1
			          FROM circle_memberships viewer
			          JOIN circle_memberships subject
			            ON subject.circle_id = viewer.circle_id
			          WHERE viewer.user_id = $8
			            AND viewer.left_at IS NULL
			            AND subject.user_id = $1
			            AND subject.left_at IS NULL
			            AND subject.sharing_enabled
			            AND subject.sharing_started_at <= $2
			      )
			  )
		)
		SELECT id, user_id, visible_start, ended_at,
		       CASE
		           WHEN ended_at = started_at THEN 0
		           ELSE distance_m * (
		               EXTRACT(EPOCH FROM (ended_at - visible_start)) /
		               EXTRACT(EPOCH FROM (ended_at - started_at))
		           )
		       END,
		       EXTRACT(EPOCH FROM (ended_at - visible_start))::bigint,
		       dominant_activity, confidence, algorithm_version, updated_at,
		       ST_XMin(Box2D(visible_path)), ST_YMin(Box2D(visible_path)),
		       ST_XMax(Box2D(visible_path)), ST_YMax(Box2D(visible_path))
		FROM visible
		WHERE ($5::timestamptz IS NULL OR (visible_start, id) > ($5, $6::uuid))
		ORDER BY visible_start, id
		LIMIT $7
	`, subjectID, access.ShareStart, request.From, request.To, cursorTime, cursorID,
		request.Limit, access.ViewerID)
	if err != nil {
		return nil, fmt.Errorf("list tracks: %w", err)
	}
	defer rows.Close()
	var result []Summary
	for rows.Next() {
		var item Summary
		var west, south, east, north *float64
		if err := rows.Scan(
			&item.ID, &item.UserID, &item.StartedAt, &item.EndedAt,
			&item.DistanceM, &item.DurationS, &item.DominantActivity,
			&item.Confidence, &item.AlgorithmVersion, &item.UpdatedAt,
			&west, &south, &east, &north,
		); err != nil {
			return nil, fmt.Errorf("scan track: %w", err)
		}
		if west != nil && south != nil && east != nil && north != nil {
			item.Bounds = &Bounds{West: *west, South: *south, East: *east, North: *north}
		}
		result = append(result, item)
	}
	if err := rows.Err(); err != nil {
		return nil, fmt.Errorf("iterate tracks: %w", err)
	}
	return result, nil
}

func (r *PostgresRepository) Get(
	ctx context.Context,
	trackID string,
	ownerID string,
	access Access,
) (Detail, error) {
	var result Detail
	var west, south, east, north *float64
	err := r.pool.QueryRow(ctx, `
		WITH visible AS (
			SELECT t.*,
			       GREATEST(t.started_at, COALESCE($3, t.started_at)) AS visible_start,
			       CASE
			           WHEN $3::timestamptz IS NULL OR t.started_at >= $3 THEN t.path
			           ELSE ST_LineSubstring(
			               t.path,
			               LEAST(1, GREATEST(0,
			                   EXTRACT(EPOCH FROM ($3 - t.started_at)) /
			                   NULLIF(EXTRACT(EPOCH FROM (t.ended_at - t.started_at)), 0)
			               )), 1)
			       END AS visible_path
			FROM tracks t
			WHERE t.id = $1 AND t.user_id = $2
			  AND t.ended_at >= COALESCE($3, t.started_at)
			  AND (
			      $4::uuid = $2::uuid
			      OR EXISTS (
			          SELECT 1
			          FROM circle_memberships viewer
			          JOIN circle_memberships subject
			            ON subject.circle_id = viewer.circle_id
			          WHERE viewer.user_id = $4
			            AND viewer.left_at IS NULL
			            AND subject.user_id = $2
			            AND subject.left_at IS NULL
			            AND subject.sharing_enabled
			            AND subject.sharing_started_at <= $3
			      )
			  )
		)
		SELECT id, user_id, visible_start, ended_at,
		       CASE
		           WHEN ended_at = started_at THEN 0
		           ELSE distance_m * EXTRACT(EPOCH FROM (ended_at - visible_start)) /
		                EXTRACT(EPOCH FROM (ended_at - started_at))
		       END,
		       EXTRACT(EPOCH FROM (ended_at - visible_start))::bigint,
		       dominant_activity, confidence, algorithm_version, updated_at,
		       ST_XMin(Box2D(visible_path)), ST_YMin(Box2D(visible_path)),
		       ST_XMax(Box2D(visible_path)), ST_YMax(Box2D(visible_path))
		FROM visible
	`, trackID, ownerID, access.ShareStart, access.ViewerID).Scan(
		&result.ID, &result.UserID, &result.StartedAt, &result.EndedAt,
		&result.DistanceM, &result.DurationS, &result.DominantActivity,
		&result.Confidence, &result.AlgorithmVersion, &result.UpdatedAt,
		&west, &south, &east, &north,
	)
	if errors.Is(err, pgx.ErrNoRows) {
		return Detail{}, ErrNotFound
	}
	if err != nil {
		return Detail{}, fmt.Errorf("get track: %w", err)
	}
	if west != nil && south != nil && east != nil && north != nil {
		result.Bounds = &Bounds{West: *west, South: *south, East: *east, North: *north}
	}
	segments, err := r.listSegments(
		ctx, r.pool, trackID, access.ShareStart, access.ViewerID, ownerID,
	)
	if err != nil {
		return Detail{}, err
	}
	result.Segments = segments
	if result.Segments == nil {
		result.Segments = []Segment{}
	}
	return result, nil
}

type queryer interface {
	Query(context.Context, string, ...any) (pgx.Rows, error)
	QueryRow(context.Context, string, ...any) pgx.Row
}

func (r *PostgresRepository) listSegments(
	ctx context.Context,
	db queryer,
	trackID string,
	shareStart *time.Time,
	viewerID string,
	ownerID string,
) ([]Segment, error) {
	rows, err := db.Query(ctx, `
		SELECT s.id, s.track_id,
		       GREATEST(s.started_at, COALESCE($2, s.started_at)),
		       s.ended_at,
		       CASE
		           WHEN s.ended_at = s.started_at THEN 0
		           ELSE s.distance_m * EXTRACT(EPOCH FROM (
		               s.ended_at - GREATEST(s.started_at, COALESCE($2, s.started_at))
		           )) / EXTRACT(EPOCH FROM (s.ended_at - s.started_at))
		       END,
		       EXTRACT(EPOCH FROM (
		           s.ended_at - GREATEST(s.started_at, COALESCE($2, s.started_at))
		       ))::bigint,
		       COALESCE(c.corrected_activity, s.activity),
		       CASE WHEN c.id IS NULL THEN s.confidence ELSE 1 END,
		       CASE
		           WHEN c.id IS NOT NULL THEN 'manual'
		           WHEN s.source IN ('client_transition', 'client_activity', 'fused')
		               THEN 'client_activity_recognition'
		           WHEN s.source = 'provider_speed' THEN 'provider_speed'
		           ELSE 'server_inferred'
		       END,
		       c.id IS NOT NULL,
		       s.algorithm_version
		FROM track_segments s
		LEFT JOIN LATERAL (
			SELECT correction.id, correction.corrected_activity
			FROM activity_corrections correction
			WHERE correction.track_segment_id = s.id
			  AND correction.reverted_at IS NULL
			ORDER BY correction.created_at DESC
			LIMIT 1
		) c ON true
		WHERE s.track_id = $1
		  AND s.ended_at >= COALESCE($2, s.started_at)
		  AND (
		      $3::uuid = $4::uuid
		      OR EXISTS (
		          SELECT 1
		          FROM circle_memberships viewer
		          JOIN circle_memberships subject
		            ON subject.circle_id = viewer.circle_id
		          WHERE viewer.user_id = $3
		            AND viewer.left_at IS NULL
		            AND subject.user_id = $4
		            AND subject.left_at IS NULL
		            AND subject.sharing_enabled
		            AND subject.sharing_started_at <= $2
		      )
		)
		ORDER BY GREATEST(s.started_at, COALESCE($2, s.started_at)), s.id
		LIMIT 1000
	`, trackID, shareStart, viewerID, ownerID)
	if err != nil {
		return nil, fmt.Errorf("list track segments: %w", err)
	}
	defer rows.Close()
	var result []Segment
	for rows.Next() {
		var segment Segment
		if err := rows.Scan(
			&segment.ID, &segment.TrackID, &segment.StartedAt, &segment.EndedAt,
			&segment.DistanceM, &segment.DurationS, &segment.Activity.Type,
			&segment.Activity.Confidence, &segment.Activity.Source,
			&segment.Activity.Corrected, &segment.AlgorithmVersion,
		); err != nil {
			return nil, fmt.Errorf("scan track segment: %w", err)
		}
		result = append(result, segment)
	}
	return result, rows.Err()
}

func (r *PostgresRepository) GeoJSON(
	ctx context.Context,
	trackID string,
	ownerID string,
	access Access,
	maxPoints int,
) (FeatureCollection, error) {
	var segmentCount int
	err := r.pool.QueryRow(ctx, `
		SELECT count(*)
		FROM track_segments s
		JOIN tracks t ON t.id = s.track_id
		WHERE s.track_id = $1 AND t.user_id = $2
		  AND s.ended_at >= COALESCE($3, s.started_at)
		  AND (
		      $4::uuid = $2::uuid
		      OR EXISTS (
		          SELECT 1
		          FROM circle_memberships viewer
		          JOIN circle_memberships subject
		            ON subject.circle_id = viewer.circle_id
		          WHERE viewer.user_id = $4
		            AND viewer.left_at IS NULL
		            AND subject.user_id = $2
		            AND subject.left_at IS NULL
		            AND subject.sharing_enabled
		            AND subject.sharing_started_at <= $3
		      )
		  )
	`, trackID, ownerID, access.ShareStart, access.ViewerID).Scan(&segmentCount)
	if err != nil {
		return FeatureCollection{}, fmt.Errorf("count track segments: %w", err)
	}
	if segmentCount == 0 {
		return FeatureCollection{}, ErrNotFound
	}
	if segmentCount > 1000 {
		return FeatureCollection{}, ErrValidation
	}
	if segmentCount*2 > maxPoints {
		return FeatureCollection{}, ErrValidation
	}
	target := max(2, maxPoints/segmentCount)
	rows, err := r.pool.Query(ctx, `
		WITH clipped AS (
			SELECT s.*,
			       CASE
			           WHEN $3::timestamptz IS NULL OR s.started_at >= $3 THEN s.path
			           ELSE ST_LineSubstring(
			               s.path,
			               LEAST(1, GREATEST(0,
			                   EXTRACT(EPOCH FROM ($3 - s.started_at)) /
			                   NULLIF(EXTRACT(EPOCH FROM (s.ended_at - s.started_at)), 0)
			               )), 1)
			       END AS visible_path,
			       GREATEST(s.started_at, COALESCE($3, s.started_at)) AS visible_start
			FROM track_segments s
			JOIN tracks t ON t.id = s.track_id
			WHERE s.track_id = $1 AND t.user_id = $2
			  AND s.ended_at >= COALESCE($3, s.started_at)
			  AND (
			      $5::uuid = $2::uuid
			      OR EXISTS (
			          SELECT 1
			          FROM circle_memberships viewer
			          JOIN circle_memberships subject
			            ON subject.circle_id = viewer.circle_id
			          WHERE viewer.user_id = $5
			            AND viewer.left_at IS NULL
			            AND subject.user_id = $2
			            AND subject.left_at IS NULL
			            AND subject.sharing_enabled
			            AND subject.sharing_started_at <= $3
			      )
			  )
		),
		candidates AS (
			SELECT s.id, s.track_id, s.visible_start, s.ended_at,
			       s.activity, s.confidence, s.source, s.algorithm_version,
			       c.id AS correction_id, c.corrected_activity,
			       simplified.geom, simplified.tolerance
			FROM clipped s
			LEFT JOIN LATERAL (
				SELECT correction.id, correction.corrected_activity
				FROM activity_corrections correction
				WHERE correction.track_segment_id = s.id
				  AND correction.reverted_at IS NULL
				ORDER BY correction.created_at DESC
				LIMIT 1
			) c ON true
			CROSS JOIN LATERAL (
				SELECT option.geom, option.tolerance
				FROM (
					SELECT s.visible_path AS geom, 0::double precision AS tolerance
					UNION ALL
					SELECT ST_SimplifyPreserveTopology(
					           s.visible_path,
					           power(2::double precision, series.step) * 0.00000001
					       ) AS geom,
					       power(2::double precision, series.step) * 0.00000001
					FROM generate_series(0, 40) AS series(step)
				) option
				WHERE ST_NPoints(option.geom) <= $4
				ORDER BY option.tolerance
				LIMIT 1
			) simplified
		)
		SELECT id, track_id, visible_start, ended_at,
		       COALESCE(corrected_activity, activity),
		       CASE WHEN correction_id IS NULL THEN confidence ELSE 1 END,
		       CASE
		           WHEN correction_id IS NOT NULL THEN 'manual'
		           WHEN source IN ('client_transition', 'client_activity', 'fused')
		               THEN 'client_activity_recognition'
		           WHEN source = 'provider_speed' THEN 'provider_speed'
		           ELSE 'server_inferred'
		       END,
		       correction_id IS NOT NULL,
		       ST_AsGeoJSON(geom, 7)
		FROM candidates
		ORDER BY visible_start, id
	`, trackID, ownerID, access.ShareStart, target, access.ViewerID)
	if err != nil {
		return FeatureCollection{}, fmt.Errorf("get track geojson: %w", err)
	}
	defer rows.Close()
	result := FeatureCollection{Type: "FeatureCollection", Features: []Feature{}}
	for rows.Next() {
		var feature Feature
		var geometryJSON []byte
		feature.Type = "Feature"
		if err := rows.Scan(
			&feature.ID, &feature.Properties.TrackID,
			&feature.Properties.StartedAt, &feature.Properties.EndedAt,
			&feature.Properties.Activity, &feature.Properties.Confidence,
			&feature.Properties.Source, &feature.Properties.Corrected,
			&geometryJSON,
		); err != nil {
			return FeatureCollection{}, fmt.Errorf("scan track geojson: %w", err)
		}
		feature.Properties.SegmentID = feature.ID
		if err := json.Unmarshal(geometryJSON, &feature.Geometry); err != nil {
			return FeatureCollection{}, fmt.Errorf("decode track geometry: %w", err)
		}
		result.Features = append(result.Features, feature)
		includeBBox(&result, feature.Geometry.Coordinates)
	}
	if err := rows.Err(); err != nil {
		return FeatureCollection{}, fmt.Errorf("iterate track geojson: %w", err)
	}
	if len(result.Features) == 0 {
		return FeatureCollection{}, ErrNotFound
	}
	return result, nil
}

func includeBBox(collection *FeatureCollection, positions []Position) {
	for _, position := range positions {
		if len(position) < 2 || !finite(position[0]) || !finite(position[1]) {
			continue
		}
		if len(collection.BBox) == 0 {
			collection.BBox = []float64{position[0], position[1], position[0], position[1]}
			continue
		}
		collection.BBox[0] = math.Min(collection.BBox[0], position[0])
		collection.BBox[1] = math.Min(collection.BBox[1], position[1])
		collection.BBox[2] = math.Max(collection.BBox[2], position[0])
		collection.BBox[3] = math.Max(collection.BBox[3], position[1])
	}
}

func (r *PostgresRepository) CorrectActivity(
	ctx context.Context,
	principal auth.Principal,
	segmentID string,
	activity string,
) (Segment, error) {
	tx, err := r.pool.BeginTx(ctx, pgx.TxOptions{IsoLevel: pgx.Serializable})
	if err != nil {
		return Segment{}, err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	var trackID, ownerID string
	err = tx.QueryRow(ctx, `
		SELECT s.track_id, t.user_id
		FROM track_segments s
		JOIN tracks t ON t.id = s.track_id
		WHERE s.id = $1
		FOR UPDATE OF s
	`, segmentID).Scan(&trackID, &ownerID)
	if errors.Is(err, pgx.ErrNoRows) {
		return Segment{}, ErrNotFound
	}
	if err != nil {
		return Segment{}, fmt.Errorf("lock track segment: %w", err)
	}
	if ownerID != principal.UserID {
		return Segment{}, ErrNotFound
	}
	var correctionID string
	err = tx.QueryRow(ctx, `
		SELECT id
		FROM activity_corrections
		WHERE track_segment_id = $1 AND reverted_at IS NULL
		FOR UPDATE
	`, segmentID).Scan(&correctionID)
	switch {
	case err == nil:
		_, err = tx.Exec(ctx, `
			UPDATE activity_corrections SET corrected_activity = $2 WHERE id = $1
		`, correctionID, activity)
	case errors.Is(err, pgx.ErrNoRows):
		err = tx.QueryRow(ctx, `
			INSERT INTO activity_corrections (
				track_segment_id, corrected_activity, user_id,
				segment_started_at, segment_ended_at
			)
			SELECT s.id, $2, t.user_id, s.started_at, s.ended_at
			FROM track_segments s
			JOIN tracks t ON t.id = s.track_id
			WHERE s.id = $1
			RETURNING id
		`, segmentID, activity).Scan(&correctionID)
	}
	if err != nil {
		return Segment{}, fmt.Errorf("store activity correction: %w", err)
	}
	if _, err := tx.Exec(ctx, `
		INSERT INTO audit_events (
			actor_user_id, actor_device_id, action, subject_type, subject_id, metadata
		)
		VALUES ($1, $2, 'track_segment.activity_corrected', 'track_segment', $3,
		        jsonb_build_object('activity', $4::text))
	`, principal.UserID, principal.DeviceID, segmentID, activity); err != nil {
		return Segment{}, fmt.Errorf("audit activity correction: %w", err)
	}
	segment, err := r.getSegment(ctx, tx, segmentID)
	if err != nil {
		return Segment{}, err
	}
	if err := tx.Commit(ctx); err != nil {
		return Segment{}, err
	}
	_ = trackID
	return segment, nil
}

func (r *PostgresRepository) RevertActivity(
	ctx context.Context,
	principal auth.Principal,
	segmentID string,
) (Segment, error) {
	tx, err := r.pool.BeginTx(ctx, pgx.TxOptions{IsoLevel: pgx.Serializable})
	if err != nil {
		return Segment{}, err
	}
	defer func() { _ = tx.Rollback(ctx) }()
	var ownerID string
	err = tx.QueryRow(ctx, `
		SELECT t.user_id
		FROM track_segments s
		JOIN tracks t ON t.id = s.track_id
		WHERE s.id = $1
		FOR UPDATE OF s
	`, segmentID).Scan(&ownerID)
	if errors.Is(err, pgx.ErrNoRows) {
		return Segment{}, ErrNotFound
	}
	if err != nil {
		return Segment{}, err
	}
	if ownerID != principal.UserID {
		return Segment{}, ErrNotFound
	}
	command, err := tx.Exec(ctx, `
		UPDATE activity_corrections
		SET reverted_at = clock_timestamp()
		WHERE track_segment_id = $1 AND user_id = $2 AND reverted_at IS NULL
	`, segmentID, principal.UserID)
	if err != nil {
		return Segment{}, fmt.Errorf("revert activity correction: %w", err)
	}
	if command.RowsAffected() > 0 {
		if _, err := tx.Exec(ctx, `
			INSERT INTO audit_events (
				actor_user_id, actor_device_id, action, subject_type, subject_id, metadata
			)
			VALUES ($1, $2, 'track_segment.activity_correction_reverted',
			        'track_segment', $3, '{}'::jsonb)
		`, principal.UserID, principal.DeviceID, segmentID); err != nil {
			return Segment{}, fmt.Errorf("audit activity reversion: %w", err)
		}
	}
	segment, err := r.getSegment(ctx, tx, segmentID)
	if err != nil {
		return Segment{}, err
	}
	if err := tx.Commit(ctx); err != nil {
		return Segment{}, err
	}
	return segment, nil
}

func (r *PostgresRepository) getSegment(
	ctx context.Context,
	db queryer,
	segmentID string,
) (Segment, error) {
	var segment Segment
	err := db.QueryRow(ctx, `
		SELECT s.id, s.track_id, s.started_at, s.ended_at, s.distance_m, s.duration_s,
		       COALESCE(c.corrected_activity, s.activity),
		       CASE WHEN c.id IS NULL THEN s.confidence ELSE 1 END,
		       CASE
		           WHEN c.id IS NOT NULL THEN 'manual'
		           WHEN s.source IN ('client_transition', 'client_activity', 'fused')
		               THEN 'client_activity_recognition'
		           WHEN s.source = 'provider_speed' THEN 'provider_speed'
		           ELSE 'server_inferred'
		       END,
		       c.id IS NOT NULL,
		       s.algorithm_version
		FROM track_segments s
		LEFT JOIN LATERAL (
			SELECT correction.id, correction.corrected_activity
			FROM activity_corrections correction
			WHERE correction.track_segment_id = s.id AND correction.reverted_at IS NULL
			ORDER BY correction.created_at DESC
			LIMIT 1
		) c ON true
		WHERE s.id = $1
	`, segmentID).Scan(
		&segment.ID, &segment.TrackID, &segment.StartedAt, &segment.EndedAt,
		&segment.DistanceM, &segment.DurationS, &segment.Activity.Type,
		&segment.Activity.Confidence, &segment.Activity.Source,
		&segment.Activity.Corrected, &segment.AlgorithmVersion,
	)
	if errors.Is(err, pgx.ErrNoRows) {
		return Segment{}, ErrNotFound
	}
	if err != nil {
		return Segment{}, fmt.Errorf("get track segment: %w", err)
	}
	return segment, nil
}
