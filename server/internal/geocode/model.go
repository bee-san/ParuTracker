package geocode

import (
	"context"
	"encoding/json"
	"errors"
	"math"
)

var (
	ErrDisabled  = errors.New("reverse geocoding is disabled")
	ErrInvalid   = errors.New("invalid reverse geocoding request")
	ErrNoResult  = errors.New("reverse geocoder returned no result")
	ErrRateLimit = errors.New("reverse geocoder rate limited the request")
	ErrUpstream  = errors.New("reverse geocoder request failed")
	ErrCache     = errors.New("reverse geocoder cache failed")
	ErrDatabase  = errors.New("reverse geocoding database operation failed")
	ErrClaimLost = errors.New("reverse geocoding job claim is no longer active")
)

type Point struct {
	Latitude  float64
	Longitude float64
}

func (p Point) valid() bool {
	return !math.IsNaN(p.Latitude) && !math.IsInf(p.Latitude, 0) &&
		!math.IsNaN(p.Longitude) && !math.IsInf(p.Longitude, 0) &&
		p.Latitude >= -90 && p.Latitude <= 90 &&
		p.Longitude >= -180 && p.Longitude <= 180
}

type Result struct {
	Name        string          `json:"name"`
	DisplayName string          `json:"display_name"`
	Category    string          `json:"category,omitempty"`
	Provider    string          `json:"provider"`
	Attribution string          `json:"attribution"`
	Payload     json.RawMessage `json:"payload"`
}

type ManualPlace struct {
	Name     string
	Category string
	Manual   bool
}

type Suggestion struct {
	Name        string
	Category    string
	Provider    string
	Attribution string
	Payload     json.RawMessage
}

type Provider interface {
	Name() string
	Reverse(context.Context, Point) (Result, error)
}

type Cache interface {
	Get(context.Context, string) (Result, bool, error)
	Put(context.Context, string, Result) error
}

type Waiter interface {
	Wait(context.Context) error
}
