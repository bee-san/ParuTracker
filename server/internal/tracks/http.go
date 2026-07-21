package tracks

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"net/http"
	"strconv"
	"strings"
	"time"

	"github.com/go-chi/chi/v5"

	"github.com/bee-san/ParuTracker/server/internal/apiutil"
	"github.com/bee-san/ParuTracker/server/internal/auth"
)

type HTTPHandler struct {
	service *Service
}

func NewHTTPHandler(service *Service) *HTTPHandler {
	return &HTTPHandler{service: service}
}

func (h *HTTPHandler) Mount(router chi.Router) {
	router.Get("/api/v1/users/{user_id}/tracks", h.list)
	router.Get("/api/v1/tracks/{track_id}", h.get)
	router.Get("/api/v1/tracks/{track_id}/geojson", h.geoJSON)
	router.Patch("/api/v1/track-segments/{segment_id}/activity", h.correctActivity)
	router.Delete("/api/v1/track-segments/{segment_id}/activity", h.revertActivity)
}

func (h *HTTPHandler) list(w http.ResponseWriter, r *http.Request) {
	from, fromErr := time.Parse(time.RFC3339, r.URL.Query().Get("from"))
	to, toErr := time.Parse(time.RFC3339, r.URL.Query().Get("to"))
	limit, limitErr := parseLimit(r.URL.Query().Get("limit"), DefaultLimit)
	cursor, cursorErr := decodeCursor(
		r.URL.Query().Get("cursor"), "tracks", chi.URLParam(r, "user_id"), from, to,
	)
	if fromErr != nil || toErr != nil || limitErr != nil || cursorErr != nil {
		writeBadParameter(w)
		return
	}
	result, err := h.service.List(
		r.Context(), auth.RequirePrincipal(r), chi.URLParam(r, "user_id"),
		PageRequest{From: from, To: to, Cursor: cursor, Limit: limit},
	)
	if err != nil {
		writeError(w, err)
		return
	}
	writeCachedJSON(w, r, http.StatusOK, "application/json", result)
}

func (h *HTTPHandler) get(w http.ResponseWriter, r *http.Request) {
	trackID := chi.URLParam(r, "track_id")
	if !validUUID(trackID) {
		writeError(w, ErrNotFound)
		return
	}
	result, err := h.service.Get(
		r.Context(), auth.RequirePrincipal(r), trackID,
	)
	if err != nil {
		writeError(w, err)
		return
	}
	writeCachedJSON(w, r, http.StatusOK, "application/json", result)
}

func (h *HTTPHandler) geoJSON(w http.ResponseWriter, r *http.Request) {
	maxPoints := 2000
	if value := r.URL.Query().Get("max_points"); value != "" {
		parsed, err := strconv.Atoi(value)
		if err != nil || parsed < 2 || parsed > 10000 {
			writeBadParameter(w)
			return
		}
		maxPoints = parsed
	}
	trackID := chi.URLParam(r, "track_id")
	result, err := h.service.GeoJSON(
		r.Context(), auth.RequirePrincipal(r), trackID, maxPoints,
	)
	if err != nil {
		if errors.Is(err, ErrValidation) {
			writeBadParameter(w)
			return
		}
		writeError(w, err)
		return
	}
	writeCachedJSON(w, r, http.StatusOK, "application/geo+json", result)
}

func (h *HTTPHandler) correctActivity(w http.ResponseWriter, r *http.Request) {
	if !apiutil.RequireMediaType(w, r, "application/merge-patch+json") {
		return
	}
	var request struct {
		Activity string `json:"activity"`
	}
	if err := apiutil.DecodeJSON(r, &request); err != nil {
		apiutil.WriteDecodeError(w, err)
		return
	}
	result, err := h.service.CorrectActivity(
		r.Context(), auth.RequirePrincipal(r), chi.URLParam(r, "segment_id"), request.Activity,
	)
	if err != nil {
		writeError(w, err)
		return
	}
	apiutil.WriteJSON(w, http.StatusOK, result)
}

func writeBadParameter(w http.ResponseWriter) {
	apiutil.WriteError(w, http.StatusBadRequest, "invalid_parameter", "A query or path parameter is malformed.")
}

func (h *HTTPHandler) revertActivity(w http.ResponseWriter, r *http.Request) {
	if !validIdempotencyKey(r.Header.Get("Idempotency-Key")) {
		apiutil.WriteError(w, http.StatusBadRequest, "invalid_idempotency_key", "A valid Idempotency-Key header is required.")
		return
	}
	result, err := h.service.RevertActivity(
		r.Context(), auth.RequirePrincipal(r), chi.URLParam(r, "segment_id"),
	)
	if err != nil {
		writeError(w, err)
		return
	}
	apiutil.WriteJSON(w, http.StatusOK, result)
}

func parseLimit(value string, defaultValue int) (int, error) {
	if value == "" {
		return defaultValue, nil
	}
	limit, err := strconv.Atoi(value)
	if err != nil || limit < 1 || limit > MaxLimit {
		return 0, ErrValidation
	}
	return limit, nil
}

func validIdempotencyKey(value string) bool {
	if len(value) < 16 || len(value) > 128 {
		return false
	}
	for _, character := range value {
		if (character >= 'a' && character <= 'z') ||
			(character >= 'A' && character <= 'Z') ||
			(character >= '0' && character <= '9') ||
			strings.ContainsRune("._~-", character) {
			continue
		}
		return false
	}
	return true
}

func writeCachedJSON(
	w http.ResponseWriter,
	r *http.Request,
	status int,
	contentType string,
	value any,
) {
	body, err := json.Marshal(value)
	if err != nil {
		apiutil.WriteError(w, http.StatusInternalServerError, "internal_error", "The response could not be encoded.")
		return
	}
	sum := sha256.Sum256(body)
	etag := `"` + hex.EncodeToString(sum[:]) + `"`
	matches, err := apiutil.ETagMatches(r.Header.Get("If-None-Match"), etag)
	if err != nil {
		apiutil.WriteError(w, http.StatusBadRequest, "invalid_header", "If-None-Match exceeds 128 bytes.")
		return
	}
	w.Header().Set("ETag", etag)
	w.Header().Set("Cache-Control", "private, no-cache")
	if matches {
		w.WriteHeader(http.StatusNotModified)
		return
	}
	w.Header().Set("Content-Type", contentType)
	w.WriteHeader(status)
	_, _ = w.Write(append(body, '\n'))
}

func writeError(w http.ResponseWriter, err error) {
	switch {
	case errors.Is(err, ErrValidation):
		apiutil.WriteError(w, http.StatusUnprocessableEntity, "validation_failed", "The supplied track fields or parameters are invalid.")
	case errors.Is(err, ErrForbidden):
		apiutil.WriteError(w, http.StatusForbidden, "forbidden", "This history is not currently shared with you.")
	case errors.Is(err, ErrNotFound):
		apiutil.WriteError(w, http.StatusNotFound, "not_found", "The track or segment was not found.")
	default:
		apiutil.WriteError(w, http.StatusInternalServerError, "internal_error", "The track request could not be completed.")
	}
}
