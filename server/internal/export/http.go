package exports

import (
	"encoding/base64"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"net/http"
	"regexp"
	"strconv"

	"github.com/go-chi/chi/v5"

	"github.com/bee-san/ParuTracker/server/internal/apiutil"
	"github.com/bee-san/ParuTracker/server/internal/auth"
)

var byteRangePattern = regexp.MustCompile(`^bytes=([0-9]+)-([0-9]*)$`)

type HTTPHandler struct {
	service *Service
}

func NewHTTPHandler(service *Service) *HTTPHandler {
	return &HTTPHandler{service: service}
}

func (h *HTTPHandler) Mount(router chi.Router) {
	router.Post("/api/v1/exports", h.create)
	router.Get("/api/v1/exports/{export_id}", h.get)
	router.Delete("/api/v1/exports/{export_id}", h.delete)
	router.Get("/api/v1/exports/{export_id}/download", h.download)
}

func (h *HTTPHandler) create(w http.ResponseWriter, r *http.Request) {
	if !apiutil.RequireMediaType(w, r, "application/json") {
		return
	}
	var request CreateRequest
	if err := apiutil.DecodeJSON(r, &request); err != nil {
		apiutil.WriteDecodeError(w, err)
		return
	}
	job, err := h.service.Create(
		r.Context(), auth.RequirePrincipal(r), request,
		r.Header.Get("Idempotency-Key"),
	)
	if err != nil {
		writeHTTPError(w, err)
		return
	}
	w.Header().Set("Location", "/api/v1/exports/"+job.ID)
	apiutil.WriteJSON(w, http.StatusAccepted, job)
}

func (h *HTTPHandler) get(w http.ResponseWriter, r *http.Request) {
	job, err := h.service.Get(
		r.Context(), auth.RequirePrincipal(r), chi.URLParam(r, "export_id"),
	)
	if err != nil {
		writeHTTPError(w, err)
		return
	}
	apiutil.WriteJSON(w, http.StatusOK, job)
}

func (h *HTTPHandler) delete(w http.ResponseWriter, r *http.Request) {
	err := h.service.Delete(
		r.Context(), auth.RequirePrincipal(r), chi.URLParam(r, "export_id"),
		r.Header.Get("Idempotency-Key"),
	)
	if err != nil {
		writeHTTPError(w, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (h *HTTPHandler) download(w http.ResponseWriter, r *http.Request) {
	download, err := h.service.Download(
		r.Context(), auth.RequirePrincipal(r), chi.URLParam(r, "export_id"),
	)
	if err != nil {
		writeHTTPError(w, err)
		return
	}
	defer download.Body.Close()
	checksum, err := hex.DecodeString(download.Artifact.SHA256)
	if err != nil {
		writeHTTPError(w, err)
		return
	}
	w.Header().Set("Accept-Ranges", "bytes")
	w.Header().Set("Content-Disposition", fmt.Sprintf(`attachment; filename="%s"`, download.Artifact.Filename))
	w.Header().Set("Content-Type", download.Artifact.ContentType)
	w.Header().Set("Digest", "sha-256=:"+base64.StdEncoding.EncodeToString(checksum)+":")
	w.Header().Set("Cache-Control", "private, no-store")

	start, end, partial, err := parseByteRange(
		r.Header.Get("Range"), download.Artifact.SizeBytes,
	)
	if err != nil {
		w.Header().Set("Content-Range", fmt.Sprintf("bytes */%d", download.Artifact.SizeBytes))
		apiutil.WriteError(w, http.StatusRequestedRangeNotSatisfiable, "range_not_satisfiable", "The requested byte range is not satisfiable.")
		return
	}
	if _, err := download.Body.Seek(start, io.SeekStart); err != nil {
		writeHTTPError(w, err)
		return
	}
	length := end - start + 1
	if partial {
		w.Header().Set("Content-Type", "application/octet-stream")
		w.Header().Set("Content-Range", fmt.Sprintf(
			"bytes %d-%d/%d", start, end, download.Artifact.SizeBytes,
		))
		w.Header().Set("Content-Length", strconv.FormatInt(length, 10))
		w.WriteHeader(http.StatusPartialContent)
	} else {
		w.Header().Set("Content-Length", strconv.FormatInt(download.Artifact.SizeBytes, 10))
		w.WriteHeader(http.StatusOK)
	}
	_, _ = io.CopyN(w, download.Body, length)
}

func parseByteRange(value string, size int64) (int64, int64, bool, error) {
	if size < 0 {
		return 0, 0, false, ErrValidation
	}
	if value == "" {
		if size == 0 {
			return 0, -1, false, nil
		}
		return 0, size - 1, false, nil
	}
	if len(value) > 64 {
		return 0, 0, false, ErrValidation
	}
	matches := byteRangePattern.FindStringSubmatch(value)
	if matches == nil {
		return 0, 0, false, ErrValidation
	}
	start, err := strconv.ParseInt(matches[1], 10, 64)
	if err != nil || start >= size {
		return 0, 0, false, ErrValidation
	}
	end := size - 1
	if matches[2] != "" {
		end, err = strconv.ParseInt(matches[2], 10, 64)
		if err != nil || end < start {
			return 0, 0, false, ErrValidation
		}
		if end >= size {
			end = size - 1
		}
	}
	return start, end, true, nil
}

func writeHTTPError(w http.ResponseWriter, err error) {
	switch {
	case errors.Is(err, ErrValidation):
		apiutil.WriteError(w, http.StatusUnprocessableEntity, "validation_failed", "The supplied export request is invalid.")
	case errors.Is(err, ErrConflict):
		apiutil.WriteError(w, http.StatusConflict, "idempotency_conflict", "The Idempotency-Key was already used for another request.")
	case errors.Is(err, ErrRateLimit):
		w.Header().Set("Retry-After", "60")
		apiutil.WriteError(w, http.StatusTooManyRequests, "export_limit_reached", "The active export limit has been reached.")
	case errors.Is(err, ErrNotFound):
		apiutil.WriteError(w, http.StatusNotFound, "not_found", "The export was not found.")
	case errors.Is(err, ErrNotReady):
		apiutil.WriteError(w, http.StatusConflict, "export_not_ready", "The export artifact is not ready.")
	case errors.Is(err, ErrExpired):
		apiutil.WriteError(w, http.StatusGone, "export_expired", "The export artifact has expired.")
	default:
		apiutil.WriteError(w, http.StatusInternalServerError, "internal_error", "The export request could not be completed.")
	}
}
