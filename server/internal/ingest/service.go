package ingest

import (
	"context"
	"fmt"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/auth"
	"github.com/bee-san/ParuTracker/server/internal/jobs"
)

type Service struct {
	repository Repository
	queue      jobs.DeriveEnqueuer
	publisher  Publisher
	metrics    Metrics
	now        func() time.Time
}

type Metrics interface {
	AddIngestSamples(outcome string, count int)
}

type Option func(*Service)

func WithMetrics(metrics Metrics) Option {
	return func(service *Service) {
		service.metrics = metrics
	}
}

func NewService(
	repository Repository,
	queue jobs.DeriveEnqueuer,
	publisher Publisher,
	options ...Option,
) *Service {
	service := &Service{
		repository: repository,
		queue:      queue,
		publisher:  publisher,
		now:        func() time.Time { return time.Now().UTC() },
	}
	for _, option := range options {
		if option != nil {
			option(service)
		}
	}
	return service
}

func (s *Service) Ingest(
	ctx context.Context,
	principal auth.Principal,
	keyHash string,
	payloadHash string,
	samples []Sample,
	rejected []Rejection,
) (Response, error) {
	result, err := s.repository.Process(ctx, ProcessRequest{
		Principal: principal, KeyHash: keyHash, PayloadHash: payloadHash,
		Samples: samples, Rejected: rejected, ServerTime: s.now(),
	})
	if err != nil {
		return Response{}, err
	}
	if s.metrics != nil {
		s.metrics.AddIngestSamples("accepted", len(result.Response.AcceptedIDs))
		s.metrics.AddIngestSamples("duplicate", len(result.Response.DuplicateIDs))
		s.metrics.AddIngestSamples("rejected", len(result.Response.Rejected))
	}

	if s.queue != nil && len(result.DeriveSamples) != 0 {
		from, to := sampleBounds(result.DeriveSamples)
		if err := s.queue.EnqueueDerive(ctx, jobs.DeriveRequest{
			UserID: principal.UserID, From: from, To: to,
		}); err != nil {
			return Response{}, fmt.Errorf("enqueue committed samples for derivation: %w", err)
		}
	}
	if s.publisher != nil && !result.Replay {
		for _, sample := range result.Committed {
			// Realtime delivery is best effort; the committed latest endpoint is
			// the recovery path for disconnected or slow viewers.
			_ = s.publisher.PublishSample(ctx, sample)
		}
	}
	return result.Response, nil
}

func sampleBounds(samples []CommittedSample) (time.Time, time.Time) {
	from, to := samples[0].CapturedAt, samples[0].CapturedAt
	for _, sample := range samples[1:] {
		if sample.CapturedAt.Before(from) {
			from = sample.CapturedAt
		}
		if sample.CapturedAt.After(to) {
			to = sample.CapturedAt
		}
	}
	return from, to
}
