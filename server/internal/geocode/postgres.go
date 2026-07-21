package geocode

import (
	"context"
	"errors"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"
)

type geocodingJob struct {
	ID         string
	ClaimToken string
	Point      Point
	Attempts   int
	Applicable bool
}

type jobStore interface {
	Claim(context.Context, time.Duration) (geocodingJob, error)
	Retry(context.Context, geocodingJob, time.Time, string) error
	Fail(context.Context, geocodingJob, string) error
	Supersede(context.Context, geocodingJob) error
	Apply(context.Context, geocodingJob, Suggestion) (string, error)
}

type postgresJobStore struct {
	pool *pgxpool.Pool
}

func newPostgresJobStore(pool *pgxpool.Pool) *postgresJobStore {
	return &postgresJobStore{pool: pool}
}

func (s *postgresJobStore) Claim(
	ctx context.Context,
	leaseDuration time.Duration,
) (geocodingJob, error) {
	if s == nil || s.pool == nil {
		return geocodingJob{}, ErrDatabase
	}
	var job geocodingJob
	err := s.pool.QueryRow(ctx, `
		WITH candidate AS (
			SELECT id
			FROM place_geocoding_jobs
			WHERE (
				status = 'queued'
				AND available_at <= clock_timestamp()
			) OR (
				status = 'running'
				AND lease_expires_at <= clock_timestamp()
			)
			ORDER BY CASE
				         WHEN status = 'queued' THEN available_at
				         ELSE lease_expires_at
				     END,
				     created_at,
				     id
			FOR UPDATE SKIP LOCKED
			LIMIT 1
		),
		claimed AS (
			UPDATE place_geocoding_jobs job
			SET status = 'running',
			    attempts = job.attempts + 1,
			    claim_token = gen_random_uuid(),
			    lease_expires_at = clock_timestamp()
			        + make_interval(secs => $1::double precision),
			    error_code = NULL,
			    started_at = clock_timestamp(),
			    completed_at = NULL
			FROM candidate
			WHERE job.id = candidate.id
			RETURNING job.*
		)
		SELECT claimed.id,
		       claimed.claim_token,
		       claimed.attempts,
		       ST_Y(claimed.place_center::geometry),
		       ST_X(claimed.place_center::geometry),
		       EXISTS (
		           SELECT 1
		           FROM places place
		           WHERE place.id = claimed.place_id
		             AND place.manually_edited_at IS NULL
		             AND place.source = claimed.place_source
		             AND place.name IS NOT DISTINCT FROM claimed.place_name
		             AND place.category IS NOT DISTINCT FROM claimed.place_category
		             AND place.radius_m = claimed.place_radius_m
		             AND place.updated_at = claimed.place_updated_at
		             AND ST_Equals(
		                 place.center::geometry,
		                 claimed.place_center::geometry
		             )
		       )
		FROM claimed
	`, leaseDuration.Seconds()).Scan(
		&job.ID,
		&job.ClaimToken,
		&job.Attempts,
		&job.Point.Latitude,
		&job.Point.Longitude,
		&job.Applicable,
	)
	if errors.Is(err, pgx.ErrNoRows) {
		return geocodingJob{}, pgx.ErrNoRows
	}
	if err != nil {
		return geocodingJob{}, databaseError("claim place geocoding", err)
	}
	return job, nil
}

func (s *postgresJobStore) Retry(
	ctx context.Context,
	job geocodingJob,
	availableAt time.Time,
	code string,
) error {
	tag, err := s.pool.Exec(ctx, `
		UPDATE place_geocoding_jobs
		SET status = 'queued',
		    available_at = $3,
		    claim_token = NULL,
		    lease_expires_at = NULL,
		    error_code = $4,
		    started_at = NULL,
		    completed_at = NULL
		WHERE id = $1
		  AND status = 'running'
		  AND claim_token = $2
	`, job.ID, job.ClaimToken, availableAt, code)
	if err != nil {
		return databaseError("retry place geocoding", err)
	}
	return claimed(tag.RowsAffected())
}

func (s *postgresJobStore) Fail(
	ctx context.Context,
	job geocodingJob,
	code string,
) error {
	tag, err := s.pool.Exec(ctx, `
		UPDATE place_geocoding_jobs
		SET status = 'failed',
		    claim_token = NULL,
		    lease_expires_at = NULL,
		    error_code = $3,
		    completed_at = clock_timestamp()
		WHERE id = $1
		  AND status = 'running'
		  AND claim_token = $2
	`, job.ID, job.ClaimToken, code)
	if err != nil {
		return databaseError("fail place geocoding", err)
	}
	return claimed(tag.RowsAffected())
}

func (s *postgresJobStore) Supersede(
	ctx context.Context,
	job geocodingJob,
) error {
	tag, err := s.pool.Exec(ctx, `
		UPDATE place_geocoding_jobs
		SET status = 'superseded',
		    claim_token = NULL,
		    lease_expires_at = NULL,
		    error_code = NULL,
		    completed_at = clock_timestamp()
		WHERE id = $1
		  AND status = 'running'
		  AND claim_token = $2
	`, job.ID, job.ClaimToken)
	if err != nil {
		return databaseError("supersede place geocoding", err)
	}
	return claimed(tag.RowsAffected())
}

func (s *postgresJobStore) Apply(
	ctx context.Context,
	job geocodingJob,
	suggestion Suggestion,
) (string, error) {
	var status string
	err := s.pool.QueryRow(ctx, `
		WITH active AS (
			SELECT job.*
			FROM place_geocoding_jobs job
			WHERE job.id = $1
			  AND job.status = 'running'
			  AND job.claim_token = $2
			FOR UPDATE
		),
		applied AS (
			UPDATE places place
			SET name = COALESCE(place.name, $3),
			    category = COALESCE(place.category, $4),
			    geocoder_payload = $5::jsonb,
			    source = 'geocoder'
			FROM active job
			WHERE place.id = job.place_id
			  AND place.manually_edited_at IS NULL
			  AND place.source = job.place_source
			  AND place.name IS NOT DISTINCT FROM job.place_name
			  AND place.category IS NOT DISTINCT FROM job.place_category
			  AND place.radius_m = job.place_radius_m
			  AND place.updated_at = job.place_updated_at
			  AND ST_Equals(place.center::geometry, job.place_center::geometry)
			RETURNING place.id
		),
		finished AS (
			UPDATE place_geocoding_jobs job
			SET status = CASE
					WHEN EXISTS (SELECT 1 FROM applied) THEN 'succeeded'
					ELSE 'superseded'
				END,
			    claim_token = NULL,
			    lease_expires_at = NULL,
			    error_code = NULL,
			    completed_at = clock_timestamp()
			FROM active
			WHERE job.id = active.id
			RETURNING job.status
		)
		SELECT status
		FROM finished
	`, job.ID, job.ClaimToken, nullable(suggestion.Name),
		nullable(suggestion.Category), suggestion.Payload).Scan(&status)
	if errors.Is(err, pgx.ErrNoRows) {
		return "", ErrClaimLost
	}
	if err != nil {
		return "", databaseError("apply place geocoding", err)
	}
	return status, nil
}

func claimed(rows int64) error {
	if rows != 1 {
		return ErrClaimLost
	}
	return nil
}

func nullable(value string) any {
	if value == "" {
		return nil
	}
	return value
}
