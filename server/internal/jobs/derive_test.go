package jobs

import (
	"context"
	"errors"
	"testing"
	"time"
)

type recordingQueue struct {
	requests []DeriveRequest
}

func (q *recordingQueue) EnqueueDerive(_ context.Context, request DeriveRequest) error {
	q.requests = append(q.requests, request)
	return nil
}

func TestDeriveRequestRangeValidation(t *testing.T) {
	queue := NewPostgresDeriveQueue(nil)
	now := time.Now()
	err := queue.EnqueueDerive(context.Background(), DeriveRequest{
		UserID: "user", From: now, To: now.Add(-time.Second),
	})
	if !errors.Is(err, ErrInvalidRange) {
		t.Fatalf("EnqueueDerive error = %v, want ErrInvalidRange", err)
	}
}
