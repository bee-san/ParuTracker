package exports

import (
	"context"
	"crypto/sha256"
	"errors"
	"fmt"
	"time"

	"github.com/jackc/pgx/v5"
)

type Worker struct {
	repository Repository
	store      ArtifactStore
	ttl        time.Duration
	now        func() time.Time
}

func NewWorker(repository Repository, store ArtifactStore, ttl time.Duration) *Worker {
	if ttl <= 0 {
		ttl = DefaultArtifactTTL
	}
	return &Worker{
		repository: repository, store: store, ttl: ttl,
		now: func() time.Time { return time.Now().UTC() },
	}
}

func (w *Worker) ProcessOne(ctx context.Context) (bool, error) {
	expired, err := w.repository.Expire(ctx, w.now())
	if err != nil {
		return false, fmt.Errorf("expire export artifacts: %w", err)
	}
	for _, objectKey := range expired {
		if err := w.store.Delete(ctx, objectKey); err != nil {
			return false, fmt.Errorf("delete expired export artifact: %w", err)
		}
		if err := w.repository.ClearArtifact(ctx, objectKey); err != nil {
			return false, fmt.Errorf("clear expired export artifact: %w", err)
		}
	}
	if len(expired) > 0 {
		return true, nil
	}
	job, err := w.repository.Claim(ctx)
	if errors.Is(err, pgx.ErrNoRows) {
		return false, nil
	}
	if err != nil {
		return false, err
	}
	data, err := w.repository.LoadData(ctx, job)
	if err != nil {
		_ = w.repository.Fail(ctx, job.ID, "data_query_failed")
		return true, fmt.Errorf("load export data: %w", err)
	}
	now := w.now()
	body, err := encodeArtifact(job, data, now)
	if err != nil {
		_ = w.repository.Fail(ctx, job.ID, "encoding_failed")
		return true, fmt.Errorf("encode export: %w", err)
	}
	if err := w.store.Put(ctx, job.ID, body); err != nil {
		_ = w.repository.Fail(ctx, job.ID, "artifact_write_failed")
		return true, fmt.Errorf("store export: %w", err)
	}
	sum := sha256.Sum256(body)
	completed, err := w.repository.Complete(ctx, job.ID, StoredArtifact{
		ObjectKey: job.ID, SHA256: sum[:], SizeBytes: int64(len(body)),
		ExpiresAt: now.Add(w.ttl), ContentType: contentType(job.Format),
		Filename: exportFilename(job.ID, job.Format),
	})
	if err != nil {
		_ = w.store.Delete(ctx, job.ID)
		_ = w.repository.Fail(ctx, job.ID, "completion_failed")
		return true, fmt.Errorf("complete export: %w", err)
	}
	if !completed {
		_ = w.store.Delete(ctx, job.ID)
	}
	return true, nil
}

func (w *Worker) Run(ctx context.Context, pollInterval time.Duration) error {
	if pollInterval <= 0 {
		pollInterval = time.Second
	}
	timer := time.NewTimer(0)
	defer timer.Stop()
	for {
		select {
		case <-ctx.Done():
			return ctx.Err()
		case <-timer.C:
			processed, err := w.ProcessOne(ctx)
			if err != nil {
				return err
			}
			if processed {
				timer.Reset(0)
			} else {
				timer.Reset(pollInterval)
			}
		}
	}
}
