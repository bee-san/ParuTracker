package ingest

import (
	"context"
	"errors"
	"testing"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/auth"
	"github.com/bee-san/ParuTracker/server/internal/jobs"
)

type serviceRepository struct {
	committed bool
	result    ProcessResult
	err       error
}

func (r *serviceRepository) Process(context.Context, ProcessRequest) (ProcessResult, error) {
	r.committed = true
	return r.result, r.err
}

type serviceQueue struct {
	repository *serviceRepository
	called     bool
	request    jobs.DeriveRequest
	err        error
}

func (q *serviceQueue) EnqueueDerive(_ context.Context, request jobs.DeriveRequest) error {
	if !q.repository.committed {
		panic("derive job enqueued before commit")
	}
	q.called, q.request = true, request
	return q.err
}

type servicePublisher struct {
	repository *serviceRepository
	called     int
}

func (p *servicePublisher) PublishSample(context.Context, CommittedSample) error {
	if !p.repository.committed {
		panic("sample published before commit")
	}
	p.called++
	return nil
}

type serviceMetrics map[string]int

func (m serviceMetrics) AddIngestSamples(outcome string, count int) {
	m[outcome] += count
}

func TestServiceRunsDerivationAndPublicationAfterCommit(t *testing.T) {
	first := time.Date(2026, 7, 21, 10, 0, 0, 0, time.UTC)
	last := first.Add(time.Minute)
	repository := &serviceRepository{result: ProcessResult{
		Response: Response{
			AcceptedIDs:  []string{"a", "b"},
			DuplicateIDs: []string{"c"},
			Rejected:     []Rejection{{ID: "d"}},
		},
		Committed: []CommittedSample{{Sample: Sample{CapturedAt: first}}},
		DeriveSamples: []CommittedSample{
			{Sample: Sample{CapturedAt: last}},
			{Sample: Sample{CapturedAt: first}},
		},
	}}
	queue := &serviceQueue{repository: repository}
	publisher := &servicePublisher{repository: repository}
	metrics := serviceMetrics{}
	service := NewService(repository, queue, publisher, WithMetrics(metrics))
	_, err := service.Ingest(context.Background(), auth.Principal{UserID: "user"},
		"key", "payload", nil, nil)
	if err != nil {
		t.Fatal(err)
	}
	if !queue.called || queue.request.From != first || queue.request.To != last {
		t.Fatalf("derive request = %#v", queue.request)
	}
	if publisher.called != 1 {
		t.Fatalf("published %d samples, want 1", publisher.called)
	}
	if metrics["accepted"] != 2 || metrics["duplicate"] != 1 || metrics["rejected"] != 1 {
		t.Fatalf("ingest metrics = %#v", metrics)
	}
}

func TestServiceDoesNotRepublishBatchReplay(t *testing.T) {
	repository := &serviceRepository{result: ProcessResult{
		Replay: true, Committed: []CommittedSample{{}},
	}}
	publisher := &servicePublisher{repository: repository}
	service := NewService(repository, nil, publisher)
	if _, err := service.Ingest(context.Background(), auth.Principal{}, "key", "payload", nil, nil); err != nil {
		t.Fatal(err)
	}
	if publisher.called != 0 {
		t.Fatal("replayed batch was republished")
	}
}

func TestServiceReportsPostCommitQueueFailure(t *testing.T) {
	repository := &serviceRepository{result: ProcessResult{
		DeriveSamples: []CommittedSample{{Sample: Sample{CapturedAt: time.Now()}}},
	}}
	queue := &serviceQueue{repository: repository, err: errors.New("queue unavailable")}
	service := NewService(repository, queue, nil)
	_, err := service.Ingest(context.Background(), auth.Principal{}, "key", "payload", nil, nil)
	if err == nil {
		t.Fatal("queue failure was hidden")
	}
}

func TestServiceDoesNotRunSideEffectsWhenRepositoryFails(t *testing.T) {
	repository := &serviceRepository{err: errors.New("commit failed")}
	queue := &serviceQueue{repository: repository}
	publisher := &servicePublisher{repository: repository}
	service := NewService(repository, queue, publisher)
	_, err := service.Ingest(context.Background(), auth.Principal{}, "key", "payload", nil, nil)
	if err == nil {
		t.Fatal("repository failure was hidden")
	}
	if queue.called || publisher.called != 0 {
		t.Fatal("post-commit side effects ran after repository failure")
	}
}
