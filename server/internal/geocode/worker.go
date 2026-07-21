package geocode

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"strings"
	"sync"
	"time"
	"unicode/utf8"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"
)

type WorkerConfig struct {
	PollInterval    time.Duration
	RetryBase       time.Duration
	RetryMaximum    time.Duration
	LeaseDuration   time.Duration
	FinalizeTimeout time.Duration
	MaxAttempts     int
}

func DefaultWorkerConfig() WorkerConfig {
	return WorkerConfig{
		PollInterval:    time.Second,
		RetryBase:       10 * time.Second,
		RetryMaximum:    15 * time.Minute,
		LeaseDuration:   5 * time.Minute,
		FinalizeTimeout: 5 * time.Second,
		MaxAttempts:     5,
	}
}

type WorkerOption func(*Worker)

func WithWorkerConfig(config WorkerConfig) WorkerOption {
	return func(worker *Worker) {
		worker.config = normalizeWorkerConfig(config)
	}
}

func WithWorkerClock(now func() time.Time) WorkerOption {
	return func(worker *Worker) {
		if now != nil {
			worker.now = now
		}
	}
}

type Worker struct {
	store   jobStore
	service *Service
	config  WorkerConfig
	now     func() time.Time

	processMu sync.Mutex
}

func NewWorker(
	pool *pgxpool.Pool,
	service *Service,
	options ...WorkerOption,
) *Worker {
	return newWorker(newPostgresJobStore(pool), service, options...)
}

func newWorker(
	store jobStore,
	service *Service,
	options ...WorkerOption,
) *Worker {
	worker := &Worker{
		store:   store,
		service: service,
		config:  DefaultWorkerConfig(),
		now:     func() time.Time { return time.Now().UTC() },
	}
	for _, option := range options {
		if option != nil {
			option(worker)
		}
	}
	worker.config = normalizeWorkerConfig(worker.config)
	return worker
}

func (w *Worker) Run(ctx context.Context) error {
	if w == nil || w.service == nil || !w.service.Enabled() {
		<-ctx.Done()
		return nil
	}
	timer := time.NewTimer(0)
	defer timer.Stop()
	for {
		select {
		case <-ctx.Done():
			return nil
		case <-timer.C:
		}
		processed, err := w.ProcessOne(ctx)
		if err != nil {
			return err
		}
		delay := w.config.PollInterval
		if processed {
			delay = 0
		}
		timer.Reset(delay)
	}
}

func (w *Worker) ProcessOne(ctx context.Context) (bool, error) {
	if w == nil || w.service == nil || !w.service.Enabled() {
		return false, nil
	}
	if w.store == nil {
		return false, ErrDatabase
	}
	w.processMu.Lock()
	defer w.processMu.Unlock()

	job, err := w.store.Claim(ctx, w.config.LeaseDuration)
	if errors.Is(err, pgx.ErrNoRows) {
		return false, nil
	}
	if err != nil {
		return false, err
	}
	if !job.Applicable {
		return true, w.finalize(func(finalizeCtx context.Context) error {
			return w.store.Supersede(finalizeCtx, job)
		})
	}
	if job.Attempts > w.config.MaxAttempts {
		return true, w.finalize(func(finalizeCtx context.Context) error {
			return w.store.Fail(finalizeCtx, job, "retry_limit")
		})
	}

	result, err := w.service.Reverse(ctx, job.Point)
	if err != nil {
		return true, w.handleProviderFailure(job, err)
	}
	suggestion, err := storedSuggestion(result)
	if err != nil {
		return true, w.finalize(func(finalizeCtx context.Context) error {
			return w.store.Fail(finalizeCtx, job, "invalid")
		})
	}
	err = w.finalize(func(finalizeCtx context.Context) error {
		_, applyErr := w.store.Apply(finalizeCtx, job, suggestion)
		return applyErr
	})
	return true, err
}

