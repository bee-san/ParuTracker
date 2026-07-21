package geocode

import (
	"context"
	"encoding/json"
	"errors"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/jackc/pgx/v5"
)

type scriptedProvider struct {
	result Result
	err    error
	calls  atomic.Int32
}

func (*scriptedProvider) Name() string {
	return "scripted"
}

func (p *scriptedProvider) Reverse(context.Context, Point) (Result, error) {
	p.calls.Add(1)
	return p.result, p.err
}

type recordingJobStore struct {
	job           geocodingJob
	claimErr      error
	claims        int
	retryAt       time.Time
	retryCode     string
	failedCode    string
	superseded    bool
	applied       Suggestion
	appliedStatus string
}

func (s *recordingJobStore) Claim(context.Context, time.Duration) (geocodingJob, error) {
	s.claims++
	if s.claimErr != nil {
		return geocodingJob{}, s.claimErr
	}
	return s.job, nil
}

func (s *recordingJobStore) Retry(
	_ context.Context,
	_ geocodingJob,
	availableAt time.Time,
	code string,
) error {
	s.retryAt, s.retryCode = availableAt, code
	return nil
}

func (s *recordingJobStore) Fail(
	_ context.Context,
	_ geocodingJob,
	code string,
) error {
	s.failedCode = code
	return nil
}

func (s *recordingJobStore) Supersede(context.Context, geocodingJob) error {
	s.superseded = true
	return nil
}

func (s *recordingJobStore) Apply(
	_ context.Context,
	_ geocodingJob,
	suggestion Suggestion,
) (string, error) {
	s.applied = suggestion
	if s.appliedStatus == "" {
		s.appliedStatus = "succeeded"
	}
	return s.appliedStatus, nil
}

func TestDisabledWorkerDoesNotClaimOrCallProvider(t *testing.T) {
	store := &recordingJobStore{}
	worker := newWorker(store, Disabled())
	processed, err := worker.ProcessOne(context.Background())
	if err != nil || processed {
		t.Fatalf("ProcessOne() = %v, %v", processed, err)
	}
	if store.claims != 0 {
		t.Fatalf("disabled worker claims = %d", store.claims)
	}
}

func TestWorkerSchedulesBoundedRateLimitRetry(t *testing.T) {
	now := time.Date(2026, 7, 21, 12, 0, 0, 0, time.UTC)
	provider := &scriptedProvider{err: ErrRateLimit}
	store := &recordingJobStore{job: geocodingJob{
		ID: "job", ClaimToken: "claim",
		Point:    Point{Latitude: 48, Longitude: 2},
		Attempts: 3, Applicable: true,
	}}
	worker := newWorker(
		store,
		NewService(provider, nil, nil),
		WithWorkerClock(func() time.Time { return now }),
		WithWorkerConfig(WorkerConfig{
			RetryBase: 2 * time.Second, RetryMaximum: 5 * time.Second,
			MaxAttempts: 4,
		}),
	)
	processed, err := worker.ProcessOne(context.Background())
	if err != nil || !processed {
		t.Fatalf("ProcessOne() = %v, %v", processed, err)
	}
	if provider.calls.Load() != 1 || store.retryCode != "rate_limited" {
		t.Fatalf("calls=%d retry code=%q", provider.calls.Load(), store.retryCode)
	}
	if want := now.Add(5 * time.Second); !store.retryAt.Equal(want) {
		t.Fatalf("retry at %v, want %v", store.retryAt, want)
	}
	if store.failedCode != "" {
		t.Fatalf("unexpected terminal failure %q", store.failedCode)
	}
}

func TestWorkerTerminallyRecordsNoResult(t *testing.T) {
	provider := &scriptedProvider{err: ErrNoResult}
	store := &recordingJobStore{job: geocodingJob{
		ID: "job", ClaimToken: "claim",
		Point:    Point{Latitude: 48, Longitude: 2},
		Attempts: 1, Applicable: true,
	}}
	processed, err := newWorker(store, NewService(provider, nil, nil)).
		ProcessOne(context.Background())
	if err != nil || !processed {
		t.Fatalf("ProcessOne() = %v, %v", processed, err)
	}
	if store.failedCode != "no_result" || !store.retryAt.IsZero() {
		t.Fatalf("failed=%q retry=%v", store.failedCode, store.retryAt)
	}
}

func TestWorkerStoresProviderAttributionAndPayload(t *testing.T) {
	provider := &scriptedProvider{result: Result{
		Name: "  Central Station  ", Category: "travel",
		Provider: "scripted", Attribution: "Provider terms",
		Payload: json.RawMessage(`{"kind":"station"}`),
	}}
	store := &recordingJobStore{job: geocodingJob{
		ID: "job", ClaimToken: "claim",
		Point:    Point{Latitude: 48, Longitude: 2},
		Attempts: 1, Applicable: true,
	}}
	processed, err := newWorker(store, NewService(provider, nil, nil)).
		ProcessOne(context.Background())
	if err != nil || !processed {
		t.Fatalf("ProcessOne() = %v, %v", processed, err)
	}
	if store.applied.Name != "Central Station" ||
		store.applied.Category != "travel" {
		t.Fatalf("applied suggestion = %#v", store.applied)
	}
	var payload struct {
		Provider    string          `json:"provider"`
		Attribution string          `json:"attribution"`
		Payload     json.RawMessage `json:"payload"`
	}
	if err := json.Unmarshal(store.applied.Payload, &payload); err != nil {
		t.Fatal(err)
	}
	if payload.Provider != "scripted" ||
		payload.Attribution != "Provider terms" ||
		string(payload.Payload) != `{"kind":"station"}` {
		t.Fatalf("stored payload = %s", store.applied.Payload)
	}
}

func TestWorkerSupersedesChangedPlaceWithoutProviderCall(t *testing.T) {
	provider := &scriptedProvider{}
	store := &recordingJobStore{job: geocodingJob{
		ID: "job", ClaimToken: "claim", Attempts: 1, Applicable: false,
	}}
	processed, err := newWorker(store, NewService(provider, nil, nil)).
		ProcessOne(context.Background())
	if err != nil || !processed {
		t.Fatalf("ProcessOne() = %v, %v", processed, err)
	}
	if !store.superseded || provider.calls.Load() != 0 {
		t.Fatalf("superseded=%v provider calls=%d", store.superseded, provider.calls.Load())
	}
}

func TestProviderErrorsDoNotExposeCoordinates(t *testing.T) {
	sensitive := errors.New("GET https://provider/reverse?lat=48.1&lon=2.2 failed")
	provider := &scriptedProvider{err: sensitive}
	_, err := NewService(provider, nil, nil).Reverse(
		context.Background(), Point{Latitude: 48.1, Longitude: 2.2},
	)
	if !errors.Is(err, ErrUpstream) {
		t.Fatalf("Reverse() error = %v", err)
	}
	if strings.Contains(err.Error(), "48.1") ||
		strings.Contains(err.Error(), "2.2") ||
		strings.Contains(err.Error(), "provider/reverse") {
		t.Fatalf("sensitive provider error escaped: %v", err)
	}
}

func TestIdleWorkerReportsNoWork(t *testing.T) {
	store := &recordingJobStore{claimErr: pgx.ErrNoRows}
	provider := &scriptedProvider{}
	processed, err := newWorker(store, NewService(provider, nil, nil)).
		ProcessOne(context.Background())
	if err != nil || processed {
		t.Fatalf("ProcessOne() = %v, %v", processed, err)
	}
}
