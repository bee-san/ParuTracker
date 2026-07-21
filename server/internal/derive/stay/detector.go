// Package stay detects bounded stationary dwell periods with a deterministic sweep.
package stay

import (
	"sort"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/derive/model"
	"github.com/bee-san/ParuTracker/server/internal/geo"
)

const AlgorithmVersion = "stay-v1"

type Config struct {
	Radius             geo.Meters
	MinimumDwell       time.Duration
	MinimumPoints      int
	MaximumGap         time.Duration
	DriftCapMultiplier float64
	ReentryGap         time.Duration
	ReentryDistance    geo.Meters
	MaximumAccuracy    geo.Meters
	StationarySpeed    geo.MetersPerSecond
}

func DefaultConfig() Config {
	return Config{
		Radius: 75, MinimumDwell: 10 * time.Minute, MinimumPoints: 3,
		MaximumGap: 15 * time.Minute, DriftCapMultiplier: 1.5,
		ReentryGap: 10 * time.Minute, ReentryDistance: 75,
		MaximumAccuracy: 100, StationarySpeed: .5,
	}
}

type Visit struct {
	StartedAt        time.Time
	EndedAt          time.Time
	Center           geo.Point
	Radius           geo.Meters
	SampleIDs        []string
	Status           string
	Confidence       model.Confidence
	Source           model.Source
	AlgorithmVersion string
}

func Detect(samples []model.Sample, cfg Config) []Visit {
	points := eligible(samples, cfg)
	if len(points) == 0 {
		return nil
	}
	var visits []Visit
	candidate := []model.Sample{points[0]}
	highSpeedRun := 0
	for _, point := range points[1:] {
		last := candidate[len(candidate)-1]
		elapsed := point.CapturedAt.Sub(last.CapturedAt)
		measuredSpeed := geo.MetersPerSecond(0)
		if elapsed > 0 {
			measuredSpeed = geo.Speed(geo.Distance(last.Position, point.Position), geo.Seconds(elapsed.Seconds()))
		}
		reportedMoving := point.ReportedSpeed != nil && *point.ReportedSpeed > cfg.StationarySpeed
		if reportedMoving || measuredSpeed > cfg.StationarySpeed {
			highSpeedRun++
		} else {
			highSpeedRun = 0
		}
		hardBreak := elapsed > cfg.MaximumGap || highSpeedRun >= 2
		if !hardBreak && accepts(candidate, point, cfg) {
			candidate = append(candidate, point)
			continue
		}
		if visit, ok := finish(candidate, cfg); ok {
			visits = append(visits, visit)
		}
		candidate = []model.Sample{point}
		highSpeedRun = 0
	}
	if visit, ok := finish(candidate, cfg); ok {
		visits = append(visits, visit)
	}
	return MergeReentries(visits, cfg)
}

func eligible(samples []model.Sample, cfg Config) []model.Sample {
	result := make([]model.Sample, 0, len(samples))
	for _, sample := range samples {
		if sample.Excluded || sample.Accuracy < 0 || sample.Accuracy > cfg.MaximumAccuracy ||
			sample.Position.Validate() != nil {
			continue
		}
		result = append(result, sample)
	}
	sort.SliceStable(result, func(i, j int) bool {
		if !result[i].CapturedAt.Equal(result[j].CapturedAt) {
			return result[i].CapturedAt.Before(result[j].CapturedAt)
		}
		return result[i].ID < result[j].ID
	})
	return result
}

func accepts(candidate []model.Sample, next model.Sample, cfg Config) bool {
	center := centroid(candidate)
	if geo.Distance(center, next.Position) > cfg.Radius {
		return false
	}
	proposed := append(append([]model.Sample(nil), candidate...), next)
	return geo.Distance(candidate[0].Position, centroid(proposed)) <=
		geo.Meters(cfg.DriftCapMultiplier*float64(cfg.Radius))
}

