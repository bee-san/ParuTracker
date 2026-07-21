package timeline

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"net/http"
	"strconv"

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
	router.Get("/api/v1/users/{user_id}/timeline", h.get)
}

func (h *HTTPHandler) get(w http.ResponseWriter, r *http.Request) {
	userID := chi.URLParam(r, "user_id")
	date := r.URL.Query().Get("date")
	timezone := r.URL.Query().Get("timezone")
	limit := DefaultLimit
	var err error
	if value := r.URL.Query().Get("limit"); value != "" {
		limit, err = strconv.Atoi(value)
	}
	cursor, cursorErr := decodeCursor(r.URL.Query().Get("cursor"), userID, date, timezone)
	if err != nil || cursorErr != nil {
		apiutil.WriteError(w, http.StatusBadRequest, "invalid_parameter", "The timeline cursor or limit is malformed.")
		return
	}
	result, err := h.service.Get(
		r.Context(), auth.RequirePrincipal(r), userID,
		Request{Date: date, Timezone: timezone, Cursor: cursor, Limit: limit},
	)
	if err != nil {
		writeError(w, err)
		return
	}
	writeCachedJSON(w, r, result)
}

func writeCachedJSON(w http.ResponseWriter, r *http.Request, value Response) {
	body, err := json.Marshal(value)
	if err != nil {
		writeError(w, err)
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
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(http.StatusOK)
	_, _ = w.Write(append(body, '\n'))
}

func writeError(w http.ResponseWriter, err error) {
	switch {
	case errors.Is(err, ErrValidation):
		apiutil.WriteError(w, http.StatusUnprocessableEntity, "validation_failed", "The timeline date, timezone, cursor, or limit is invalid.")
	case errors.Is(err, ErrForbidden):
		apiutil.WriteError(w, http.StatusForbidden, "forbidden", "This user's timeline is not currently shared with you.")
	case errors.Is(err, ErrNotFound):
		apiutil.WriteError(w, http.StatusNotFound, "not_found", "The timeline user was not found.")
	default:
		apiutil.WriteError(w, http.StatusInternalServerError, "internal_error", "The timeline could not be loaded.")
	}
}
