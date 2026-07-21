package stay

import (
	"testing"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/derive/model"
	"github.com/bee-san/ParuTracker/server/internal/geo"
)

func TestDetectDefaultThresholds(t *testing.T) {
	base := time.Date(2026, 3, 1, 8, 0, 0, 0, time.UTC)
	samples := []model.Sample{
		staySample("a", base, 0),
		staySample("b", base.Add(5*time.Minute), .0001),
		staySample("c", base.Add(10*time.Minute), -.0001),
	}
	got := Detect(samples, DefaultConfig())
	if len(got) != 1 || len(got[0].SampleIDs) != 3 || got[0].Status != "suggested" ||
		got[0].AlgorithmVersion != AlgorithmVersion || got[0].Confidence.Overall <= 0 {
		t.Fatalf("unexpected visits: %#v", got)
	}
}

func TestDriftCapPreventsEndlessSlowWalk(t *testing.T) {
	base := time.Date(2026, 3, 1, 8, 0, 0, 0, time.UTC)
	var samples []model.Sample
	for i := 0; i < 12; i++ {
		samples = append(samples, staySample(string(rune('a'+i)), base.Add(time.Duration(i)*5*time.Minute), float64(i)*.00035))
	}
	got := Detect(samples, DefaultConfig())
	byID := make(map[string]model.Sample, len(samples))
	for _, sample := range samples {
		byID[sample.ID] = sample
	}
	for _, visit := range got {
		if len(visit.SampleIDs) == len(samples) {
			t.Fatal("slow walking was retained as one endless stay")
		}
		origin := byID[visit.SampleIDs[0]].Position
		if geo.Distance(origin, visit.Center) > 1.5*DefaultConfig().Radius {
			t.Fatalf("drifting visit escaped cap: %#v", visit)
		}
	}
}

func TestBriefReentryMergeAndLongGap(t *testing.T) {
	base := time.Date(2026, 3, 1, 8, 0, 0, 0, time.UTC)
	first := Visit{StartedAt: base, EndedAt: base.Add(10 * time.Minute), Center: geo.Point{Latitude: 52}, SampleIDs: []string{"a", "b", "c"}, Confidence: model.Confidence{Overall: .8}}
	second := Visit{StartedAt: base.Add(15 * time.Minute), EndedAt: base.Add(25 * time.Minute), Center: geo.Point{Latitude: 52, Longitude: .0001}, SampleIDs: []string{"d", "e", "f"}, Confidence: model.Confidence{Overall: .9}}
	if got := MergeReentries([]Visit{first, second}, DefaultConfig()); len(got) != 1 || len(got[0].SampleIDs) != 6 {
		t.Fatalf("brief re-entry not merged: %#v", got)
	}
	second.StartedAt = base.Add(30 * time.Minute)
	if got := MergeReentries([]Visit{first, second}, DefaultConfig()); len(got) != 2 {
		t.Fatalf("long gap merged: %#v", got)
	}
}

func TestExcludesPoorAccuracyAndSustainedMovement(t *testing.T) {
	base := time.Date(2026, 3, 1, 8, 0, 0, 0, time.UTC)
	fast := geo.MetersPerSecond(2)
	samples := []model.Sample{
		staySample("a", base, 0),
		staySample("bad", base.Add(5*time.Minute), 0),
		staySample("c", base.Add(10*time.Minute), 0),
		staySample("d", base.Add(15*time.Minute), 0),
	}
	samples[1].Accuracy = 101
	samples[2].ReportedSpeed = &fast
	samples[3].ReportedSpeed = &fast
	if got := Detect(samples, DefaultConfig()); len(got) != 0 {
		t.Fatalf("movement/poor accuracy produced visit: %#v", got)
	}
}

func staySample(id string, at time.Time, lon float64) model.Sample {
	return model.Sample{
		ID: id, CapturedAt: at, Position: geo.Point{Latitude: 52, Longitude: geo.Degrees(lon)}, Accuracy: 5,
	}
}
