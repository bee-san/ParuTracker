package apiutil

import (
	"errors"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestDecodeJSONReportsBodyLimit(t *testing.T) {
	request := httptest.NewRequest(
		http.MethodPost,
		"/",
		strings.NewReader(`{"value":"too long"}`),
	)
	recorder := httptest.NewRecorder()
	request.Body = http.MaxBytesReader(recorder, request.Body, 8)
	var body struct {
		Value string `json:"value"`
	}
	if err := DecodeJSON(request, &body); !errors.Is(err, ErrBodyTooLarge) {
		t.Fatalf("DecodeJSON error = %v", err)
	}
}

func TestRequireMediaTypeAllowsParametersButRejectsAnotherType(t *testing.T) {
	request := httptest.NewRequest(http.MethodPost, "/", nil)
	request.Header.Set("Content-Type", "application/json; charset=utf-8")
	if !RequireMediaType(httptest.NewRecorder(), request, "application/json") {
		t.Fatal("JSON with a charset was rejected")
	}

	request.Header.Set("Content-Type", "text/plain")
	response := httptest.NewRecorder()
	if RequireMediaType(response, request, "application/json") {
		t.Fatal("text/plain was accepted")
	}
	if response.Code != http.StatusUnsupportedMediaType {
		t.Fatalf("status = %d", response.Code)
	}
}

func TestETagMatchesBoundsConditionalHeader(t *testing.T) {
	matched, err := ETagMatches(`"other", "current"`, `"current"`)
	if err != nil || !matched {
		t.Fatalf("ETagMatches = %v, %v", matched, err)
	}
	if _, err := ETagMatches(strings.Repeat("a", 129), `"current"`); !errors.Is(err, ErrHeaderTooLarge) {
		t.Fatalf("overlong ETag error = %v", err)
	}
}
