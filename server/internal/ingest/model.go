package ingest

import (
	"context"
	"encoding/json"
	"errors"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/auth"
)

var (
	ErrConflict       = errors.New("idempotency key reused with different content")
	ErrInvalidRequest = errors.New("invalid batch request")
	ErrDeviceInactive = errors.New("device is revoked or user is disabled")
)

type ActivityEvidence struct {
	Type       string  `json:"type"`
	Confidence float64 `json:"confidence"`
	Source     string  `json:"source"`
}

type Sample struct {
	ID                 string
	SequenceNumber     int64
	CapturedAt         time.Time
	Latitude           float64
	Longitude          float64
	AccuracyM          float64
	AltitudeM          *float64
	VerticalAccuracyM  *float64
	SpeedMPS           *float64
	BearingDeg         *float64
	BearingAccuracyDeg *float64
	Activity           *ActivityEvidence
	BatteryPercent     *int
	IsCharging         *bool
	IsMock             bool
	Provider           string
	ClientTimezone     *string
	Metadata           map[string]any
}

type FieldError struct {
	Path    string `json:"path"`
	Code    string `json:"code"`
	Message string `json:"message"`
}

type Rejection struct {
	ID      string       `json:"id"`
	Code    string       `json:"code"`
	Message string       `json:"message"`
	Errors  []FieldError `json:"errors,omitempty"`
}

type Response struct {
	AcceptedIDs  []string    `json:"accepted_ids"`
	DuplicateIDs []string    `json:"duplicate_ids"`
	Rejected     []Rejection `json:"rejected"`
	ServerTime   time.Time   `json:"server_time"`
	NextCursor   *string     `json:"next_cursor"`
}

type CommittedSample struct {
	Sample
	UserID     string
	DeviceID   string
	ReceivedAt time.Time
}

type ProcessRequest struct {
	Principal   auth.Principal
	KeyHash     string
	PayloadHash string
	Samples     []Sample
	Rejected    []Rejection
	ServerTime  time.Time
}

type ProcessResult struct {
	Response      Response
	Committed     []CommittedSample
	DeriveSamples []CommittedSample
	Replay        bool
}

type Repository interface {
	Process(context.Context, ProcessRequest) (ProcessResult, error)
}

type Publisher interface {
	PublishSample(context.Context, CommittedSample) error
}

type rawBatch struct {
	Samples []json.RawMessage `json:"samples"`
}
