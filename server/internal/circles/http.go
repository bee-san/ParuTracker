package circles

import (
	"errors"
	"net/http"
	"strconv"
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
	router.Get("/api/v1/circles", h.list)
	router.Post("/api/v1/circles", h.create)
	router.Get("/api/v1/circles/{circleID}", h.get)
	router.Patch("/api/v1/circles/{circleID}", h.update)
	router.Delete("/api/v1/circles/{circleID}", h.delete)
	router.Get("/api/v1/circles/{circleID}/members", h.members)
	router.Patch("/api/v1/circles/{circleID}/members/{userID}", h.updateMember)
	router.Delete("/api/v1/circles/{circleID}/members/{userID}", h.removeMember)
	router.Get("/api/v1/circles/{circleID}/invitations", h.invitations)
	router.Post("/api/v1/circles/{circleID}/invitations", h.createInvitation)
	router.Get("/api/v1/circles/{circleID}/invitations/{invitationID}", h.invitation)
	router.Delete("/api/v1/circles/{circleID}/invitations/{invitationID}", h.revokeInvitation)
	router.Post("/api/v1/invitations/preview", h.preview)
	router.Post("/api/v1/invitations/join", h.join)
	router.Post("/api/v1/circles/{circleID}/leave", h.leave)
	router.Patch("/api/v1/circles/{circleID}/sharing", h.setSharing)
}

func (h *HTTPHandler) list(w http.ResponseWriter, r *http.Request) {
	limit, ok := pageLimit(w, r)
	if !ok {
		return
	}
	page, next, err := h.service.List(
		r.Context(), auth.RequirePrincipal(r), r.URL.Query().Get("cursor"), limit,
	)
	if err != nil {
		writeError(w, err)
		return
	}
	writePage(w, page.Data, page.HasMore, next)
}

func (h *HTTPHandler) create(w http.ResponseWriter, r *http.Request) {
	if !apiutil.RequireMediaType(w, r, "application/json") {
		return
	}
	var request struct {
		Name string `json:"name"`
	}
	if err := apiutil.DecodeJSON(r, &request); err != nil {
		apiutil.WriteDecodeError(w, err)
		return
	}
	circle, err := h.service.Create(r.Context(), auth.RequirePrincipal(r), request.Name)
	if err != nil {
		writeError(w, err)
		return
	}
	w.Header().Set("Location", "/api/v1/circles/"+circle.ID)
	apiutil.WriteJSON(w, http.StatusCreated, circle)
}

func (h *HTTPHandler) get(w http.ResponseWriter, r *http.Request) {
	circle, err := h.service.Get(
		r.Context(), auth.RequirePrincipal(r), chi.URLParam(r, "circleID"),
	)
	if err != nil {
		writeError(w, err)
		return
	}
	apiutil.WriteJSON(w, http.StatusOK, circle)
}

func (h *HTTPHandler) update(w http.ResponseWriter, r *http.Request) {
	if !apiutil.RequireMediaType(w, r, "application/merge-patch+json") {
		return
	}
	var request struct {
		Name string `json:"name"`
	}
	if err := apiutil.DecodeJSON(r, &request); err != nil {
		apiutil.WriteDecodeError(w, err)
		return
	}
	circle, err := h.service.Update(
		r.Context(), auth.RequirePrincipal(r), chi.URLParam(r, "circleID"), request.Name,
	)
	if err != nil {
		writeError(w, err)
		return
	}
	apiutil.WriteJSON(w, http.StatusOK, circle)
}

