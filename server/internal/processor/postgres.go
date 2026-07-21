package processor

import (
	"context"
	"database/sql"
	"errors"
	"fmt"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgtype"
	"github.com/jackc/pgx/v5/pgxpool"

	"github.com/bee-san/ParuTracker/server/internal/derive/model"
	"github.com/bee-san/ParuTracker/server/internal/geo"
	"github.com/bee-san/ParuTracker/server/internal/geocode"
)

type PostgresStore struct {
	pool *pgxpool.Pool
}

func NewPostgresStore(pool *pgxpool.Pool) *PostgresStore {
	return &PostgresStore{pool: pool}
}

func (s *PostgresStore) Claim(ctx context.Context) (Job, error) {
	if s == nil || s.pool == nil {
		return Job{}, ErrNilStore
	}
	tx, err := s.pool.BeginTx(ctx, pgx.TxOptions{})
	if err != nil {
		return Job{}, fmt.Errorf("begin claim: %w", err)
	}
	defer func() { _ = tx.Rollback(ctx) }()

	var job Job
	var pipelines []string
	err = tx.QueryRow(ctx, `
		WITH candidate AS (
			SELECT id
			FROM derivation_rebuilds
			WHERE status = 'queued'
			  AND available_at <= clock_timestamp()
			ORDER BY available_at, created_at, id
			FOR UPDATE SKIP LOCKED
			LIMIT 1
		)
		UPDATE derivation_rebuilds rebuild
		SET status = 'running',
		    attempts = rebuild.attempts + 1,
		    started_at = clock_timestamp(),
		    completed_at = NULL,
		    error_code = NULL
		FROM candidate
		WHERE rebuild.id = candidate.id
		RETURNING rebuild.id, rebuild.user_id, rebuild.from_at, rebuild.to_at,
		          rebuild.pipelines, rebuild.attempts
	`).Scan(&job.ID, &job.UserID, &job.From, &job.To, &pipelines, &job.Attempts)
	if errors.Is(err, pgx.ErrNoRows) {
		return Job{}, pgx.ErrNoRows
	}
	if err != nil {
		return Job{}, fmt.Errorf("claim row: %w", err)
	}
	job.Pipelines = make([]Pipeline, len(pipelines))
	for i, pipeline := range pipelines {
		job.Pipelines[i] = Pipeline(pipeline)
	}
	if err := tx.Commit(ctx); err != nil {
		return Job{}, fmt.Errorf("commit claim: %w", err)
	}
	return job, nil
}

func (s *PostgresStore) Transact(
	ctx context.Context,
	job Job,
	fn func(context.Context, Transaction) (Result, error),
) (Result, error) {
	if s == nil || s.pool == nil {
		return Result{}, ErrNilStore
	}
	tx, err := s.pool.BeginTx(ctx, pgx.TxOptions{IsoLevel: pgx.Serializable})
	if err != nil {
		return Result{}, fmt.Errorf("begin rebuild: %w", err)
	}
	defer func() { _ = tx.Rollback(ctx) }()
	if _, err := tx.Exec(ctx,
		`SELECT pg_advisory_xact_lock(hashtextextended($1, 8082701))`,
		job.UserID,
	); err != nil {
		return Result{}, fmt.Errorf("lock rebuild user: %w", err)
	}
	var active bool
	if err := tx.QueryRow(ctx, `
		SELECT EXISTS (
			SELECT 1
			FROM derivation_rebuilds
			WHERE id = $1
			  AND user_id = $2
			  AND status = 'running'
			  AND attempts = $3
		)
	`, job.ID, job.UserID, job.Attempts).Scan(&active); err != nil {
		return Result{}, fmt.Errorf("verify rebuild claim: %w", err)
	}
	if !active {
		return Result{}, fmt.Errorf("%w: claim is no longer active", ErrInvalidJob)
	}
	result, err := fn(ctx, &postgresTransaction{tx: tx})
	if err != nil {
		return Result{}, err
	}
	tag, err := tx.Exec(ctx, `
		UPDATE derivation_rebuilds
		SET status = 'succeeded',
		    completed_at = clock_timestamp(),
		    error_code = NULL
		WHERE id = $1
		  AND status = 'running'
		  AND attempts = $2
	`, job.ID, job.Attempts)
	if err != nil {
		return Result{}, fmt.Errorf("complete rebuild: %w", err)
	}
	if tag.RowsAffected() != 1 {
		return Result{}, fmt.Errorf("%w: rebuild completion lost claim", ErrInvalidJob)
	}
	if err := tx.Commit(ctx); err != nil {
		return Result{}, fmt.Errorf("commit rebuild: %w", err)
	}
	return result, nil
}

