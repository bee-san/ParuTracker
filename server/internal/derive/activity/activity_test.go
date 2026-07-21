package activity

import (
	"encoding/json"
	"os"
	"path/filepath"
	"testing"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/derive/model"
	"github.com/bee-san/ParuTracker/server/internal/geo"
)

func TestMedianSmoothingRejectsSingleSpike(t *testing.T) {
	base := time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)
	values := []SpeedInterval{
		{Start: base, End: base.Add(time.Minute), Speed: 1},
		{Start: base.Add(time.Minute), End: base.Add(2 * time.Minute), Speed: 100},
		{Start: base.Add(2 * time.Minute), End: base.Add(3 * time.Minute), Speed: 1},
	}
	got := MedianSmooth(values, 3, 10*time.Minute)
	if got[1].Speed != 1 {
		t.Fatalf("median speed = %v, want 1", got[1].Speed)
	}
}

func TestFusionHysteresisMergeAndManualCorrection(t *testing.T) {
	base := time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)
	samples := straightSamples(base, []float64{0, .0008, .0016, .0100, .0024, .0032})
	client := []Evidence{{
		Start: base, End: base.Add(5 * time.Minute), Activity: model.ActivityWalking,
		Confidence: .95, Source: model.SourceClient,
	}}
	got := Derive("track", samples, client, DefaultConfig())
	if len(got) != 1 || got[0].Activity != model.ActivityWalking || got[0].Source != model.SourceFused {
		t.Fatalf("unexpected fused segments: %#v", got)
	}
	corrected := ApplyCorrections(got, map[string]model.Activity{got[0].ID: model.ActivityCycling})
	if corrected[0].Activity != model.ActivityCycling || corrected[0].OriginalActivity != model.ActivityWalking ||
		corrected[0].Source != model.SourceManual || got[0].Activity != model.ActivityWalking {
		t.Fatalf("manual overlay failed or mutated source: %#v / %#v", got, corrected)
	}
	for i := 1; i < len(got); i++ {
		if got[i-1].EndedAt.After(got[i].StartedAt) {
			t.Fatalf("activity segments overlap: %#v", got)
		}
	}
}

type qualityFixture struct {
	MinimumPrecision float64       `json:"minimum_precision"`
	MinimumRecall    float64       `json:"minimum_recall"`
	Cases            []qualityCase `json:"cases"`
}

type qualityCase struct {
	Name      string    `json:"name"`
	SpeedsMPS []float64 `json:"speeds_mps"`
	Walking   bool      `json:"walking"`
}

func TestWalkingVsNotQualityReportFixture(t *testing.T) {
	data, err := os.ReadFile(filepath.Join("testdata", "walking_quality.json"))
	if err != nil {
		t.Fatal(err)
	}
	var fixture qualityFixture
	if err := json.Unmarshal(data, &fixture); err != nil {
		t.Fatal(err)
	}
	var tp, fp, tn, fn int
	for _, item := range fixture.Cases {
		values := make([]SpeedInterval, len(item.SpeedsMPS))
		for i, speed := range item.SpeedsMPS {
			values[i] = SpeedInterval{Start: time.Unix(int64(i*60), 0), End: time.Unix(int64((i+1)*60), 0), Speed: geo.MetersPerSecond(speed)}
		}
		smoothed := MedianSmooth(values, 5, 10*time.Minute)
		walkingVotes := 0
		for _, value := range smoothed {
			mode, _ := Classify(value.Speed)
			if mode == model.ActivityWalking {
				walkingVotes++
			}
		}
		predicted := walkingVotes*2 >= len(smoothed)
		switch {
		case predicted && item.Walking:
			tp++
		case predicted:
			fp++
		case item.Walking:
			fn++
		default:
			tn++
		}
		t.Logf("%s: labelled_walking=%t predicted_walking=%t", item.Name, item.Walking, predicted)
	}
	precision := float64(tp) / float64(tp+fp)
	recall := float64(tp) / float64(tp+fn)
	t.Logf("walking-vs-not report: TP=%d FP=%d TN=%d FN=%d precision=%.3f recall=%.3f", tp, fp, tn, fn, precision, recall)
	if precision < fixture.MinimumPrecision || recall < fixture.MinimumRecall {
		t.Fatalf("quality gate failed: precision %.3f/%.3f recall %.3f/%.3f", precision, fixture.MinimumPrecision, recall, fixture.MinimumRecall)
	}
}

func straightSamples(base time.Time, longitudes []float64) []model.Sample {
	result := make([]model.Sample, len(longitudes))
	for i, lon := range longitudes {
		result[i] = model.Sample{
			ID: string(rune('a' + i)), DeviceID: "d", CapturedAt: base.Add(time.Duration(i) * time.Minute),
			Position: geo.Point{Latitude: 52, Longitude: geo.Degrees(lon)}, Accuracy: 3,
		}
	}
	return result
}
