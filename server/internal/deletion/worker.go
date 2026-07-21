package deletion

import (
	"context"
	"errors"
	"fmt"
	"time"

	"github.com/jackc/pgx/v5"
)

type Worker struct {
	repository Repository
}

func NewWorker(repository Repository) *Worker {
	return &Worker{repository: repository}
}

func (w *Worker) ProcessOne(ctx context.Context) (bool, error) {
	reconciled, err := w.repository.ReconcileOne(ctx)
	if err != nil {
		return false, fmt.Errorf("reconcile deletion rebuild: %w", err)
	}
	if reconciled {
		return true, nil
	}
	request, err := w.repository.Claim(ctx)
	if errors.Is(err, pgx.ErrNoRows) {
		return false, nil
	}
	if err != nil {
		return false, fmt.Errorf("claim deletion: %w", err)
	}
	if err := w.repository.Execute(ctx, request); err != nil {
		_ = w.repository.Fail(ctx, request.ID, "deletion_failed")
		return true, fmt.Errorf("execute deletion: %w", err)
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