func (s *PostgresStore) Retry(ctx context.Context, job Job, availableAt time.Time, code string) error {
	tag, err := s.pool.Exec(ctx, `
		UPDATE derivation_rebuilds
		SET status = 'queued',
		    available_at = $3,
		    started_at = NULL,
		    completed_at = NULL,
		    error_code = $4
		WHERE id = $1
		  AND status = 'running'
		  AND attempts = $2
	`, job.ID, job.Attempts, availableAt, code)
	if err != nil {
		return fmt.Errorf("requeue rebuild: %w", err)
	}
	if tag.RowsAffected() != 1 {
		return fmt.Errorf("%w: retry lost claim", ErrInvalidJob)
	}
	return nil
}

func (s *PostgresStore) Fail(ctx context.Context, job Job, code string) error {
	tag, err := s.pool.Exec(ctx, `
		UPDATE derivation_rebuilds
		SET status = 'failed',
		    completed_at = clock_timestamp(),
		    error_code = $3
		WHERE id = $1
		  AND status = 'running'
		  AND attempts = $2
	`, job.ID, job.Attempts, code)
	if err != nil {
		return fmt.Errorf("fail rebuild: %w", err)
	}
	if tag.RowsAffected() != 1 {
		return fmt.Errorf("%w: failure lost claim", ErrInvalidJob)
	}
	return nil
}

type postgresTransaction struct {
	tx pgx.Tx
}

func (p *postgresTransaction) ExpandWindow(
	ctx context.Context,
	userID string,
	window Window,
	overlap time.Duration,
) (Window, error) {
	var replaceStart, replaceEnd time.Time
	err := p.tx.QueryRow(ctx, `
		WITH affected AS (
			SELECT started_at, ended_at
			FROM tracks
			WHERE user_id = $1
			  AND started_at <= $3
			  AND ended_at >= $2
			UNION ALL
			SELECT started_at, ended_at
			FROM visits
			WHERE user_id = $1
			  AND status = 'suggested'
			  AND NOT manual_override
			  AND started_at <= $3
			  AND ended_at >= $2
		)
		SELECT LEAST($2::timestamptz, COALESCE(min(started_at), $2::timestamptz)),
		       GREATEST($3::timestamptz, COALESCE(max(ended_at), $3::timestamptz))
		FROM affected
	`, userID, window.ReplaceStart, window.ReplaceEnd).Scan(&replaceStart, &replaceEnd)
	if err != nil {
		return Window{}, fmt.Errorf("expand replacement window: %w", err)
	}
	return Window{
		ReplaceStart: replaceStart,
		ReplaceEnd:   replaceEnd,
		ReadStart:    replaceStart.Add(-overlap),
		ReadEnd:      replaceEnd.Add(overlap),
	}, nil
}

func (p *postgresTransaction) LoadSamples(
	ctx context.Context,
	userID string,
	window Window,
) ([]Sample, error) {
	rows, err := p.tx.Query(ctx, `
		SELECT id, device_id, captured_at, received_at,
		       ST_X(position::geometry), ST_Y(position::geometry),
		       accuracy_m, speed_mps, activity_type,
		       activity_confidence::float8, activity_source,
		       excluded_from_derivation
		FROM location_samples
		WHERE user_id = $1
		  AND captured_at >= $2
		  AND captured_at <= $3
		ORDER BY captured_at, device_id, id
	`, userID, window.ReadStart, window.ReadEnd)
	if err != nil {
		return nil, fmt.Errorf("load samples: %w", err)
	}
	defer rows.Close()
	var result []Sample
	for rows.Next() {
		var sample Sample
		var longitude, latitude, accuracy float64
		var speed, confidence sql.NullFloat64
		var activityType, activitySource sql.NullString
		if err := rows.Scan(
			&sample.ID, &sample.DeviceID, &sample.CapturedAt, &sample.ReceivedAt,
			&longitude, &latitude, &accuracy, &speed, &activityType,
			&confidence, &activitySource, &sample.Excluded,
		); err != nil {
			return nil, fmt.Errorf("scan sample: %w", err)
		}
		sample.Position = geo.Point{
			Latitude: geo.Degrees(latitude), Longitude: geo.Degrees(longitude),
		}
		sample.Accuracy = geo.Meters(accuracy)
		if speed.Valid {
			value := geo.MetersPerSecond(speed.Float64)
			sample.ReportedSpeed = &value
		}
		if activityType.Valid {
			sample.ClientActivity = model.Activity(activityType.String)
		}
		if confidence.Valid {
			sample.ActivityConfidence = confidence.Float64
		}
		if activitySource.Valid {
			sample.ActivitySource = model.SourceClient
		}
		result = append(result, sample)
	}
	if err := rows.Err(); err != nil {
		return nil, fmt.Errorf("iterate samples: %w", err)
	}
	return result, nil
}

