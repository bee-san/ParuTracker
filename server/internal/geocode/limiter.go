package geocode

import (
	"context"
	"errors"
	"math"
	"sync"
	"time"
)

type RateLimiter struct {
	mu       sync.Mutex
	interval time.Duration
	next     time.Time
	now      func() time.Time
}

func NewRateLimiter(requestsPerSecond float64) (*RateLimiter, error) {
	if requestsPerSecond <= 0 || math.IsNaN(requestsPerSecond) || math.IsInf(requestsPerSecond, 0) {
		return nil, ErrInvalid
	}
	return &RateLimiter{
		interval: time.Duration(float64(time.Second) / requestsPerSecond),
		now:      time.Now,
	}, nil
}

func (l *RateLimiter) Wait(ctx context.Context) error {
	l.mu.Lock()
	now := l.now()
	wait := time.Duration(0)
	if l.next.After(now) {
		wait = l.next.Sub(now)
		l.next = l.next.Add(l.interval)
	} else {
		l.next = now.Add(l.interval)
	}
	l.mu.Unlock()
	if wait <= 0 {
		return nil
	}
	timer := time.NewTimer(wait)
	defer timer.Stop()
	select {
	case <-ctx.Done():
		return errors.Join(ErrRateLimit, ctx.Err())
	case <-timer.C:
		return nil
	}
}
