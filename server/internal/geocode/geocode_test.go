package geocode

import (
	"context"
	"errors"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

type countingProvider struct {
	calls atomic.Int32
}

func (*countingProvider) Name() string {
	return "test"
}

func (p *countingProvider) Reverse(context.Context, Point) (Result, error) {
	p.calls.Add(1)
	return Result{Name: "Provider name", Category: "work", Provider: "test"}, nil
}

func TestDisabledModeAndManualAuthority(t *testing.T) {
	service := Disabled()
	if service.Enabled() {
		t.Fatal("disabled service reported enabled")
	}
	if _, err := service.Reverse(context.Background(), Point{}); !errors.Is(err, ErrDisabled) {
		t.Fatalf("disabled reverse error = %v", err)
	}
	suggestion, err := service.Suggest(context.Background(), Point{
		Latitude: 999, Longitude: 999,
	}, ManualPlace{Name: "Home", Category: "home", Manual: true})
	if err != nil {
		t.Fatal(err)
	}
	if suggestion.Name != "Home" || suggestion.Provider != "manual" {
		t.Fatalf("manual suggestion overwritten: %#v", suggestion)
	}
}

func TestCacheAvoidsRepeatedProviderCalls(t *testing.T) {
	provider := &countingProvider{}
	service := NewService(provider, NewMemoryCache(time.Hour, 10), nil)
	point := Point{Latitude: 48.8566, Longitude: 2.3522}
	for range 2 {
		if _, err := service.Reverse(context.Background(), point); err != nil {
			t.Fatal(err)
		}
	}
	if calls := provider.calls.Load(); calls != 1 {
		t.Fatalf("provider calls = %d, want 1", calls)
	}
}

func TestManualFieldsWinOverProviderSuggestion(t *testing.T) {
	provider := &countingProvider{}
	service := NewService(provider, nil, nil)
	suggestion, err := service.Suggest(
		context.Background(),
		Point{Latitude: 48.8566, Longitude: 2.3522},
		ManualPlace{Name: "My office"},
	)
	if err != nil {
		t.Fatal(err)
	}
	if suggestion.Name != "My office" || suggestion.Category != "work" {
		t.Fatalf("suggestion = %#v", suggestion)
	}
}

func TestPhotonAndNominatimNormalization(t *testing.T) {
	tests := []struct {
		name     string
		response string
		new      func(string, string, *http.Client) (*HTTPProvider, error)
		wantName string
		wantType string
	}{
		{
			name:     "photon",
			response: `{"features":[{"properties":{"name":"Cafe Central","city":"Paris","country":"France","osm_key":"amenity","osm_value":"cafe"}}]}`,
			new:      NewPhoton, wantName: "Cafe Central", wantType: "food",
		},
		{
			name:     "nominatim",
			response: `{"name":"Central Station","display_name":"Central Station, Paris","category":"railway","type":"station","licence":"ODbL","address":{"city":"Paris"}}`,
			new:      NewNominatim, wantName: "Central Station", wantType: "travel",
		},
	}
	for _, test := range tests {
		t.Run(test.name, func(t *testing.T) {
			var requestPath, userAgent string
			server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				requestPath, userAgent = r.URL.String(), r.UserAgent()
				w.Header().Set("Content-Type", "application/json")
				_, _ = w.Write([]byte(test.response))
			}))
			defer server.Close()
			provider, err := test.new(server.URL, "ParuTracker tests", server.Client())
			if err != nil {
				t.Fatal(err)
			}
			result, err := provider.Reverse(
				context.Background(), Point{Latitude: 48.8, Longitude: 2.3},
			)
			if err != nil {
				t.Fatal(err)
			}
			if result.Name != test.wantName || result.Category != test.wantType {
				t.Fatalf("result = %#v", result)
			}
			if !strings.HasPrefix(requestPath, "/reverse?") ||
				!strings.Contains(requestPath, "lat=") ||
				userAgent != "ParuTracker tests" {
				t.Fatalf("request path/user-agent = %q / %q", requestPath, userAgent)
			}
		})
	}
}

func TestServiceLeavesTransientRetriesToDurableWorker(t *testing.T) {
	var calls atomic.Int32
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		if calls.Add(1) == 1 {
			http.Error(w, "temporary", http.StatusBadGateway)
			return
		}
		_, _ = w.Write([]byte(`{"features":[{"properties":{"name":"Recovered"}}]}`))
	}))
	defer server.Close()
	provider, err := NewPhoton(server.URL, "ParuTracker tests", server.Client())
	if err != nil {
		t.Fatal(err)
	}
	limiter, err := NewRateLimiter(1000)
	if err != nil {
		t.Fatal(err)
	}
	service := NewService(provider, nil, limiter)
	_, err = service.Reverse(
		context.Background(), Point{Latitude: 1, Longitude: 2},
	)
	if !errors.Is(err, ErrUpstream) || calls.Load() != 1 {
		t.Fatalf("first call error=%v calls=%d", err, calls.Load())
	}
	result, err := service.Reverse(
		context.Background(), Point{Latitude: 1, Longitude: 2},
	)
	if err != nil {
		t.Fatal(err)
	}
	if result.Name != "Recovered" || calls.Load() != 2 {
		t.Fatalf("second result=%#v calls=%d", result, calls.Load())
	}
}