func (p *postgresTransaction) SaveAnomalies(
	ctx context.Context,
	userID string,
	marks []AnomalyMark,
) error {
	for _, mark := range marks {
		var reason any
		if mark.Reason != "" {
			reason = mark.Reason
		}
		tag, err := p.tx.Exec(ctx, `
			UPDATE location_samples
			SET anomaly_reason = $3,
			    excluded_from_derivation = $4,
			    anomaly_checked_at = clock_timestamp()
			WHERE id = $1
			  AND user_id = $2
		`, mark.SampleID, userID, reason, mark.Excluded)
		if err != nil {
			return fmt.Errorf("save anomaly mark: %w", err)
		}
		if tag.RowsAffected() != 1 {
			return fmt.Errorf("save anomaly mark %s: sample not found", mark.SampleID)
		}
	}
	return nil
}

func (p *postgresTransaction) LoadCorrections(
	ctx context.Context,
	userID string,
	window Window,
) ([]Correction, error) {
	rows, err := p.tx.Query(ctx, `
		SELECT id, segment_started_at, segment_ended_at, corrected_activity
		FROM activity_corrections
		WHERE user_id = $1
		  AND reverted_at IS NULL
		  AND segment_started_at <= $3
		  AND segment_ended_at >= $2
		ORDER BY segment_started_at, id
	`, userID, window.ReadStart, window.ReadEnd)
	if err != nil {
		return nil, fmt.Errorf("load activity corrections: %w", err)
	}
	defer rows.Close()
	var result []Correction
	for rows.Next() {
		var correction Correction
		if err := rows.Scan(
			&correction.ID, &correction.StartedAt, &correction.EndedAt,
			&correction.CorrectedActivity,
		); err != nil {
			return nil, fmt.Errorf("scan activity correction: %w", err)
		}
		result = append(result, correction)
	}
	if err := rows.Err(); err != nil {
		return nil, fmt.Errorf("iterate activity corrections: %w", err)
	}
	return result, nil
}

