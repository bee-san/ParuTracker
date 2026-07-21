package auth

import (
	"context"
	"crypto/subtle"
	"errors"
	"fmt"
	"strings"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/platform/ratelimit"
)

type Service struct {
	repository Repository
	now        func() time.Time
	limiter    DeviceLimiter
}

type DeviceLimiter interface {
	Allow(string, time.Time) ratelimit.Decision
}

type Option func(*Service)

func WithDeviceLimiter(limiter DeviceLimiter) Option {
	return func(service *Service) {
		service.limiter = limiter
	}
}

func NewService(repository Repository, options ...Option) *Service {
	limiter, err := ratelimit.New(ratelimit.DefaultConfig())
	if err != nil {
		panic(err)
	}
	service := &Service{
		repository: repository,
		now:        func() time.Time { return time.Now().UTC() },
		limiter:    limiter,
	}
	for _, option := range options {
		if option != nil {
			option(service)
		}
	}
	return service
}

func (s *Service) CreateEnrollment(
	ctx context.Context,
	displayName, timezone string,
	ttl time.Duration,
) (Enrollment, error) {
	displayName = strings.TrimSpace(displayName)
	timezone = strings.TrimSpace(timezone)
	if displayName == "" || len(displayName) > 80 || !validTimezone(timezone) ||
		ttl < time.Minute || ttl > 24*time.Hour {
		return Enrollment{}, ErrValidation
	}
	code, hash, err := newEnrollmentCode()
	if err != nil {
		return Enrollment{}, fmt.Errorf("generate enrollment code: %w", err)
	}
	expiresAt := s.now().Add(ttl)
	userID, err := s.repository.CreateEnrollment(ctx, displayName, timezone, hash, expiresAt)
	if err != nil {
		return Enrollment{}, err
	}
	return Enrollment{Code: code, UserID: userID, ExpiresAt: expiresAt}, nil
}

type ExchangeInput struct {
	Code       string
	DeviceName string
	Platform   string
	AppVersion string
}

type ExchangeOutput struct {
	Token     string
	Principal Principal
	Device    Device
}

func (s *Service) Exchange(ctx context.Context, input ExchangeInput) (ExchangeOutput, error) {
	input.Code = strings.TrimSpace(input.Code)
	input.DeviceName = strings.TrimSpace(input.DeviceName)
	input.Platform = strings.ToLower(strings.TrimSpace(input.Platform))
	input.AppVersion = strings.TrimSpace(input.AppVersion)
	if !validCredential(input.Code, enrollmentCodePrefix, enrollmentCodeBytes) ||
		input.DeviceName == "" || len(input.DeviceName) > 80 ||
		input.Platform != "android" ||
		input.AppVersion == "" || len(input.AppVersion) > 64 {
		return ExchangeOutput{}, ErrValidation
	}
	token, hash, prefix, err := newDeviceToken()
	if err != nil {
		return ExchangeOutput{}, fmt.Errorf("generate device token: %w", err)
	}
	result, err := s.repository.ExchangeEnrollment(ctx, ExchangeParams{
		Code: input.Code, DeviceName: input.DeviceName, Platform: input.Platform,
		AppVersion: input.AppVersion, TokenHash: hash, TokenPrefix: prefix,
	})
	if err != nil {
		return ExchangeOutput{}, err
	}
	return ExchangeOutput{Token: token, Principal: result.Principal, Device: result.Device}, nil
}

func (s *Service) Authenticate(ctx context.Context, token string) (Principal, error) {
	prefix, err := tokenLookupPrefix(token)
	if err != nil {
		return Principal{}, ErrInvalidToken
	}
	candidates, err := s.repository.TokenCandidates(ctx, prefix)
	if err != nil {
		return Principal{}, err
	}
	actual := credentialHash(token)
	for _, candidate := range candidates {
		if len(candidate.TokenHash) != len(actual) ||
			subtle.ConstantTimeCompare(candidate.TokenHash, actual[:]) != 1 {
			continue
		}
		if candidate.DisabledAt != nil {
			return Principal{}, ErrDisabledUser
		}
		if candidate.RevokedAt != nil {
			return Principal{}, ErrRevokedToken
		}
		now := s.now()
		if s.limiter != nil {
			decision := s.limiter.Allow(candidate.Principal.DeviceID, now)
			if !decision.Allowed {
				return Principal{}, &RateLimitError{RetryAfter: decision.RetryAfter}
			}
		}
		if err := s.repository.TouchDevice(ctx, candidate.Principal.DeviceID, now); err != nil {
			return Principal{}, err
		}
		return candidate.Principal, nil
	}
	return Principal{}, ErrInvalidToken
}

func (s *Service) Me(ctx context.Context, principal Principal) (Me, error) {
	return s.repository.GetMe(ctx, principal.UserID, principal.DeviceID)
}

func (s *Service) Devices(ctx context.Context, principal Principal) ([]Device, error) {
	return s.repository.ListDevices(ctx, principal.UserID, principal.DeviceID)
}

func (s *Service) UpdateMe(
	ctx context.Context,
	principal Principal,
	displayName, timezone *string,
) (Me, error) {
	if displayName == nil && timezone == nil {
		return Me{}, ErrValidation
	}
	if displayName != nil {
		value := strings.TrimSpace(*displayName)
		if value == "" || len(value) > 80 {
			return Me{}, ErrValidation
		}
		displayName = &value
	}
	if timezone != nil {
		value := strings.TrimSpace(*timezone)
		if !validTimezone(value) {
			return Me{}, ErrValidation
		}
		timezone = &value
	}
	return s.repository.UpdateMe(
		ctx, principal.UserID, principal.DeviceID, displayName, timezone,
	)
}

func (s *Service) RevokeDevice(ctx context.Context, principal Principal, targetDeviceID string) error {
	targetDeviceID = strings.TrimSpace(targetDeviceID)
	if !validUUID(targetDeviceID) {
		return ErrNotFound
	}
	return s.repository.RevokeDevice(ctx, principal.UserID, principal.DeviceID, targetDeviceID)
}

func IsAuthenticationError(err error) bool {
	return errors.Is(err, ErrInvalidToken) ||
		errors.Is(err, ErrRevokedToken) ||
		errors.Is(err, ErrDisabledUser)
}

func validTimezone(value string) bool {
	if value == "" || len(value) > 64 {
		return false
	}
	_, err := time.LoadLocation(value)
	return err == nil
}