func finish(candidate []model.Sample, cfg Config) (Visit, bool) {
	if len(candidate) < cfg.MinimumPoints ||
		candidate[len(candidate)-1].CapturedAt.Sub(candidate[0].CapturedAt) < cfg.MinimumDwell {
		return Visit{}, false
	}
	center := centroid(candidate)
	var radius geo.Meters
	var accuracy float64
	ids := make([]string, len(candidate))
	for i, sample := range candidate {
		ids[i] = sample.ID
		radius = maxMeters(radius, geo.Distance(center, sample.Position))
		accuracy += float64(sample.Accuracy)
	}
	dwellScore := model.ClampConfidence(candidate[len(candidate)-1].CapturedAt.Sub(candidate[0].CapturedAt).Seconds() / (2 * cfg.MinimumDwell.Seconds()))
	pointScore := model.ClampConfidence(float64(len(candidate)) / float64(cfg.MinimumPoints*2))
	compactness := model.ClampConfidence(1 - float64(radius)/(float64(cfg.Radius)*1.5))
	accuracyScore := model.ClampConfidence(1 - accuracy/float64(len(candidate))/float64(cfg.MaximumAccuracy))
	components := map[string]float64{
		"dwell": dwellScore, "points": pointScore, "compactness": compactness, "accuracy": accuracyScore,
	}
	return Visit{
		StartedAt: candidate[0].CapturedAt, EndedAt: candidate[len(candidate)-1].CapturedAt,
		Center: center, Radius: radius, SampleIDs: ids, Status: "suggested",
		Confidence: model.Confidence{
			Overall:    (dwellScore + pointScore + compactness + accuracyScore) / 4,
			Components: components,
		},
		Source:           model.SourceDerived,
		AlgorithmVersion: AlgorithmVersion,
	}, true
}

func MergeReentries(visits []Visit, cfg Config) []Visit {
	if len(visits) < 2 {
		return append([]Visit(nil), visits...)
	}
	result := []Visit{visits[0]}
	for _, visit := range visits[1:] {
		last := &result[len(result)-1]
		if visit.StartedAt.Sub(last.EndedAt) <= cfg.ReentryGap &&
			geo.Distance(last.Center, visit.Center) <= cfg.ReentryDistance {
			lastCenter := last.Center
			lastRadius := last.Radius
			total := float64(len(last.SampleIDs) + len(visit.SampleIDs))
			last.Center = geo.WeightedCentroid([]geo.WeightedPoint{
				{Point: last.Center, Weight: float64(len(last.SampleIDs))},
				{Point: visit.Center, Weight: float64(len(visit.SampleIDs))},
			})
			last.EndedAt = visit.EndedAt
			last.SampleIDs = append(last.SampleIDs, visit.SampleIDs...)
			last.Radius = maxMeters(
				lastRadius+geo.Distance(lastCenter, last.Center),
				visit.Radius+geo.Distance(visit.Center, last.Center),
			)
			last.Confidence.Overall =
				(last.Confidence.Overall*float64(len(last.SampleIDs)-len(visit.SampleIDs)) +
					visit.Confidence.Overall*float64(len(visit.SampleIDs))) / total
			for name, value := range visit.Confidence.Components {
				if last.Confidence.Components == nil {
					last.Confidence.Components = map[string]float64{}
				}
				previous := last.Confidence.Components[name]
				last.Confidence.Components[name] =
					(previous*float64(len(last.SampleIDs)-len(visit.SampleIDs)) +
						value*float64(len(visit.SampleIDs))) / total
			}
			continue
		}
		result = append(result, visit)
	}
	return result
}

func centroid(samples []model.Sample) geo.Point {
	points := make([]geo.WeightedPoint, len(samples))
	for i, sample := range samples {
		points[i] = geo.WeightedPoint{Point: sample.Position, Weight: 1}
	}
	return geo.WeightedCentroid(points)
}

func maxMeters(a, b geo.Meters) geo.Meters {
	if a > b {
		return a
	}
	return b
}
