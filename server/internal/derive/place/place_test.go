package place

import (
	"testing"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/geo"
)

func TestMatchVisitPrioritizesManualExactMatch(t *testing.T) {
	visit := Visit{Center: geo.Point{Latitude: 52}, SuggestedName: "Home"}
	places := []Place{
		{ID: "near-geocoder", Center: geo.Point{Latitude: 52}, Radius: 50, Source: "geocoder"},
		{ID: "manual", Name: "home", Center: geo.Point{Latitude: 52, Longitude: .0002}, Radius: 50, Source: "manual"},
	}
	got, ok := MatchVisit(visit, places)
	if !ok || got.Place.ID != "manual" {
		t.Fatalf("unexpected match: %#v, %t", got, ok)
	}
}

func TestRecurringSuggestionAndNoSilentSchool(t *testing.T) {
	base := time.Date(2026, 4, 6, 9, 0, 0, 0, time.UTC)
	visits := []Visit{
		{ID: "a", Center: geo.Point{Latitude: 52}, StartedAt: base, EndedAt: base.Add(4 * time.Hour)},
		{ID: "b", Center: geo.Point{Latitude: 52, Longitude: .0001}, StartedAt: base.AddDate(0, 0, 1), EndedAt: base.AddDate(0, 0, 1).Add(4 * time.Hour)},
		{ID: "c", Center: geo.Point{Latitude: 52, Longitude: -.0001}, StartedAt: base.AddDate(0, 0, 2), EndedAt: base.AddDate(0, 0, 2).Add(4 * time.Hour)},
	}
	got := Suggest(visits, DefaultClusterConfig(), time.UTC, nil)
	if len(got) != 1 || got[0].VisitCount != 3 || got[0].Category != "work" ||
		got[0].Category == "school" || got[0].AlgorithmVersion != AlgorithmVersion {
		t.Fatalf("unexpected suggestions: %#v", got)
	}
}

func TestLongDwellCanSuggestBeforeThreeVisits(t *testing.T) {
	base := time.Date(2026, 4, 6, 6, 0, 0, 0, time.UTC)
	visits := []Visit{
		{ID: "a", Center: geo.Point{Latitude: 52}, StartedAt: base, EndedAt: base.Add(7 * time.Hour)},
		{ID: "b", Center: geo.Point{Latitude: 52, Longitude: .0001}, StartedAt: base.AddDate(0, 0, 1), EndedAt: base.AddDate(0, 0, 1).Add(7 * time.Hour)},
	}
	got := Suggest(visits, DefaultClusterConfig(), time.UTC, nil)
	if len(got) != 1 || got[0].VisitCount != 2 || got[0].TotalDwell != 14*time.Hour {
		t.Fatalf("long-dwell recurring place not suggested: %#v", got)
	}
}

func TestHomeAcrossLocalOvernightsAndConfirmedHomeExcludesWork(t *testing.T) {
	location, err := time.LoadLocation("America/New_York")
	if err != nil {
		t.Fatal(err)
	}
	var visits []Visit
	for day := 1; day <= 3; day++ {
		start := time.Date(2026, 4, day, 22, 0, 0, 0, location)
		visits = append(visits, Visit{ID: string(rune('a' + day)), Center: geo.Point{Latitude: 40}, StartedAt: start, EndedAt: start.Add(7 * time.Hour)})
	}
	category, confidence := CategoryHeuristic(visits, location, nil, visits[0].Center)
	if category != "home" || confidence <= .5 {
		t.Fatalf("category = %q %.2f", category, confidence)
	}
}

func TestManualFieldsSurviveRegeneration(t *testing.T) {
	edited := time.Now()
	existing := Place{ID: "p", Name: "My Place", Category: "other", Radius: 25, Source: "manual", ManuallyEditedAt: edited}
	generated := Place{ID: "new", Name: "Geocoder", Category: "work", Radius: 100, Source: "geocoder"}
	got := PreserveManual(existing, generated)
	if got.ID != "p" || got.Name != "My Place" || got.Category != "other" || got.Radius != 25 || got.Source != "manual" {
		t.Fatalf("manual data overwritten: %#v", got)
	}
}