func (p *postgresTransaction) ReplaceTracks(
	ctx context.Context,
	userID string,
	window Window,
	tracks []DerivedTrack,
) (int64, int64, error) {
	if _, err := p.tx.Exec(ctx, `
		DELETE FROM tracks
		WHERE user_id = $1
		  AND started_at <= $3
		  AND ended_at >= $2
	`, userID, window.ReplaceStart, window.ReplaceEnd); err != nil {
		return 0, 0, fmt.Errorf("delete rebuilt tracks: %w", err)
	}
	var trackCount, segmentCount int64
	for _, current := range tracks {
		trackSampleIDs, err := postgresUUIDs(current.SampleIDs)
		if err != nil {
			return 0, 0, fmt.Errorf("encode track sample IDs: %w", err)
		}
		tag, err := p.tx.Exec(ctx, `
			WITH ordered AS (
				SELECT id, captured_at, position::geometry AS point
				FROM location_samples
				WHERE user_id = $2
				  AND id = ANY($3::uuid[])
				  AND NOT excluded_from_derivation
				ORDER BY captured_at, id
			), built AS (
				SELECT min(captured_at) AS started_at,
				       max(captured_at) AS ended_at,
				       ST_MakeLine(point ORDER BY captured_at, id) AS path,
				       count(*) AS point_count
				FROM ordered
			)
			INSERT INTO tracks (
				id, user_id, started_at, ended_at, path, distance_m, duration_s,
				dominant_activity, confidence, algorithm_version
			)
			SELECT $1, $2, started_at, ended_at, path,
			       ST_Length(path::geography),
			       EXTRACT(EPOCH FROM (ended_at - started_at))::bigint,
			       $4, $5, $6
			FROM built
			WHERE point_count >= 2
		`, current.ID, userID, trackSampleIDs, current.DominantActivity,
			current.Confidence, current.AlgorithmVersion)
		if err != nil {
			return 0, 0, fmt.Errorf("insert track: %w", err)
		}
		if tag.RowsAffected() != 1 {
			continue
		}
		trackCount++
		if _, err := p.tx.Exec(ctx, `
			INSERT INTO track_samples (track_id, sample_id, ordinal)
			SELECT $1, input.sample_id, (input.ordinal - 1)::integer
			FROM unnest($2::uuid[]) WITH ORDINALITY AS input(sample_id, ordinal)
			ORDER BY input.ordinal
		`, current.ID, trackSampleIDs); err != nil {
			return 0, 0, fmt.Errorf("attach track samples: %w", err)
		}
		for _, segment := range current.Segments {
			segmentSampleIDs, err := postgresUUIDs(segment.SampleIDs)
			if err != nil {
				return 0, 0, fmt.Errorf("encode segment sample IDs: %w", err)
			}
			tag, err := p.tx.Exec(ctx, `
				WITH ordered AS (
					SELECT sample.id, sample.captured_at, sample.position::geometry AS point
					FROM location_samples sample
					WHERE sample.id = ANY($4::uuid[])
					  AND sample.user_id = $3
					ORDER BY sample.captured_at, sample.id
				), built AS (
					SELECT min(captured_at) AS started_at,
					       max(captured_at) AS ended_at,
					       ST_MakeLine(point ORDER BY captured_at, id) AS path,
					       count(*) AS point_count
					FROM ordered
				)
				INSERT INTO track_segments (
					id, track_id, started_at, ended_at, path, distance_m, duration_s,
					activity, confidence, source, algorithm_version
				)
				SELECT $1, $2, started_at, ended_at, path,
				       ST_Length(path::geography),
				       EXTRACT(EPOCH FROM (ended_at - started_at))::bigint,
				       $5, $6, $7, $8
				FROM built
				WHERE point_count >= 2
			`, segment.ID, current.ID, userID, segmentSampleIDs, segment.Activity,
				segment.Confidence, segment.Source, segment.AlgorithmVersion)
			if err != nil {
				return 0, 0, fmt.Errorf("insert track segment: %w", err)
			}
			segmentCount += tag.RowsAffected()
		}
	}
	if err := p.reattachCorrections(ctx, userID, window); err != nil {
		return 0, 0, err
	}
	return trackCount, segmentCount, nil
}

func (p *postgresTransaction) reattachCorrections(
	ctx context.Context,
	userID string,
	window Window,
) error {
	rows, err := p.tx.Query(ctx, `
		SELECT id, segment_started_at, segment_ended_at
		FROM activity_corrections
		WHERE user_id = $1
		  AND track_segment_id IS NULL
		  AND reverted_at IS NULL
		  AND segment_started_at <= $3
		  AND segment_ended_at >= $2
		ORDER BY segment_started_at, id
	`, userID, window.ReadStart, window.ReadEnd)
	if err != nil {
		return fmt.Errorf("load detached corrections: %w", err)
	}
	type detached struct {
		id         string
		start, end time.Time
	}
	var corrections []detached
	for rows.Next() {
		var correction detached
		if err := rows.Scan(&correction.id, &correction.start, &correction.end); err != nil {
			rows.Close()
			return fmt.Errorf("scan detached correction: %w", err)
		}
		corrections = append(corrections, correction)
	}
	if err := rows.Err(); err != nil {
		rows.Close()
		return fmt.Errorf("iterate detached corrections: %w", err)
	}
	rows.Close()

	for _, correction := range corrections {
		var segmentID string
		err := p.tx.QueryRow(ctx, `
			SELECT segment.id
			FROM track_segments segment
			JOIN tracks track ON track.id = segment.track_id
			LEFT JOIN activity_corrections attached
			  ON attached.track_segment_id = segment.id
			 AND attached.reverted_at IS NULL
			WHERE track.user_id = $1
			  AND attached.id IS NULL
			  AND segment.started_at <= $3
			  AND segment.ended_at >= $2
			ORDER BY EXTRACT(EPOCH FROM (
				LEAST(segment.ended_at, $3::timestamptz) -
				GREATEST(segment.started_at, $2::timestamptz)
			)) DESC,
			segment.started_at, segment.id
			LIMIT 1
		`, userID, correction.start, correction.end).Scan(&segmentID)
		if errors.Is(err, pgx.ErrNoRows) {
			continue
		}
		if err != nil {
			return fmt.Errorf("match detached correction: %w", err)
		}
		if _, err := p.tx.Exec(ctx, `
			UPDATE activity_corrections
			SET track_segment_id = $2
			WHERE id = $1
			  AND track_segment_id IS NULL
			  AND reverted_at IS NULL
		`, correction.id, segmentID); err != nil {
			return fmt.Errorf("reattach activity correction: %w", err)
		}
	}
	return nil
}

