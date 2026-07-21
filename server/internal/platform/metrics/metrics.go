package metrics

import (
	"context"
	"net/http"
	"strconv"
	"time"

	"github.com/go-chi/chi/v5"
	"github.com/go-chi/chi/v5/middleware"
	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"
	"github.com/prometheus/client_golang/prometheus"
	"github.com/prometheus/client_golang/prometheus/promhttp"
)

type PoolStats interface {
	Stat() *pgxpool.Stat
}

type Metrics struct {
	registry        *prometheus.Registry
	requestDuration *prometheus.HistogramVec
	requestsTotal   *prometheus.CounterVec
	inFlight        prometheus.Gauge
	panicsTotal     prometheus.Counter
	ingestSamples   *prometheus.CounterVec
	realtimeCurrent prometheus.Gauge
	realtimeClosed  *prometheus.CounterVec
}

func New(pool PoolStats) *Metrics {
	m := &Metrics{
		registry: prometheus.NewRegistry(),
		requestDuration: prometheus.NewHistogramVec(prometheus.HistogramOpts{
			Namespace: "parutracker",
			Subsystem: "http",
			Name:      "request_duration_seconds",
			Help:      "Duration of completed HTTP requests.",
			Buckets:   prometheus.DefBuckets,
		}, []string{"method", "route", "status"}),
		requestsTotal: prometheus.NewCounterVec(prometheus.CounterOpts{
			Namespace: "parutracker",
			Subsystem: "http",
			Name:      "requests_total",
			Help:      "Number of completed HTTP requests.",
		}, []string{"method", "route", "status"}),
		inFlight: prometheus.NewGauge(prometheus.GaugeOpts{
			Namespace: "parutracker",
			Subsystem: "http",
			Name:      "requests_in_flight",
			Help:      "Number of HTTP requests currently being served.",
		}),
		panicsTotal: prometheus.NewCounter(prometheus.CounterOpts{
			Namespace: "parutracker",
			Subsystem: "http",
			Name:      "panics_total",
			Help:      "Number of recovered HTTP handler panics.",
		}),
		ingestSamples: prometheus.NewCounterVec(prometheus.CounterOpts{
			Namespace: "parutracker",
			Subsystem: "ingest",
			Name:      "samples_total",
			Help:      "Number of sample outcomes returned by ingestion.",
		}, []string{"outcome"}),
		realtimeCurrent: prometheus.NewGauge(prometheus.GaugeOpts{
			Namespace: "parutracker",
			Subsystem: "realtime",
			Name:      "connections",
			Help:      "Number of active realtime connections.",
		}),
		realtimeClosed: prometheus.NewCounterVec(prometheus.CounterOpts{
			Namespace: "parutracker",
			Subsystem: "realtime",
			Name:      "disconnects_total",
			Help:      "Number of realtime disconnections by bounded reason.",
		}, []string{"reason"}),
	}
	m.registry.MustRegister(
		m.requestDuration,
		m.requestsTotal,
		m.inFlight,
		m.panicsTotal,
		m.ingestSamples,
		m.realtimeCurrent,
		m.realtimeClosed,
	)
	for _, outcome := range []string{"accepted", "duplicate", "rejected"} {
		m.ingestSamples.WithLabelValues(outcome)
	}
	for _, reason := range []string{
		"authorization_changed",
		"buffer_overflow",
		"client_closed",
		"shutdown",
		"other",
	} {
		m.realtimeClosed.WithLabelValues(reason)
	}
	if pool != nil {
		m.registerPool(pool)
		if queue, ok := pool.(queryRower); ok {
			m.registry.MustRegister(newDerivationCollector(queue))
		}
	}
	return m
}

func (m *Metrics) Handler() http.Handler {
	return promhttp.HandlerFor(m.registry, promhttp.HandlerOpts{
		ErrorHandling: promhttp.HTTPErrorOnError,
	})
}

func (m *Metrics) Middleware(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		started := time.Now()
		m.inFlight.Inc()
		defer m.inFlight.Dec()
		wrapped := middleware.NewWrapResponseWriter(w, r.ProtoMajor)
		next.ServeHTTP(wrapped, r)

		route := chi.RouteContext(r.Context()).RoutePattern()
		if route == "" {
			route = "unmatched"
		}
		method := normalizedMethod(r.Method)
		status := strconv.Itoa(wrapped.Status())
		m.requestsTotal.WithLabelValues(method, route, status).Inc()
		m.requestDuration.WithLabelValues(method, route, status).Observe(time.Since(started).Seconds())
	})
}

func (m *Metrics) CountPanic() {
	m.panicsTotal.Inc()
}

func (m *Metrics) AddIngestSamples(outcome string, count int) {
	if m == nil || count <= 0 {
		return
	}
	switch outcome {
	case "accepted", "duplicate", "rejected":
		m.ingestSamples.WithLabelValues(outcome).Add(float64(count))
	}
}

func (m *Metrics) RealtimeConnected() {
	if m != nil {
		m.realtimeCurrent.Inc()
	}
}

func (m *Metrics) RealtimeDisconnected(reason string) {
	if m == nil {
		return
	}
	switch reason {
	case "authorization_changed", "buffer_overflow", "client_closed", "shutdown":
	default:
		reason = "other"
	}
	m.realtimeCurrent.Dec()
	m.realtimeClosed.WithLabelValues(reason).Inc()
}