func (w *Worker) handleProviderFailure(job geocodingJob, providerErr error) error {
	code, terminal := providerErrorCode(providerErr)
	return w.finalize(func(finalizeCtx context.Context) error {
		if terminal || job.Attempts >= w.config.MaxAttempts {
			return w.store.Fail(finalizeCtx, job, code)
		}
		availableAt := w.now().Add(w.retryDelay(job.Attempts))
		return w.store.Retry(finalizeCtx, job, availableAt, code)
	})
}

func (w *Worker) finalize(update func(context.Context) error) error {
	ctx, cancel := context.WithTimeout(context.Background(), w.config.FinalizeTimeout)
	defer cancel()
	err := update(ctx)
	if errors.Is(err, ErrClaimLost) {
		return nil
	}
	return err
}

func (w *Worker) retryDelay(attempt int) time.Duration {
	if attempt < 1 {
		attempt = 1
	}
	delay := w.config.RetryBase
	for i := 1; i < attempt && delay < w.config.RetryMaximum; i++ {
		if delay > w.config.RetryMaximum/2 {
			return w.config.RetryMaximum
		}
		delay *= 2
	}
	if delay > w.config.RetryMaximum {
		return w.config.RetryMaximum
	}
	return delay
}

func providerErrorCode(err error) (string, bool) {
	switch {
	case errors.Is(err, ErrNoResult):
		return "no_result", true
	case errors.Is(err, ErrInvalid):
		return "invalid", true
	case errors.Is(err, ErrDisabled):
		return "disabled", true
	case errors.Is(err, ErrRateLimit):
		return "rate_limited", false
	case errors.Is(err, ErrCache):
		return "cache", false
	default:
		return "upstream", false
	}
}

func storedSuggestion(result Result) (Suggestion, error) {
	result.Name = strings.TrimSpace(result.Name)
	result.Category = strings.TrimSpace(result.Category)
	result.Provider = strings.TrimSpace(result.Provider)
	result.Attribution = strings.TrimSpace(result.Attribution)
	if result.Name == "" || utf8.RuneCountInString(result.Name) > 300 ||
		result.Provider == "" || utf8.RuneCountInString(result.Provider) > 100 ||
		utf8.RuneCountInString(result.Attribution) > 2000 ||
		(result.Category != "" && !geocoderCategories[result.Category]) {
		return Suggestion{}, ErrInvalid
	}
	payload := bytes.TrimSpace(result.Payload)
	if len(payload) == 0 {
		payload = []byte(`{}`)
	}
	if len(payload) > maxProviderResponse || !json.Valid(payload) {
		return Suggestion{}, ErrInvalid
	}
	stored, err := json.Marshal(struct {
		Provider    string          `json:"provider"`
		Attribution string          `json:"attribution"`
		Payload     json.RawMessage `json:"payload"`
	}{
		Provider: result.Provider, Attribution: result.Attribution,
		Payload: payload,
	})
	if err != nil {
		return Suggestion{}, ErrInvalid
	}
	return Suggestion{
		Name: result.Name, Category: result.Category,
		Provider: result.Provider, Attribution: result.Attribution,
		Payload: stored,
	}, nil
}

var geocoderCategories = map[string]bool{
	"home": true, "work": true, "school": true, "food": true,
	"shopping": true, "health": true, "travel": true, "other": true,
}

func normalizeWorkerConfig(config WorkerConfig) WorkerConfig {
	defaults := DefaultWorkerConfig()
	if config.PollInterval <= 0 {
		config.PollInterval = defaults.PollInterval
	}
	if config.RetryBase <= 0 {
		config.RetryBase = defaults.RetryBase
	}
	if config.RetryMaximum < config.RetryBase {
		config.RetryMaximum = maxWorkerDuration(defaults.RetryMaximum, config.RetryBase)
	}
	if config.LeaseDuration <= 0 {
		config.LeaseDuration = defaults.LeaseDuration
	}
	if config.FinalizeTimeout <= 0 {
		config.FinalizeTimeout = defaults.FinalizeTimeout
	}
	if config.MaxAttempts <= 0 {
		config.MaxAttempts = defaults.MaxAttempts
	}
	return config
}

func maxWorkerDuration(a, b time.Duration) time.Duration {
	if a > b {
		return a
	}
	return b
}
