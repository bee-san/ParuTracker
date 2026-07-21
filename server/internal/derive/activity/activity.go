// Package activity smooths speed evidence and produces explainable activity segments.
package activity

import (
	"crypto/sha256"
	"encoding/hex"
	"sort"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/derive/model"
	"github.com/bee-san/ParuTracker/server/internal/geo"
)

const AlgorithmVersion = "activity-v1"

type SpeedInterval struct {
	Start      time.Time
	End        time.Time
	Speed      geo.MetersPerSecond
	Confidence float64
}

type Evidence struct {
	Start      time.Time
	End        time.Time
	Activity   model.Activity
	Confidence float64
	Source     model.Source
}

type Segment struct {
	ID               string
	TrackID          string
	StartedAt        time.Time
	EndedAt          time.Time
	Activity         model.Activity
	OriginalActivity model.Activity
	Confidence       float64
	Source           model.Source
	AlgorithmVersion string
}

type Config struct {
	MedianSamples       int
	MedianTimeWindow    time.Duration
	MinimumSegment      time.Duration
	MinimumClientWeight float64
}

func DefaultConfig() Config {
	return Config{
		MedianSamples:       5,
		MedianTimeWindow:    5 * time.Minute,
		MinimumSegment:      time.Minute,
		MinimumClientWeight: .5,
	}
}

func PairwiseSpeeds(samples []model.Sample) []SpeedInterval {
	if len(samples) < 2 {
		return nil
	}
	result := make([]SpeedInterval, 0, len(samples)-1)
	for i := 1; i < len(samples); i++ {
		elapsed := samples[i].CapturedAt.Sub(samples[i-1].CapturedAt)
		if elapsed <= 0 {
			continue
		}
		distance := geo.Distance(samples[i-1].Position, samples[i].Position)
		confidence := 1.0
		uncertainty := samples[i-1].Accuracy + samples[i].Accuracy
		if uncertainty > 0 {
			confidence = model.ClampConfidence(float64(distance) / float64(distance+uncertainty))
		}
		result = append(result, SpeedInterval{
			Start: samples[i-1].CapturedAt, End: samples[i].CapturedAt,
			Speed: geo.Speed(distance, geo.Seconds(elapsed.Seconds())), Confidence: confidence,
		})
	}
	return result
}

func MedianSmooth(values []SpeedInterval, sampleWindow int, timeWindow time.Duration) []SpeedInterval {
	if sampleWindow < 1 {
		sampleWindow = 1
	}
	result := append([]SpeedInterval(nil), values...)
	half := sampleWindow / 2
	for i := range values {
		window := make([]float64, 0, sampleWindow)
		for j := max(0, i-half); j <= min(len(values)-1, i+half); j++ {
			if timeWindow > 0 && absDuration(midpoint(values[i]).Sub(midpoint(values[j]))) > timeWindow/2 {
				continue
			}
			window = append(window, float64(values[j].Speed))
		}
		sort.Float64s(window)
		if len(window) > 0 {
			result[i].Speed = geo.MetersPerSecond(window[len(window)/2])
		}
	}
	return result
}

func Classify(speed geo.MetersPerSecond) (model.Activity, float64) {
	switch {
	case speed < 0:
		return model.ActivityUnknown, 0
	case speed < .5:
		return model.ActivityStationary, .9
	case speed <= 2.2:
		return model.ActivityWalking, .85
	case speed <= 3.3:
		return model.ActivityRunning, .58
	case speed < 7:
		return model.ActivityCycling, .52
	default:
		return model.ActivityDriving, minFloat(.95, .65+float64(speed-7)/40)
	}
}

func Derive(trackID string, samples []model.Sample, client []Evidence, cfg Config) []Segment {
	speeds := MedianSmooth(PairwiseSpeeds(samples), cfg.MedianSamples, cfg.MedianTimeWindow)
	raw := make([]Segment, 0, len(speeds))
	for _, interval := range speeds {
		mode, confidence := Classify(interval.Speed)
		confidence *= interval.Confidence
		source := model.SourceDerived
		if evidence, ok := strongestEvidence(interval.Start, interval.End, client); ok {
			clientWeight := model.ClampConfidence(evidence.Confidence) * overlapFraction(interval.Start, interval.End, evidence.Start, evidence.End)
			if clientWeight >= cfg.MinimumClientWeight {
				if evidence.Activity == mode {
					confidence = 1 - (1-confidence)*(1-clientWeight)
				} else if clientWeight > confidence {
					mode, confidence = evidence.Activity, clientWeight
				}
				source = model.SourceFused
			}
		}
		raw = append(raw, Segment{
			TrackID: trackID, StartedAt: interval.Start, EndedAt: interval.End,
			Activity: mode, Confidence: model.ClampConfidence(confidence), Source: source,
			AlgorithmVersion: AlgorithmVersion,
		})
	}
	return stabilize(merge(raw), cfg.MinimumSegment)
}

