package ratelimit

import (
	"errors"
	"math"
	"sync"
	"time"
)

type Config struct {
	RequestsPerSecond float64
	Burst             int
	IdleTTL           time.Duration
	MaxEntries        int
}

func DefaultConfig() Config {
	return Config{
		RequestsPerSecond: 2,
		Burst:             60,
		IdleTTL:           15 * time.Minute,
		MaxEntries:        10_000,
	}
}

type Decision struct {
	Allowed    bool
	RetryAfter time.Duration
}

type entry struct {
	tokens   float64
	updated  time.Time
	lastSeen time.Time
}

type Limiter struct {
	mu      sync.Mutex
	config  Config
	entries map[string]*entry
	calls   uint64
}

func New(config Config) (*Limiter, error) {
	if config.RequestsPerSecond <= 0 || math.IsNaN(config.RequestsPerSecond) ||
		math.IsInf(config.RequestsPerSecond, 0) || config.Burst < 1 ||
		config.IdleTTL <= 0 || config.MaxEntries < 1 {
		return nil, errors.New("invalid rate limiter configuration")
	}
	return &Limiter{
		config:  config,
		entries: make(map[string]*entry),
	}, nil
}

func (l *Limiter) Allow(key string, now time.Time) Decision {
	if l == nil {
		return Decision{Allowed: true}
	}
	if key == "" {
		return Decision{RetryAfter: time.Second}
	}
	now = now.UTC()

	l.mu.Lock()
	defer l.mu.Unlock()

	l.calls++
	if l.calls%256 == 0 {
		l.removeIdle(now)
	}

	item := l.entries[key]
	if item == nil {
		if len(l.entries) >= l.config.MaxEntries {
			l.removeIdle(now)
		}
		if len(l.entries) >= l.config.MaxEntries {
			return Decision{RetryAfter: time.Second}
		}
		item = &entry{
			tokens:   float64(l.config.Burst),
			updated:  now,
			lastSeen: now,
		}
		l.entries[key] = item
	}

	elapsed := now.Sub(item.updated).Seconds()
	if elapsed > 0 {
		item.tokens = min(
			float64(l.config.Burst),
			item.tokens+elapsed*l.config.RequestsPerSecond,
		)
		item.updated = now
	}
	item.lastSeen = now
	if item.tokens >= 1 {
		item.tokens--
		return Decision{Allowed: true}
	}

	waitSeconds := (1 - item.tokens) / l.config.RequestsPerSecond
	retryAfter := time.Duration(math.Ceil(waitSeconds*1000)) * time.Millisecond
	if retryAfter < time.Millisecond {
		retryAfter = time.Millisecond
	}
	return Decision{RetryAfter: retryAfter}
}

func (l *Limiter) removeIdle(now time.Time) {
	for key, item := range l.entries {
		if now.Sub(item.lastSeen) >= l.config.IdleTTL {
			delete(l.entries, key)
		}
	}
}
