package geocode

import (
	"context"
	"errors"
	"strconv"
	"strings"
)

type Service struct {
	provider Provider
	cache    Cache
	limiter  Waiter
}

func Disabled() *Service {
	return &Service{}
}

func NewService(provider Provider, cache Cache, limiter Waiter) *Service {
	return &Service{provider: provider, cache: cache, limiter: limiter}
}

func (s *Service) Enabled() bool {
	return s != nil && s.provider != nil
}

func (s *Service) Attribution() string {
	if !s.Enabled() {
		return ""
	}
	type attributor interface {
		Attribution() string
	}
	if provider, ok := s.provider.(attributor); ok {
		return provider.Attribution()
	}
	return ""
}

func (s *Service) Reverse(ctx context.Context, point Point) (Result, error) {
	if !point.valid() {
		return Result{}, ErrInvalid
	}
	if !s.Enabled() {
		return Result{}, ErrDisabled
	}
	key := cacheKey(s.provider.Name(), point)
	if s.cache != nil {
		result, found, err := s.cache.Get(ctx, key)
		if err != nil {
			return Result{}, safeContextError(ctx, ErrCache)
		}
		if found {
			return result, nil
		}
	}
	if s.limiter != nil {
		if err := s.limiter.Wait(ctx); err != nil {
			return Result{}, safeProviderError(ctx, err, ErrRateLimit)
		}
	}
	result, err := s.provider.Reverse(ctx, point)
	if err != nil {
		return Result{}, safeProviderError(ctx, err, ErrUpstream)
	}
	if strings.TrimSpace(result.Provider) == "" {
		result.Provider = s.provider.Name()
	}
	if strings.TrimSpace(result.Attribution) == "" {
		result.Attribution = s.Attribution()
	}
	if s.cache != nil {
		if err := s.cache.Put(ctx, key, result); err != nil {
			return Result{}, safeContextError(ctx, ErrCache)
		}
	}
	return result, nil
}

// Suggest preserves manually edited fields without contacting an external
// provider. Non-manual existing values also win over provider suggestions.
func (s *Service) Suggest(
	ctx context.Context,
	point Point,
	existing ManualPlace,
) (Suggestion, error) {
	if existing.Manual {
		return Suggestion{
			Name: existing.Name, Category: existing.Category, Provider: "manual",
		}, nil
	}
	result, err := s.Reverse(ctx, point)
	if err != nil {
		return Suggestion{}, err
	}
	name, category := result.Name, result.Category
	if strings.TrimSpace(existing.Name) != "" {
		name = existing.Name
	}
	if strings.TrimSpace(existing.Category) != "" {
		category = existing.Category
	}
	return Suggestion{
		Name: name, Category: category, Provider: result.Provider,
		Attribution: result.Attribution,
		Payload:     append([]byte(nil), result.Payload...),
	}, nil
}

func cacheKey(provider string, point Point) string {
	return provider + ":" +
		strconv.FormatFloat(point.Latitude, 'f', 5, 64) + ":" +
		strconv.FormatFloat(point.Longitude, 'f', 5, 64)
}

func safeProviderError(ctx context.Context, err, fallback error) error {
	switch {
	case errors.Is(err, ErrInvalid):
		return safeContextError(ctx, ErrInvalid)
	case errors.Is(err, ErrNoResult):
		return safeContextError(ctx, ErrNoResult)
	case errors.Is(err, ErrRateLimit):
		return safeContextError(ctx, ErrRateLimit)
	case errors.Is(err, ErrDisabled):
		return safeContextError(ctx, ErrDisabled)
	case errors.Is(err, ErrCache):
		return safeContextError(ctx, ErrCache)
	default:
		return safeContextError(ctx, fallback)
	}
}

func safeContextError(ctx context.Context, kind error) error {
	if err := ctx.Err(); err != nil {
		return errors.Join(kind, err)
	}
	return kind
}
