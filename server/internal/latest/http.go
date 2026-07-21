package latest

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"net/http"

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
	router.Get("/api/v1/circles/{circleID}/members/latest", h.circleMembers)
}

func (h *HTTPHandler) circleMembers(w http.ResponseWriter, r *http.Request) {
	response, err := h.service.CircleMembers(
		r.Context(), auth.RequirePrincipal(r), chi.URLParam(r, "circleID"),
	)
	if err != nil {
		switch {
		case errors.Is(err, ErrNotFound):
			apiutil.WriteError(w, http.StatusNotFound, "not_found", "The circle was not found.")
		case errors.Is(err, ErrForbidden):
			apiutil.WriteError(w, http.StatusForbidden, "forbidden", "Active circle membership is required.")
		default:
			apiutil.WriteError(w, http.StatusInternalServerError, "internal_error", "Latest locations could not be loaded.")
		}
		return
	}
	encoded, err := json.Marshal(response)
	if err != nil {
		apiutil.WriteError(w, http.StatusInternalServerError, "internal_error", "Latest locations could not be encoded.")
		return
	}
	digest := sha256.Sum256(encoded)
	etag := `"` + hex.EncodeToString(digest[:]) + `"`
	matches, err := apiutil.ETagMatches(r.Header.Get("If-None-Match"), etag)
	if err != nil {
		apiutil.WriteError(w, http.StatusBadRequest, "invalid_header", "If-None-Match exceeds 128 bytes.")
		return
	}
	w.Header().Set("ETag", etag)
	if matches {
		w.WriteHeader(http.StatusNotModified)
		return
	}
	apiutil.WriteJSON(w, http.StatusOK, response)
}