func (p *postgresTransaction) ReplaceVisits(
	ctx context.Context,
	userID string,
	window Window,
	visits []DerivedVisit,
) (int64, error) {
	if _, err := p.tx.Exec(ctx, `
		DELETE FROM visits
		WHERE user_id = $1
		  AND status = 'suggested'
		  AND NOT manual_override
		  AND started_at <= $3
		  AND ended_at >= $2
	`, userID, window.ReplaceStart, window.ReplaceEnd); err != nil {
		return 0, fmt.Errorf("delete rebuilt visits: %w", err)
	}
	var count int64
	for _, visit := range visits {
		var placeID any
		if visit.PlaceID != "" {
			placeID = visit.PlaceID
		}
		var actualID string
		var writable bool
		err := p.tx.QueryRow(ctx, `
			WITH upserted AS (
				INSERT INTO visits (
					id, user_id, place_id, derivation_key, started_at, ended_at,
					duration_s, center, radius_m, status, confidence, algorithm_version
				)
				VALUES (
					$1, $2, $3, $4, $5, $6,
					EXTRACT(EPOCH FROM ($6::timestamptz - $5::timestamptz))::bigint,
					ST_SetSRID(ST_MakePoint($7, $8), 4326)::geography,
					$9, 'suggested', $10, $11
				)
				ON CONFLICT (user_id, derivation_key) WHERE derivation_key IS NOT NULL
				DO UPDATE SET
					place_id = EXCLUDED.place_id,
					started_at = EXCLUDED.started_at,
					ended_at = EXCLUDED.ended_at,
					duration_s = EXCLUDED.duration_s,
					center = EXCLUDED.center,
					radius_m = EXCLUDED.radius_m,
					confidence = EXCLUDED.confidence,
					algorithm_version = EXCLUDED.algorithm_version
				WHERE NOT visits.manual_override
				  AND visits.status = 'suggested'
				RETURNING id
			)
			SELECT id, true
			FROM upserted
			UNION ALL
			SELECT id, false
			FROM visits
			WHERE user_id = $2
			  AND derivation_key = $4
			  AND (manual_override OR status <> 'suggested')
			LIMIT 1
		`, visit.ID, userID, placeID, visit.DerivationKey, visit.StartedAt,
			visit.EndedAt, visit.Center.Longitude, visit.Center.Latitude,
			maxMeters(visit.Radius, 0.001), visit.Confidence,
			visit.AlgorithmVersion).Scan(&actualID, &writable)
		if err != nil {
			return 0, fmt.Errorf("upsert derived visit: %w", err)
		}
		if !writable {
			continue
		}
		visitSampleIDs, err := postgresUUIDs(visit.SampleIDs)
		if err != nil {
			return 0, fmt.Errorf("encode visit sample IDs: %w", err)
		}
		if _, err := p.tx.Exec(ctx, `
			INSERT INTO visit_samples (visit_id, sample_id)
			SELECT $1, sample.id
			FROM unnest($2::uuid[]) input(id)
			JOIN location_samples sample
			  ON sample.id = input.id
			 AND sample.user_id = $3
			ON CONFLICT DO NOTHING
		`, actualID, visitSampleIDs, userID); err != nil {
			return 0, fmt.Errorf("attach visit samples: %w", err)
		}
		count++
	}
	return count, nil
}

