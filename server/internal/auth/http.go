package auth

import (
	"errors"
	"net/http"
	"time"

	"github.com/go-chi/chi/v5"

	"github.com/bee-san/ParuTracker/server/internal/apiutil"
)

type HTTPHandler struct {
	service *Service
}

func NewHTTPHandler(service *Service) *HTTPHandler {
	return &HTTPHandler{service: service}
}

func (h *HTTPHandler) MountPublic(router chi.Router) {
	router.Post("/api/v1/enrollments/exchange", h.exchange)
}

func (h *HTTPHandler) MountAuthenticated(router chi.Router) {
	router.Group(func(router chi.Router) {
		router.Use(h.service.Middleware)
		router.Get("/api/v1/me", h.me)
		router.Patch("/api/v1/me", h.updateMe)
		router.Get("/api/v1/devices", h.devices)
		router.Post("/api/v1/devices/{deviceID}/revoke", h.revokeDevice)
	})
}

type exchangeRequest struct {
	Code       string `json:"code"`
	DeviceName string `json:"device_name"`
	Platform   string `json:"platform"`
	AppVersion string `json:"app_version"`
}

func (h *HTTPHandler) exchange(w http.ResponseWriter, r *http.Request) {
	if !apiutil.RequireMediaType(w, r, "application/json") {
		return
	}
	var request exchangeRequest
	if err := apiutil.DecodeJSON(r, &request); err != nil {
		apiutil.WriteDecodeError(w, err)
		return
	}
	result, err := h.service.Exchange(r.Context(), ExchangeInput{
		Code: request.Code, DeviceName: request.DeviceName,
		Platform: request.Platform, AppVersion: request.AppVersion,
	})
	if err != nil {
		switch {
		case errors.Is(err, ErrValidation):
			apiutil.WriteError(w, http.StatusUnprocessableEntity, "validation_failed", "Enrollment fields are invalid.")
		case errors.Is(err, ErrExpiredCode), errors.Is(err, ErrUsedCode), errors.Is(err, ErrInvalidCode):
			apiutil.WriteError(w, http.StatusUnauthorized, "invalid_enrollment_code", "The enrollment code is invalid, expired, or already used.")
		default:
			apiutil.WriteError(w, http.StatusInternalServerError, "internal_error", "Enrollment could not be completed.")
		}
		return
	}
	apiutil.WriteJSON(w, http.StatusCreated, map[string]any{
		"token_type":   "Bearer",
		"device_token": result.Token,
		"device":       result.Device,
		"user": User{
			ID:          result.Principal.UserID,
			DisplayName: result.Principal.DisplayName,
			Timezone:    result.Principal.Timezone,
			CreatedAt:   result.Principal.UserCreatedAt,
		},
		"server": defaultServerInfo(),
	})
}

func (h *HTTPHandler) me(w http.ResponseWriter, r *http.Request) {
	me, err := h.service.Me(r.Context(), RequirePrincipal(r))
	if err != nil {
		apiutil.WriteError(w, http.StatusInternalServerError, "internal_error", "The account could not be loaded.")
		return
	}
	apiutil.WriteJSON(w, http.StatusOK, me)
}

func (h *HTTPHandler) updateMe(w http.ResponseWriter, r *http.Request) {
	if !apiutil.RequireMediaType(w, r, "application/merge-patch+json") {
		return
	}
	var request struct {
		DisplayName *string `json:"display_name"`
		Timezone    *string `json:"timezone"`
	}
	if err := apiutil.DecodeJSON(r, &request); err != nil {
		apiutil.WriteDecodeError(w, err)
		return
	}
	me, err := h.service.UpdateMe(
		r.Context(), RequirePrincipal(r), request.DisplayName, request.Timezone,
	)
	if err != nil {
		if errors.Is(err, ErrValidation) {
			apiutil.WriteError(w, http.StatusUnprocessableEntity, "validation_failed", "The profile fields are invalid.")
			return
		}
		apiutil.WriteError(w, http.StatusInternalServerError, "internal_error", "The profile could not be updated.")
		return
	}
	apiutil.WriteJSON(w, http.StatusOK, me)
}

func (h *HTTPHandler) devices(w http.ResponseWriter, r *http.Request) {
	devices, err := h.service.Devices(r.Context(), RequirePrincipal(r))
	if err != nil {
		apiutil.WriteError(w, http.StatusInternalServerError, "internal_error", "Devices could not be loaded.")
		return
	}
	if devices == nil {
		devices = []Device{}
	}
	apiutil.WriteJSON(w, http.StatusOK, DeviceList{Data: devices})
}

func (h *HTTPHandler) revokeDevice(w http.ResponseWriter, r *http.Request) {
	err := h.service.RevokeDevice(r.Context(), RequirePrincipal(r), chi.URLParam(r, "deviceID"))
	if err != nil {
		switch {
		case errors.Is(err, ErrNotFound):
			apiutil.WriteError(w, http.StatusNotFound, "not_found", "The device was not found.")
		case errors.Is(err, ErrValidation):
			apiutil.WriteError(w, http.StatusUnprocessableEntity, "validation_failed", "The device identifier is invalid.")
		default:
			apiutil.WriteError(w, http.StatusInternalServerError, "internal_error", "The device could not be revoked.")
		}
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func defaultServerInfo() map[string]any {
	return map[string]any{
		"name":                   "ParuTracker",
		"server_version":         "0.1.0",
		"supported_api_versions": []string{"v1"},
		"server_time":            time.Now().UTC(),
		"capabilities": map[string]any{
			"websocket":            true,
			"exports":              true,
			"deletion":             true,
			"reverse_geocoding":    false,
			"map_style_url":        nil,
			"geocoder_attribution": nil,
			"insecure_http":        false,
		},
		"limits": map[string]any{
			"samples_per_batch":        500,
			"batch_compressed_bytes":   2 << 20,
			"batch_decompressed_bytes": 10 << 20,
			"history_range_days":       31,
			"page_size_max":            100,
			"geojson_points_max":       10000,
		},
	}
}
