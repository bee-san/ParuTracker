package anomaly

import (
	"encoding/json"
	"os"
	"path/filepath"
	"testing"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/derive/model"
	"github.com/bee-san/ParuTracker/server/internal/geo"
)

type anomalyFixture struct {
	Samples []struct {
		ID         string   `json:"id"`
		CapturedAt string   `json:"captured_at"`
		ReceivedAt string   `json:"received_at"`
		Latitude   float64  `json:"latitude"`
		Longitude  float64  `json:"longitude"`
		AccuracyM  float64  `json:"accuracy_m"`
		Reasons    []Reason `json:"reasons"`
	} `json:"samples"`
}

func TestAnomalyGoldenFixture(t *testing.T) {
	data, err := os.ReadFile(filepath.Join("testdata", "anomalies.json"))
	if err != nil {
		t.Fatal(err)
	}
	var fixture anomalyFixture
	if err := json.Unmarshal(data, &fixture); err != nil {
		t.Fatal(err)
	}
	samples := make([]model.Sample, len(fixture.Samples))
	for i, item := range fixture.Samples {
		captured, err := time.Parse(time.RFC3339, item.CapturedAt)
		if err != nil {
			t.Fatal(err)
		}
		received, err := time.Parse(time.RFC3339, item.ReceivedAt)
		if err != nil {
			t.Fatal(err)
		}
		samples[i] = model.Sample{
			ID: item.ID, DeviceID: "fixture", CapturedAt: captured, ReceivedAt: received,
			Position: geo.Point{Latitude: geo.Degrees(item.Latitude), Longitude: geo.Degrees(item.Longitude)},
			Accuracy: geo.Meters(item.AccuracyM),
		}
	}
	got := MarkSamples(samples, DefaultConfig())
	for i, mark := range got {
		reasons := make(map[Reason]bool, len(mark.Findings))
		for _, finding := range mark.Findings {
			reasons[finding.Reason] = true
		}
		for _, expected := range fixture.Samples[i].Reasons {
			if !reasons[expected] {
				t.Errorf("%s: missing %q in %#v", mark.Sample.ID, expected, mark.Findings)
			}
		}
		if len(reasons) != len(fixture.Samples[i].Reasons) {
			t.Errorf("%s: got reasons %#v, want %#v", mark.Sample.ID, reasons, fixture.Samples[i].Reasons)
		}
	}
}

func TestMarkSamplesReasonsAndSourcePreservation(t *testing.T) {
	base := time.Date(2026, 1, 2, 12, 0, 0, 0, time.UTC)
	samples := []model.Sample{
		{ID: "null", DeviceID: "d", CapturedAt: base, ReceivedAt: base, Position: geo.Point{}, Accuracy: 5},
		{ID: "poor", DeviceID: "d", CapturedAt: base.Add(time.Minute), ReceivedAt: base.Add(time.Minute), Position: geo.Point{Latitude: 1}, Accuracy: 101},
		{ID: "future", DeviceID: "d", CapturedAt: base.Add(time.Hour), ReceivedAt: base, Position: geo.Point{Latitude: 1}, Accuracy: 5},
	}
	got := MarkSamples(samples, DefaultConfig())
	for i := range got {
		if !got[i].Excluded || got[i].Sample.ID != samples[i].ID ||
			got[i].Sample.CapturedAt != samples[i].CapturedAt || got[i].Sample.Position != samples[i].Position {
			t.Fatalf("mark %d did not preserve and mark source: %#v", i, got[i])
		}
	}
}

func TestTeleportSandwichButNotValidFastTravel(t *testing.T) {
	base := time.Date(2026, 1, 2, 12, 0, 0, 0, time.UTC)
	point := func(id string, minute int, lon float64) model.Sample {
		at := base.Add(time.Duration(minute) * time.Minute)
		return model.Sample{ID: id, DeviceID: "d", CapturedAt: at, ReceivedAt: at, Position: geo.Point{Latitude: 52, Longitude: geo.Degrees(lon)}, Accuracy: 5}
	}
	teleport := MarkSamples([]model.Sample{
		point("a", 0, 0), point("bad", 1, 1), point("c", 2, .0001),
	}, DefaultConfig())
	if !has(teleport[1], ReasonTeleportSandwich) {
		t.Fatalf("middle sample not marked: %#v", teleport)
	}
	fast := MarkSamples([]model.Sample{
		point("a", 0, 0), point("b", 60, 1), point("c", 120, 2),
	}, DefaultConfig())
	if has(fast[1], ReasonTeleportSandwich) {
		t.Fatal("coherent fast travel was marked as a sandwich")
	}
}

func has(mark Mark, reason Reason) bool {
	for _, finding := range mark.Findings {
		if finding.Reason == reason {
			return true
		}
	}
	return false
}
