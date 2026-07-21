package visits

import (
	"context"
	"math"
	"strings"
	"unicode/utf8"

	"github.com/bee-san/ParuTracker/server/internal/auth"
)

var validStatuses = map[string]bool{
	"suggested": true,
	"confirmed": true,
	"declined":  true,
}

type Service struct {
	repository Repository
}

func NewService(repository Repository) *Service {
	return &Service{repository: repository}
}

func (s *Service) Get(
	ctx context.Context,
	principal auth.Principal,
	visitID string,
) (Visit, error) {
	if !validUUID(visitID) {
		return Visit{}, ErrValidation
	}
	return s.repository.Get(ctx, principal.UserID, visitID)
}

func (s *Service) Review(
	ctx context.Context,
	principal auth.Principal,
	visitID string,
	review Review,
) (Visit, error) {
	if !validUUID(visitID) ||
		(!review.SetStatus && !review.SetName && !review.SetPlaceID &&
			!review.SetApplyPlaceToSimilar) {
		return Visit{}, ErrValidation
	}
	if review.SetStatus {
		review.Status = strings.TrimSpace(review.Status)
		if !validStatuses[review.Status] {
			return Visit{}, ErrValidation
		}
	}
	if review.SetName && review.Name != nil {
		trimmed := strings.TrimSpace(*review.Name)
		length := utf8.RuneCountInString(trimmed)
		if length < 1 || length > 120 {
			return Visit{}, ErrValidation
		}
		review.Name = &trimmed
	}
	if review.SetPlaceID && review.PlaceID != nil && !validUUID(*review.PlaceID) {
		return Visit{}, ErrValidation
	}
	return s.repository.Review(ctx, principal, visitID, review)
}

func confidenceFactors(confidence float64) []ConfidenceFactor {
	if math.IsNaN(confidence) || math.IsInf(confidence, 0) {
		confidence = 0
	}
	confidence = max(0, min(1, confidence))
	return []ConfidenceFactor{{Name: "dwell", Score: confidence}}
}