func (p *postgresTransaction) LoadPlaces(
	ctx context.Context,
	userID string,
) ([]ExistingPlace, error) {
	rows, err := p.tx.Query(ctx, `
		SELECT id, COALESCE(name, ''), COALESCE(category, ''),
		       ST_X(center::geometry), ST_Y(center::geometry),
		       radius_m, source, manually_edited_at
		FROM places
		WHERE user_id = $1
		ORDER BY id
	`, userID)
	if err != nil {
		return nil, fmt.Errorf("load places: %w", err)
	}
	defer rows.Close()
	var result []ExistingPlace
	for rows.Next() {
		var current ExistingPlace
		var longitude, latitude float64
		var edited sql.NullTime
		if err := rows.Scan(
			&current.ID, &current.Name, &current.Category,
			&longitude, &latitude, &current.Radius, &current.Source, &edited,
		); err != nil {
			return nil, fmt.Errorf("scan place: %w", err)
		}
		current.Center = geo.Point{
			Latitude: geo.Degrees(latitude), Longitude: geo.Degrees(longitude),
		}
		if edited.Valid {
			current.ManuallyEditedAt = edited.Time
		}
		result = append(result, current)
	}
	if err := rows.Err(); err != nil {
		return nil, fmt.Errorf("iterate places: %w", err)
	}
	return result, nil
}

func (p *postgresTransaction) LoadPlaceVisits(
	ctx context.Context,
	userID string,
) ([]PlaceVisit, *time.Location, error) {
	var timezone string
	if err := p.tx.QueryRow(ctx, `SELECT timezone FROM users WHERE id = $1`, userID).Scan(&timezone); err != nil {
		return nil, nil, fmt.Errorf("load user timezone: %w", err)
	}
	location, err := time.LoadLocation(timezone)
	if err != nil {
		return nil, nil, fmt.Errorf("load timezone %q: %w", timezone, err)
	}
	rows, err := p.tx.Query(ctx, `
		SELECT id, place_id, ST_X(center::geometry), ST_Y(center::geometry),
		       started_at, ended_at
		FROM visits
		WHERE user_id = $1
		  AND status <> 'declined'
		ORDER BY started_at, id
	`, userID)
	if err != nil {
		return nil, nil, fmt.Errorf("load visits for place discovery: %w", err)
	}
	defer rows.Close()
	var result []PlaceVisit
	for rows.Next() {
		var visit PlaceVisit
		var placeID sql.NullString
		var longitude, latitude float64
		if err := rows.Scan(
			&visit.ID, &placeID, &longitude, &latitude,
			&visit.StartedAt, &visit.EndedAt,
		); err != nil {
			return nil, nil, fmt.Errorf("scan place visit: %w", err)
		}
		if placeID.Valid {
			visit.PlaceID = placeID.String
		}
		visit.Center = geo.Point{
			Latitude: geo.Degrees(latitude), Longitude: geo.Degrees(longitude),
		}
		result = append(result, visit)
	}
	if err := rows.Err(); err != nil {
		return nil, nil, fmt.Errorf("iterate place visits: %w", err)
	}
	return result, location, nil
}

