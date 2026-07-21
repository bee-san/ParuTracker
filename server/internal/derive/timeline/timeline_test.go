package timeline

import (
	"testing"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/derive/model"
	"github.com/bee-san/ParuTracker/server/internal/geo"
)

func TestMidnightTrackSharesKeepCanonicalTrack(t *testing.T) {
	location, err := time.LoadLocation("Europe/London")
	if err != nil {
		t.Fatal(err)
	}
	start := time.Date(2026, 6, 1, 23, 30, 0, 0, location)
	tracks := []Track{{
		ID: "track", StartedAt: start, EndedAt: start.Add(time.Hour), Distance: 1000,
		Path:     []geo.Point{{Latitude: 51}, {Latitude: 51.1}},
		Segments: []ActivitySegment{{ID: "s", StartedAt: start, EndedAt: start.Add(time.Hour), Activity: model.ActivityWalking}},
	}}
	first, err := Assemble(start, location, tracks, nil)
	if err != nil {
		t.Fatal(err)
	}
	second, err := Assemble(start.AddDate(0, 0, 1), location, tracks, nil)
	if err != nil {
		t.Fatal(err)
	}
	if len(first.Items) != 1 || len(second.Items) != 1 ||
		first.Items[0].CanonicalID != "track" || second.Items[0].CanonicalID != "track" ||
		first.Items[0].Distance != 500 || second.Items[0].Distance != 500 ||
		!first.Items[0].ContinuesAfter || !second.Items[0].ContinuesBefore {
		t.Fatalf("unexpected shares:\n%#v\n%#v", first.Items, second.Items)
	}
	if tracks[0].StartedAt != start || tracks[0].Distance != 1000 {
		t.Fatal("canonical track was mutated")
	}
}

func TestDSTLocalDayDurations(t *testing.T) {
	location, err := time.LoadLocation("America/New_York")
	if err != nil {
		t.Fatal(err)
	}
	spring, err := Assemble(time.Date(2026, 3, 8, 12, 0, 0, 0, location), location, nil, nil)
	if err != nil {
		t.Fatal(err)
	}
	fall, err := Assemble(time.Date(2026, 11, 1, 12, 0, 0, 0, location), location, nil, nil)
	if err != nil {
		t.Fatal(err)
	}
	if spring.DayEndedAt.Sub(spring.DayStartedAt) != 23*time.Hour {
		t.Fatalf("spring day = %v", spring.DayEndedAt.Sub(spring.DayStartedAt))
	}
	if fall.DayEndedAt.Sub(fall.DayStartedAt) != 25*time.Hour {
		t.Fatalf("fall day = %v", fall.DayEndedAt.Sub(fall.DayStartedAt))
	}
}

func TestInterleaveSummaryBoundsAndDistinctConfirmedPlaces(t *testing.T) {
	location := time.UTC
	base := time.Date(2026, 5, 1, 0, 0, 0, 0, location)
	tracks := []Track{{
		ID: "t", StartedAt: base.Add(2 * time.Hour), EndedAt: base.Add(3 * time.Hour), Distance: 200,
		Path: []geo.Point{{Latitude: 51, Longitude: -1}, {Latitude: 52, Longitude: 1}},
	}}
	visits := []Visit{
		{ID: "v1", PlaceID: "p", Confirmed: true, StartedAt: base.Add(time.Hour), EndedAt: base.Add(2 * time.Hour), Center: geo.Point{Latitude: 50}},
		{ID: "v2", PlaceID: "p", Confirmed: true, StartedAt: base.Add(4 * time.Hour), EndedAt: base.Add(5 * time.Hour), Center: geo.Point{Latitude: 53}},
	}
	got, err := Assemble(base, location, tracks, visits)
	if err != nil {
		t.Fatal(err)
	}
	if len(got.Items) != 3 || got.Items[0].Kind != "visit" || got.Items[1].Kind != "track" ||
		got.Summary.Distance != 200 || got.Summary.MovingDuration != 3600 ||
		got.Summary.StationaryDuration != 7200 || got.Summary.DistinctPlaces != 1 ||
		!got.Bounds.Valid || got.Bounds.South != 50 || got.Bounds.North != 53 {
		t.Fatalf("unexpected day: %#v", got)
	}
}