func ApplyCorrections(segments []Segment, corrections map[string]model.Activity) []Segment {
	result := append([]Segment(nil), segments...)
	for i := range result {
		result[i].OriginalActivity = result[i].Activity
		if corrected, ok := corrections[result[i].ID]; ok {
			result[i].Activity = corrected
			result[i].Confidence = 1
			result[i].Source = model.SourceManual
		}
	}
	return result
}

func stabilize(segments []Segment, minimum time.Duration) []Segment {
	if minimum <= 0 {
		return assignIDs(merge(segments))
	}
	for len(segments) > 1 {
		short := -1
		for i := range segments {
			if segments[i].EndedAt.Sub(segments[i].StartedAt) < minimum {
				short = i
				break
			}
		}
		if short < 0 {
			break
		}
		target := short - 1
		if target < 0 || (short+1 < len(segments) && segments[short+1].Confidence > segments[target].Confidence) {
			target = short + 1
		}
		if target < 0 || target >= len(segments) {
			break
		}
		segments[short].Activity = segments[target].Activity
		segments[short].Source = model.SourceFused
		segments[short].Confidence = minFloat(segments[short].Confidence, segments[target].Confidence)
		segments = merge(segments)
	}
	return assignIDs(segments)
}

func merge(segments []Segment) []Segment {
	if len(segments) == 0 {
		return nil
	}
	result := []Segment{segments[0]}
	for _, segment := range segments[1:] {
		last := &result[len(result)-1]
		if last.Activity == segment.Activity && last.EndedAt.Equal(segment.StartedAt) {
			d1 := last.EndedAt.Sub(last.StartedAt).Seconds()
			d2 := segment.EndedAt.Sub(segment.StartedAt).Seconds()
			if d1+d2 > 0 {
				last.Confidence = (last.Confidence*d1 + segment.Confidence*d2) / (d1 + d2)
			}
			last.EndedAt = segment.EndedAt
			if last.Source != segment.Source {
				last.Source = model.SourceFused
			}
			continue
		}
		result = append(result, segment)
	}
	return result
}

func assignIDs(segments []Segment) []Segment {
	for i := range segments {
		sum := sha256.Sum256([]byte(segments[i].TrackID + "\x00" +
			segments[i].StartedAt.UTC().Format(time.RFC3339Nano) + "\x00" +
			segments[i].EndedAt.UTC().Format(time.RFC3339Nano)))
		segments[i].ID = hex.EncodeToString(sum[:12])
	}
	return segments
}

func strongestEvidence(start, end time.Time, evidence []Evidence) (Evidence, bool) {
	var best Evidence
	bestWeight := 0.0
	for _, item := range evidence {
		weight := model.ClampConfidence(item.Confidence) * overlapFraction(start, end, item.Start, item.End)
		if weight > bestWeight {
			best, bestWeight = item, weight
		}
	}
	return best, bestWeight > 0
}

func overlapFraction(aStart, aEnd, bStart, bEnd time.Time) float64 {
	start, end := aStart, aEnd
	if bStart.After(start) {
		start = bStart
	}
	if bEnd.Before(end) {
		end = bEnd
	}
	if !end.After(start) || !aEnd.After(aStart) {
		return 0
	}
	return end.Sub(start).Seconds() / aEnd.Sub(aStart).Seconds()
}

func midpoint(v SpeedInterval) time.Time { return v.Start.Add(v.End.Sub(v.Start) / 2) }
func absDuration(v time.Duration) time.Duration {
	if v < 0 {
		return -v
	}
	return v
}
func minFloat(a, b float64) float64 {
	if a < b {
		return a
	}
	return b
}
