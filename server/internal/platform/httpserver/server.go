package httpserver

import (
	"context"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"net"
	"net/http"
	"regexp"
	"strings"
	"time"

	"github.com/go-chi/chi/v5"
	"github.com/go-chi/chi/v5/middleware"

	"github.com/bee-san/ParuTracker/server/internal/platform/config"
	platformmetrics "github.com/bee-san/ParuTracker/server/internal/platform/metrics"
)

type RouteRegistrar interface {
	RegisterRoutes(chi.Router)
}

type RouteRegistrarFunc func(chi.Router)

func (f RouteRegistrarFunc) RegisterRoutes(router chi.Router) {
	f(router)
}

type ReadinessChecker interface {
	Check(context.Context) error
}

type GracefulShutdowner interface {
	Shutdown(context.Context) error
}

type Dependencies struct {
	Config    config.Config
	Logger    *slog.Logger
	Readiness ReadinessChecker
	Metrics   *platformmetrics.Metrics
	Routes    RouteRegistrar
}

type Server struct {
	httpServer      *http.Server
	shutdownTimeout time.Duration
	shutdowner      GracefulShutdowner
}

func New(deps Dependencies) *Server {
	router := chi.NewRouter()
	router.Use(requestID)
	router.Use(deps.Metrics.Middleware)
	router.Use(accessLog(deps.Logger))
	router.Use(recovery(deps.Logger, deps.Metrics))
	router.Use(maxBody(deps.Config.MaxBodyBytes))

	router.Get("/healthz", health)
	router.Get("/readyz", ready(deps.Readiness))
	router.Handle("/metrics", metricsAuth(deps.Config.MetricsAuthToken, deps.Metrics.Handler()))
	if deps.Routes != nil {
		deps.Routes.RegisterRoutes(router)
	}
	router.NotFound(jsonError(http.StatusNotFound, "not_found"))
	router.MethodNotAllowed(jsonError(http.StatusMethodNotAllowed, "method_not_allowed"))

	return &Server{
		httpServer: &http.Server{
			Addr:              deps.Config.ListenAddr,
			Handler:           router,
			ReadHeaderTimeout: deps.Config.ReadHeaderTimeout,
			ReadTimeout:       deps.Config.ReadTimeout,
			WriteTimeout:      deps.Config.WriteTimeout,
			IdleTimeout:       deps.Config.IdleTimeout,
			MaxHeaderBytes:    maxRequestHeaderBytes,
		},
		shutdownTimeout: deps.Config.ShutdownTimeout,
		shutdowner:      shutdowner(deps.Routes),
	}
}

func (s *Server) Handler() http.Handler {
	return s.httpServer.Handler
}

func (s *Server) Serve(ctx context.Context, listener net.Listener) error {
	errCh := make(chan error, 1)
	go func() {
		errCh <- s.httpServer.Serve(listener)
	}()

	select {
	case err := <-errCh:
		if errors.Is(err, http.ErrServerClosed) {
			return nil
		}
		return err
	case <-ctx.Done():
	}

	shutdownCtx, cancel := context.WithTimeout(context.Background(), s.shutdownTimeout)
	defer cancel()
	shutdownDone := make(chan error, 1)
	go func() {
		shutdownDone <- s.httpServer.Shutdown(shutdownCtx)
	}()
	var lifecycleErr error
	if s.shutdowner != nil {
		lifecycleErr = s.shutdowner.Shutdown(shutdownCtx)
	}
	shutdownErr := <-shutdownDone
	if shutdownErr != nil {
		_ = s.httpServer.Close()
	}
	serveErr := <-errCh
	if !errors.Is(serveErr, http.ErrServerClosed) {
		return serveErr
	}
	if shutdownErr != nil {
		return shutdownErr
	}
	return lifecycleErr
}

func (s *Server) ListenAndServe(ctx context.Context) error {
	listener, err := net.Listen("tcp", s.httpServer.Addr)
	if err != nil {
		return err
	}
	return s.Serve(ctx, listener)
}

type contextKey uint8

