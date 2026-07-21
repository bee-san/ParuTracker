package config

import (
	"errors"
	"fmt"
	"net"
	"net/url"
	"os"
	"strconv"
	"strings"
	"time"
)

const prefix = "PARUTRACKER_"

type Secret struct {
	value []byte
}

func (s Secret) Bytes() []byte {
	return append([]byte(nil), s.value...)
}

func (s Secret) IsZero() bool {
	return len(s.value) == 0
}

func (Secret) String() string {
	return "[REDACTED]"
}

func (Secret) GoString() string {
	return "[REDACTED]"
}

type Config struct {
	DatabaseURL          string
	PublicURL            *url.URL
	ListenAddr           string
	BootstrapSecret      Secret
	LogLevel             string
	MigrationsDir        string
	MaxBodyBytes         int64
	ReadHeaderTimeout    time.Duration
	ReadTimeout          time.Duration
	WriteTimeout         time.Duration
	IdleTimeout          time.Duration
	ShutdownTimeout      time.Duration
	MigrationLockTimeout time.Duration
	DBConnectTimeout     time.Duration
	DBMaxConnections     int32
	DBMinConnections     int32
	MetricsAuthToken     Secret
	MapStyleURL          string
	GeocoderURL          string
	GeocoderProvider     string
	GeocoderUserAgent    string
	GeocoderRate         float64
	ExportDir            string
}

var allowed = map[string]struct{}{
	"PARUTRACKER_DATABASE_URL":                {},
	"PARUTRACKER_PUBLIC_URL":                  {},
	"PARUTRACKER_LISTEN_ADDR":                 {},
	"PARUTRACKER_BOOTSTRAP_ADMIN_SECRET":      {},
	"PARUTRACKER_BOOTSTRAP_ADMIN_SECRET_FILE": {},
	"PARUTRACKER_LOG_LEVEL":                   {},
	"PARUTRACKER_MIGRATIONS_DIR":              {},
	"PARUTRACKER_MAX_BODY_BYTES":              {},
	"PARUTRACKER_HTTP_READ_HEADER_TIMEOUT":    {},
	"PARUTRACKER_HTTP_READ_TIMEOUT":           {},
	"PARUTRACKER_HTTP_WRITE_TIMEOUT":          {},
	"PARUTRACKER_HTTP_IDLE_TIMEOUT":           {},
	"PARUTRACKER_SHUTDOWN_TIMEOUT":            {},
	"PARUTRACKER_MIGRATION_LOCK_TIMEOUT":      {},
	"PARUTRACKER_DB_CONNECT_TIMEOUT":          {},
	"PARUTRACKER_DB_MAX_CONNECTIONS":          {},
	"PARUTRACKER_DB_MIN_CONNECTIONS":          {},
	"PARUTRACKER_METRICS_AUTH_TOKEN":          {},
	"PARUTRACKER_METRICS_AUTH_TOKEN_FILE":     {},
	"PARUTRACKER_MAP_STYLE_URL":               {},
	"PARUTRACKER_GEOCODER_URL":                {},
	"PARUTRACKER_GEOCODER_PROVIDER":           {},
	"PARUTRACKER_GEOCODER_USER_AGENT":         {},
	"PARUTRACKER_GEOCODER_RATE_PER_SECOND":    {},
	"PARUTRACKER_EXPORT_DIR":                  {},
}

func Load() (Config, error) {
	return LoadFrom(os.Environ(), os.ReadFile)
}

