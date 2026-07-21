package visits

import (
	"context"
	"errors"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/auth"
	"github.com/bee-san/ParuTracker/server/internal/geo"
)

var (
	ErrNotFound   = errors.New("visit not found")
	ErrForbidden  = errors.New("visit access forbidden")
	ErrValidation = errors.New("visit validation failed")
)

type ConfidenceFactor struct {
	Name  string  `json:"name"`
	Score float64 `json:"score"`
}

type Visit struct {
	ID                string             `json:"id"`
	UserID            string             `json:"user_id"`
	PlaceID           *string            `json:"place_id"`
	StartedAt         time.Time          `json:"started_at"`
	EndedAt           time.Time          `json:"ended_at"`
	DurationS         int64              `json:"duration_s"`
	Center            geo.Point          `json:"center"`
	RadiusM           float64            `json:"radius_m"`
	Status            string             `json:"status"`
	Confidence        float64            `json:"confidence"`
	ConfidenceFactors []ConfidenceFactor `json:"confidence_factors"`
	Name              *string            `json:"name"`
	ManualOverride    bool               `json:"manual_override"`
	AlgorithmVersion  string             `json:"algorithm_version"`
	UpdatedAt         time.Time          `json:"updated_at"`
}

type Review struct {
	Status                    string
	SetStatus                 bool
	Name                      *string
	SetName                   bool
	PlaceID                   *string
	SetPlaceID                bool
	ApplyPlaceToSimilarVisits bool
	SetApplyPlaceToSimilar    bool
}

type Repository interface {
	Get(context.Context, string, string) (Visit, error)
	Review(context.Context, auth.Principal, string, Review) (Visit, error)
}