const requestIDKey contextKey = iota

const (
	maxIngestRequestBytes int64 = 10 << 20
	maxRequestHeaderBytes       = 64 << 10
)

var validRequestID = regexp.MustCompile(
	`^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[1-5][0-9a-fA-F]{3}-[89aAbB][0-9a-fA-F]{3}-[0-9a-fA-F]{12}$`,
)

func RequestID(ctx context.Context) string {
	value, _ := ctx.Value(requestIDKey).(string)
	return value
}

func requestID(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		id := r.Header.Get("X-Request-ID")
		if !validRequestID.MatchString(id) {
			var random [16]byte
			if _, err := rand.Read(random[:]); err != nil {
				sum := sha256.Sum256([]byte(time.Now().UTC().String()))
				copy(random[:], sum[:])
			}
			random[6] = (random[6] & 0x0f) | 0x40
			random[8] = (random[8] & 0x3f) | 0x80
			id = fmt.Sprintf("%08x-%04x-%04x-%04x-%012x",
				random[0:4], random[4:6], random[6:8], random[8:10], random[10:16],
			)
		}
		w.Header().Set("X-Request-ID", id)
		next.ServeHTTP(w, r.WithContext(context.WithValue(r.Context(), requestIDKey, id)))
	})
}

func maxBody(limit int64) func(http.Handler) http.Handler {
	return func(next http.Handler) http.Handler {
		return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			if r.Body != nil {
				requestLimit := limit
				if r.URL.Path == "/api/v1/samples:batch" {
					requestLimit = max(requestLimit, maxIngestRequestBytes)
				}
				r.Body = http.MaxBytesReader(w, r.Body, requestLimit)
			}
			next.ServeHTTP(w, r)
		})
	}
}

func recovery(logger *slog.Logger, metrics *platformmetrics.Metrics) func(http.Handler) http.Handler {
	return func(next http.Handler) http.Handler {
		return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			defer func() {
				if recovered := recover(); recovered != nil {
					metrics.CountPanic()
					logger.ErrorContext(r.Context(), "http handler panic recovered",
						"request_id", RequestID(r.Context()),
						"method", r.Method,
					)
					writeJSONError(w, http.StatusInternalServerError, "internal_error")
				}
			}()
			next.ServeHTTP(w, r)
		})
	}
}

func accessLog(logger *slog.Logger) func(http.Handler) http.Handler {
	return func(next http.Handler) http.Handler {
		return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			started := time.Now()
			recorder := middleware.NewWrapResponseWriter(w, r.ProtoMajor)
			next.ServeHTTP(recorder, r)
			route := chi.RouteContext(r.Context()).RoutePattern()
			if route == "" {
				route = "unmatched"
			}
			logger.InfoContext(r.Context(), "http request",
				"request_id", RequestID(r.Context()),
				"method", r.Method,
				"route", route,
				"status", recorder.Status(),
				"duration_ms", time.Since(started).Milliseconds(),
			)
		})
	}
}

func metricsAuth(secret config.Secret, next http.Handler) http.Handler {
	if secret.IsZero() {
		return next
	}
	expected := sha256.Sum256(secret.Bytes())
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		provided := strings.TrimPrefix(r.Header.Get("Authorization"), "Bearer ")
		actual := sha256.Sum256([]byte(provided))
		if provided == "" || subtle.ConstantTimeCompare(actual[:], expected[:]) != 1 {
			w.Header().Set("WWW-Authenticate", "Bearer")
			writeJSONError(w, http.StatusUnauthorized, "unauthorized")
			return
		}
		next.ServeHTTP(w, r)
	})
}

func jsonError(status int, code string) http.HandlerFunc {
	return func(w http.ResponseWriter, _ *http.Request) {
		writeJSONError(w, status, code)
	}
}

func writeJSONError(w http.ResponseWriter, status int, code string) {
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(map[string]string{"error": code})
}

func shutdowner(routes RouteRegistrar) GracefulShutdowner {
	value, _ := routes.(GracefulShutdowner)
	return value
}
