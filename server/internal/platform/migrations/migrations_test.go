package migrations

import (
	"crypto/sha256"
	"strings"
	"testing"
	"testing/fstest"
)

func TestReadOrdersAndParsesGooseMigrations(t *testing.T) {
	t.Parallel()
	source := fstest.MapFS{
		"000002_second.sql": &fstest.MapFile{Data: []byte("-- +goose Up\nSELECT 2;\n-- +goose Down\nSELECT -2;\n")},
		"000001_first.sql":  &fstest.MapFile{Data: []byte("-- +goose Up\nSELECT 1;\n-- +goose Down\nSELECT -1;\n")},
		"README.md":         &fstest.MapFile{Data: []byte("ignored")},
	}
	got, err := Read(source)
	if err != nil {
		t.Fatalf("Read() error = %v", err)
	}
	if len(got) != 2 || got[0].Version != 1 || got[1].Version != 2 {
		t.Fatalf("Read() = %+v", got)
	}
	if strings.Contains(got[0].SQL, "SELECT -1") {
		t.Fatalf("down migration included in up SQL: %q", got[0].SQL)
	}
	if got[0].Checksum != sha256.Sum256([]byte(got[0].SQL)) {
		t.Fatal("checksum does not cover parsed up SQL")
	}
}

func TestReadRejectsInvalidMigrations(t *testing.T) {
	t.Parallel()
	tests := []struct {
		name   string
		source fstest.MapFS
	}{
		{"missing marker", fstest.MapFS{"000001_bad.sql": &fstest.MapFile{Data: []byte("SELECT 1;")}}},
		{"duplicate version", fstest.MapFS{
			"000001_one.sql": &fstest.MapFile{Data: []byte("-- +goose Up\nSELECT 1;")},
			"000001_two.sql": &fstest.MapFile{Data: []byte("-- +goose Up\nSELECT 2;")},
		}},
		{"invalid name", fstest.MapFS{"first.sql": &fstest.MapFile{Data: []byte("-- +goose Up\nSELECT 1;")}}},
	}
	for _, tt := range tests {
		tt := tt
		t.Run(tt.name, func(t *testing.T) {
			t.Parallel()
			if _, err := Read(tt.source); err == nil {
				t.Fatal("Read() error = nil")
			}
		})
	}
}

func TestCompareDetectsPendingDriftAndUnknown(t *testing.T) {
	t.Parallel()
	checksum := sha256.Sum256([]byte("SELECT 1;\n"))
	expected := []Migration{{Version: 1, Name: "000001_one.sql", SQL: "SELECT 1;\n", Checksum: checksum}}

	if err := compare(expected, nil, false); err == nil || !strings.Contains(err.Error(), "pending") {
		t.Fatalf("pending compare error = %v", err)
	}
	if err := compare(expected, map[int64]appliedMigration{
		1: {name: expected[0].Name, checksum: checksum[:]},
	}, false); err != nil {
		t.Fatalf("compatible compare error = %v", err)
	}
	if err := compare(expected, map[int64]appliedMigration{
		1: {name: expected[0].Name, checksum: make([]byte, sha256.Size)},
	}, false); err == nil || !strings.Contains(err.Error(), "checksum") {
		t.Fatalf("drift compare error = %v", err)
	}
	if err := compare(expected, map[int64]appliedMigration{
		1: {name: expected[0].Name, checksum: checksum[:]},
		2: {name: "000002_unknown.sql", checksum: checksum[:]},
	}, false); err == nil || !strings.Contains(err.Error(), "unknown") {
		t.Fatalf("unknown compare error = %v", err)
	}

	secondChecksum := sha256.Sum256([]byte("SELECT 2;\n"))
	outOfOrder := []Migration{
		expected[0],
		{Version: 2, Name: "000002_two.sql", SQL: "SELECT 2;\n", Checksum: secondChecksum},
	}
	if err := compare(outOfOrder, map[int64]appliedMigration{
		2: {name: outOfOrder[1].Name, checksum: secondChecksum[:]},
	}, true); err == nil || !strings.Contains(err.Error(), "after a pending migration") {
		t.Fatalf("out-of-order compare error = %v", err)
	}
}
