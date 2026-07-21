package visits

import (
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
	router.Get("/api/v1/visits/{visit_id}", h.get)
	router.Patch("/api/v1/visits/{visit_id}", h.review)
}

func (h *HTTPHandler) get(w http.ResponseWriter, r *http.Request) {
	if !validUUID(chi.URLParam(r, "visit_id")) {
		writeError(w, ErrNotFound)
		return
	}
	result, err := h.service.Get(
		r.Context(), auth.RequirePrincipal(r), chi.URLParam(r, "visit_id"),
	)
	if err != nil {
		writeError(w, err)
		return
	}
	apiutil.WriteJSON(w, http.StatusOK, result)
}

func (h *HTTPHandler) review(w http.ResponseWriter, r *http.Request) {
	if !apiutil.RequireMediaType(w, r, "application/merge-patch+json") {
		return
	}
	var raw map[string]json.RawMessage
	if err := apiutil.DecodeJSON(r, &raw); err != nil {
		apiutil.WriteDecodeError(w, err)
		return
	}
	review, err := decodeReview(raw)
	if err != nil {
		writeError(w, ErrValidation)
		return
	}
	result, err := h.service.Review(
		r.Context(), auth.RequirePrincipal(r), chi.URLParam(r, "visit_id"), review,
	)
	if err != nil {
		writeError(w, err)
		return
	}
	apiutil.WriteJSON(w, http.StatusOK, result)
}

func decodeReview(raw map[string]json.RawMessage) (Review, error) {
	var review Review
	for name, value := range raw {
		switch name {
		case "status":
			if string(value) == "null" {
				return Review{}, ErrValidation
			}
			review.SetStatus = true
			if err := json.Unmarshal(value, &review.Status); err != nil {
				return Review{}, err
			}
		case "name":
			review.SetName = true
			if string(value) != "null" {
				var decoded string
				if err := json.Unmarshal(value, &decoded); err != nil {
					return Review{}, err
				}
				review.Name = &decoded
			}
		case "place_id":
			review.SetPlaceID = true
			if string(value) != "null" {
				var decoded string
				if err := json.Unmarshal(value, &decoded); err != nil {
					return Review{}, err
				}
				review.PlaceID = &decoded
			}
		case "apply_place_to_similar_visits":
			if string(value) == "null" {
				return Review{}, ErrValidation
			}
			if err := json.Unmarshal(value, &review.ApplyPlaceToSimilarVisits); err != nil {
				return Review{}, err
			}
			review.SetApplyPlaceToSimilar = true
		default:
			return Review{}, ErrValidation
		}
	}
	return review, nil
}

func writeError(w http.ResponseWriter, err error) {
	switch {
	case errors.Is(err, ErrValidation):
		apiutil.WriteError(w, http.StatusUnprocessableEntity, "validation_failed", "The supplied visit review is invalid.")
	case errors.Is(err, ErrForbidden):
		apiutil.WriteError(w, http.StatusForbidden, "forbidden", "This visit is not available or cannot be edited.")
	case errors.Is(err, ErrNotFound):
		apiutil.WriteError(w, http.StatusNotFound, "not_found", "The visit was not found.")
	default:
		apiutil.WriteError(w, http.StatusInternalServerError, "internal_error", "The visit request could not be completed.")
	}
}
