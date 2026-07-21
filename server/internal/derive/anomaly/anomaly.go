// Package anomaly marks suspect samples without removing or changing source data.
package anomaly

import (
	"sort"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/derive/model"
	"github.com/bee-san/ParuTracker/server/internal/geo"
)

const AlgorithmVersion = "anomaly-v1"

type Reason string

const (
	ReasonNullIsland       Reason = "null_island"
	ReasonPoorAccuracy     Reason = "poor_accuracy"
	ReasonTimestamp        Reason = "impossible_timestamp"
	ReasonTeleportSandwich Reason = "impossible_speed_sandwich"
)

type Config struct {
	MaxAccuracy       geo.Meters
	EarliestTimestamp time.Time
	MaxFutureSkew     time.Duration
	MaxSpeed          geo.MetersPerSecond
	OuterMaxSpeed     geo.MetersPerSecond
}

func DefaultConfig() Config {
	return Config{
		MaxAccuracy:       100,
		EarliestTimestamp: time.Date(2000, 1, 1, 0, 0, 0, 0, time.UTC),
		MaxFutureSkew:     10 * time.Minute,
		MaxSpeed:          100,
		OuterMaxSpeed:     70,
	}
}

type Finding struct {
	SampleID   string
	Reason     Reason
	Confidence float64
	Metrics    map[string]float64
}

type Mark struct {
	Sample           model.Sample
	Excluded         bool
	Findings         []Finding
	Source           model.Source
	AlgorithmVersion string
}

func MarkSamples(samples []model.Sample, cfg Config) []Mark {
	marks := make([]Mark, len(samples))
	for i, sample := range samples {
		marks[i].Sample = sample
		marks[i].Source = model.SourceDerived
		marks[i].AlgorithmVersion = AlgorithmVersion
		if sample.Position.Latitude == 0 && sample.Position.Longitude == 0 {
			marks[i].add(ReasonNullIsland, nil)
		}
		if sample.Accuracy < 0 || sample.Accuracy > cfg.MaxAccuracy {
			marks[i].add(ReasonPoorAccuracy, map[string]float64{
				"accuracy_m":     float64(sample.Accuracy),
				"max_accuracy_m": float64(cfg.MaxAccuracy),
			})
		}
		if sample.CapturedAt.Before(cfg.EarliestTimestamp) ||
			(!sample.ReceivedAt.IsZero() && sample.CapturedAt.After(sample.ReceivedAt.Add(cfg.MaxFutureSkew))) {
			marks[i].add(ReasonTimestamp, map[string]float64{
				"future_skew_s": sample.CapturedAt.Sub(sample.ReceivedAt).Seconds(),
			})
		}
	}

	order := make([]int, len(samples))
	for i := range order {
		order[i] = i
	}
	sort.SliceStable(order, func(i, j int) bool {
		a, b := samples[order[i]], samples[order[j]]
		if a.DeviceID != b.DeviceID {
			return a.DeviceID < b.DeviceID
		}
		if !a.CapturedAt.Equal(b.CapturedAt) {
			return a.CapturedAt.Before(b.CapturedAt)
		}
		return a.ID < b.ID
	})
	for i := 1; i+1 < len(order); i++ {
		ai, bi, ci := order[i-1], order[i], order[i+1]
		a, b, c := samples[ai], samples[bi], samples[ci]
		if a.DeviceID != b.DeviceID || b.DeviceID != c.DeviceID ||
			marks[ai].Excluded || marks[bi].Excluded || marks[ci].Excluded {
			continue
		}
		ab := legSpeed(a, b)
		bc := legSpeed(b, c)
		ac := legSpeed(a, c)
		if ab > cfg.MaxSpeed && bc > cfg.MaxSpeed && ac <= cfg.OuterMaxSpeed {
			marks[bi].add(ReasonTeleportSandwich, map[string]float64{
				"inbound_speed_mps":  float64(ab),
				"outbound_speed_mps": float64(bc),
				"outer_speed_mps":    float64(ac),
			})
		}
	}
	return marks
}

func legSpeed(a, b model.Sample) geo.MetersPerSecond {
	seconds := b.CapturedAt.Sub(a.CapturedAt).Seconds()
	if seconds <= 0 {
		return 0
	}
	return geo.Speed(geo.Distance(a.Position, b.Position), geo.Seconds(seconds))
}

func (m *Mark) add(reason Reason, metrics map[string]float64) {
	m.Excluded = true
	m.Findings = append(m.Findings, Finding{
		SampleID: m.Sample.ID, Reason: reason, Confidence: 1, Metrics: metrics,
	})
}