func (m *Metrics) registerPool(pool PoolStats) {
	gauges := []prometheus.Collector{
		prometheus.NewGaugeFunc(prometheus.GaugeOpts{
			Namespace: "parutracker", Subsystem: "db_pool", Name: "acquired_connections",
			Help: "Connections currently acquired from the PostgreSQL pool.",
		}, func() float64 { return float64(pool.Stat().AcquiredConns()) }),
		prometheus.NewGaugeFunc(prometheus.GaugeOpts{
			Namespace: "parutracker", Subsystem: "db_pool", Name: "idle_connections",
			Help: "Idle connections in the PostgreSQL pool.",
		}, func() float64 { return float64(pool.Stat().IdleConns()) }),
		prometheus.NewGaugeFunc(prometheus.GaugeOpts{
			Namespace: "parutracker", Subsystem: "db_pool", Name: "total_connections",
			Help: "Total connections in the PostgreSQL pool.",
		}, func() float64 { return float64(pool.Stat().TotalConns()) }),
		prometheus.NewGaugeFunc(prometheus.GaugeOpts{
			Namespace: "parutracker", Subsystem: "db_pool", Name: "max_connections",
			Help: "Configured maximum connections in the PostgreSQL pool.",
		}, func() float64 { return float64(pool.Stat().MaxConns()) }),
	}
	m.registry.MustRegister(gauges...)
}

type queryRower interface {
	QueryRow(context.Context, string, ...any) pgx.Row
}

type derivationCollector struct {
	query queryRower

	queueDepth     *prometheus.Desc
	oldestQueueAge *prometheus.Desc
	jobs           *prometheus.Desc
	duration       *prometheus.Desc
}

func newDerivationCollector(query queryRower) *derivationCollector {
	return &derivationCollector{
		query: query,
		queueDepth: prometheus.NewDesc(
			"parutracker_derivation_queue_depth",
			"Number of derivation jobs currently queued.",
			nil,
			nil,
		),
		oldestQueueAge: prometheus.NewDesc(
			"parutracker_derivation_queue_oldest_age_seconds",
			"Age in seconds of the oldest queued derivation job.",
			nil,
			nil,
		),
		jobs: prometheus.NewDesc(
			"parutracker_derivation_jobs",
			"Current number of derivation jobs by bounded status.",
			[]string{"status"},
			nil,
		),
		duration: prometheus.NewDesc(
			"parutracker_derivation_duration_seconds",
			"Observed derivation completion duration by bounded statistic.",
			[]string{"statistic"},
			nil,
		),
	}
}

func (c *derivationCollector) Describe(ch chan<- *prometheus.Desc) {
	ch <- c.queueDepth
	ch <- c.oldestQueueAge
	ch <- c.jobs
	ch <- c.duration
}

func (c *derivationCollector) Collect(ch chan<- prometheus.Metric) {
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancel()

	var queued, running, succeeded, failed, cancelled int64
	var oldestAge, averageDuration, maximumDuration float64
	err := c.query.QueryRow(ctx, `
		SELECT
			count(*) FILTER (WHERE status = 'queued'),
			count(*) FILTER (WHERE status = 'running'),
			count(*) FILTER (WHERE status = 'succeeded'),
			count(*) FILTER (WHERE status = 'failed'),
			count(*) FILTER (WHERE status = 'cancelled'),
			COALESCE(
				GREATEST(
					0,
					EXTRACT(EPOCH FROM (
						clock_timestamp() -
						min(created_at) FILTER (WHERE status = 'queued')
					))
				),
				0
			)::double precision,
			COALESCE(
				avg(EXTRACT(EPOCH FROM (completed_at - started_at)))
					FILTER (WHERE started_at IS NOT NULL AND completed_at IS NOT NULL),
				0
			)::double precision,
			COALESCE(
				max(EXTRACT(EPOCH FROM (completed_at - started_at)))
					FILTER (WHERE started_at IS NOT NULL AND completed_at IS NOT NULL),
				0
			)::double precision
		FROM derivation_rebuilds
	`).Scan(
		&queued,
		&running,
		&succeeded,
		&failed,
		&cancelled,
		&oldestAge,
		&averageDuration,
		&maximumDuration,
	)
	if err != nil {
		return
	}

	ch <- prometheus.MustNewConstMetric(c.queueDepth, prometheus.GaugeValue, float64(queued))
	ch <- prometheus.MustNewConstMetric(c.oldestQueueAge, prometheus.GaugeValue, oldestAge)
	for status, count := range map[string]int64{
		"queued":    queued,
		"running":   running,
		"succeeded": succeeded,
		"failed":    failed,
		"cancelled": cancelled,
	} {
		ch <- prometheus.MustNewConstMetric(c.jobs, prometheus.GaugeValue, float64(count), status)
	}
	ch <- prometheus.MustNewConstMetric(
		c.duration,
		prometheus.GaugeValue,
		averageDuration,
		"average",
	)
	ch <- prometheus.MustNewConstMetric(
		c.duration,
		prometheus.GaugeValue,
		maximumDuration,
		"maximum",
	)
}

func normalizedMethod(method string) string {
	switch method {
	case http.MethodGet, http.MethodHead, http.MethodPost, http.MethodPut,
		http.MethodPatch, http.MethodDelete, http.MethodOptions:
		return method
	default:
		return "OTHER"
	}
}
