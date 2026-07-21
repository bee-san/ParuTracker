// Package geo contains deterministic, database-independent geospatial primitives.
package geo

import (
	"errors"
	"math"
)

const (
	// AlgorithmVersion changes when distance semantics change.
	AlgorithmVersion = "geo-haversine-v1"
	earthRadiusM     = 6371008.8
)

type (
	Meters          float64
	Seconds         float64
	MetersPerSecond float64
	Degrees         float64
)

type Point struct {
	Latitude  Degrees `json:"latitude"`
	Longitude Degrees `json:"longitude"`
}

var ErrInvalidPoint = errors.New("latitude or longitude is not finite or is out of range")

func (p Point) Validate() error {
	if !finite(float64(p.Latitude)) || !finite(float64(p.Longitude)) ||
		p.Latitude < -90 || p.Latitude > 90 || p.Longitude < -180 || p.Longitude > 180 {
		return ErrInvalidPoint
	}
	return nil
}

// Distance returns the great-circle distance on the IUGG mean-radius sphere.
func Distance(a, b Point) Meters {
	if a == b {
		return 0
	}
	lat1 := radians(float64(a.Latitude))
	lat2 := radians(float64(b.Latitude))
	dLat := lat2 - lat1
	dLon := radians(float64(b.Longitude - a.Longitude))
	sinLat := math.Sin(dLat / 2)
	sinLon := math.Sin(dLon / 2)
	h := sinLat*sinLat + math.Cos(lat1)*math.Cos(lat2)*sinLon*sinLon
	h = math.Min(1, math.Max(0, h))
	return Meters(2 * earthRadiusM * math.Asin(math.Sqrt(h)))
}

func Speed(distance Meters, elapsed Seconds) MetersPerSecond {
	if elapsed <= 0 {
		return 0
	}
	return MetersPerSecond(distance / Meters(elapsed))
}

func WeightedCentroid(points []WeightedPoint) Point {
	var x, y, z, total float64
	for _, item := range points {
		if item.Weight <= 0 || item.Point.Validate() != nil {
			continue
		}
		lat := radians(float64(item.Point.Latitude))
		lon := radians(float64(item.Point.Longitude))
		x += item.Weight * math.Cos(lat) * math.Cos(lon)
		y += item.Weight * math.Cos(lat) * math.Sin(lon)
		z += item.Weight * math.Sin(lat)
		total += item.Weight
	}
	if total == 0 {
		return Point{}
	}
	lon := math.Atan2(y, x)
	hyp := math.Hypot(x, y)
	lat := math.Atan2(z, hyp)
	return Point{Latitude: Degrees(lat * 180 / math.Pi), Longitude: Degrees(lon * 180 / math.Pi)}
}

type WeightedPoint struct {
	Point  Point
	Weight float64
}

func radians(v float64) float64 { return v * math.Pi / 180 }
func finite(v float64) bool     { return !math.IsNaN(v) && !math.IsInf(v, 0) }
