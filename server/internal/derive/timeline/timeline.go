// Package timeline assembles presentation-only local-day shares of canonical data.
package timeline

import (
	"errors"
	"sort"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/derive/model"
	"github.com/bee-san/ParuTracker/server/internal/geo"
)

const AlgorithmVersion = "timeline-v1"

type ActivitySegment struct {
	ID         string
	StartedAt  time.Time
	EndedAt    time.Time
	Activity   model.Activity
	Confidence float64
	Source     model.Source
}

type Track struct {
	ID        string
	StartedAt time.Time
	EndedAt   time.Time
	Distance  geo.Meters
	Path      []geo.Point
	Segments  []ActivitySegment
}

type Visit struct {
	ID        string
	PlaceID   string
	PlaceName string
	Confirmed bool
	StartedAt time.Time
	EndedAt   time.Time
	Center    geo.Point
}

type SegmentShare struct {
	SegmentID  string
	StartedAt  time.Time
	EndedAt    time.Time
	Activity   model.Activity
	Confidence float64
	Source     model.Source
}

type Item struct {
	PresentationID  string
	CanonicalID     string
	Kind            string
	StartedAt       time.Time
	EndedAt         time.Time
	ContinuesBefore bool
	ContinuesAfter  bool
	Distance        geo.Meters
	PlaceID         string
	PlaceName       string
	Confirmed       bool
	Segments        []SegmentShare
	Path            []geo.Point
}

type Bounds struct {
	South geo.Degrees
	West  geo.Degrees
	North geo.Degrees
	East  geo.Degrees
	Valid bool
}

type Summary struct {
	Distance           geo.Meters
	MovingDuration     geo.Seconds
	StationaryDuration geo.Seconds
	DistinctPlaces     int
}

type Day struct {
	LocalDate        string
	Timezone         string
	DayStartedAt     time.Time
	DayEndedAt       time.Time
	Items            []Item
	Summary          Summary
	Bounds           Bounds
	AlgorithmVersion string
}

var ErrInvalidTimezone = errors.New("timeline location is required")

func Assemble(localDate time.Time, location *time.Location, tracks []Track, visits []Visit) (Day, error) {
	if location == nil {
		return Day{}, ErrInvalidTimezone
	}
	local := localDate.In(location)
	start := time.Date(local.Year(), local.Month(), local.Day(), 0, 0, 0, 0, location)
	end := start.AddDate(0, 0, 1)
	result := Day{
		LocalDate: start.Format("2006-01-02"), Timezone: location.String(),
		DayStartedAt: start, DayEndedAt: end, AlgorithmVersion: AlgorithmVersion,
	}
	for _, track := range tracks {
		shareStart, shareEnd, ok := clip(track.StartedAt, track.EndedAt, start, end)
		if !ok {
			continue
		}
		fraction := durationFraction(track.StartedAt, track.EndedAt, shareStart, shareEnd)
		item := Item{
			PresentationID: track.ID + "@" + result.LocalDate, CanonicalID: track.ID, Kind: "track",
			StartedAt: shareStart, EndedAt: shareEnd,
			ContinuesBefore: track.StartedAt.Before(start), ContinuesAfter: track.EndedAt.After(end),
			Distance: geo.Meters(float64(track.Distance) * fraction), Path: append([]geo.Point(nil), track.Path...),
		}
		for _, segment := range track.Segments {
			segmentStart, segmentEnd, segmentOK := clip(segment.StartedAt, segment.EndedAt, start, end)
			if segmentOK {
				item.Segments = append(item.Segments, SegmentShare{
					SegmentID: segment.ID, StartedAt: segmentStart, EndedAt: segmentEnd,
					Activity: segment.Activity, Confidence: segment.Confidence, Source: segment.Source,
				})
			}
		}
		result.Items = append(result.Items, item)
		result.Summary.Distance += item.Distance
		for _, segment := range item.Segments {
			seconds := geo.Seconds(segment.EndedAt.Sub(segment.StartedAt).Seconds())
			if segment.Activity == model.ActivityStationary {
				result.Summary.StationaryDuration += seconds
			} else {
				result.Summary.MovingDuration += seconds
			}
		}
		if len(item.Segments) == 0 {
			result.Summary.MovingDuration += geo.Seconds(item.EndedAt.Sub(item.StartedAt).Seconds())
		}
		for _, point := range item.Path {
			result.Bounds.include(point)
		}
	}
	distinct := map[string]bool{}
	for _, visit := range visits {
		shareStart, shareEnd, ok := clip(visit.StartedAt, visit.EndedAt, start, end)
		if !ok {
			continue
		}
		item := Item{
			PresentationID: visit.ID + "@" + result.LocalDate, CanonicalID: visit.ID, Kind: "visit",
			StartedAt: shareStart, EndedAt: shareEnd,
			ContinuesBefore: visit.StartedAt.Before(start), ContinuesAfter: visit.EndedAt.After(end),
			PlaceID: visit.PlaceID, PlaceName: visit.PlaceName, Confirmed: visit.Confirmed,
		}
		result.Items = append(result.Items, item)
		result.Summary.StationaryDuration += geo.Seconds(shareEnd.Sub(shareStart).Seconds())
		result.Bounds.include(visit.Center)
		if visit.Confirmed && visit.PlaceID != "" {
			distinct[visit.PlaceID] = true
		}
	}
	result.Summary.DistinctPlaces = len(distinct)
	sort.SliceStable(result.Items, func(i, j int) bool {
		if !result.Items[i].StartedAt.Equal(result.Items[j].StartedAt) {
			return result.Items[i].StartedAt.Before(result.Items[j].StartedAt)
		}
		if result.Items[i].Kind != result.Items[j].Kind {
			return result.Items[i].Kind < result.Items[j].Kind
		}
		return result.Items[i].CanonicalID < result.Items[j].CanonicalID
	})
	return result, nil
}

func clip(itemStart, itemEnd, dayStart, dayEnd time.Time) (time.Time, time.Time, bool) {
	if !itemEnd.After(dayStart) || !itemStart.Before(dayEnd) || !itemEnd.After(itemStart) {
		return time.Time{}, time.Time{}, false
	}
	if itemStart.Before(dayStart) {
		itemStart = dayStart
	}
	if itemEnd.After(dayEnd) {
		itemEnd = dayEnd
	}
	return itemStart, itemEnd, true
}

func durationFraction(start, end, shareStart, shareEnd time.Time) float64 {
	total := end.Sub(start)
	if total <= 0 {
		return 0
	}
	return shareEnd.Sub(shareStart).Seconds() / total.Seconds()
}

func (b *Bounds) include(point geo.Point) {
	if point.Validate() != nil {
		return
	}
	if !b.Valid {
		b.South, b.North = point.Latitude, point.Latitude
		b.West, b.East = point.Longitude, point.Longitude
		b.Valid = true
		return
	}
	if point.Latitude < b.South {
		b.South = point.Latitude
	}
	if point.Latitude > b.North {
		b.North = point.Latitude
	}
	if point.Longitude < b.West {
		b.West = point.Longitude
	}
	if point.Longitude > b.East {
		b.East = point.Longitude
	}
}
