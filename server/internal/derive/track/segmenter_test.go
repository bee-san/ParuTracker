package track

import (
	"math"
	"reflect"
	"slices"
	"testing"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/derive/model"
	"github.com/bee-san/ParuTracker/server/internal/geo"
)

func TestSegmentBoundariesAndSingletonVisibility(t *testing.T) {
	base := time.Date(2026, 2, 1, 10, 0, 0, 0, time.UTC)
	samples := []model.Sample{
		sample("a", "phone", base, 0),
		sample("b", "phone", base.Add(time.Minute), .0005),
		sample("c", "phone", base.Add(12*time.Minute), .001),
		sample("d", "watch", base.Add(13*time.Minute), .0015),
	}
	got := Segment(samples, DefaultConfig())
	if len(got) != 3 || !got[0].IsJourney || got[1].IsJourney || got[2].IsJourney {
		t.Fatalf("unexpected tracks: %#v", got)
	}
	if got[1].StartBoundary != BoundaryTimeGap || got[2].StartBoundary != BoundaryDevice {
		t.Fatalf("unexpected boundaries: %q, %q", got[1].StartBoundary, got[2].StartBoundary)
	}
}

func TestSegmentStableForReorderedAndDuplicateTimeInput(t *testing.T) {
	base := time.Date(2026, 2, 1, 10, 0, 0, 0, time.UTC)
	input := []model.Sample{
		sample("c", "phone", base.Add(2*time.Minute), .001),
		sample("a", "phone", base, 0),
		sample("b2", "phone", base.Add(time.Minute), .0006),
		sample("b1", "phone", base.Add(time.Minute), .0005),
	}
	first := Segment(input, DefaultConfig())
	slices.Reverse(input)
	second := Segment(input, DefaultConfig())
	if !reflect.DeepEqual(first, second) {
		t.Fatalf("rerun differs:\n%#v\n%#v", first, second)
	}
	for i := 1; i < len(first); i++ {
		if first[i-1].EndedAt.After(first[i].StartedAt) {
			t.Fatalf("tracks overlap: %#v and %#v", first[i-1], first[i])
		}
	}
}

func TestLateDataOverlapIncludesNeighbors(t *testing.T) {
	base := time.Date(2026, 2, 1, 10, 0, 0, 0, time.UTC)
	late := sample("late", "phone", base, 0)
	window, ok := WindowForLateData([]model.Sample{late}, 10*time.Minute)
	if !ok || window.ReadStart != base.Add(-10*time.Minute) || window.ReadEnd != base.Add(10*time.Minute) {
		t.Fatalf("unexpected window: %#v", window)
	}
	all := []model.Sample{
		sample("before", "phone", base.Add(-11*time.Minute), 0),
		late,
		sample("after", "phone", base.Add(9*time.Minute), .001),
	}
	got := SelectWindow(all, window)
	if len(got) != 2 || got[0].ID != "late" || got[1].ID != "after" {
		t.Fatalf("selected %#v", got)
	}
}

func sample(id, device string, at time.Time, lon float64) model.Sample {
	return model.Sample{
		ID: id, DeviceID: device, CapturedAt: at,
		Position: geo.Point{Latitude: 52, Longitude: geo.Degrees(lon)},
	}
}

func FuzzSegmentReprocessingDeterminism(f *testing.F) {
	f.Add(0.0, .0001, .0002, int64(60))
	f.Add(-10.0, 10.0, -10.0, int64(900))
	f.Fuzz(func(t *testing.T, lonA, lonB, lonC float64, spacingSeconds int64) {
		if math.IsNaN(lonA) || math.IsNaN(lonB) || math.IsNaN(lonC) {
			t.Skip()
		}
		normalize := func(value float64) float64 { return math.Mod(value, 180) }
		if spacingSeconds < 0 {
			spacingSeconds = -spacingSeconds
		}
		spacingSeconds %= 3600
		base := time.Unix(1_700_000_000, 0)
		input := []model.Sample{
			sample("a", "d", base, normalize(lonA)),
			sample("b", "d", base.Add(time.Duration(spacingSeconds)*time.Second), normalize(lonB)),
			sample("c", "d", base.Add(time.Duration(spacingSeconds*2)*time.Second), normalize(lonC)),
		}
		first := Segment(input, DefaultConfig())
		slices.Reverse(input)
		second := Segment(input, DefaultConfig())
		if !reflect.DeepEqual(first, second) {
			t.Fatalf("non-deterministic result: %#v / %#v", first, second)
		}
	})
}
