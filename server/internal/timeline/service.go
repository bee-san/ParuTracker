package timeline

import (
	"context"
	"regexp"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/auth"
	derivetimeline "github.com/bee-san/ParuTracker/server/internal/derive/timeline"
	"github.com/bee-san/ParuTracker/server/internal/geo"
)

const (
	DefaultLimit = 50
	MaxLimit     = 100
	MaxDayItems  = 500
)

var timezonePattern = regexp.MustCompile(`^[A-Za-z0-9._+-]+(?:/[A-Za-z0-9._+-]+)*$`)

type Service struct {
	repository Repository
}

func NewService(repository Repository) *Service {
	return &Service{repository: repository}
}

func (s *Service) Get(
	ctx context.Context,
	principal auth.Principal,
	subjectUserID string,
	request Request,
) (Response, error) {
	if !validUUID(subjectUserID) || request.Limit < 1 || request.Limit > MaxLimit ||
		len(request.Timezone) < 1 || len(request.Timezone) > 64 ||
		!timezonePattern.MatchString(request.Timezone) {
		return Response{}, ErrValidation
	}
	location, err := time.LoadLocation(request.Timezone)
	if err != nil {
		return Response{}, ErrValidation
	}
	localDate, err := time.ParseInLocation("2006-01-02", request.Date, location)
	if err != nil || localDate.Format("2006-01-02") != request.Date {
		return Response{}, ErrValidation
	}
	dayStart := time.Date(
		localDate.Year(), localDate.Month(), localDate.Day(),
		0, 0, 0, 0, location,
	)
	dayEnd := dayStart.AddDate(0, 0, 1)
	access, err := s.repository.Access(ctx, principal.UserID, subjectUserID)
	if err != nil {
		return Response{}, err
	}
	trackRecords, visitRecords, err := s.repository.LoadDay(
		ctx, subjectUserID, access, dayStart.UTC(), dayEnd.UTC(),
	)
	if err != nil {
		return Response{}, err
	}

	derivedTracks := make([]derivetimeline.Track, 0, len(trackRecords))
	trackByID := make(map[string]TrackRecord, len(trackRecords))
	for _, record := range trackRecords {
		trackByID[record.Track.ID] = record
		derivedTracks = append(derivedTracks, derivetimeline.Track{
			ID: record.Track.ID, StartedAt: record.Track.StartedAt, EndedAt: record.Track.EndedAt,
			Distance: geo.Meters(record.Track.DistanceM),
		})
	}
	derivedVisits := make([]derivetimeline.Visit, 0, len(visitRecords))
	visitByID := make(map[string]VisitRecord, len(visitRecords))
	for _, record := range visitRecords {
		visitByID[record.Visit.ID] = record
		placeID := ""
		if record.Visit.PlaceID != nil {
			placeID = *record.Visit.PlaceID
		}
		name := ""
		if record.Visit.Name != nil {
			name = *record.Visit.Name
		}
		derivedVisits = append(derivedVisits, derivetimeline.Visit{
			ID: record.Visit.ID, PlaceID: placeID, PlaceName: name,
			Confirmed: record.Visit.Status == "confirmed",
			StartedAt: record.Visit.StartedAt, EndedAt: record.Visit.EndedAt,
			Center: record.Visit.Center,
		})
	}
	day, err := derivetimeline.Assemble(localDate, location, derivedTracks, derivedVisits)
	if err != nil {
		return Response{}, ErrValidation
	}

	allItems := make([]Item, 0, len(day.Items))
	for _, derived := range day.Items {
		switch derived.Kind {
		case "track":
			record, ok := trackByID[derived.CanonicalID]
			if !ok {
				continue
			}
			track := record.Track
			allItems = append(allItems, Item{
				Type: "journey", StartedAt: derived.StartedAt.UTC(), EndedAt: derived.EndedAt.UTC(),
				Track: &track,
			})
		case "visit":
			record, ok := visitByID[derived.CanonicalID]
			if !ok {
				continue
			}
			visit := record.Visit
			allItems = append(allItems, Item{
				Type: "visit", StartedAt: derived.StartedAt.UTC(), EndedAt: derived.EndedAt.UTC(),
				Visit: &visit,
			})
		}
	}
	if len(allItems) > MaxDayItems {
		allItems = allItems[:MaxDayItems]
	}
	startIndex := 0
	if request.Cursor != nil {
		found := false
		for index, item := range allItems {
			id := itemID(item)
			if item.StartedAt.After(request.Cursor.StartedAt) ||
				(item.StartedAt.Equal(request.Cursor.StartedAt) &&
					(item.Type > request.Cursor.Type ||
						(item.Type == request.Cursor.Type && id > request.Cursor.ID))) {
				startIndex = index
				found = true
				break
			}
		}
		if !found {
			startIndex = len(allItems)
		}
	}
	endIndex := min(len(allItems), startIndex+request.Limit)
	page := allItems[startIndex:endIndex]
	response := Response{
		UserID: subjectUserID, Date: request.Date, Timezone: request.Timezone,
		DayStartedAt: dayStart.UTC(), DayEndedAt: dayEnd.UTC(),
		Summary: Summary{
			DistanceM:          float64(day.Summary.Distance),
			MovingDurationS:    min(86400, int64(day.Summary.MovingDuration)),
			StationaryDuration: min(86400, int64(day.Summary.StationaryDuration)),
			ConfirmedPlaces:    day.Summary.DistinctPlaces,
		},
		Bounds: dayBounds(trackRecords, visitRecords),
		Data:   page,
		Pagination: Pagination{
			HasMore: endIndex < len(allItems),
		},
	}
	if response.Data == nil {
		response.Data = []Item{}
	}
	if response.Pagination.HasMore {
		last := response.Data[len(response.Data)-1]
		cursor := encodeCursor(
			subjectUserID, request.Date, request.Timezone,
			last.StartedAt, last.Type, itemID(last),
		)
		response.Pagination.NextCursor = &cursor
	}
	return response, nil
}

func itemID(item Item) string {
	if item.Track != nil {
		return item.Track.ID
	}
	if item.Visit != nil {
		return item.Visit.ID
	}
	return ""
}

func dayBounds(trackRecords []TrackRecord, visitRecords []VisitRecord) *Bounds {
	var result *Bounds
	include := func(west, south, east, north float64) {
		if result == nil {
			result = &Bounds{West: west, South: south, East: east, North: north}
			return
		}
		result.West = min(result.West, west)
		result.South = min(result.South, south)
		result.East = max(result.East, east)
		result.North = max(result.North, north)
	}
	for _, record := range trackRecords {
		if record.PresentationBounds != nil {
			bounds := record.PresentationBounds
			include(bounds.West, bounds.South, bounds.East, bounds.North)
		}
	}
	for _, record := range visitRecords {
		center := record.Visit.Center
		if center.Validate() == nil {
			include(float64(center.Longitude), float64(center.Latitude),
				float64(center.Longitude), float64(center.Latitude))
		}
	}
	return result
}
