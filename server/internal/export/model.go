package exports

import (
	"context"
	"encoding/json"
	"errors"
	"io"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/auth"
)

var (
	ErrConflict   = errors.New("export conflict")
	ErrNotFound   = errors.New("export not found")
	ErrNotReady   = errors.New("export not ready")
	ErrExpired    = errors.New("export expired")
	ErrValidation = errors.New("export validation failed")
	ErrRateLimit  = errors.New("export rate limit exceeded")
)

type CreateRequest struct {
	Format   string     `json:"format"`
	Datasets []string   `json:"datasets"`
	From     *time.Time `json:"from,omitempty"`
	To       *time.Time `json:"to,omitempty"`
}

type JobError struct {
	Code    string `json:"code"`
	Message string `json:"message"`
}

type Artifact struct {
	DownloadPath string    `json:"download_path"`
	ContentType  string    `json:"content_type"`
	Filename     string    `json:"filename"`
	SizeBytes    int64     `json:"size_bytes"`
	SHA256       string    `json:"sha256"`
	ExpiresAt    time.Time `json:"expires_at"`
}

type Job struct {
	ID              string    `json:"id"`
	Status          string    `json:"status"`
	Format          string    `json:"format"`
	Datasets        []string  `json:"datasets"`
	ProgressPercent int       `json:"progress_percent"`
	CreatedAt       time.Time `json:"created_at"`
	UpdatedAt       time.Time `json:"updated_at"`
	Artifact        *Artifact `json:"artifact"`
	Error           *JobError `json:"error"`
	Expired         bool      `json:"-"`
}

type ClaimedJob struct {
	ID       string
	UserID   string
	Format   string
	Datasets []string
	From     *time.Time
	To       *time.Time
}

type StoredArtifact struct {
	ObjectKey   string
	SHA256      []byte
	SizeBytes   int64
	ExpiresAt   time.Time
	ContentType string
	Filename    string
}

type Repository interface {
	Create(context.Context, auth.Principal, CreateRequest, string, string) (Job, error)
	Get(context.Context, string, string) (Job, error)
	Cancel(context.Context, auth.Principal, string, string) (string, error)
	Claim(context.Context) (ClaimedJob, error)
	LoadData(context.Context, ClaimedJob) (Data, error)
	Complete(context.Context, string, StoredArtifact) (bool, error)
	Fail(context.Context, string, string) error
	Expire(context.Context, time.Time) ([]string, error)
	ClearArtifact(context.Context, string) error
}

type ArtifactStore interface {
	Put(context.Context, string, []byte) error
	Open(context.Context, string) (io.ReadSeekCloser, error)
	Delete(context.Context, string) error
}

type Sample struct {
	ID                     string          `json:"id"`
	DeviceID               string          `json:"device_id"`
	CapturedAt             time.Time       `json:"captured_at"`
	ReceivedAt             time.Time       `json:"received_at"`
	Longitude              float64         `json:"longitude"`
	Latitude               float64         `json:"latitude"`
	AccuracyM              float64         `json:"accuracy_m"`
	AltitudeM              *float64        `json:"altitude_m"`
	VerticalAccuracyM      *float64        `json:"vertical_accuracy_m"`
	SpeedMPS               *float64        `json:"speed_mps"`
	BearingDeg             *float64        `json:"bearing_deg"`
	ActivityType           *string         `json:"activity_type"`
	ActivityConfidence     *float64        `json:"activity_confidence"`
	ActivitySource         *string         `json:"activity_source"`
	BatteryPercent         *int16          `json:"battery_percent"`
	IsCharging             *bool           `json:"is_charging"`
	IsMock                 bool            `json:"is_mock"`
	Provider               *string         `json:"provider"`
	SequenceNumber         *int64          `json:"sequence_number"`
	ClientTimezone         *string         `json:"client_timezone"`
	Metadata               json.RawMessage `json:"metadata"`
	AnomalyReason          *string         `json:"anomaly_reason"`
	ExcludedFromDerivation bool            `json:"excluded_from_derivation"`
}

type Track struct {
	ID               string          `json:"id"`
	StartedAt        time.Time       `json:"started_at"`
	EndedAt          time.Time       `json:"ended_at"`
	DistanceM        float64         `json:"distance_m"`
	DurationS        int64           `json:"duration_s"`
	DominantActivity string          `json:"dominant_activity"`
	Confidence       float64         `json:"confidence"`
	AlgorithmVersion string          `json:"algorithm_version"`
	Geometry         json.RawMessage `json:"geometry"`
}

type Visit struct {
	ID               string    `json:"id"`
	PlaceID          *string   `json:"place_id"`
	StartedAt        time.Time `json:"started_at"`
	EndedAt          time.Time `json:"ended_at"`
	DurationS        int64     `json:"duration_s"`
	Longitude        float64   `json:"longitude"`
	Latitude         float64   `json:"latitude"`
	RadiusM          float64   `json:"radius_m"`
	Status           string    `json:"status"`
	Confidence       float64   `json:"confidence"`
	Name             *string   `json:"name"`
	ManualOverride   bool      `json:"manual_override"`
	AlgorithmVersion string    `json:"algorithm_version"`
}

type Place struct {
	ID               string     `json:"id"`
	Name             *string    `json:"name"`
	Category         *string    `json:"category"`
	Longitude        float64    `json:"longitude"`
	Latitude         float64    `json:"latitude"`
	RadiusM          float64    `json:"radius_m"`
	Source           string     `json:"source"`
	VisitCount       int        `json:"visit_count"`
	FirstSeenAt      *time.Time `json:"first_seen_at"`
	LastSeenAt       *time.Time `json:"last_seen_at"`
	ManuallyEditedAt *time.Time `json:"manually_edited_at"`
}

type Correction struct {
	ID                string     `json:"id"`
	TrackSegmentID    *string    `json:"track_segment_id"`
	CorrectedActivity string     `json:"corrected_activity"`
	SegmentStartedAt  time.Time  `json:"segment_started_at"`
	SegmentEndedAt    time.Time  `json:"segment_ended_at"`
	CreatedAt         time.Time  `json:"created_at"`
	RevertedAt        *time.Time `json:"reverted_at"`
}

type Data struct {
	Samples     []Sample
	Tracks      []Track
	Visits      []Visit
	Places      []Place
	Corrections []Correction
}
