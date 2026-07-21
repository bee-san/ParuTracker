package logging

import (
	"context"
	"io"
	"log/slog"
	"strings"
)

func New(output io.Writer, level string) *slog.Logger {
	var configuredLevel slog.Level
	switch level {
	case "debug":
		configuredLevel = slog.LevelDebug
	case "warn":
		configuredLevel = slog.LevelWarn
	case "error":
		configuredLevel = slog.LevelError
	default:
		configuredLevel = slog.LevelInfo
	}
	handler := slog.NewJSONHandler(output, &slog.HandlerOptions{
		Level:       configuredLevel,
		ReplaceAttr: redactAttr,
	})
	return slog.New(&safeHandler{next: handler})
}

type safeHandler struct {
	next slog.Handler
}

func (h *safeHandler) Enabled(ctx context.Context, level slog.Level) bool {
	return h.next.Enabled(ctx, level)
}

func (h *safeHandler) Handle(ctx context.Context, record slog.Record) error {
	return h.next.Handle(ctx, record)
}

func (h *safeHandler) WithAttrs(attrs []slog.Attr) slog.Handler {
	return &safeHandler{next: h.next.WithAttrs(attrs)}
}

func (h *safeHandler) WithGroup(name string) slog.Handler {
	return &safeHandler{next: h.next.WithGroup(name)}
}

func redactAttr(_ []string, attr slog.Attr) slog.Attr {
	if sensitiveKey(attr.Key) {
		return slog.String(attr.Key, "[REDACTED]")
	}
	if attr.Value.Kind() == slog.KindGroup {
		group := attr.Value.Group()
		for i := range group {
			group[i] = redactAttr(nil, group[i])
		}
		return slog.Group(attr.Key, attrsToAny(group)...)
	}
	return attr
}

func sensitiveKey(key string) bool {
	normalized := strings.ToLower(strings.TrimSpace(key))
	normalized = strings.NewReplacer("-", "_", ".", "_").Replace(normalized)
	parts := strings.FieldsFunc(normalized, func(r rune) bool { return r == '_' })
	for _, part := range parts {
		switch part {
		case "authorization", "bearer", "cookie", "credential", "latitude", "longitude",
			"password", "secret", "token", "coordinate", "coordinates", "geometry",
			"location", "point", "position":
			return true
		}
	}
	switch normalized {
	case "lat", "lon", "lng", "code", "raw_query", "query":
		return true
	}
	return false
}

func attrsToAny(attrs []slog.Attr) []any {
	result := make([]any, len(attrs))
	for i := range attrs {
		result[i] = attrs[i]
	}
	return result
}
