package timeline

import (
	"context"
	"errors"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/tracks"
	"github.com/bee-san/ParuTracker/server/internal/visits"
)

var (
	ErrNotFound   = errors.New("timeline user not found")
	ErrForbidden  = errors.New("timeline access forbidden")
	ErrValidation = errors.New("timeline validation failed")
)

type Access struct {
	Owner      bool
	ShareStart *time.Time
	ViewerID   string
	SubjectID  string
}

type TrackRecord struct {
	Track               tracks.Summary
	PresentationStarted time.Time
	PresentationEnded   time.Time
	PresentationBounds  *tracks.Bounds
}

type VisitRecord struct {
	Visit               visits.Visit
	PresentationStarted time.Time
	PresentationEnded   time.Time
}

type Bounds struct {
	West  float64 `json:"west"`
	South float64 `json:"south"`
	East  float64 `json:"east"`
	North float64 `json:"north"`
}

type Summary struct {
	DistanceM          float64 `json:"distance_m"`
	MovingDurationS    int64   `json:"moving_duration_s"`
	StationaryDuration int64   `json:"stationary_duration_s"`
	ConfirmedPlaces    int     `json:"confirmed_place_count"`
}

type Item struct {
	Type      string          `json:"type"`
	StartedAt time.Time       `json:"started_at"`
	EndedAt   time.Time       `json:"ended_at"`
	Track     *tracks.Summary `json:"track,omitempty"`
	Visit     *visits.Visit   `json:"visit,omitempty"`
}

type Pagination struct {
	HasMore    bool    `json:"has_more"`
	NextCursor *string `json:"next_cursor"`
}

type Response struct {
	UserID       string     `json:"user_id"`
	Date         string     `json:"date"`
	Timezone     string     `json:"timezone"`
	DayStartedAt time.Time  `json:"day_started_at"`
	DayEndedAt   time.Time  `json:"day_ended_at"`
	Summary      Summary    `json:"summary"`
	Bounds       *Bounds    `json:"bounds"`
	Data         []Item     `json:"data"`
	Pagination   Pagination `json:"pagination"`
}

type Cursor struct {
	StartedAt time.Time
	Type      string
	ID        string
}

type Request struct {
	Date     string
	Timezone string
	Cursor   *Cursor
	Limit    int
}

type Repository interface {
	Access(context.Context, string, string) (Access, error)
	LoadDay(context.Context, string, Access, time.Time, time.Time) ([]TrackRecord, []VisitRecord, error)
}