func (h *HTTPHandler) delete(w http.ResponseWriter, r *http.Request) {
	if err := h.service.Delete(
		r.Context(), auth.RequirePrincipal(r), chi.URLParam(r, "circleID"),
	); err != nil {
		writeError(w, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (h *HTTPHandler) members(w http.ResponseWriter, r *http.Request) {
	limit, ok := pageLimit(w, r)
	if !ok {
		return
	}
	page, next, err := h.service.Members(
		r.Context(), auth.RequirePrincipal(r), chi.URLParam(r, "circleID"),
		r.URL.Query().Get("cursor"), limit,
	)
	if err != nil {
		writeError(w, err)
		return
	}
	writePage(w, page.Data, page.HasMore, next)
}

func (h *HTTPHandler) updateMember(w http.ResponseWriter, r *http.Request) {
	if !apiutil.RequireMediaType(w, r, "application/merge-patch+json") {
		return
	}
	var request struct {
		Role string `json:"role"`
	}
	if err := apiutil.DecodeJSON(r, &request); err != nil {
		apiutil.WriteDecodeError(w, err)
		return
	}
	member, err := h.service.UpdateMember(
		r.Context(), auth.RequirePrincipal(r), chi.URLParam(r, "circleID"),
		chi.URLParam(r, "userID"), request.Role,
	)
	if err != nil {
		writeError(w, err)
		return
	}
	apiutil.WriteJSON(w, http.StatusOK, member)
}

func (h *HTTPHandler) removeMember(w http.ResponseWriter, r *http.Request) {
	err := h.service.RemoveMember(
		r.Context(), auth.RequirePrincipal(r), chi.URLParam(r, "circleID"),
		chi.URLParam(r, "userID"),
	)
	if err != nil {
		writeError(w, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (h *HTTPHandler) invitations(w http.ResponseWriter, r *http.Request) {
	limit, ok := pageLimit(w, r)
	if !ok {
		return
	}
	page, next, err := h.service.Invitations(
		r.Context(), auth.RequirePrincipal(r), chi.URLParam(r, "circleID"),
		r.URL.Query().Get("cursor"), limit,
	)
	if err != nil {
		writeError(w, err)
		return
	}
	writePage(w, page.Data, page.HasMore, next)
}

func (h *HTTPHandler) createInvitation(w http.ResponseWriter, r *http.Request) {
	if !apiutil.RequireMediaType(w, r, "application/json") {
		return
	}
	var request struct {
		ExpiresAt time.Time `json:"expires_at"`
		MaxUses   int       `json:"max_uses"`
	}
	if err := apiutil.DecodeJSON(r, &request); err != nil {
		apiutil.WriteDecodeError(w, err)
		return
	}
	invitation, err := h.service.CreateInvitation(
		r.Context(), auth.RequirePrincipal(r), chi.URLParam(r, "circleID"),
		request.ExpiresAt, request.MaxUses,
	)
	if err != nil {
		writeError(w, err)
		return
	}
	apiutil.WriteJSON(w, http.StatusCreated, invitation)
}

func (h *HTTPHandler) invitation(w http.ResponseWriter, r *http.Request) {
	invitation, err := h.service.Invitation(
		r.Context(), auth.RequirePrincipal(r), chi.URLParam(r, "circleID"),
		chi.URLParam(r, "invitationID"),
	)
	if err != nil {
		writeError(w, err)
		return
	}
	apiutil.WriteJSON(w, http.StatusOK, invitation)
}

func (h *HTTPHandler) revokeInvitation(w http.ResponseWriter, r *http.Request) {
	err := h.service.RevokeInvitation(
		r.Context(), auth.RequirePrincipal(r), chi.URLParam(r, "circleID"),
		chi.URLParam(r, "invitationID"),
	)
	if err != nil {
		writeError(w, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (h *HTTPHandler) preview(w http.ResponseWriter, r *http.Request) {
	if !apiutil.RequireMediaType(w, r, "application/json") {
		return
	}
	var request struct {
		InvitationToken string `json:"invitation_token"`
	}
	if err := apiutil.DecodeJSON(r, &request); err != nil {
		apiutil.WriteDecodeError(w, err)
		return
	}
	preview, err := h.service.Preview(r.Context(), request.InvitationToken)
	if err != nil {
		writeError(w, err)
		return
	}
	apiutil.WriteJSON(w, http.StatusOK, preview)
}

func (h *HTTPHandler) join(w http.ResponseWriter, r *http.Request) {
	if !apiutil.RequireMediaType(w, r, "application/json") {
		return
	}
	var request struct {
		InvitationToken string `json:"invitation_token"`
		SharingEnabled  *bool  `json:"sharing_enabled"`
	}
	if err := apiutil.DecodeJSON(r, &request); err != nil || request.SharingEnabled == nil {
		if err != nil {
			apiutil.WriteDecodeError(w, err)
		} else {
			apiutil.WriteError(w, http.StatusBadRequest, "invalid_request", "sharing_enabled is required.")
		}
		return
	}
	circle, err := h.service.Join(
		r.Context(), auth.RequirePrincipal(r), request.InvitationToken,
		*request.SharingEnabled,
	)
	if err != nil {
		writeError(w, err)
		return
	}
	apiutil.WriteJSON(w, http.StatusCreated, circle)
}

func (h *HTTPHandler) leave(w http.ResponseWriter, r *http.Request) {
	err := h.service.Leave(r.Context(), auth.RequirePrincipal(r), chi.URLParam(r, "circleID"))
	if err != nil {
		writeError(w, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (h *HTTPHandler) setSharing(w http.ResponseWriter, r *http.Request) {
	if !apiutil.RequireMediaType(w, r, "application/merge-patch+json") {
		return
	}
	var request struct {
		SharingEnabled *bool `json:"sharing_enabled"`
	}
	if err := apiutil.DecodeJSON(r, &request); err != nil || request.SharingEnabled == nil {
		if err != nil {
			apiutil.WriteDecodeError(w, err)
		} else {
			apiutil.WriteError(w, http.StatusBadRequest, "invalid_request", "The request body is not valid.")
		}
		return
	}
	member, err := h.service.SetSharing(
		r.Context(), auth.RequirePrincipal(r), chi.URLParam(r, "circleID"),
		*request.SharingEnabled,
	)
	if err != nil {
		writeError(w, err)
		return
	}
	apiutil.WriteJSON(w, http.StatusOK, member)
}

func pageLimit(w http.ResponseWriter, r *http.Request) (int, bool) {
	raw := r.URL.Query().Get("limit")
	if raw == "" {
		return 50, true
	}
	limit, err := strconv.Atoi(raw)
	if err != nil || limit < 1 || limit > 100 {
		apiutil.WriteError(w, http.StatusBadRequest, "invalid_pagination", "Limit must be between 1 and 100.")
		return 0, false
	}
	return limit, true
}

func writePage[T any](w http.ResponseWriter, data []T, hasMore bool, next string) {
	var nextCursor any
	if next != "" {
		nextCursor = next
	}
	apiutil.WriteJSON(w, http.StatusOK, map[string]any{
		"data": data,
		"pagination": map[string]any{
			"has_more": hasMore, "next_cursor": nextCursor,
		},
	})
}

func writeError(w http.ResponseWriter, err error) {
	switch {
	case errors.Is(err, ErrInvalidCursor):
		apiutil.WriteError(w, http.StatusBadRequest, "invalid_cursor", "The pagination cursor is invalid.")
	case errors.Is(err, ErrValidation):
		apiutil.WriteError(w, http.StatusUnprocessableEntity, "validation_failed", "The supplied fields are invalid.")
	case errors.Is(err, ErrForbidden):
		apiutil.WriteError(w, http.StatusForbidden, "forbidden", "This circle action is not allowed.")
	case errors.Is(err, ErrNotFound):
		apiutil.WriteError(w, http.StatusNotFound, "not_found", "The requested circle resource was not found.")
	case errors.Is(err, ErrInvitationInvalid), errors.Is(err, ErrInvitationExpired), errors.Is(err, ErrInvitationUsed):
		apiutil.WriteError(w, http.StatusNotFound, "invitation_unavailable", "The invitation is invalid, expired, or exhausted.")
	case errors.Is(err, ErrOwnerMustTransfer), errors.Is(err, ErrLastOwner):
		apiutil.WriteError(w, http.StatusConflict, "owner_required", "The circle must retain at least one owner.")
	case errors.Is(err, ErrAlreadyMember):
		apiutil.WriteError(w, http.StatusConflict, "already_member", "The user is already an active member.")
	case errors.Is(err, ErrCircleFull):
		apiutil.WriteError(w, http.StatusConflict, "circle_full", "The circle member limit has been reached.")
	default:
		apiutil.WriteError(w, http.StatusInternalServerError, "internal_error", "The circle action could not be completed.")
	}
}
