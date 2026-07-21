package main

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"testing"

	"github.com/go-chi/chi/v5"

	"github.com/bee-san/ParuTracker/server/internal/platform/config"
)

func TestCommandRequiresExplicitMode(t *testing.T) {
	t.Parallel()
	var output bytes.Buffer
	cmd := command{stdout: &output, stderr: &output}
	if err := cmd.run(nil); err == nil || !strings.Contains(err.Error(), "usage") {
		t.Fatalf("run(nil) error = %v", err)
	}
	if err := cmd.run([]string{"unknown"}); err == nil || !strings.Contains(err.Error(), "unknown command") {
		t.Fatalf("run(unknown) error = %v", err)
	}
}

func TestHealthcheck(t *testing.T) {
	t.Parallel()
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		w.WriteHeader(http.StatusNoContent)
	}))
	defer server.Close()
	var output bytes.Buffer
	cmd := command{stdout: &output, stderr: &output}
	if err := cmd.healthcheck([]string{"--url", server.URL}); err != nil {
		t.Fatalf("healthcheck() error = %v", err)
	}
}

func TestDomainRuntimeRegistersDataControlRoutes(t *testing.T) {
	t.Parallel()
	publicURL, err := url.Parse("https://tracker.example")
	if err != nil {
		t.Fatal(err)
	}
	runtime, err := newDomainRuntime(nil, config.Config{
		PublicURL: publicURL,
		ExportDir: t.TempDir(),
	}, nil)
	if err != nil {
		t.Fatal(err)
	}
	router := chi.NewRouter()
	runtime.RegisterRoutes(router)

	routes := make(map[string]bool)
	if err := chi.Walk(router, func(
		method string,
		route string,
		_ http.Handler,
		_ ...func(http.Handler) http.Handler,
	) error {
		routes[method+" "+route] = true
		return nil
	}); err != nil {
		t.Fatal(err)
	}
	for _, route := range []string{
		"POST /api/v1/exports",
		"GET /api/v1/exports/{export_id}",
		"GET /api/v1/exports/{export_id}/download",
		"DELETE /api/v1/exports/{export_id}",
		"POST /api/v1/me/location-data/deletion-preview",
		"DELETE /api/v1/me/location-data",
		"GET /api/v1/me/location-data/deletions/{deletion_id}",
	} {
		if !routes[route] {
			t.Errorf("route %q is not registered", route)
		}
	}
}

func TestConfiguredGeocoderIsExposedByServerInfo(t *testing.T) {
	t.Parallel()
	publicURL, err := url.Parse("https://tracker.example")
	if err != nil {
		t.Fatal(err)
	}
	runtime, err := newDomainRuntime(nil, config.Config{
		PublicURL:         publicURL,
		ExportDir:         t.TempDir(),
		GeocoderURL:       "https://photon.example",
		GeocoderProvider:  "photon",
		GeocoderUserAgent: "ParuTracker test",
		GeocoderRate:      1,
	}, nil)
	if err != nil {
		t.Fatal(err)
	}
	request := httptest.NewRequest(http.MethodGet, "/api/v1/server-info", nil)
	response := httptest.NewRecorder()
	serverInfo(runtime.cfg, runtime.geocoder).ServeHTTP(response, request)
	if response.Code != http.StatusOK {
		t.Fatalf("server-info status = %d", response.Code)
	}
	var payload struct {
		Capabilities struct {
			ReverseGeocoding bool    `json:"reverse_geocoding"`
			Attribution      *string `json:"geocoder_attribution"`
		} `json:"capabilities"`
	}
	if err := json.NewDecoder(response.Body).Decode(&payload); err != nil {
		t.Fatal(err)
	}
	if !payload.Capabilities.ReverseGeocoding ||
		payload.Capabilities.Attribution == nil ||
		!strings.Contains(*payload.Capabilities.Attribution, "OpenStreetMap") {
		t.Fatalf("geocoder capabilities = %+v", payload.Capabilities)
	}
}

func TestEnrollmentURIContainsVersionedServerAndCode(t *testing.T) {
	t.Parallel()
	serverURL, err := url.Parse("https://tracker.example/household")
	if err != nil {
		t.Fatal(err)
	}
	value, err := url.Parse(enrollmentURI(serverURL, "code_1234"))
	if err != nil {
		t.Fatal(err)
	}
	if value.Scheme != "parutracker" || value.Host != "enroll" ||
		value.Query().Get("v") != "1" ||
		value.Query().Get("server") != serverURL.String() ||
		value.Query().Get("code") != "code_1234" {
		t.Fatalf("enrollment URI = %q", value.String())
	}
}
