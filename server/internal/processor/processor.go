// Package processor runs queued PostgreSQL derivation rebuilds.
package processor

import (
	"context"
	"errors"
	"fmt"
	"strings"
	"sync"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"
)

var (
	ErrInvalidJob = errors.New("invalid derivation rebuild")
	ErrNilStore   = errors.New("processor store is nil")
)

type Pipeline string

const (
	PipelineAnomaly  Pipeline = "anomaly"
	PipelineTracks   Pipeline = "tracks"
	PipelineActivity Pipeline = "activity"
	PipelineVisits   Pipeline = "visits"
	PipelinePlaces   Pipeline = "places"
)

type Job struct {
	ID        string
	UserID    string
	From      time.Time
	To        time.Time
	Pipelines []Pipeline
	Attempts  int
}

type Window struct {
	ReadStart    time.Time
	ReadEnd      time.Time
	ReplaceStart time.Time
	ReplaceEnd   time.Time
}

type Result struct {
	SamplesMarked   int64
	TracksBuilt     int64
	SegmentsBuilt   int64
	VisitsBuilt     int64
	PlacesMatched   int64
	PlacesSuggested int64
}

type Store interface {
	Claim(context.Context) (Job, error)
	Transact(context.Context, Job, func(context.Context, Transaction) (Result, error)) (Result, error)
	Retry(context.Context, Job, time.Time, string) error
	Fail(context.Context, Job, string) error
}

type Transaction interface {
	ExpandWindow(context.Context, string, Window, time.Duration) (Window, error)
	LoadSamples(context.Context, string, Window) ([]Sample, error)
	SaveAnomalies(context.Context, string, []AnomalyMark) error
	LoadCorrections(context.Context, string, Window) ([]Correction, error)
	ReplaceTracks(context.Context, string, Window, []DerivedTrack) (int64, int64, error)
	ReplaceVisits(context.Context, string, Window, []DerivedVisit) (int64, error)
	LoadPlaces(context.Context, string) ([]ExistingPlace, error)
	LoadPlaceVisits(context.Context, string) ([]PlaceVisit, *time.Location, error)
	SavePlaces(context.Context, string, []DerivedPlace) (int64, int64, error)
	MarkSamplesDerived(context.Context, string, Window) error
	SaveWatermark(context.Context, string, Pipeline, time.Time, string) error
}

type Config struct {
	PollInterval    time.Duration
	Overlap         time.Duration
	RetryBase       time.Duration
	RetryMaximum    time.Duration
	FinalizeTimeout time.Duration
	MaxAttempts     int
}

func DefaultConfig() Config {
	return Config{
		PollInterval:    time.Second,
		Overlap:         30 * time.Minute,
		RetryBase:       5 * time.Second,
		RetryMaximum:    15 * time.Minute,
		FinalizeTimeout: 5 * time.Second,
		MaxAttempts:     5,
	}
}

type Option func(*Processor)

func WithConfig(cfg Config) Option {
	return func(p *Processor) { p.config = normalizeConfig(cfg) }
}

func WithClock(now func() time.Time) Option {
	return func(p *Processor) {
		if now != nil {
			p.now = now
		}
	}
}

type Status struct {
	Running         bool
	Idle            bool
	CurrentJobID    string
	Processed       uint64
	Succeeded       uint64
	Retried         uint64
	Failed          uint64
	LastStartedAt   time.Time
	LastCompletedAt time.Time
	LastErrorCode   string
}

type Processor struct {
	store  Store
	config Config
	now    func() time.Time

	processMu sync.Mutex
	statusMu  sync.RWMutex
	status    Status
}

func New(pool *pgxpool.Pool, options ...Option) *Processor {
	return NewWithStore(NewPostgresStore(pool), options...)
}

func NewWithStore(store Store, options ...Option) *Processor {
	p := &Processor{
		store:  store,
		config: DefaultConfig(),
		now:    func() time.Time { return time.Now().UTC() },
		status: Status{Idle: true},
	}
	for _, option := range options {
		if option != nil {
			option(p)
		}
	}
	p.config = normalizeConfig(p.config)
	return p
}

func (p *Processor) Status() Status {
	p.statusMu.RLock()
	defer p.statusMu.RUnlock()
	return p.status
}

func (p *Processor) Run(ctx context.Context) error {
	if p.store == nil {
		return ErrNilStore
	}
	timer := time.NewTimer(0)
	defer timer.Stop()
	for {
		select {
		case <-ctx.Done():
			return nil
		case <-timer.C:
		}
		processed, err := p.ProcessOne(ctx)
		if err != nil {
			processed = false
		}
		delay := p.config.PollInterval
		if processed {
			delay = 0
		}
		timer.Reset(delay)
	}
}

