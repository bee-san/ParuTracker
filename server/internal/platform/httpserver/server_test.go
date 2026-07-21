package httpserver

import (
	"bytes"
	"context"
	"errors"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/go-chi/chi/v5"

	"github.com/bee-san/ParuTracker/server/internal/platform/config"
	"github.com/bee-san/ParuTracker/server/internal/platform/logging"
	platformmetrics "github.com/bee-san/ParuTracker/server/internal/platform/metrics"
)

type readinessFunc func(context.Context) error

func (f readinessFunc) Check(ctx context.Context) error {
	return f(ctx)
}

func TestHealthAndReadiness(t *testing.T) {
	t.Parallel()
	var mu sync.RWMutex
	readyErr := errors.New("database unavailable")
	checker := readinessFunc(func(context.Context) error {
		mu.RLock()
		defer mu.RUnlock()
		return readyErr
	})
	server := testServer(t, checker, nil)

	assertStatus(t, server.Handler(), "/healthz", http.StatusOK)
	assertStatus(t, server.Handler(), "/readyz", http.StatusServiceUnavailable)
	mu.Lock()
	readyErr = nil
	mu.Unlock()
	assertStatus(t, server.Handler(), "/readyz", http.StatusOK)
}

func TestMetricsDoNotUseRequestValuesAsLabels(t *testing.T) {
	t.Parallel()
	routes := RouteRegistrarFunc(func(router chi.Router) {
		router.Get("/api/v1/users/{userID}", func(w http.ResponseWriter, _ *http.Request) {
			w.WriteHeader(http.StatusNoContent)
		})
	})
	server := testServer(t, readinessFunc(func(context.Context) error { return nil }), routes)
	assertStatus(t, server.Handler(), "/api/v1/users/private-user-coordinate-47.1", http.StatusNoContent)

	request := httptest.NewRequest(http.MethodGet, "/metrics", nil)
	response := httptest.NewRecorder()
	server.Handler().ServeHTTP(response, request)
	body := response.Body.String()
	if response.Code != http.StatusOK {
		t.Fatalf("GET /metrics status = %d, body = %s", response.Code, body)
	}
	if strings.Contains(body, "private-user") || strings.Contains(body, "47.1") {
		t.Fatalf("metrics contain request values: %s", body)
	}
	if !strings.Contains(body, `route="/api/v1/users/{userID}"`) {
		t.Fatalf("metrics do not contain route template: %s", body)
	}
}

func TestRequestIDAndRecovery(t *testing.T) {
	t.Parallel()
	routes := RouteRegistrarFunc(func(router chi.Router) {
		router.Get("/panic", func(http.ResponseWriter, *http.Request) {
			panic("token=must-not-be-logged")
		})
	})
	server := testServer(t, readinessFunc(func(context.Context) error { return nil }), routes)
	request := httptest.NewRequest(http.MethodGet, "/panic?latitude=47.1", nil)
	request.Header.Set("X-Request-ID", "invalid request id with spaces")
	response := httptest.NewRecorder()
	server.Handler().ServeHTTP(response, request)
	if response.Code != http.StatusInternalServerError {
		t.Fatalf("panic response = %d", response.Code)
	}
	if id := response.Header().Get("X-Request-ID"); !validRequestID.MatchString(id) {
		t.Fatalf("generated request ID = %q", id)
	}
}

func TestValidRequestIDIsPreserved(t *testing.T) {
	t.Parallel()
	server := testServer(t, readinessFunc(func(context.Context) error { return nil }), nil)
	const requestID = "550e8400-e29b-41d4-a716-446655440000"
	request := httptest.NewRequest(http.MethodGet, "/healthz", nil)
	request.Header.Set("X-Request-ID", requestID)
	response := httptest.NewRecorder()
	server.Handler().ServeHTTP(response, request)
	if got := response.Header().Get("X-Request-ID"); got != requestID {
		t.Fatalf("X-Request-ID = %q, want %q", got, requestID)
	}
}

func TestBodyLimit(t *testing.T) {
	t.Parallel()
	routes := RouteRegistrarFunc(func(router chi.Router) {
		router.Post("/read", func(w http.ResponseWriter, r *http.Request) {
			_, err := io.ReadAll(r.Body)
			if err != nil {
				writeJSONError(w, http.StatusRequestEntityTooLarge, "body_too_large")
				return
			}
			w.WriteHeader(http.StatusNoContent)
		})
	})
	server := testServer(t, readinessFunc(func(context.Context) error { return nil }), routes)
	request := httptest.NewRequest(http.MethodPost, "/read", strings.NewReader(strings.Repeat("x", 2048)))
	response := httptest.NewRecorder()
	server.Handler().ServeHTTP(response, request)
	if response.Code != http.StatusRequestEntityTooLarge {
		t.Fatalf("oversized body status = %d", response.Code)
	}
}

