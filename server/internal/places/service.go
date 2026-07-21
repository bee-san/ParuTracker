package places

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"math"
	"strings"
	"unicode/utf8"

	"github.com/bee-san/ParuTracker/server/internal/auth"
)

const (
	DefaultLimit = 50
	MaxLimit     = 100
)

var validCategories = map[string]bool{
	"home": true, "work": true, "school": true, "family": true,
	"food": true, "shopping": true, "recreation": true, "travel": true, "other": true,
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
	request ListRequest,
) (List, error) {
	if request.Limit < 1 || request.Limit > MaxLimit ||
		(request.Category != "" && !validCategories[request.Category]) ||
		(request.Cursor != nil && !validUUID(request.Cursor.ID)) {
		return List{}, ErrValidation
	}
	request.Limit++
	rows, err := s.repository.List(ctx, principal.UserID, request)
	if err != nil {
		return List{}, err
	}
	result := List{Data: rows}
	if len(result.Data) >= request.Limit {
		result.Data = result.Data[:request.Limit-1]
		result.Pagination.HasMore = true
	}
	if result.Pagination.HasMore {
		last := result.Data[len(result.Data)-1]
		cursor := encodeCursor(request.Category, last.Name, last.ID)
		result.Pagination.NextCursor = &cursor
	}
	if result.Data == nil {
		result.Data = []Place{}
	}
	return result, nil
}

func (s *Service) Create(
	ctx context.Context,
	principal auth.Principal,
	input CreateInput,
	idempotencyKey string,
) (Place, error) {
	input = normalize(input)
	if !validInput(input) || !validIdempotencyKey(idempotencyKey) {
		return Place{}, ErrValidation
	}
	payload, _ := json.Marshal(input)
	sum := sha256.Sum256(payload)
	return s.repository.Create(ctx, principal, input, idempotencyKey, hex.EncodeToString(sum[:]))
}

func (s *Service) Get(
	ctx context.Context,
	principal auth.Principal,
	placeID string,
) (Place, error) {
	if !validUUID(placeID) {
		return Place{}, ErrValidation
	}
	return s.repository.Get(ctx, principal.UserID, placeID)
}

func (s *Service) Update(
	ctx context.Context,
	principal auth.Principal,
	placeID string,
	patch Patch,
) (Place, error) {
	if !validUUID(placeID) || (!patch.SetName && !patch.SetCategory && !patch.SetCenter && !patch.SetRadiusM) {
		return Place{}, ErrValidation
	}
	current, err := s.repository.Get(ctx, principal.UserID, placeID)
	if err != nil {
		return Place{}, err
	}
	input := CreateInput{
		Name: current.Name, Category: current.Category,
		Center: current.Center, RadiusM: current.RadiusM,
	}
	if patch.SetName {
		input.Name = patch.Name
	}
	if patch.SetCategory {
		input.Category = patch.Category
	}
	if patch.SetCenter {
		input.Center = patch.Center
	}
	if patch.SetRadiusM {
		input.RadiusM = patch.RadiusM
	}
	input = normalize(input)
	if !validInput(input) {
		return Place{}, ErrValidation
	}
	return s.repository.Update(ctx, principal, placeID, input)
}

func (s *Service) Delete(
	ctx context.Context,
	principal auth.Principal,
	placeID string,
	idempotencyKey string,
) error {
	if !validUUID(placeID) || !validIdempotencyKey(idempotencyKey) {
		return ErrValidation
	}
	return s.repository.Delete(ctx, principal, placeID, idempotencyKey)
}

func normalize(input CreateInput) CreateInput {
	input.Name = strings.TrimSpace(input.Name)
	input.Category = strings.TrimSpace(input.Category)
	return input
}

func validInput(input CreateInput) bool {
	nameLength := utf8.RuneCountInString(input.Name)
	return nameLength >= 1 && nameLength <= 120 &&
		validCategories[input.Category] && input.Center.Validate() == nil &&
		finite(input.RadiusM) && input.RadiusM >= 5 && input.RadiusM <= 5000
}

func finite(value float64) bool {
	return !math.IsNaN(value) && !math.IsInf(value, 0)
}
