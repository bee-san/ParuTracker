package backup

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestManifestRoundTripAndChecksum(t *testing.T) {
	t.Parallel()
	dir := t.TempDir()
	dump := filepath.Join(dir, "backup.dump")
	if err := os.WriteFile(dump, []byte("sensitive location database"), 0o600); err != nil {
		t.Fatal(err)
	}
	checksum, err := checksumFile(dump)
	if err != nil {
		t.Fatal(err)
	}
	manifest := Manifest{
		Format:             "postgresql-custom-v1",
		ApplicationVersion: "test",
		CreatedAt:          time.Now().UTC(),
		SHA256:             checksum,
	}
	if err := writeManifest(dump+manifestSuffix, manifest); err != nil {
		t.Fatal(err)
	}
	got, err := readManifest(dump + manifestSuffix)
	if err != nil {
		t.Fatal(err)
	}
	if got.SHA256 != checksum || len(checksum) != 64 {
		t.Fatalf("manifest = %+v", got)
	}
	info, err := os.Stat(dump + manifestSuffix)
	if err != nil {
		t.Fatal(err)
	}
	if info.Mode().Perm()&0o077 != 0 {
		t.Fatalf("manifest permissions = %o", info.Mode().Perm())
	}
}

func TestReadManifestRejectsUnknownFields(t *testing.T) {
	t.Parallel()
	path := filepath.Join(t.TempDir(), "manifest.json")
	data := `{"format":"postgresql-custom-v1","created_at":"2026-01-01T00:00:00Z","sha256":"` +
		strings.Repeat("a", 64) + `","database_url":"secret"}`
	if err := os.WriteFile(path, []byte(data), 0o600); err != nil {
		t.Fatal(err)
	}
	if _, err := readManifest(path); err == nil {
		t.Fatal("readManifest() error = nil")
	}
}

func TestDatabaseEnvironmentKeepsCredentialsOutOfDatabaseName(t *testing.T) {
	t.Parallel()
	environment, databaseName, err := databaseEnvironment(
		"postgres://tracker:p%40ssword@db.example:5433/paru%20tracker?sslmode=require",
	)
	if err != nil {
		t.Fatal(err)
	}
	if databaseName != "paru tracker" || strings.Contains(databaseName, "password") {
		t.Fatalf("database name = %q", databaseName)
	}
	joined := strings.Join(environment, "\n")
	for _, want := range []string{
		"PGHOST=db.example", "PGPORT=5433", "PGUSER=tracker",
		"PGPASSWORD=p@ssword", "PGDATABASE=paru tracker", "PGSSLMODE=require",
	} {
		if !strings.Contains(joined, want) {
			t.Fatalf("environment missing %q: %s", want, joined)
		}
	}
}
