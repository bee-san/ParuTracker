package tracks

import (
	"context"
	"errors"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/auth"
)

var (
	ErrNotFound   = errors.New("track not found")
	ErrForbidden  = errors.New("track access forbidden")
	ErrValidation = errors.New("track validation failed")
)

type Bounds struct {
	West  float64 `json:"west"`
	South float64 `json:"south"`
	East  float64 `json:"east"`
	North float64 `json:"north"`
}

type Summary struct {
	ID               string    `json:"id"`
	UserID           string    `json:"user_id"`
	StartedAt        time.Time `json:"started_at"`
	EndedAt          time.Time `json:"ended_at"`
	DistanceM        float64   `json:"distance_m"`
	DurationS        int64     `json:"duration_s"`
	DominantActivity string    `json:"dominant_activity"`
	Confidence       float64   `json:"confidence"`
	AlgorithmVersion string    `json:"algorithm_version"`
	UpdatedAt        time.Time `json:"updated_at"`
	Bounds           *Bounds   `json:"bounds,omitempty"`
}

type ActivityEstimate struct {
	Type       string  `json:"type"`
	Confidence float64 `json:"confidence"`
	Source     string  `json:"source"`
	Corrected  bool    `json:"corrected"`
}

type Segment struct {
	ID               string           `json:"id"`
	TrackID          string           `json:"track_id"`
	StartedAt        time.Time        `json:"started_at"`
	EndedAt          time.Time        `json:"ended_at"`
	DistanceM        float64          `json:"distance_m"`
	DurationS        int64            `json:"duration_s"`
	Activity         ActivityEstimate `json:"activity"`
	AlgorithmVersion string           `json:"algorithm_version"`
}

type Detail struct {
	Summary
	Segments []Segment `json:"segments"`
}

type Pagination struct {
	HasMore    bool    `json:"has_more"`
	NextCursor *string `json:"next_cursor"`
}

type List struct {
	Data       []Summary  `json:"data"`
	Pagination Pagination `json:"pagination"`
}

type Position []float64

type LineString struct {
	Type        string     `json:"type"`
	Coordinates []Position `json:"coordinates"`
}

type FeatureProperties struct {
	TrackID    string    `json:"track_id"`
	SegmentID  string    `json:"segment_id"`
	StartedAt  time.Time `json:"started_at"`
	EndedAt    time.Time `json:"ended_at"`
	Activity   string    `json:"activity"`
	Confidence float64   `json:"confidence"`
	Source     string    `json:"source"`
	Corrected  bool      `json:"corrected"`
}

type Feature struct {
	Type       string            `json:"type"`
	ID         string            `json:"id"`
	Geometry   LineString        `json:"geometry"`
	Properties FeatureProperties `json:"properties"`
}

type FeatureCollection struct {
	Type     string    `json:"type"`
	BBox     []float64 `json:"bbox"`
	Features []Feature `json:"features"`
}

type Cursor struct {
	StartedAt time.Time
	ID        string
}

type PageRequest struct {
	From   time.Time
	To     time.Time
	Cursor *Cursor
	Limit  int
}

type Access struct {
	Owner      bool
	ShareStart *time.Time
	ViewerID   string
	SubjectID  string
}

type Repository interface {
	Access(context.Context, string, string) (Access, error)
	TrackOwner(context.Context, string) (string, error)
	List(context.Context, string, Access, PageRequest) ([]Summary, error)
	Get(context.Context, string, string, Access) (Detail, error)
	GeoJSON(context.Context, string, string, Access, int) (FeatureCollection, error)
	CorrectActivity(context.Context, auth.Principal, string, string) (Segment, error)
	RevertActivity(context.Context, auth.Principal, string) (Segment, error)
}