func LoadFrom(environ []string, readFile func(string) ([]byte, error)) (Config, error) {
	values := make(map[string]string, len(environ))
	for _, entry := range environ {
		key, value, ok := strings.Cut(entry, "=")
		if !ok {
			continue
		}
		if strings.HasPrefix(key, prefix) {
			if _, ok := allowed[key]; !ok {
				return Config{}, fmt.Errorf("unknown configuration variable %s", key)
			}
			values[key] = value
		}
	}

	databaseURL, err := required(values, "PARUTRACKER_DATABASE_URL")
	if err != nil {
		return Config{}, err
	}
	if err := validateDatabaseURL(databaseURL); err != nil {
		return Config{}, err
	}

	publicRaw, err := required(values, "PARUTRACKER_PUBLIC_URL")
	if err != nil {
		return Config{}, err
	}
	publicURL, err := parseHTTPURL("PARUTRACKER_PUBLIC_URL", publicRaw, false)
	if err != nil {
		return Config{}, err
	}

	bootstrapSecret, err := loadSecret(values, "PARUTRACKER_BOOTSTRAP_ADMIN_SECRET", readFile, true)
	if err != nil {
		return Config{}, err
	}
	if err := validateBootstrapSecret(bootstrapSecret.value); err != nil {
		return Config{}, err
	}
	metricsSecret, err := loadSecret(values, "PARUTRACKER_METRICS_AUTH_TOKEN", readFile, false)
	if err != nil {
		return Config{}, err
	}

	cfg := Config{
		DatabaseURL:          databaseURL,
		PublicURL:            publicURL,
		ListenAddr:           valueOr(values, "PARUTRACKER_LISTEN_ADDR", ":8080"),
		BootstrapSecret:      bootstrapSecret,
		LogLevel:             valueOr(values, "PARUTRACKER_LOG_LEVEL", "info"),
		MigrationsDir:        valueOr(values, "PARUTRACKER_MIGRATIONS_DIR", "db/migrations"),
		MaxBodyBytes:         1 << 20,
		ReadHeaderTimeout:    5 * time.Second,
		ReadTimeout:          30 * time.Second,
		WriteTimeout:         30 * time.Second,
		IdleTimeout:          2 * time.Minute,
		ShutdownTimeout:      20 * time.Second,
		MigrationLockTimeout: 2 * time.Minute,
		DBConnectTimeout:     10 * time.Second,
		DBMaxConnections:     20,
		DBMinConnections:     1,
		MetricsAuthToken:     metricsSecret,
		MapStyleURL:          values["PARUTRACKER_MAP_STYLE_URL"],
		GeocoderURL:          values["PARUTRACKER_GEOCODER_URL"],
		GeocoderProvider:     valueOr(values, "PARUTRACKER_GEOCODER_PROVIDER", "photon"),
		GeocoderUserAgent:    values["PARUTRACKER_GEOCODER_USER_AGENT"],
		GeocoderRate:         1,
		ExportDir:            "data/exports",
	}
	if value, configured := values["PARUTRACKER_EXPORT_DIR"]; configured {
		cfg.ExportDir = value
	}

	if err := parseConfigValues(&cfg, values); err != nil {
		return Config{}, err
	}
	if err := validateConfig(cfg); err != nil {
		return Config{}, err
	}
	return cfg, nil
}

func parseConfigValues(cfg *Config, values map[string]string) error {
	var err error
	if cfg.MaxBodyBytes, err = parseInt64(values, "PARUTRACKER_MAX_BODY_BYTES", cfg.MaxBodyBytes); err != nil {
		return err
	}
	durationFields := []struct {
		key    string
		target *time.Duration
	}{
		{"PARUTRACKER_HTTP_READ_HEADER_TIMEOUT", &cfg.ReadHeaderTimeout},
		{"PARUTRACKER_HTTP_READ_TIMEOUT", &cfg.ReadTimeout},
		{"PARUTRACKER_HTTP_WRITE_TIMEOUT", &cfg.WriteTimeout},
		{"PARUTRACKER_HTTP_IDLE_TIMEOUT", &cfg.IdleTimeout},
		{"PARUTRACKER_SHUTDOWN_TIMEOUT", &cfg.ShutdownTimeout},
		{"PARUTRACKER_MIGRATION_LOCK_TIMEOUT", &cfg.MigrationLockTimeout},
		{"PARUTRACKER_DB_CONNECT_TIMEOUT", &cfg.DBConnectTimeout},
	}
	for _, field := range durationFields {
		if *field.target, err = parseDuration(values, field.key, *field.target); err != nil {
			return err
		}
	}
	if cfg.DBMaxConnections, err = parseInt32(values, "PARUTRACKER_DB_MAX_CONNECTIONS", cfg.DBMaxConnections); err != nil {
		return err
	}
	if cfg.DBMinConnections, err = parseInt32(values, "PARUTRACKER_DB_MIN_CONNECTIONS", cfg.DBMinConnections); err != nil {
		return err
	}
	if raw := values["PARUTRACKER_GEOCODER_RATE_PER_SECOND"]; raw != "" {
		cfg.GeocoderRate, err = strconv.ParseFloat(raw, 64)
		if err != nil {
			return fmt.Errorf("PARUTRACKER_GEOCODER_RATE_PER_SECOND must be a number: %w", err)
		}
	}
	return nil
}

