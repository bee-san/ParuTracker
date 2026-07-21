package config

import (
	"errors"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestLoadFromValidEnvironment(t *testing.T) {
	t.Parallel()
	cfg, err := LoadFrom(baseEnvironment(), os.ReadFile)
	if err != nil {
		t.Fatalf("LoadFrom() error = %v", err)
	}
	if cfg.ListenAddr != ":8080" || cfg.PublicURL.String() != "https://tracker.example" {
		t.Fatalf("unexpected config: %+v", cfg)
	}
	if cfg.ExportDir != "data/exports" {
		t.Fatalf("export directory = %q", cfg.ExportDir)
	}
	if got := string(cfg.BootstrapSecret.Bytes()); got != strings.Repeat("a", 32) {
		t.Fatalf("bootstrap secret = %q", got)
	}
	if got := cfg.BootstrapSecret.String(); got != "[REDACTED]" {
		t.Fatalf("secret String() = %q", got)
	}
}

func TestLoadFromSecretFile(t *testing.T) {
	t.Parallel()
	dir := t.TempDir()
	path := filepath.Join(dir, "bootstrap")
	if err := os.WriteFile(path, []byte(strings.Repeat("b", 40)+"\r\n"), 0o600); err != nil {
		t.Fatal(err)
	}
	env := baseEnvironment()
	env[2] = "PARUTRACKER_BOOTSTRAP_ADMIN_SECRET_FILE=" + path

	cfg, err := LoadFrom(env, os.ReadFile)
	if err != nil {
		t.Fatalf("LoadFrom() error = %v", err)
	}
	if got := string(cfg.BootstrapSecret.Bytes()); got != strings.Repeat("b", 40) {
		t.Fatalf("file secret = %q", got)
	}
}

func TestLoadFromRejectsInvalidConfiguration(t *testing.T) {
	t.Parallel()
	tests := []struct {
		name string
		env  []string
		want string
	}{
		{"missing database", baseEnvironment()[1:], "DATABASE_URL is required"},
		{"unknown variable", append(baseEnvironment(), "PARUTRACKER_DATABSE_URL=x"), "unknown configuration"},
		{"both secret sources", append(baseEnvironment(), "PARUTRACKER_BOOTSTRAP_ADMIN_SECRET_FILE=/secret"), "mutually exclusive"},
		{"short secret", replace(baseEnvironment(), 2, "PARUTRACKER_BOOTSTRAP_ADMIN_SECRET=short"), "at least 32 bytes"},
		{"known secret", replace(baseEnvironment(), 2, "PARUTRACKER_BOOTSTRAP_ADMIN_SECRET=replace-with-a-random-secret"), "known default"},
		{"bad public URL", replace(baseEnvironment(), 1, "PARUTRACKER_PUBLIC_URL=https://user:pass@example.test"), "must not include credentials"},
		{"bad listen address", append(baseEnvironment(), "PARUTRACKER_LISTEN_ADDR=8080"), "host:port"},
		{"bad duration", append(baseEnvironment(), "PARUTRACKER_SHUTDOWN_TIMEOUT=eventually"), "must be a duration"},
		{"empty export directory", append(baseEnvironment(), "PARUTRACKER_EXPORT_DIR=   "), "EXPORT_DIR must not be empty"},
		{
			"geocoder without user agent",
			append(baseEnvironment(), "PARUTRACKER_GEOCODER_URL=https://photon.example"),
			"GEOCODER_USER_AGENT is required",
		},
		{
			"unsupported geocoder provider",
			append(baseEnvironment(), "PARUTRACKER_GEOCODER_PROVIDER=unknown"),
			"must be photon or nominatim",
		},
	}
	for _, tt := range tests {
		tt := tt
		t.Run(tt.name, func(t *testing.T) {
			t.Parallel()
			_, err := LoadFrom(tt.env, func(string) ([]byte, error) {
				return nil, errors.New("unavailable")
			})
			if err == nil || !strings.Contains(err.Error(), tt.want) {
				t.Fatalf("LoadFrom() error = %v, want containing %q", err, tt.want)
			}
		})
	}
}

func TestLoadFromSecretFileErrorsAreSafe(t *testing.T) {
	t.Parallel()
	env := replace(baseEnvironment(), 2, "PARUTRACKER_BOOTSTRAP_ADMIN_SECRET_FILE=/run/secrets/bootstrap")
	_, err := LoadFrom(env, func(string) ([]byte, error) {
		return nil, os.ErrPermission
	})
	if err == nil || !strings.Contains(err.Error(), "read PARUTRACKER_BOOTSTRAP_ADMIN_SECRET_FILE") {
		t.Fatalf("LoadFrom() error = %v", err)
	}
}

func baseEnvironment() []string {
	return []string{
		"PARUTRACKER_DATABASE_URL=postgres://tracker:password@db:5432/tracker?sslmode=disable",
		"PARUTRACKER_PUBLIC_URL=https://tracker.example",
		"PARUTRACKER_BOOTSTRAP_ADMIN_SECRET=" + strings.Repeat("a", 32),
	}
}

func replace(values []string, index int, value string) []string {
	result := append([]string(nil), values...)
	result[index] = value
	return result
}
