// Package track deterministically groups accepted observations into journeys.
package track

import (
	"crypto/sha256"
	"encoding/hex"
	"sort"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/derive/model"
	"github.com/bee-san/ParuTracker/server/internal/geo"
)

const AlgorithmVersion = "track-v1"

type Config struct {
	MaxTimeGap   time.Duration
	MaxJump      geo.Meters
	MaxJumpSpeed geo.MetersPerSecond
}

func DefaultConfig() Config {
	return Config{MaxTimeGap: 10 * time.Minute, MaxJump: 5_000, MaxJumpSpeed: 70}
}

type Boundary string

const (
	BoundaryStart     Boundary = "start"
	BoundaryTimeGap   Boundary = "time_gap"
	BoundaryDevice    Boundary = "device_switch"
	BoundaryJump      Boundary = "implausible_jump"
	BoundaryLongVisit Boundary = "long_visit"
)

type Track struct {
	ID               string
	DeviceID         string
	StartedAt        time.Time
	EndedAt          time.Time
	Samples          []model.Sample
	Distance         geo.Meters
	Duration         geo.Seconds
	StartBoundary    Boundary
	IsJourney        bool
	Confidence       float64
	Source           model.Source
	AlgorithmVersion string
}

func Segment(samples []model.Sample, cfg Config) []Track {
	accepted := make([]model.Sample, 0, len(samples))
	for _, sample := range samples {
		if !sample.Excluded {
			accepted = append(accepted, sample)
		}
	}
	sort.SliceStable(accepted, func(i, j int) bool {
		if !accepted[i].CapturedAt.Equal(accepted[j].CapturedAt) {
			return accepted[i].CapturedAt.Before(accepted[j].CapturedAt)
		}
		if accepted[i].DeviceID != accepted[j].DeviceID {
			return accepted[i].DeviceID < accepted[j].DeviceID
		}
		return accepted[i].ID < accepted[j].ID
	})
	if len(accepted) == 0 {
		return nil
	}

	var tracks []Track
	start := 0
	boundary := BoundaryStart
	for i := 1; i < len(accepted); i++ {
		nextBoundary := splitReason(accepted[i-1], accepted[i], cfg)
		if nextBoundary == "" {
			continue
		}
		tracks = append(tracks, build(accepted[start:i], boundary))
		start, boundary = i, nextBoundary
	}
	tracks = append(tracks, build(accepted[start:], boundary))
	return tracks
}

func splitReason(a, b model.Sample, cfg Config) Boundary {
	if a.DeviceID != b.DeviceID {
		return BoundaryDevice
	}
	if a.LongVisitBoundary || b.LongVisitBoundary {
		return BoundaryLongVisit
	}
	elapsed := b.CapturedAt.Sub(a.CapturedAt)
	if elapsed < 0 || elapsed > cfg.MaxTimeGap {
		return BoundaryTimeGap
	}
	distance := geo.Distance(a.Position, b.Position)
	if distance > cfg.MaxJump ||
		(elapsed > 0 && geo.Speed(distance, geo.Seconds(elapsed.Seconds())) > cfg.MaxJumpSpeed) {
		return BoundaryJump
	}
	return ""
}

func build(samples []model.Sample, boundary Boundary) Track {
	result := Track{
		DeviceID:         samples[0].DeviceID,
		StartedAt:        samples[0].CapturedAt,
		EndedAt:          samples[len(samples)-1].CapturedAt,
		Samples:          append([]model.Sample(nil), samples...),
		StartBoundary:    boundary,
		IsJourney:        len(samples) >= 2,
		Confidence:       1,
		Source:           model.SourceDerived,
		AlgorithmVersion: AlgorithmVersion,
	}
	result.Duration = geo.Seconds(result.EndedAt.Sub(result.StartedAt).Seconds())
	for i := 1; i < len(samples); i++ {
		result.Distance += geo.Distance(samples[i-1].Position, samples[i].Position)
	}
	sum := sha256.Sum256([]byte(samples[0].DeviceID + "\x00" + samples[0].ID + "\x00" + samples[len(samples)-1].ID))
	result.ID = hex.EncodeToString(sum[:12])
	return result
}
