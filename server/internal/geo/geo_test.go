package geo

import (
	"math"
	"testing"
)

func TestDistanceKnownBaselineAndUnits(t *testing.T) {
	a := Point{Latitude: 51.5007, Longitude: -0.1246}
	b := Point{Latitude: 48.8584, Longitude: 2.2945}
	got := Distance(a, b)
	if got < 340_000 || got > 342_000 {
		t.Fatalf("London to Paris = %.0f m, want approximately 341 km", got)
	}
	if gotSpeed := Speed(100, 20); gotSpeed != 5 {
		t.Fatalf("Speed(100 m, 20 s) = %v m/s", gotSpeed)
	}
}

func TestDistanceProperties(t *testing.T) {
	points := []Point{
		{},
		{Latitude: 90, Longitude: 180},
		{Latitude: -33.8688, Longitude: 151.2093},
		{Latitude: 37.7749, Longitude: -122.4194},
	}
	for _, a := range points {
		for _, b := range points {
			ab, ba := Distance(a, b), Distance(b, a)
			if ab < 0 || math.Abs(float64(ab-ba)) > 1e-7 {
				t.Fatalf("distance property failed for %#v and %#v: %v, %v", a, b, ab, ba)
			}
		}
	}
}

func FuzzDistanceProperties(f *testing.F) {
	f.Add(1.0, 2.0, 3.0, 4.0)
	f.Add(-90.0, -180.0, 90.0, 180.0)
	f.Fuzz(func(t *testing.T, lat1, lon1, lat2, lon2 float64) {
		if math.IsNaN(lat1) || math.IsNaN(lon1) || math.IsNaN(lat2) || math.IsNaN(lon2) {
			t.Skip()
		}
		a := Point{Latitude: Degrees(math.Mod(lat1, 90)), Longitude: Degrees(math.Mod(lon1, 180))}
		b := Point{Latitude: Degrees(math.Mod(lat2, 90)), Longitude: Degrees(math.Mod(lon2, 180))}
		ab, ba := Distance(a, b), Distance(b, a)
		if ab < 0 || math.IsNaN(float64(ab)) || math.Abs(float64(ab-ba)) > 1e-6 {
			t.Fatalf("invalid distances: %v, %v", ab, ba)
		}
	})
}
