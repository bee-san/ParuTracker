package auth

import (
	"context"
	"errors"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/platform/ratelimit"
)

type fakeRepository struct {
	createdHash []byte
	exchanged   ExchangeParams
	candidates  []TokenCandidate
	touchErr    error
}

func (f *fakeRepository) CreateEnrollment(_ context.Context, _, _ string, hash []byte, _ time.Time) (string, error) {
	f.createdHash = append([]byte(nil), hash...)
	return "user-1", nil
}

func (f *fakeRepository) ExchangeEnrollment(_ context.Context, params ExchangeParams) (ExchangeResult, error) {
	f.exchanged = params
	return ExchangeResult{
		Principal: Principal{UserID: "user-1", DeviceID: "device-1"},
		Device:    Device{ID: "device-1"},
	}, nil
}

func (f *fakeRepository) TokenCandidates(context.Context, string) ([]TokenCandidate, error) {
	return f.candidates, nil
}

func (f *fakeRepository) TouchDevice(context.Context, string, time.Time) error {
	return f.touchErr
}
func (*fakeRepository) GetMe(context.Context, string, string) (Me, error) {
	return Me{}, nil
}
func (*fakeRepository) ListDevices(context.Context, string, string) ([]Device, error) {
	return nil, nil
}
func (*fakeRepository) UpdateMe(context.Context, string, string, *string, *string) (Me, error) {
	return Me{}, nil
}
func (*fakeRepository) RevokeDevice(context.Context, string, string, string) error { return nil }

func TestCreateEnrollmentDoesNotStorePlaintextCode(t *testing.T) {
	repository := &fakeRepository{}
	service := NewService(repository)
	service.now = func() time.Time { return time.Date(2026, 7, 21, 12, 0, 0, 0, time.UTC) }

	enrollment, err := service.CreateEnrollment(context.Background(), "Alice", "Europe/London", 15*time.Minute)
	if err != nil {
		t.Fatal(err)
	}
	if enrollment.Code == "" || string(repository.createdHash) == enrollment.Code {
		t.Fatal("repository must receive only a code hash")
	}
	if enrollment.ExpiresAt.Sub(service.now()) != 15*time.Minute {
		t.Fatalf("unexpected expiry: %s", enrollment.ExpiresAt)
	}
}

func TestAuthenticateUsesHashAndRejectsWrongToken(t *testing.T) {
	token, hash, _, err := newDeviceToken()
	if err != nil {
		t.Fatal(err)
	}
	repository := &fakeRepository{candidates: []TokenCandidate{{
		Principal: Principal{UserID: "user-1", DeviceID: "device-1"},
		TokenHash: hash,
	}}}
	service := NewService(repository)
	if _, err := service.Authenticate(context.Background(), token); err != nil {
		t.Fatalf("valid token rejected: %v", err)
	}
	wrong := token[:len(token)-1] + "x"
	if _, err := service.Authenticate(context.Background(), wrong); err != ErrInvalidToken {
		t.Fatalf("wrong token error = %v, want %v", err, ErrInvalidToken)
	}
}

type denyLimiter struct{}

func (denyLimiter) Allow(string, time.Time) ratelimit.Decision {
	return ratelimit.Decision{RetryAfter: 1500 * time.Millisecond}
}

func TestAuthenticateRejectsLimitedAndConcurrentlyRevokedDevice(t *testing.T) {
	token, hash, _, err := newDeviceToken()
	if err != nil {
		t.Fatal(err)
	}
	candidate := TokenCandidate{
		Principal: Principal{UserID: "user-1", DeviceID: "device-1"},
		TokenHash: hash,
	}
	limited := NewService(
		&fakeRepository{candidates: []TokenCandidate{candidate}},
		WithDeviceLimiter(denyLimiter{}),
	)
	var rateErr *RateLimitError
	if _, err := limited.Authenticate(context.Background(), token); !errors.As(err, &rateErr) {
		t.Fatalf("limited authentication error = %v", err)
	}

	revoked := NewService(&fakeRepository{
		candidates: []TokenCandidate{candidate},
		touchErr:   ErrRevokedToken,
	})
	if _, err := revoked.Authenticate(context.Background(), token); !errors.Is(err, ErrRevokedToken) {
		t.Fatalf("concurrent revocation error = %v", err)
	}
}

func TestMiddlewareReturnsRateLimitContract(t *testing.T) {
	token, hash, _, err := newDeviceToken()
	if err != nil {
		t.Fatal(err)
	}
	service := NewService(
		&fakeRepository{candidates: []TokenCandidate{{
			Principal: Principal{UserID: "user-1", DeviceID: "device-1"},
			TokenHash: hash,
		}}},
		WithDeviceLimiter(denyLimiter{}),
	)
	called := false
	handler := service.Middleware(http.HandlerFunc(func(http.ResponseWriter, *http.Request) {
		called = true
	}))
	request := httptest.NewRequest(http.MethodGet, "/api/v1/me", nil)
	request.Header.Set("Authorization", "Bearer "+token)
	response := httptest.NewRecorder()
	handler.ServeHTTP(response, request)

	if called {
		t.Fatal("rate-limited request reached the handler")
	}
	if response.Code != http.StatusTooManyRequests {
		t.Fatalf("status = %d, body = %s", response.Code, response.Body.String())
	}
	if retryAfter := response.Header().Get("Retry-After"); retryAfter != "2" {
		t.Fatalf("Retry-After = %q, want 2", retryAfter)
	}
	if contentType := response.Header().Get("Content-Type"); contentType != "application/problem+json" {
		t.Fatalf("Content-Type = %q", contentType)
	}
}

func TestCredentialsRequireIssuedShape(t *testing.T) {
	service := NewService(&fakeRepository{})
	_, err := service.Exchange(context.Background(), ExchangeInput{
		Code:       "pte_short",
		DeviceName: "Phone",
		Platform:   "android",
		AppVersion: "1.0.0",
	})
	if !errors.Is(err, ErrValidation) {
		t.Fatalf("short enrollment code error = %v", err)
	}
	if _, err := service.Authenticate(context.Background(), "ptd_short"); !errors.Is(err, ErrInvalidToken) {
		t.Fatalf("short device token error = %v", err)
	}
}