func (p *postgresTransaction) SavePlaces(
	ctx context.Context,
	userID string,
	places []DerivedPlace,
) (int64, int64, error) {
	var matched, suggested int64
	newPlaceIDs := make([]string, 0, len(places))
	for _, current := range places {
		var category any
		if current.Category != "" {
			category = current.Category
		}
		if _, err := p.tx.Exec(ctx, `
			INSERT INTO places (
				id, user_id, category, center, radius_m, source,
				visit_count, first_seen_at, last_seen_at
			)
			VALUES (
				$1, $2, $3,
				ST_SetSRID(ST_MakePoint($4, $5), 4326)::geography,
				$6, 'cluster', $7, $8, $9
			)
			ON CONFLICT (id) DO UPDATE SET
				category = CASE
					WHEN places.manually_edited_at IS NULL THEN EXCLUDED.category
					ELSE places.category
				END,
				center = CASE
					WHEN places.manually_edited_at IS NULL THEN EXCLUDED.center
					ELSE places.center
				END,
				radius_m = CASE
					WHEN places.manually_edited_at IS NULL THEN EXCLUDED.radius_m
					ELSE places.radius_m
				END,
				source = CASE
					WHEN places.manually_edited_at IS NULL THEN EXCLUDED.source
					ELSE places.source
				END,
				visit_count = EXCLUDED.visit_count,
				first_seen_at = EXCLUDED.first_seen_at,
				last_seen_at = EXCLUDED.last_seen_at
			WHERE places.user_id = EXCLUDED.user_id
		`, current.ID, userID, category, current.Center.Longitude,
			current.Center.Latitude, maxMeters(current.Radius, 1),
			current.VisitCount, current.FirstSeenAt, current.LastSeenAt); err != nil {
			return 0, 0, fmt.Errorf("upsert derived place: %w", err)
		}
		visitIDs, err := postgresUUIDs(current.VisitIDs)
		if err != nil {
			return 0, 0, fmt.Errorf("encode place visit IDs: %w", err)
		}
		if _, err := p.tx.Exec(ctx, `
			UPDATE visits
			SET place_id = $1
			WHERE user_id = $2
			  AND id = ANY($3::uuid[])
			  AND status = 'suggested'
			  AND NOT manual_override
			  AND place_id IS NULL
		`, current.ID, userID, visitIDs); err != nil {
			return 0, 0, fmt.Errorf("link place visits: %w", err)
		}
		if current.IsNew {
			suggested++
			newPlaceIDs = append(newPlaceIDs, current.ID)
		} else {
			matched++
		}
	}
	if _, err := p.tx.Exec(ctx, `
		UPDATE places place
		SET visit_count = aggregate.visit_count,
		    first_seen_at = aggregate.first_seen_at,
		    last_seen_at = aggregate.last_seen_at
		FROM (
			SELECT candidate.id,
			       count(visit.id)::integer AS visit_count,
			       min(visit.started_at) AS first_seen_at,
			       max(visit.ended_at) AS last_seen_at
			FROM places candidate
			LEFT JOIN visits visit
			  ON visit.place_id = candidate.id
			 AND visit.status <> 'declined'
			WHERE candidate.user_id = $1
			GROUP BY candidate.id
		) aggregate
		WHERE place.id = aggregate.id
	`, userID); err != nil {
		return 0, 0, fmt.Errorf("recount place visits: %w", err)
	}
	if _, err := geocode.EnqueuePlaces(ctx, p.tx, newPlaceIDs); err != nil {
		return 0, 0, fmt.Errorf("enqueue place geocoding: %w", err)
	}
	return matched, suggested, nil
}

func (p *postgresTransaction) MarkSamplesDerived(
	ctx context.Context,
	userID string,
	window Window,
) error {
	_, err := p.tx.Exec(ctx, `
		UPDATE location_samples
		SET derived_at = clock_timestamp()
		WHERE user_id = $1
		  AND captured_at >= $2
		  AND captured_at <= $3
		  AND NOT excluded_from_derivation
	`, userID, window.ReplaceStart, window.ReplaceEnd)
	if err != nil {
		return fmt.Errorf("mark samples derived: %w", err)
	}
	return nil
}

func (p *postgresTransaction) SaveWatermark(
	ctx context.Context,
	userID string,
	pipeline Pipeline,
	processedThrough time.Time,
	version string,
) error {
	_, err := p.tx.Exec(ctx, `
		INSERT INTO derivation_watermarks (
			user_id, pipeline, processed_through, algorithm_version
		)
		VALUES ($1, $2, $3, $4)
		ON CONFLICT (user_id, pipeline) DO UPDATE SET
			processed_through = GREATEST(
				derivation_watermarks.processed_through,
				EXCLUDED.processed_through
			),
			algorithm_version = EXCLUDED.algorithm_version,
			updated_at = clock_timestamp()
	`, userID, pipeline, processedThrough, version)
	if err != nil {
		return fmt.Errorf("save %s watermark: %w", pipeline, err)
	}
	return nil
}

func postgresUUIDs(ids []string) ([]pgtype.UUID, error) {
	result := make([]pgtype.UUID, len(ids))
	for i, id := range ids {
		if err := result[i].Scan(id); err != nil {
			return nil, fmt.Errorf("invalid UUID %q: %w", id, err)
		}
	}
	return result, nil
}
