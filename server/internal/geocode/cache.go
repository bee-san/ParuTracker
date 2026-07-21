package geocode

import (
	"context"
	"sync"
	"time"
)

type cacheEntry struct {
	result    Result
	expiresAt time.Time
}

type MemoryCache struct {
	mu      sync.Mutex
	entries map[string]cacheEntry
	ttl     time.Duration
	now     func() time.Time
	max     int
}

func NewMemoryCache(ttl time.Duration, maxEntries int) *MemoryCache {
	if ttl <= 0 {
		ttl = 30 * 24 * time.Hour
	}
	if maxEntries < 1 {
		maxEntries = 10_000
	}
	return &MemoryCache{
		entries: make(map[string]cacheEntry),
		ttl:     ttl, max: maxEntries, now: time.Now,
	}
}

func (c *MemoryCache) Get(_ context.Context, key string) (Result, bool, error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	entry, ok := c.entries[key]
	if !ok {
		return Result{}, false, nil
	}
	if !entry.expiresAt.After(c.now()) {
		delete(c.entries, key)
		return Result{}, false, nil
	}
	entry.result.Payload = append([]byte(nil), entry.result.Payload...)
	return entry.result, true, nil
}

func (c *MemoryCache) Put(_ context.Context, key string, result Result) error {
	c.mu.Lock()
	defer c.mu.Unlock()
	if len(c.entries) >= c.max {
		now := c.now()
		for candidate, entry := range c.entries {
			if !entry.expiresAt.After(now) {
				delete(c.entries, candidate)
			}
		}
	}
	if len(c.entries) >= c.max {
		var oldestKey string
		var oldest time.Time
		for candidate, entry := range c.entries {
			if oldestKey == "" || entry.expiresAt.Before(oldest) {
				oldestKey, oldest = candidate, entry.expiresAt
			}
		}
		delete(c.entries, oldestKey)
	}
	result.Payload = append([]byte(nil), result.Payload...)
	c.entries[key] = cacheEntry{result: result, expiresAt: c.now().Add(c.ttl)}
	return nil
}
