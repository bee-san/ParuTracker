package ingest

import (
	"compress/gzip"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"io"
	"mime"
	"net/http"
	"regexp"
	"strings"

	"github.com/go-chi/chi/v5"

	"github.com/bee-san/ParuTracker/server/internal/apiutil"
	"github.com/bee-san/ParuTracker/server/internal/auth"
)

const (
	maxCompressedBody   = 2 << 20
	maxDecompressedBody = 10 << 20
)

var idempotencyKeyPattern = regexp.MustCompile(`^[A-Za-z0-9._~-]{16,128}$`)

type HTTPHandler struct {
	service *Service
}

func NewHTTPHandler(service *Service) *HTTPHandler {
	return &HTTPHandler{service: service}
}

func (h *HTTPHandler) Mount(router chi.Router) {
	router.Post("/api/v1/samples:batch", h.ingest)
}

func (h *HTTPHandler) ingest(w http.ResponseWriter, r *http.Request) {
	contentType, _, err := mime.ParseMediaType(r.Header.Get("Content-Type"))
	if err != nil || contentType != "application/json" {
		writeProblem(w, http.StatusUnsupportedMediaType, "unsupported_media_type", "Content-Type must be application/json.")
		return
	}
	key := r.Header.Get("Idempotency-Key")
	if !idempotencyKeyPattern.MatchString(key) {
		writeProblem(w, http.StatusBadRequest, "invalid_idempotency_key", "Idempotency-Key is required and must match the API contract.")
		return
	}
	body, status, code, err := readBatchBody(w, r)
	if err != nil {
		writeProblem(w, status, code, err.Error())
		return
	}
	canonical, err := canonicalJSON(body)
	if err != nil {
		writeProblem(w, http.StatusBadRequest, "invalid_json", "The request body is not valid JSON.")
		return
	}
	now := h.service.now()
	samples, rejected, err := decodeAndValidateBatch(body, now)
	if err != nil {
		writeProblem(w, http.StatusUnprocessableEntity, "validation_failed", err.Error())
		return
	}
	keyDigest := sha256.Sum256([]byte(key))
	payloadDigest := sha256.Sum256(canonical)
	response, err := h.service.Ingest(
		r.Context(), auth.RequirePrincipal(r),
		hex.EncodeToString(keyDigest[:]), hex.EncodeToString(payloadDigest[:]),
		samples, rejected,
	)
	if err != nil {
		switch {
		case errors.Is(err, ErrConflict):
			writeProblem(w, http.StatusConflict, "idempotency_conflict", "Idempotency-Key was already used with different content.")
		case errors.Is(err, ErrDeviceInactive):
			writeProblem(w, http.StatusUnauthorized, "unauthorized", "The device is revoked or unavailable.")
		default:
			writeProblem(w, http.StatusInternalServerError, "internal_error", "The sample batch could not be processed.")
		}
		return
	}
	apiutil.WriteJSON(w, http.StatusOK, response)
}

func readBatchBody(w http.ResponseWriter, r *http.Request) ([]byte, int, string, error) {
	encoding := strings.TrimSpace(strings.ToLower(r.Header.Get("Content-Encoding")))
	switch encoding {
	case "":
		r.Body = http.MaxBytesReader(w, r.Body, maxDecompressedBody)
		body, err := io.ReadAll(r.Body)
		if err != nil {
			var tooLarge *http.MaxBytesError
			if errors.As(err, &tooLarge) {
				return nil, http.StatusRequestEntityTooLarge, "payload_too_large", errors.New("request body exceeds 10 MiB")
			}
			return nil, http.StatusBadRequest, "invalid_body", errors.New("request body could not be read")
		}
		return body, 0, "", nil
	case "gzip":
		r.Body = http.MaxBytesReader(w, r.Body, maxCompressedBody)
		reader, err := gzip.NewReader(r.Body)
		if err != nil {
			var tooLarge *http.MaxBytesError
			if errors.As(err, &tooLarge) {
				return nil, http.StatusRequestEntityTooLarge, "payload_too_large", errors.New("compressed request body exceeds 2 MiB")
			}
			return nil, http.StatusBadRequest, "invalid_gzip", errors.New("request body is not valid gzip")
		}
		defer reader.Close()
		body, err := io.ReadAll(io.LimitReader(reader, maxDecompressedBody+1))
		if err != nil {
			var tooLarge *http.MaxBytesError
			if errors.As(err, &tooLarge) {
				return nil, http.StatusRequestEntityTooLarge, "payload_too_large", errors.New("compressed request body exceeds 2 MiB")
			}
			return nil, http.StatusBadRequest, "invalid_gzip", errors.New("request body is not valid gzip")
		}
		if len(body) > maxDecompressedBody {
			return nil, http.StatusRequestEntityTooLarge, "payload_too_large", errors.New("decompressed request body exceeds 10 MiB")
		}
		return body, 0, "", nil
	default:
		return nil, http.StatusUnsupportedMediaType, "unsupported_content_encoding", errors.New("Content-Encoding must be gzip when present")
	}
}

func canonicalJSON(body []byte) ([]byte, error) {
	var value any
	decoder := json.NewDecoder(strings.NewReader(string(body)))
	decoder.UseNumber()
	if err := decoder.Decode(&value); err != nil {
		return nil, err
	}
	if err := decoder.Decode(&struct{}{}); !errors.Is(err, io.EOF) {
		return nil, errors.New("request body must contain one JSON value")
	}
	return json.Marshal(value)
}

func writeProblem(w http.ResponseWriter, status int, code, detail string) {
	apiutil.WriteError(w, status, code, detail)
}
