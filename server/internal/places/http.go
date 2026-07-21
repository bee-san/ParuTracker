package places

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
	"github.com/bee-san/ParuTracker/server/internal/geo"
)

type HTTPHandler struct {
	service *Service
}

func NewHTTPHandler(service *Service) *HTTPHandler {
	return &HTTPHandler{service: service}
}

func (h *HTTPHandler) Mount(router chi.Router) {
	router.Get("/api/v1/places", h.list)
	router.Post("/api/v1/places", h.create)
	router.Get("/api/v1/places/{place_id}", h.get)
	router.Patch("/api/v1/places/{place_id}", h.update)
	router.Delete("/api/v1/places/{place_id}", h.delete)
}

func (h *HTTPHandler) list(w http.ResponseWriter, r *http.Request) {
	limit := DefaultLimit
	var err error
	if value := r.URL.Query().Get("limit"); value != "" {
		limit, err = strconv.Atoi(value)
	}
	category := r.URL.Query().Get("category")
	cursor, cursorErr := decodeCursor(
		r.URL.Query().Get("cursor"), category,
	)
	if err != nil || cursorErr != nil || limit < 1 || limit > MaxLimit ||
		(category != "" && !validCategories[category]) {
		writeBadParameter(w)
		return
	}
	result, err := h.service.List(r.Context(), auth.RequirePrincipal(r), ListRequest{
		Category: category, Cursor: cursor, Limit: limit,
	})
	if err != nil {
		writeError(w, err)
		return
	}
	writeCachedJSON(w, r, result)
}

type placeRequest struct {
	Name     string    `json:"name"`
	Category string    `json:"category"`
	Center   geo.Point `json:"center"`
	RadiusM  float64   `json:"radius_m"`
}

func (h *HTTPHandler) create(w http.ResponseWriter, r *http.Request) {
	if !apiutil.RequireMediaType(w, r, "application/json") {
		return
	}
	if !validIdempotencyKey(r.Header.Get("Idempotency-Key")) {
		writeBadParameter(w)
		return
	}
	var request placeRequest
	if err := apiutil.DecodeJSON(r, &request); err != nil {
		apiutil.WriteDecodeError(w, err)
		return
	}
	result, err := h.service.Create(r.Context(), auth.RequirePrincipal(r), CreateInput{
		Name: request.Name, Category: request.Category,
		Center: request.Center, RadiusM: request.RadiusM,
	}, r.Header.Get("Idempotency-Key"))
	if err != nil {
		writeError(w, err)
		return
	}
	w.Header().Set("Location", "/api/v1/places/"+result.ID)
	apiutil.WriteJSON(w, http.StatusCreated, result)
}

func (h *HTTPHandler) get(w http.ResponseWriter, r *http.Request) {
	if !validUUID(chi.URLParam(r, "place_id")) {
		writeError(w, ErrNotFound)
		return
	}
	result, err := h.service.Get(
		r.Context(), auth.RequirePrincipal(r), chi.URLParam(r, "place_id"),
	)
	if err != nil {
		writeError(w, err)
		return
	}
	apiutil.WriteJSON(w, http.StatusOK, result)
}

func (h *HTTPHandler) update(w http.ResponseWriter, r *http.Request) {
	if !apiutil.RequireMediaType(w, r, "application/merge-patch+json") {
		return
	}
	var raw map[string]json.RawMessage
	if err := apiutil.DecodeJSON(r, &raw); err != nil {
		apiutil.WriteDecodeError(w, err)
		return
	}
	patch, err := decodePatch(raw)
	if err != nil {
		writeError(w, ErrValidation)
		return
	}
	result, err := h.service.Update(
		r.Context(), auth.RequirePrincipal(r), chi.URLParam(r, "place_id"), patch,
	)
	if err != nil {
		writeError(w, err)
		return
	}
	apiutil.WriteJSON(w, http.StatusOK, result)
}

func decodePatch(raw map[string]json.RawMessage) (Patch, error) {
	var patch Patch
	for name, value := range raw {
		if string(value) == "null" {
			return Patch{}, ErrValidation
		}
		switch name {
		case "name":
			patch.SetName = true
			if err := json.Unmarshal(value, &patch.Name); err != nil {
				return Patch{}, err
			}
		case "category":
			patch.SetCategory = true
			if err := json.Unmarshal(value, &patch.Category); err != nil {
				return Patch{}, err
			}
		case "center":
			patch.SetCenter = true
			if err := json.Unmarshal(value, &patch.Center); err != nil {
				return Patch{}, err
			}
		case "radius_m":
			patch.SetRadiusM = true
			if err := json.Unmarshal(value, &patch.RadiusM); err != nil {
				return Patch{}, err
			}
		default:
			return Patch{}, ErrValidation
		}
	}
	return patch, nil
}

func (h *HTTPHandler) delete(w http.ResponseWriter, r *http.Request) {
	if !validIdempotencyKey(r.Header.Get("Idempotency-Key")) {
		writeBadParameter(w)
		return
	}
	err := h.service.Delete(
		r.Context(), auth.RequirePrincipal(r), chi.URLParam(r, "place_id"),
		r.Header.Get("Idempotency-Key"),
	)
	if err != nil {
		writeError(w, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func writeBadParameter(w http.ResponseWriter) {
	apiutil.WriteError(w, http.StatusBadRequest, "invalid_parameter", "A required header or query parameter is malformed.")
}

func writeCachedJSON(w http.ResponseWriter, r *http.Request, value any) {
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
		apiutil.WriteError(w, http.StatusUnprocessableEntity, "validation_failed", "The supplied place fields or parameters are invalid.")
	case errors.Is(err, ErrConflict):
		apiutil.WriteError(w, http.StatusConflict, "idempotency_conflict", "The Idempotency-Key was already used for another request.")
	case errors.Is(err, ErrNotFound):
		apiutil.WriteError(w, http.StatusNotFound, "not_found", "The place was not found.")
	default:
		apiutil.WriteError(w, http.StatusInternalServerError, "internal_error", "The place request could not be completed.")
	}
}
