package metrics

import (
	"context"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"github.com/jackc/pgx/v5"
	"github.com/prometheus/client_golang/prometheus"
	"github.com/prometheus/client_golang/prometheus/promhttp"
)

func TestDomainMetricsUseOnlyBoundedLabels(t *testing.T) {
	metrics := New(nil)
	metrics.AddIngestSamples("accepted", 2)
	metrics.AddIngestSamples("private-user-id", 10)
	metrics.RealtimeConnected()
	metrics.RealtimeDisconnected("token-private-value")

	response := httptest.NewRecorder()
	metrics.Handler().ServeHTTP(response, httptest.NewRequest(http.MethodGet, "/metrics", nil))
	body := response.Body.String()
	if response.Code != http.StatusOK {
		t.Fatalf("metrics status = %d, body = %s", response.Code, body)
	}
	for _, expected := range []string{
		`parutracker_ingest_samples_total{outcome="accepted"} 2`,
		`parutracker_realtime_connections 0`,
		`parutracker_realtime_disconnects_total{reason="other"} 1`,
	} {
		if !strings.Contains(body, expected) {
			t.Fatalf("metrics missing %q:\n%s", expected, body)
		}
	}
	if strings.Contains(body, "private-user-id") ||
		strings.Contains(body, "token-private-value") {
		t.Fatalf("metrics contain unbounded values:\n%s", body)
	}
}

type derivationQuery struct{}

func (derivationQuery) QueryRow(context.Context, string, ...any) pgx.Row {
	return derivationRow{}
}

type derivationRow struct{}

func (derivationRow) Scan(destinations ...any) error {
	counts := []int64{3, 1, 8, 2, 1}
	for index, count := range counts {
		*destinations[index].(*int64) = count
	}
	*destinations[5].(*float64) = 12
	*destinations[6].(*float64) = 4.5
	*destinations[7].(*float64) = 9
	return nil
}

func TestDerivationCollectorExportsSafeQueueAndCompletionMetrics(t *testing.T) {
	registry := prometheus.NewPedanticRegistry()
	registry.MustRegister(newDerivationCollector(derivationQuery{}))
	handler := promhttp.HandlerFor(registry, promhttp.HandlerOpts{})
	response := httptest.NewRecorder()
	handler.ServeHTTP(response, httptest.NewRequest(http.MethodGet, "/metrics", nil))
	body := response.Body.String()
	if response.Code != http.StatusOK {
		t.Fatalf("collector status = %d, body = %s", response.Code, body)
	}
	for _, expected := range []string{
		`parutracker_derivation_queue_depth 3`,
		`parutracker_derivation_queue_oldest_age_seconds 12`,
		`parutracker_derivation_jobs{status="failed"} 2`,
		`parutracker_derivation_duration_seconds{statistic="average"} 4.5`,
		`parutracker_derivation_duration_seconds{statistic="maximum"} 9`,
	} {
		if !strings.Contains(body, expected) {
			t.Fatalf("collector missing %q:\n%s", expected, body)
		}
	}
}
