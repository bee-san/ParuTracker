package ingest

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"
)

type PostgresRepository struct {
	pool *pgxpool.Pool
}

func NewPostgresRepository(pool *pgxpool.Pool) *PostgresRepository {
	return &PostgresRepository{pool: pool}
}

func (r *PostgresRepository) Process(ctx context.Context, request ProcessRequest) (ProcessResult, error) {
	tx, err := r.pool.BeginTx(ctx, pgx.TxOptions{})
	if err != nil {
		return ProcessResult{}, fmt.Errorf("begin sample ingestion: %w", err)
	}
	defer func() { _ = tx.Rollback(ctx) }()

	if _, err := tx.Exec(ctx,
		`SELECT pg_advisory_xact_lock(hashtextextended($1, 41729))`,
		request.Principal.DeviceID+":"+request.KeyHash,
	); err != nil {
		return ProcessResult{}, fmt.Errorf("lock idempotency key: %w", err)
	}
	var active bool
	err = tx.QueryRow(ctx, `
		SELECT true
		FROM devices d
		JOIN users u ON u.id = d.user_id AND u.disabled_at IS NULL
		WHERE d.id = $1 AND d.user_id = $2 AND d.revoked_at IS NULL
		FOR UPDATE OF d
	`, request.Principal.DeviceID, request.Principal.UserID).Scan(&active)
	if errors.Is(err, pgx.ErrNoRows) {
		return ProcessResult{}, ErrDeviceInactive
	}
	if err != nil {
		return ProcessResult{}, fmt.Errorf("verify ingesting device: %w", err)
	}

	replayed, err := loadReplay(ctx, tx, request)
	if err != nil {
		return ProcessResult{}, err
	}
	if replayed != nil {
		if _, err := tx.Exec(ctx, `
			UPDATE devices
			SET last_seen_at = GREATEST(COALESCE(last_seen_at, $2), $2)
			WHERE id = $1 AND revoked_at IS NULL
		`, request.Principal.DeviceID, request.ServerTime); err != nil {
			return ProcessResult{}, fmt.Errorf("update replay device heartbeat: %w", err)
		}
		if err := tx.Commit(ctx); err != nil {
			return ProcessResult{}, fmt.Errorf("commit batch replay: %w", err)
		}
		return *replayed, nil
	}

	result := ProcessResult{Response: Response{
		AcceptedIDs: []string{}, DuplicateIDs: []string{},
		Rejected:   append([]Rejection{}, request.Rejected...),
		ServerTime: request.ServerTime, NextCursor: nil,
	}}
	for _, sample := range request.Samples {
		committed, inserted, err := insertSample(ctx, tx, request, sample)
		if err != nil {
			return ProcessResult{}, err
		}
		if inserted {
			result.Response.AcceptedIDs = append(result.Response.AcceptedIDs, sample.ID)
			result.Committed = append(result.Committed, committed)
			result.DeriveSamples = append(result.DeriveSamples, committed)
			continue
		}

		var existingID string
		err = tx.QueryRow(ctx, `SELECT id FROM location_samples WHERE id = $1`, sample.ID).Scan(&existingID)
		if err == nil {
			result.Response.DuplicateIDs = append(result.Response.DuplicateIDs, sample.ID)
			continue
		}
		if !errors.Is(err, pgx.ErrNoRows) {
			return ProcessResult{}, fmt.Errorf("resolve sample id conflict: %w", err)
		}
		result.Response.Rejected = append(result.Response.Rejected, Rejection{
			ID: sample.ID, Code: "duplicate_sequence",
			Message: fmt.Sprintf("sequence_number %d was already used by another sample", sample.SequenceNumber),
		})
	}
	if len(result.Committed) != 0 {
		var latestID string
		if err := tx.QueryRow(ctx, `
			SELECT id
			FROM location_samples
			WHERE user_id = $1 AND NOT excluded_from_derivation
			ORDER BY captured_at DESC, id DESC
			LIMIT 1
		`, request.Principal.UserID).Scan(&latestID); err != nil {
			return ProcessResult{}, fmt.Errorf("load latest sample after ingestion: %w", err)
		}
		var publish []CommittedSample
		for _, sample := range result.Committed {
			if sample.ID == latestID {
				publish = []CommittedSample{sample}
				break
			}
		}
		result.Committed = publish
	}

	if _, err := tx.Exec(ctx, `
		UPDATE devices
		SET last_seen_at = GREATEST(COALESCE(last_seen_at, $2), $2)
		WHERE id = $1 AND revoked_at IS NULL
	`, request.Principal.DeviceID, request.ServerTime); err != nil {
		return ProcessResult{}, fmt.Errorf("update device heartbeat: %w", err)
	}
	responseJSON, err := json.Marshal(result.Response)
	if err != nil {
		return ProcessResult{}, fmt.Errorf("encode idempotent response: %w", err)
	}
	if _, err := tx.Exec(ctx, `
		INSERT INTO audit_events (
		    actor_user_id, actor_device_id, action, subject_type, subject_id, metadata
		)
		VALUES (
		    $1, $2, 'ingest.batch', 'device', $2,
		    jsonb_build_object(
		        'key_hash', $3::text,
		        'payload_hash', $4::text,
		        'response', $5::jsonb
		    )
		)
	`, request.Principal.UserID, request.Principal.DeviceID,
		request.KeyHash, request.PayloadHash, responseJSON,
	); err != nil {
		return ProcessResult{}, fmt.Errorf("store batch idempotency result: %w", err)
	}
	if err := tx.Commit(ctx); err != nil {
		return ProcessResult{}, fmt.Errorf("commit sample ingestion: %w", err)
	}
	return result, nil
}

