package deletion

import (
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
	router.Post("/api/v1/me/location-data/deletion-preview", h.preview)
	router.Delete("/api/v1/me/location-data", h.execute)
	router.Get("/api/v1/me/location-data/deletions/{deletion_id}", h.get)
}

func (h *HTTPHandler) preview(w http.ResponseWriter, r *http.Request) {
	if !apiutil.RequireMediaType(w, r, "application/json") {
		return
	}
	var scope Scope
	if err := apiutil.DecodeJSON(r, &scope); err != nil {
		if errors.Is(err, apiutil.ErrBodyTooLarge) {
			apiutil.WriteDecodeError(w, err)
		} else if errors.Is(err, ErrValidation) {
			writeError(w, ErrValidation)
		} else {
			apiutil.WriteDecodeError(w, err)
		}
		return
	}
	preview, err := h.service.Preview(
		r.Context(), auth.RequirePrincipal(r), scope,
	)
	if err != nil {
		writeError(w, err)
		return
	}
	apiutil.WriteJSON(w, http.StatusOK, preview)
}

func (h *HTTPHandler) execute(w http.ResponseWriter, r *http.Request) {
	if !apiutil.RequireMediaType(w, r, "application/json") {
		return
	}
	var request ExecuteRequest
	if err := apiutil.DecodeJSON(r, &request); err != nil {
		if errors.Is(err, apiutil.ErrBodyTooLarge) {
			apiutil.WriteDecodeError(w, err)
		} else if errors.Is(err, ErrValidation) {
			writeError(w, ErrValidation)
		} else {
			apiutil.WriteDecodeError(w, err)
		}
		return
	}
	job, err := h.service.Execute(
		r.Context(), auth.RequirePrincipal(r), request,
		r.Header.Get("Idempotency-Key"),
	)
	if err != nil {
		writeError(w, err)
		return
	}
	w.Header().Set("Location", "/api/v1/me/location-data/deletions/"+job.ID)
	apiutil.WriteJSON(w, http.StatusAccepted, job)
}

func (h *HTTPHandler) get(w http.ResponseWriter, r *http.Request) {
	job, err := h.service.Get(
		r.Context(), auth.RequirePrincipal(r), chi.URLParam(r, "deletion_id"),
	)
	if err != nil {
		writeError(w, err)
		return
	}
	apiutil.WriteJSON(w, http.StatusOK, job)
}

func writeError(w http.ResponseWriter, err error) {
	switch {
	case errors.Is(err, ErrValidation):
		apiutil.WriteError(w, http.StatusUnprocessableEntity, "validation_failed", "The deletion scope or confirmation is invalid.")
	case errors.Is(err, ErrNotFound):
		apiutil.WriteError(w, http.StatusNotFound, "not_found", "The owned device or deletion was not found.")
	case errors.Is(err, ErrExpired):
		apiutil.WriteError(w, http.StatusGone, "preview_expired", "The deletion preview is invalid, expired, or already used.")
	case errors.Is(err, ErrConflict), errors.Is(err, ErrStale):
		apiutil.WriteError(w, http.StatusConflict, "deletion_preview_stale", "The deletion scope or current data no longer matches the preview.")
	default:
		apiutil.WriteError(w, http.StatusInternalServerError, "internal_error", "The deletion request could not be completed.")
	}
}
