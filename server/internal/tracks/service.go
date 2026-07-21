package tracks

import (
	"context"
	"math"
	"strings"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/auth"
)

const (
	DefaultLimit = 50
	MaxLimit     = 100
	MaxRange     = 31 * 24 * time.Hour
)

var validActivities = map[string]bool{
	"stationary": true,
	"walking":    true,
	"running":    true,
	"cycling":    true,
	"driving":    true,
	"unknown":    true,
}

type Service struct {
	repository Repository
}

func NewService(repository Repository) *Service {
	return &Service{repository: repository}
}

func (s *Service) List(
	ctx context.Context,
	principal auth.Principal,
	subjectUserID string,
	request PageRequest,
) (List, error) {
	if !validUUID(subjectUserID) || request.From.IsZero() || request.To.IsZero() ||
		!request.To.After(request.From) || request.To.Sub(request.From) > MaxRange ||
		request.Limit < 1 || request.Limit > MaxLimit ||
		(request.Cursor != nil && (!validUUID(request.Cursor.ID) || request.Cursor.StartedAt.IsZero())) {
		return List{}, ErrValidation
	}
	access, err := s.repository.Access(ctx, principal.UserID, subjectUserID)
	if err != nil {
		return List{}, err
	}
	rows, err := s.repository.List(ctx, subjectUserID, access, PageRequest{
		From: request.From, To: request.To, Cursor: request.Cursor, Limit: request.Limit + 1,
	})
	if err != nil {
		return List{}, err
	}
	result := List{Data: rows, Pagination: Pagination{}}
	if len(result.Data) > request.Limit {
		result.Data = result.Data[:request.Limit]
		result.Pagination.HasMore = true
	}
	if result.Pagination.HasMore {
		last := result.Data[len(result.Data)-1]
		cursor := encodeCursor(
			"tracks", subjectUserID, request.From, request.To, last.StartedAt, last.ID,
		)
		result.Pagination.NextCursor = &cursor
	}
	if result.Data == nil {
		result.Data = []Summary{}
	}
	return result, nil
}

func (s *Service) Get(
	ctx context.Context,
	principal auth.Principal,
	trackID string,
) (Detail, error) {
	if !validUUID(trackID) {
		return Detail{}, ErrValidation
	}
	access, ownerID, err := s.trackAccess(ctx, principal.UserID, trackID)
	if err != nil {
		return Detail{}, err
	}
	return s.repository.Get(ctx, trackID, ownerID, access)
}

func (s *Service) GeoJSON(
	ctx context.Context,
	principal auth.Principal,
	trackID string,
	maxPoints int,
) (FeatureCollection, error) {
	if !validUUID(trackID) || maxPoints < 2 || maxPoints > 10000 {
		return FeatureCollection{}, ErrValidation
	}
	access, ownerID, err := s.trackAccess(ctx, principal.UserID, trackID)
	if err != nil {
		return FeatureCollection{}, err
	}
	return s.repository.GeoJSON(ctx, trackID, ownerID, access, maxPoints)
}

func (s *Service) CorrectActivity(
	ctx context.Context,
	principal auth.Principal,
	segmentID string,
	activity string,
) (Segment, error) {
	activity = strings.TrimSpace(activity)
	if !validUUID(segmentID) || !validActivities[activity] {
		return Segment{}, ErrValidation
	}
	return s.repository.CorrectActivity(ctx, principal, segmentID, activity)
}

func (s *Service) RevertActivity(
	ctx context.Context,
	principal auth.Principal,
	segmentID string,
) (Segment, error) {
	if !validUUID(segmentID) {
		return Segment{}, ErrValidation
	}
	return s.repository.RevertActivity(ctx, principal, segmentID)
}

func (s *Service) trackAccess(
	ctx context.Context,
	viewerID string,
	trackID string,
) (Access, string, error) {
	ownerID, err := trackOwner(ctx, s.repository, viewerID, trackID)
	if err != nil {
		return Access{}, "", err
	}
	access, err := s.repository.Access(ctx, viewerID, ownerID)
	if err != nil {
		if err == ErrForbidden {
			return Access{}, "", ErrNotFound
		}
		return Access{}, "", err
	}
	return access, ownerID, nil
}

func trackOwner(ctx context.Context, repository Repository, _ string, trackID string) (string, error) {
	return repository.TrackOwner(ctx, trackID)
}

func clippedMetric(value float64, originalStart, originalEnd, clippedStart, clippedEnd time.Time) float64 {
	total := originalEnd.Sub(originalStart).Seconds()
	if total <= 0 {
		return 0
	}
	return value * clippedEnd.Sub(clippedStart).Seconds() / total
}

func finite(value float64) bool {
	return !math.IsNaN(value) && !math.IsInf(value, 0)
}
