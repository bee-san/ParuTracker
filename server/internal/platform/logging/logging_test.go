package logging

import (
	"bytes"
	"encoding/json"
	"log/slog"
	"testing"
)

func TestLoggerRedactsSensitiveFields(t *testing.T) {
	t.Parallel()
	var output bytes.Buffer
	logger := New(&output, "debug")
	logger.Info("request",
		"token", "device-token",
		"latitude", 47.1,
		"location", "47.1,-122.2",
		"request_id", "safe-id",
		slog.Group("nested", "longitude", -122.2, "status", 200),
	)

	var entry map[string]any
	if err := json.Unmarshal(output.Bytes(), &entry); err != nil {
		t.Fatalf("log is not JSON: %v", err)
	}
	if entry["token"] != "[REDACTED]" || entry["latitude"] != "[REDACTED]" ||
		entry["location"] != "[REDACTED]" {
		t.Fatalf("sensitive fields were not redacted: %s", output.String())
	}
	nested := entry["nested"].(map[string]any)
	if nested["longitude"] != "[REDACTED]" || nested["status"] != float64(200) {
		t.Fatalf("nested fields were not handled: %s", output.String())
	}
	if entry["request_id"] != "safe-id" {
		t.Fatalf("safe field was changed: %s", output.String())
	}
}
