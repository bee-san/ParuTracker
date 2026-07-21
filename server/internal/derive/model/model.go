// Package model defines immutable inputs and shared derivation values.
package model

import (
	"time"

	"github.com/bee-san/ParuTracker/server/internal/geo"
)

type Activity string

const (
	ActivityUnknown    Activity = "unknown"
	ActivityStationary Activity = "stationary"
	ActivityWalking    Activity = "walking"
	ActivityRunning    Activity = "running"
	ActivityCycling    Activity = "cycling"
	ActivityDriving    Activity = "driving"
)

type Source string

const (
	SourceDerived Source = "derived"
	SourceClient  Source = "client"
	SourceFused   Source = "fused"
	SourceManual  Source = "manual"
)

// Sample is copied by derivations; source observations are never mutated.
type Sample struct {
	ID                 string
	DeviceID           string
	CapturedAt         time.Time
	ReceivedAt         time.Time
	Position           geo.Point
	Accuracy           geo.Meters
	ReportedSpeed      *geo.MetersPerSecond
	ClientActivity     Activity
	ActivityConfidence float64
	ActivitySource     Source
	Excluded           bool
	LongVisitBoundary  bool
}

type Confidence struct {
	Overall    float64
	Components map[string]float64
}

func ClampConfidence(v float64) float64 {
	if v < 0 {
		return 0
	}
	if v > 1 {
		return 1
	}
	return v
}
