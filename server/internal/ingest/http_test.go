package ingest

import (
	"bytes"
	"compress/gzip"
	"crypto/rand"
	"net/http/httptest"
	"testing"
)

func TestReadBatchBodyEnforcesDecompressedLimit(t *testing.T) {
	var compressed bytes.Buffer
	writer := gzip.NewWriter(&compressed)
	if _, err := writer.Write(bytes.Repeat([]byte("x"), maxDecompressedBody+1)); err != nil {
		t.Fatal(err)
	}
	if err := writer.Close(); err != nil {
		t.Fatal(err)
	}
	request := httptest.NewRequest("POST", "/", bytes.NewReader(compressed.Bytes()))
	request.Header.Set("Content-Encoding", "gzip")
	_, status, code, err := readBatchBody(httptest.NewRecorder(), request)
	if err == nil || status != 413 || code != "payload_too_large" {
		t.Fatalf("status=%d code=%q err=%v", status, code, err)
	}
}

func TestReadBatchBodyEnforcesCompressedLimit(t *testing.T) {
	input := make([]byte, maxCompressedBody+4096)
	if _, err := rand.Read(input); err != nil {
		t.Fatal(err)
	}
	var compressed bytes.Buffer
	writer := gzip.NewWriter(&compressed)
	if _, err := writer.Write(input); err != nil {
		t.Fatal(err)
	}
	if err := writer.Close(); err != nil {
		t.Fatal(err)
	}
	if compressed.Len() <= maxCompressedBody {
		t.Fatalf("test fixture compressed to %d bytes", compressed.Len())
	}
	request := httptest.NewRequest("POST", "/", bytes.NewReader(compressed.Bytes()))
	request.Header.Set("Content-Encoding", "gzip")
	_, status, code, err := readBatchBody(httptest.NewRecorder(), request)
	if err == nil || status != 413 || code != "payload_too_large" {
		t.Fatalf("status=%d code=%q err=%v", status, code, err)
	}
}

func TestReadBatchBodyRejectsUnsupportedEncoding(t *testing.T) {
	request := httptest.NewRequest("POST", "/", bytes.NewReader(nil))
	request.Header.Set("Content-Encoding", "br")
	_, status, _, err := readBatchBody(httptest.NewRecorder(), request)
	if err == nil || status != 415 {
		t.Fatalf("status=%d err=%v", status, err)
	}
}

func TestCanonicalJSONIgnoresWhitespaceAndObjectOrder(t *testing.T) {
	first, err := canonicalJSON([]byte(`{"samples":[],"z":1}`))
	if err != nil {
		t.Fatal(err)
	}
	second, err := canonicalJSON([]byte("{\n\"z\":1,\"samples\":[] }"))
	if err != nil {
		t.Fatal(err)
	}
	if !bytes.Equal(first, second) {
		t.Fatalf("canonical forms differ: %s != %s", first, second)
	}
}
