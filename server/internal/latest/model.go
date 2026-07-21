package latest

import (
	"context"
	"errors"
	"time"
)

var (
	ErrNotFound  = errors.New("circle not found")
	ErrForbidden = errors.New("viewer is not an active circle member")
)

type UserSummary struct {
	ID          string `json:"id"`
	DisplayName string `json:"display_name"`
}

type Position struct {
	Latitude  float64 `json:"latitude"`
	Longitude float64 `json:"longitude"`
}

type ActivityEstimate struct {
	Type       string  `json:"type"`
	Confidence float64 `json:"confidence"`
	Source     string  `json:"source"`
	Corrected  bool    `json:"corrected"`
}

type Location struct {
	SampleID       string           `json:"sample_id"`
	CapturedAt     time.Time        `json:"captured_at"`
	ReceivedAt     time.Time        `json:"received_at"`
	Position       Position         `json:"position"`
	AccuracyM      float64          `json:"accuracy_m"`
	Activity       ActivityEstimate `json:"activity"`
	BatteryPercent *int             `json:"battery_percent"`
	IsCharging     *bool            `json:"is_charging,omitempty"`
	AgeSeconds     int64            `json:"age_seconds"`
	Freshness      string           `json:"freshness"`
}

type Member struct {
	Member         UserSummary `json:"member"`
	SharingEnabled bool        `json:"sharing_enabled"`
	Location       *Location   `json:"location"`
}

type Response struct {
	CircleID    string    `json:"circle_id"`
	GeneratedAt time.Time `json:"generated_at"`
	Data        []Member  `json:"data"`
}

type MemberRecord struct {
	UserID             string
	DisplayName        string
	SharingEnabled     bool
	SampleID           *string
	CapturedAt         *time.Time
	ReceivedAt         *time.Time
	Latitude           *float64
	Longitude          *float64
	AccuracyM          *float64
	ActivityType       *string
	ActivityConfidence *float64
	ActivitySource     *string
	BatteryPercent     *int
	IsCharging         *bool
}

type Repository interface {
	ListCircleMembers(context.Context, string, string) ([]MemberRecord, error)
}