func TestBodyLimitAllowsIngestionHandlerToApplyItsDocumentedLimits(t *testing.T) {
	t.Parallel()
	routes := RouteRegistrarFunc(func(router chi.Router) {
		router.Post("/api/v1/samples:batch", func(w http.ResponseWriter, r *http.Request) {
			body, err := io.ReadAll(r.Body)
			if err != nil {
				writeJSONError(w, http.StatusRequestEntityTooLarge, "body_too_large")
				return
			}
			w.WriteHeader(http.StatusNoContent)
			_, _ = w.Write(body[:0])
		})
	})
	server := testServer(t, readinessFunc(func(context.Context) error { return nil }), routes)

	request := httptest.NewRequest(
		http.MethodPost,
		"/api/v1/samples:batch",
		strings.NewReader(strings.Repeat("x", 2048)),
	)
	response := httptest.NewRecorder()
	server.Handler().ServeHTTP(response, request)
	if response.Code != http.StatusNoContent {
		t.Fatalf("ingestion body status = %d", response.Code)
	}
}

func TestServerBoundsRequestHeaders(t *testing.T) {
	t.Parallel()
	server := testServer(t, readinessFunc(func(context.Context) error { return nil }), nil)
	if server.httpServer.MaxHeaderBytes != maxRequestHeaderBytes {
		t.Fatalf(
			"MaxHeaderBytes = %d, want %d",
			server.httpServer.MaxHeaderBytes,
			maxRequestHeaderBytes,
		)
	}
}

func TestServeDrainsInFlightRequest(t *testing.T) {
	t.Parallel()
	started := make(chan struct{})
	release := make(chan struct{})
	routes := RouteRegistrarFunc(func(router chi.Router) {
		router.Get("/slow", func(w http.ResponseWriter, _ *http.Request) {
			close(started)
			<-release
			w.WriteHeader(http.StatusNoContent)
		})
	})
	server := testServer(t, readinessFunc(func(context.Context) error { return nil }), routes)
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	serveDone := make(chan error, 1)
	go func() { serveDone <- server.Serve(ctx, listener) }()

	responseDone := make(chan error, 1)
	go func() {
		response, err := http.Get("http://" + listener.Addr().String() + "/slow")
		if err == nil {
			defer response.Body.Close()
			if response.StatusCode != http.StatusNoContent {
				err = errors.New("unexpected response status")
			}
		}
		responseDone <- err
	}()
	<-started
	cancel()
	close(release)

	if err := <-responseDone; err != nil {
		t.Fatalf("in-flight request failed: %v", err)
	}
	select {
	case err := <-serveDone:
		if err != nil {
			t.Fatalf("Serve() error = %v", err)
		}
	case <-time.After(2 * time.Second):
		t.Fatal("Serve() did not shut down")
	}
}

type lifecycleRoutes struct {
	shutdownCalled chan struct{}
}

func (l *lifecycleRoutes) RegisterRoutes(router chi.Router) {
	router.Get("/ok", func(w http.ResponseWriter, _ *http.Request) {
		w.WriteHeader(http.StatusNoContent)
	})
}

func (l *lifecycleRoutes) Shutdown(context.Context) error {
	close(l.shutdownCalled)
	return nil
}

func TestServeInvokesDomainShutdownHook(t *testing.T) {
	t.Parallel()
	routes := &lifecycleRoutes{shutdownCalled: make(chan struct{})}
	server := testServer(t, readinessFunc(func(context.Context) error { return nil }), routes)
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan error, 1)
	go func() { done <- server.Serve(ctx, listener) }()
	cancel()
	if err := <-done; err != nil {
		t.Fatalf("Serve() error = %v", err)
	}
	select {
	case <-routes.shutdownCalled:
	default:
		t.Fatal("domain shutdown hook was not called")
	}
}

func testServer(t *testing.T, checker ReadinessChecker, routes RouteRegistrar) *Server {
	t.Helper()
	cfg := config.Config{
		ListenAddr:        "127.0.0.1:0",
		MaxBodyBytes:      1024,
		ReadHeaderTimeout: time.Second,
		ReadTimeout:       time.Second,
		WriteTimeout:      time.Second,
		IdleTimeout:       time.Second,
		ShutdownTimeout:   time.Second,
	}
	return New(Dependencies{
		Config:    cfg,
		Logger:    logging.New(&bytes.Buffer{}, "debug"),
		Readiness: checker,
		Metrics:   platformmetrics.New(nil),
		Routes:    routes,
	})
}

func assertStatus(t *testing.T, handler http.Handler, path string, want int) {
	t.Helper()
	request := httptest.NewRequest(http.MethodGet, path, nil)
	response := httptest.NewRecorder()
	handler.ServeHTTP(response, request)
	if response.Code != want {
		t.Fatalf("GET %s status = %d, want %d; body = %s", path, response.Code, want, response.Body.String())
	}
}
