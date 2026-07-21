package places

import (
	"context"
	"errors"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/auth"
	"github.com/bee-san/ParuTracker/server/internal/geo"
)

var (
	ErrNotFound   = errors.New("place not found")
	ErrValidation = errors.New("place validation failed")
	ErrConflict   = errors.New("place idempotency conflict")
)

type Place struct {
	ID               string     `json:"id"`
	Name             string     `json:"name"`
	Category         string     `json:"category"`
	Center           geo.Point  `json:"center"`
	RadiusM          float64    `json:"radius_m"`
	Source           string     `json:"source"`
	VisitCount       int        `json:"visit_count"`
	FirstSeenAt      *time.Time `json:"first_seen_at"`
	LastSeenAt       *time.Time `json:"last_seen_at"`
	ManuallyEditedAt *time.Time `json:"manually_edited_at"`
	CreatedAt        time.Time  `json:"created_at"`
	UpdatedAt        time.Time  `json:"updated_at"`
}

type Pagination struct {
	HasMore    bool    `json:"has_more"`
	NextCursor *string `json:"next_cursor"`
}

type List struct {
	Data       []Place    `json:"data"`
	Pagination Pagination `json:"pagination"`
}

type CreateInput struct {
	Name     string
	Category string
	Center   geo.Point
	RadiusM  float64
}

type Patch struct {
	Name        string
	SetName     bool
	Category    string
	SetCategory bool
	Center      geo.Point
	SetCenter   bool
	RadiusM     float64
	SetRadiusM  bool
}

type Cursor struct {
	Name string
	ID   string
}

type ListRequest struct {
	Category string
	Cursor   *Cursor
	Limit    int
}

type Repository interface {
	List(context.Context, string, ListRequest) ([]Place, error)
	Create(context.Context, auth.Principal, CreateInput, string, string) (Place, error)
	Get(context.Context, string, string) (Place, error)
	Update(context.Context, auth.Principal, string, CreateInput) (Place, error)
	Delete(context.Context, auth.Principal, string, string) error
}