func (p *Processor) ProcessOne(ctx context.Context) (bool, error) {
	if p.store == nil {
		return false, ErrNilStore
	}
	p.processMu.Lock()
	defer p.processMu.Unlock()

	job, err := p.store.Claim(ctx)
	if errors.Is(err, pgx.ErrNoRows) {
		p.setIdle()
		return false, nil
	}
	if err != nil {
		return false, fmt.Errorf("claim derivation rebuild: %w", err)
	}
	if err := validateJob(job); err != nil {
		p.finalizeFailure(job, "invalid_job")
		return true, err
	}
	p.setRunning(job.ID)
	_, processErr := p.store.Transact(ctx, job, func(workCtx context.Context, tx Transaction) (Result, error) {
		return p.rebuild(workCtx, tx, job)
	})
	if processErr == nil {
		p.setCompleted(true, false, "")
		return true, nil
	}

	code := errorCode(processErr)
	if job.Attempts < p.config.MaxAttempts {
		finalizeCtx, cancel := context.WithTimeout(context.Background(), p.config.FinalizeTimeout)
		defer cancel()
		availableAt := p.now().Add(p.retryDelay(job.Attempts))
		if err := p.store.Retry(finalizeCtx, job, availableAt, code); err != nil {
			p.setCompleted(false, false, "retry_update_failed")
			return true, errors.Join(fmt.Errorf("process derivation rebuild: %w", processErr), fmt.Errorf("schedule retry: %w", err))
		}
		p.setCompleted(false, true, code)
		return true, fmt.Errorf("process derivation rebuild: %w", processErr)
	}
	finalizeCtx, cancel := context.WithTimeout(context.Background(), p.config.FinalizeTimeout)
	defer cancel()
	if err := p.store.Fail(finalizeCtx, job, code); err != nil {
		p.setCompleted(false, false, "failure_update_failed")
		return true, errors.Join(fmt.Errorf("process derivation rebuild: %w", processErr), fmt.Errorf("mark failed: %w", err))
	}
	p.setCompleted(false, false, code)
	return true, fmt.Errorf("process derivation rebuild: %w", processErr)
}

func (p *Processor) finalizeFailure(job Job, code string) {
	ctx, cancel := context.WithTimeout(context.Background(), p.config.FinalizeTimeout)
	defer cancel()
	_ = p.store.Fail(ctx, job, code)
	p.setCompleted(false, false, code)
}

func (p *Processor) retryDelay(attempt int) time.Duration {
	if attempt < 1 {
		attempt = 1
	}
	delay := p.config.RetryBase
	for i := 1; i < attempt && delay < p.config.RetryMaximum; i++ {
		if delay > p.config.RetryMaximum/2 {
			return p.config.RetryMaximum
		}
		delay *= 2
	}
	if delay > p.config.RetryMaximum {
		return p.config.RetryMaximum
	}
	return delay
}

func (p *Processor) setRunning(jobID string) {
	p.statusMu.Lock()
	defer p.statusMu.Unlock()
	p.status.Running = true
	p.status.Idle = false
	p.status.CurrentJobID = jobID
	p.status.LastStartedAt = p.now()
	p.status.LastErrorCode = ""
}

func (p *Processor) setIdle() {
	p.statusMu.Lock()
	defer p.statusMu.Unlock()
	p.status.Idle = true
}

func (p *Processor) setCompleted(success, retried bool, code string) {
	p.statusMu.Lock()
	defer p.statusMu.Unlock()
	p.status.Running = false
	p.status.Idle = false
	p.status.CurrentJobID = ""
	p.status.Processed++
	p.status.LastCompletedAt = p.now()
	p.status.LastErrorCode = code
	switch {
	case success:
		p.status.Succeeded++
	case retried:
		p.status.Retried++
	default:
		p.status.Failed++
	}
}

func normalizeConfig(cfg Config) Config {
	defaults := DefaultConfig()
	if cfg.PollInterval <= 0 {
		cfg.PollInterval = defaults.PollInterval
	}
	if cfg.Overlap <= 0 {
		cfg.Overlap = defaults.Overlap
	}
	if cfg.RetryBase <= 0 {
		cfg.RetryBase = defaults.RetryBase
	}
	if cfg.RetryMaximum < cfg.RetryBase {
		cfg.RetryMaximum = maxDuration(defaults.RetryMaximum, cfg.RetryBase)
	}
	if cfg.FinalizeTimeout <= 0 {
		cfg.FinalizeTimeout = defaults.FinalizeTimeout
	}
	if cfg.MaxAttempts <= 0 {
		cfg.MaxAttempts = defaults.MaxAttempts
	}
	return cfg
}

func validateJob(job Job) error {
	if job.ID == "" || job.UserID == "" || job.From.IsZero() || job.To.IsZero() ||
		job.To.Before(job.From) || len(job.Pipelines) == 0 {
		return ErrInvalidJob
	}
	for _, pipeline := range job.Pipelines {
		switch pipeline {
		case PipelineAnomaly, PipelineTracks, PipelineActivity, PipelineVisits, PipelinePlaces:
		default:
			return fmt.Errorf("%w: unknown pipeline %q", ErrInvalidJob, pipeline)
		}
	}
	return nil
}

func errorCode(err error) string {
	switch {
	case errors.Is(err, context.Canceled):
		return "cancelled"
	case errors.Is(err, context.DeadlineExceeded):
		return "deadline_exceeded"
	default:
		code := strings.ToLower(fmt.Sprintf("%T", err))
		code = strings.NewReplacer("*", "", ".", "_", "/", "_").Replace(code)
		if len(code) > 100 {
			code = code[:100]
		}
		return code
	}
}

func maxDuration(a, b time.Duration) time.Duration {
	if a > b {
		return a
	}
	return b
}
