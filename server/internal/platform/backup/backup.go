package backup

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/url"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"time"
)

const manifestSuffix = ".manifest.json"

type Manifest struct {
	Format             string    `json:"format"`
	ApplicationVersion string    `json:"application_version"`
	CreatedAt          time.Time `json:"created_at"`
	SHA256             string    `json:"sha256"`
}

func Create(ctx context.Context, databaseURL, output, applicationVersion string) (Manifest, error) {
	if strings.TrimSpace(output) == "" {
		return Manifest{}, errors.New("backup output path is required")
	}
	if _, err := os.Stat(output); err == nil {
		return Manifest{}, fmt.Errorf("backup output %q already exists", output)
	} else if !errors.Is(err, os.ErrNotExist) {
		return Manifest{}, fmt.Errorf("inspect backup output: %w", err)
	}
	file, err := os.OpenFile(output, os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0o600)
	if err != nil {
		return Manifest{}, fmt.Errorf("create backup output: %w", err)
	}
	if err := file.Close(); err != nil {
		_ = os.Remove(output)
		return Manifest{}, fmt.Errorf("close backup output: %w", err)
	}

	environment, _, err := databaseEnvironment(databaseURL)
	if err != nil {
		_ = os.Remove(output)
		return Manifest{}, err
	}
	command := exec.CommandContext(ctx, "pg_dump",
		"--format=custom",
		"--no-owner",
		"--no-privileges",
		"--file", output,
	)
	command.Env = environment
	command.Stdout = io.Discard
	command.Stderr = io.Discard
	if err := command.Run(); err != nil {
		_ = os.Remove(output)
		return Manifest{}, fmt.Errorf("pg_dump failed: %w", err)
	}
	checksum, err := checksumFile(output)
	if err != nil {
		_ = os.Remove(output)
		return Manifest{}, err
	}
	manifest := Manifest{
		Format:             "postgresql-custom-v1",
		ApplicationVersion: applicationVersion,
		CreatedAt:          time.Now().UTC(),
		SHA256:             checksum,
	}
	if err := writeManifest(output+manifestSuffix, manifest); err != nil {
		_ = os.Remove(output)
		return Manifest{}, err
	}
	return manifest, nil
}

func Restore(ctx context.Context, databaseURL, input string) error {
	manifest, err := readManifest(input + manifestSuffix)
	if err != nil {
		return err
	}
	if manifest.Format != "postgresql-custom-v1" {
		return fmt.Errorf("unsupported backup format %q", manifest.Format)
	}
	actual, err := checksumFile(input)
	if err != nil {
		return err
	}
	if !strings.EqualFold(actual, manifest.SHA256) {
		return errors.New("backup checksum does not match its manifest")
	}
	environment, databaseName, err := databaseEnvironment(databaseURL)
	if err != nil {
		return err
	}
	command := exec.CommandContext(ctx, "pg_restore",
		"--exit-on-error",
		"--no-owner",
		"--no-privileges",
		"--dbname", databaseName,
		input,
	)
	command.Env = environment
	command.Stdout = io.Discard
	command.Stderr = io.Discard
	if err := command.Run(); err != nil {
		return fmt.Errorf("pg_restore failed: %w", err)
	}
	return nil
}

func databaseEnvironment(databaseURL string) ([]string, string, error) {
	parsed, err := url.Parse(databaseURL)
	if err != nil || (parsed.Scheme != "postgres" && parsed.Scheme != "postgresql") {
		return nil, "", errors.New("database URL is not a valid PostgreSQL URL")
	}
	databaseName := strings.TrimPrefix(parsed.EscapedPath(), "/")
	databaseName, err = url.PathUnescape(databaseName)
	if err != nil || databaseName == "" {
		return nil, "", errors.New("database URL does not contain a valid database name")
	}
	settings := map[string]string{
		"PGHOST":     parsed.Hostname(),
		"PGPORT":     parsed.Port(),
		"PGDATABASE": databaseName,
	}
	if parsed.User != nil {
		settings["PGUSER"] = parsed.User.Username()
		if password, ok := parsed.User.Password(); ok {
			settings["PGPASSWORD"] = password
		}
	}
	queryVariables := map[string]string{
		"application_name":     "PGAPPNAME",
		"channel_binding":      "PGCHANNELBINDING",
		"connect_timeout":      "PGCONNECT_TIMEOUT",
		"gssencmode":           "PGGSSENCMODE",
		"options":              "PGOPTIONS",
		"sslcert":              "PGSSLCERT",
		"sslcrl":               "PGSSLCRL",
		"sslkey":               "PGSSLKEY",
		"sslmode":              "PGSSLMODE",
		"sslrootcert":          "PGSSLROOTCERT",
		"target_session_attrs": "PGTARGETSESSIONATTRS",
	}
	for parameter, variable := range queryVariables {
		if value := parsed.Query().Get(parameter); value != "" {
			settings[variable] = value
		}
	}
	environment := make([]string, 0, len(os.Environ())+1)
	for _, entry := range os.Environ() {
		key, _, _ := strings.Cut(entry, "=")
		if _, replaced := settings[key]; replaced {
			continue
		}
		environment = append(environment, entry)
	}
	for key, value := range settings {
		if value != "" {
			environment = append(environment, key+"="+value)
		}
	}
	return environment, databaseName, nil
}

func checksumFile(path string) (string, error) {
	file, err := os.Open(filepath.Clean(path))
	if err != nil {
		return "", fmt.Errorf("open backup: %w", err)
	}
	defer file.Close()
	hash := sha256.New()
	if _, err := io.Copy(hash, file); err != nil {
		return "", fmt.Errorf("checksum backup: %w", err)
	}
	return hex.EncodeToString(hash.Sum(nil)), nil
}

func writeManifest(path string, manifest Manifest) error {
	file, err := os.OpenFile(path, os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0o600)
	if err != nil {
		return fmt.Errorf("create backup manifest: %w", err)
	}
	encoder := json.NewEncoder(file)
	encoder.SetIndent("", "  ")
	if err := encoder.Encode(manifest); err != nil {
		_ = file.Close()
		_ = os.Remove(path)
		return fmt.Errorf("write backup manifest: %w", err)
	}
	if err := file.Sync(); err != nil {
		_ = file.Close()
		_ = os.Remove(path)
		return fmt.Errorf("sync backup manifest: %w", err)
	}
	if err := file.Close(); err != nil {
		_ = os.Remove(path)
		return fmt.Errorf("close backup manifest: %w", err)
	}
	return nil
}

func readManifest(path string) (Manifest, error) {
	file, err := os.Open(filepath.Clean(path))
	if err != nil {
		return Manifest{}, fmt.Errorf("open backup manifest: %w", err)
	}
	defer file.Close()
	decoder := json.NewDecoder(io.LimitReader(file, 64<<10))
	decoder.DisallowUnknownFields()
	var manifest Manifest
	if err := decoder.Decode(&manifest); err != nil {
		return Manifest{}, fmt.Errorf("read backup manifest: %w", err)
	}
	if manifest.SHA256 == "" || manifest.CreatedAt.IsZero() {
		return Manifest{}, errors.New("backup manifest is incomplete")
	}
	return manifest, nil
}