func validateConfig(cfg Config) error {
	if _, _, err := net.SplitHostPort(cfg.ListenAddr); err != nil {
		return fmt.Errorf("PARUTRACKER_LISTEN_ADDR must be a host:port address: %w", err)
	}
	switch cfg.LogLevel {
	case "debug", "info", "warn", "error":
	default:
		return errors.New("PARUTRACKER_LOG_LEVEL must be debug, info, warn, or error")
	}
	if strings.TrimSpace(cfg.MigrationsDir) == "" {
		return errors.New("PARUTRACKER_MIGRATIONS_DIR must not be empty")
	}
	if cfg.MaxBodyBytes < 1024 || cfg.MaxBodyBytes > 64<<20 {
		return errors.New("PARUTRACKER_MAX_BODY_BYTES must be between 1024 and 67108864")
	}
	for name, value := range map[string]time.Duration{
		"PARUTRACKER_HTTP_READ_HEADER_TIMEOUT": cfg.ReadHeaderTimeout,
		"PARUTRACKER_HTTP_READ_TIMEOUT":        cfg.ReadTimeout,
		"PARUTRACKER_HTTP_WRITE_TIMEOUT":       cfg.WriteTimeout,
		"PARUTRACKER_HTTP_IDLE_TIMEOUT":        cfg.IdleTimeout,
		"PARUTRACKER_SHUTDOWN_TIMEOUT":         cfg.ShutdownTimeout,
		"PARUTRACKER_MIGRATION_LOCK_TIMEOUT":   cfg.MigrationLockTimeout,
		"PARUTRACKER_DB_CONNECT_TIMEOUT":       cfg.DBConnectTimeout,
	} {
		if value <= 0 {
			return fmt.Errorf("%s must be positive", name)
		}
	}
	if cfg.DBMinConnections < 0 || cfg.DBMaxConnections < 1 || cfg.DBMinConnections > cfg.DBMaxConnections {
		return errors.New("database connection limits must satisfy 0 <= min <= max")
	}
	if cfg.GeocoderRate <= 0 {
		return errors.New("PARUTRACKER_GEOCODER_RATE_PER_SECOND must be positive")
	}
	switch cfg.GeocoderProvider {
	case "photon", "nominatim":
	default:
		return errors.New("PARUTRACKER_GEOCODER_PROVIDER must be photon or nominatim")
	}
	if cfg.GeocoderURL != "" && strings.TrimSpace(cfg.GeocoderUserAgent) == "" {
		return errors.New("PARUTRACKER_GEOCODER_USER_AGENT is required when reverse geocoding is enabled")
	}
	if len(cfg.GeocoderUserAgent) > 256 {
		return errors.New("PARUTRACKER_GEOCODER_USER_AGENT must not exceed 256 bytes")
	}
	if strings.TrimSpace(cfg.ExportDir) == "" {
		return errors.New("PARUTRACKER_EXPORT_DIR must not be empty")
	}
	for name, raw := range map[string]string{
		"PARUTRACKER_MAP_STYLE_URL": cfg.MapStyleURL,
		"PARUTRACKER_GEOCODER_URL":  cfg.GeocoderURL,
	} {
		if raw != "" {
			if _, err := parseHTTPURL(name, raw, true); err != nil {
				return err
			}
		}
	}
	return nil
}

