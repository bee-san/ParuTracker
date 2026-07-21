package deletion

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/auth"
)

var (
	ErrConflict   = errors.New("deletion conflict")
	ErrExpired    = errors.New("deletion preview expired")
	ErrNotFound   = errors.New("deletion not found")
	ErrStale      = errors.New("deletion preview is stale")
	ErrValidation = errors.New("deletion validation failed")
)

type Scope struct {
	Kind     string     `json:"scope"`
	From     *time.Time `json:"from,omitempty"`
	To       *time.Time `json:"to,omitempty"`
	DeviceID *string    `json:"device_id,omitempty"`
}

func (s *Scope) UnmarshalJSON(body []byte) error {
	type plain Scope
	var raw map[string]json.RawMessage
	if err := json.Unmarshal(body, &raw); err != nil {
		return err
	}
	if err := json.Unmarshal(body, (*plain)(s)); err != nil {
		return err
	}
	allowed := map[string]bool{"scope": true}
	switch s.Kind {
	case "range":
		allowed["from"], allowed["to"] = true, true
	case "device":
		allowed["device_id"] = true
	case "all_location_data", "account":
	default:
		return fmt.Errorf("%w: invalid scope", ErrValidation)
	}
	for key := range raw {
		if !allowed[key] {
			return fmt.Errorf("%w: unexpected scope field", ErrValidation)
		}
	}
	return nil
}

type Counts struct {
	RawSamples          int64 `json:"raw_samples"`
	Tracks              int64 `json:"tracks"`
	TrackSegments       int64 `json:"track_segments"`
	Visits              int64 `json:"visits"`
	Places              int64 `json:"places"`
	ActivityCorrections int64 `json:"activity_corrections"`
}

type Preview struct {
	PreviewToken    string    `json:"preview_token"`
	Scope           Scope     `json:"scope"`
	Counts          Counts    `json:"counts"`
	RebuildRequired bool      `json:"rebuild_required"`
	ExpiresAt       time.Time `json:"expires_at"`
	Warnings        []string  `json:"warnings"`
}

type ExecuteRequest struct {
	PreviewToken string `json:"preview_token"`
	Scope        Scope  `json:"scope"`
	Confirmation string `json:"confirmation"`
}

type JobError struct {
	Code    string `json:"code"`
	Message string `json:"message"`
}

type Job struct {
	ID              string     `json:"id"`
	Scope           Scope      `json:"scope"`
	Status          string     `json:"status"`
	ProgressPercent int        `json:"progress_percent"`
	DeletedCounts   Counts     `json:"deleted_counts"`
	CreatedAt       time.Time  `json:"created_at"`
	UpdatedAt       time.Time  `json:"updated_at"`
	CompletedAt     *time.Time `json:"completed_at"`
	Error           *JobError  `json:"error"`
}

type PreviewRecord struct {
	ID              string
	Counts          Counts
	RebuildRequired bool
}

type ClaimedRequest struct {
	ID       string
	UserID   string
	DeviceID string
	Scope    Scope
}

type Repository interface {
	CreatePreview(
		context.Context,
		auth.Principal,
		Scope,
		string,
		string,
		time.Time,
	) (PreviewRecord, error)
	Confirm(
		context.Context,
		auth.Principal,
		Scope,
		string,
		string,
		string,
		string,
		time.Time,
	) (Job, error)
	Get(context.Context, string, string) (Job, error)
	Claim(context.Context) (ClaimedRequest, error)
	Execute(context.Context, ClaimedRequest) error
	ReconcileOne(context.Context) (bool, error)
	Fail(context.Context, string, string) error
}
