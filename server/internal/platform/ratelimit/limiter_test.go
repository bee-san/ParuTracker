package ratelimit

import (
	"testing"
	"time"
)

func TestLimiterIsPerKeyAndRefills(t *testing.T) {
	limiter, err := New(Config{
		RequestsPerSecond: 2,
		Burst:             2,
		IdleTTL:           time.Minute,
		MaxEntries:        10,
	})
	if err != nil {
		t.Fatal(err)
	}
	now := time.Date(2026, 7, 21, 12, 0, 0, 0, time.UTC)

	if !limiter.Allow("device-a", now).Allowed ||
		!limiter.Allow("device-a", now).Allowed {
		t.Fatal("initial burst was rejected")
	}
	limited := limiter.Allow("device-a", now)
	if limited.Allowed || limited.RetryAfter != 500*time.Millisecond {
		t.Fatalf("limited decision = %#v", limited)
	}
	if !limiter.Allow("device-b", now).Allowed {
		t.Fatal("one device exhausted another device's budget")
	}
	if !limiter.Allow("device-a", now.Add(500*time.Millisecond)).Allowed {
		t.Fatal("token did not refill")
	}
}

func TestLimiterBoundsTrackedDevices(t *testing.T) {
	limiter, err := New(Config{
		RequestsPerSecond: 1,
		Burst:             1,
		IdleTTL:           time.Minute,
		MaxEntries:        1,
	})
	if err != nil {
		t.Fatal(err)
	}
	now := time.Date(2026, 7, 21, 12, 0, 0, 0, time.UTC)
	if !limiter.Allow("device-a", now).Allowed {
		t.Fatal("first device was rejected")
	}
	if decision := limiter.Allow("device-b", now); decision.Allowed {
		t.Fatal("limiter exceeded its entry bound")
	}
	if !limiter.Allow("device-b", now.Add(time.Minute)).Allowed {
		t.Fatal("idle entry was not removed")
	}
}

func TestNewRejectsInvalidConfig(t *testing.T) {
	if _, err := New(Config{}); err == nil {
		t.Fatal("invalid configuration was accepted")
	}
}