func loadSecret(values map[string]string, key string, readFile func(string) ([]byte, error), requiredValue bool) (Secret, error) {
	direct := values[key]
	path := values[key+"_FILE"]
	if direct != "" && path != "" {
		return Secret{}, fmt.Errorf("%s and %s_FILE are mutually exclusive", key, key)
	}
	if direct == "" && path == "" {
		if requiredValue {
			return Secret{}, fmt.Errorf("%s or %s_FILE is required", key, key)
		}
		return Secret{}, nil
	}
	raw := []byte(direct)
	if path != "" {
		var err error
		raw, err = readFile(path)
		if err != nil {
			return Secret{}, fmt.Errorf("read %s_FILE: %w", key, err)
		}
		if len(raw) > 4098 {
			return Secret{}, fmt.Errorf("%s_FILE exceeds 4096 bytes", key)
		}
		raw = []byte(strings.TrimSuffix(strings.TrimSuffix(string(raw), "\n"), "\r"))
	}
	if len(raw) == 0 {
		return Secret{}, fmt.Errorf("%s must not be empty", key)
	}
	if len(raw) > 4096 {
		return Secret{}, fmt.Errorf("%s exceeds 4096 bytes", key)
	}
	if strings.IndexByte(string(raw), 0) >= 0 {
		return Secret{}, fmt.Errorf("%s must not contain NUL bytes", key)
	}
	return Secret{value: append([]byte(nil), raw...)}, nil
}

func validateBootstrapSecret(secret []byte) error {
	normalized := strings.ToLower(strings.TrimSpace(string(secret)))
	knownDefaults := []string{"replace-with-a-random-secret", "changeme", "change-me", "parutracker", "password", "admin"}
	for _, known := range knownDefaults {
		if normalized == known || strings.Contains(normalized, known+"-") {
			return errors.New("bootstrap admin secret is a known default")
		}
	}
	if len(secret) < 32 {
		return errors.New("bootstrap admin secret must contain at least 32 bytes")
	}
	return nil
}

func validateDatabaseURL(raw string) error {
	parsed, err := url.Parse(raw)
	if err != nil {
		return fmt.Errorf("PARUTRACKER_DATABASE_URL is invalid: %w", err)
	}
	if parsed.Scheme != "postgres" && parsed.Scheme != "postgresql" {
		return errors.New("PARUTRACKER_DATABASE_URL must use postgres or postgresql")
	}
	if parsed.Host == "" || strings.TrimPrefix(parsed.Path, "/") == "" {
		return errors.New("PARUTRACKER_DATABASE_URL must include a host and database name")
	}
	return nil
}

func parseHTTPURL(name, raw string, allowPath bool) (*url.URL, error) {
	parsed, err := url.Parse(raw)
	if err != nil {
		return nil, fmt.Errorf("%s is invalid: %w", name, err)
	}
	if (parsed.Scheme != "http" && parsed.Scheme != "https") || parsed.Host == "" {
		return nil, fmt.Errorf("%s must be an absolute http or https URL", name)
	}
	if parsed.User != nil || parsed.RawQuery != "" || parsed.Fragment != "" {
		return nil, fmt.Errorf("%s must not include credentials, query, or fragment", name)
	}
	if !allowPath && parsed.Path != "" && parsed.Path != "/" {
		return nil, fmt.Errorf("%s must not include a path", name)
	}
	return parsed, nil
}

func required(values map[string]string, key string) (string, error) {
	value := strings.TrimSpace(values[key])
	if value == "" {
		return "", fmt.Errorf("%s is required", key)
	}
	return value, nil
}

func valueOr(values map[string]string, key, fallback string) string {
	if value := strings.TrimSpace(values[key]); value != "" {
		return value
	}
	return fallback
}

func parseDuration(values map[string]string, key string, fallback time.Duration) (time.Duration, error) {
	raw := values[key]
	if raw == "" {
		return fallback, nil
	}
	value, err := time.ParseDuration(raw)
	if err != nil {
		return 0, fmt.Errorf("%s must be a duration: %w", key, err)
	}
	return value, nil
}

func parseInt64(values map[string]string, key string, fallback int64) (int64, error) {
	raw := values[key]
	if raw == "" {
		return fallback, nil
	}
	value, err := strconv.ParseInt(raw, 10, 64)
	if err != nil {
		return 0, fmt.Errorf("%s must be an integer: %w", key, err)
	}
	return value, nil
}

func parseInt32(values map[string]string, key string, fallback int32) (int32, error) {
	value, err := parseInt64(values, key, int64(fallback))
	if err != nil {
		return 0, err
	}
	if value < 0 || value > 1<<31-1 {
		return 0, fmt.Errorf("%s is out of range", key)
	}
	return int32(value), nil
}