func loadReplay(ctx context.Context, tx pgx.Tx, request ProcessRequest) (*ProcessResult, error) {
	var payloadHash string
	var responseJSON []byte
	err := tx.QueryRow(ctx, `
		SELECT metadata->>'payload_hash', metadata->'response'
		FROM audit_events
		WHERE subject_type = 'device'
		  AND subject_id = $1
		  AND actor_device_id = $1
		  AND action = 'ingest.batch'
		  AND metadata->>'key_hash' = $2
		ORDER BY created_at DESC, id DESC
		LIMIT 1
	`, request.Principal.DeviceID, request.KeyHash).Scan(&payloadHash, &responseJSON)
	if errors.Is(err, pgx.ErrNoRows) {
		return nil, nil
	}
	if err != nil {
		return nil, fmt.Errorf("load batch idempotency result: %w", err)
	}
	if payloadHash != request.PayloadHash {
		return nil, ErrConflict
	}
	result := ProcessResult{Replay: true}
	if err := json.Unmarshal(responseJSON, &result.Response); err != nil {
		return nil, fmt.Errorf("decode batch idempotency result: %w", err)
	}
	for _, id := range result.Response.AcceptedIDs {
		var sample CommittedSample
		err := tx.QueryRow(ctx, `
			SELECT id, captured_at, received_at,
			       ST_Y(position::geometry), ST_X(position::geometry),
			       accuracy_m, sequence_number, is_mock, provider
			FROM location_samples
			WHERE id = $1 AND user_id = $2 AND device_id = $3
			  AND derived_at IS NULL
		`, id, request.Principal.UserID, request.Principal.DeviceID).Scan(
			&sample.ID, &sample.CapturedAt, &sample.ReceivedAt,
			&sample.Latitude, &sample.Longitude, &sample.AccuracyM,
			&sample.SequenceNumber, &sample.IsMock, &sample.Provider,
		)
		if errors.Is(err, pgx.ErrNoRows) {
			continue
		}
		if err != nil {
			return nil, fmt.Errorf("load replay derivation sample: %w", err)
		}
		sample.UserID = request.Principal.UserID
		sample.DeviceID = request.Principal.DeviceID
		result.DeriveSamples = append(result.DeriveSamples, sample)
	}
	return &result, nil
}

func insertSample(
	ctx context.Context,
	tx pgx.Tx,
	request ProcessRequest,
	sample Sample,
) (CommittedSample, bool, error) {
	metadata, err := json.Marshal(sample.Metadata)
	if err != nil {
		return CommittedSample{}, false, fmt.Errorf("encode sample metadata: %w", err)
	}
	var activityType, activitySource *string
	var activityConfidence *float64
	if sample.Activity != nil {
		mappedType := map[string]string{
			"still": "stationary", "walking": "walking", "running": "running",
			"on_bicycle": "cycling", "in_vehicle": "driving", "unknown": "unknown",
		}[sample.Activity.Type]
		mappedSource := map[string]string{
			"client_activity_recognition": "client_activity",
			"provider_speed":              "provider",
		}[sample.Activity.Source]
		activityType, activitySource = &mappedType, &mappedSource
		activityConfidence = &sample.Activity.Confidence
	}
	var receivedAt time.Time
	err = tx.QueryRow(ctx, `
		INSERT INTO location_samples (
		    id, user_id, device_id, captured_at, received_at, position,
		    accuracy_m, altitude_m, vertical_accuracy_m, speed_mps,
		    bearing_deg, bearing_accuracy_deg, activity_type,
		    activity_confidence, activity_source, battery_percent,
		    is_charging, is_mock, provider, sequence_number,
		    client_timezone, metadata
		)
		VALUES (
		    $1, $2, $3, $4, clock_timestamp(),
		    ST_SetSRID(ST_MakePoint($5, $6), 4326)::geography,
		    $7, $8, $9, $10, $11, $12, $13, $14, $15, $16, $17,
		    $18, $19, $20, $21, $22::jsonb
		)
		ON CONFLICT DO NOTHING
		RETURNING received_at
	`, sample.ID, request.Principal.UserID, request.Principal.DeviceID,
		sample.CapturedAt, sample.Longitude, sample.Latitude, sample.AccuracyM,
		sample.AltitudeM, sample.VerticalAccuracyM, sample.SpeedMPS,
		sample.BearingDeg, sample.BearingAccuracyDeg, activityType,
		activityConfidence, activitySource, sample.BatteryPercent,
		sample.IsCharging, sample.IsMock, sample.Provider,
		sample.SequenceNumber, sample.ClientTimezone, metadata,
	).Scan(&receivedAt)
	if errors.Is(err, pgx.ErrNoRows) {
		return CommittedSample{}, false, nil
	}
	if err != nil {
		return CommittedSample{}, false, fmt.Errorf("insert location sample %s: %w", sample.ID, err)
	}
	return CommittedSample{
		Sample: sample, UserID: request.Principal.UserID,
		DeviceID: request.Principal.DeviceID, ReceivedAt: receivedAt,
	}, true, nil
}
