package exports

import (
	"context"
	"encoding/json"
	"encoding/xml"
	"errors"
	"io"
	"strings"
	"testing"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/auth"
)

const exportTestID = "018f5f8c-7f3b-7d1a-9a31-2b9979af1260"

type fakeRepository struct {
	createRequest CreateRequest
	createUser    string
	job           Job
	claimed       ClaimedJob
	data          Data
	completed     bool
	expired       []string
}

func (f *fakeRepository) Create(_ context.Context, principal auth.Principal, request CreateRequest, _, _ string) (Job, error) {
	f.createUser, f.createRequest = principal.UserID, request
	return f.job, nil
}
func (f *fakeRepository) Get(context.Context, string, string) (Job, error) {
	return f.job, nil
}
func (*fakeRepository) Cancel(context.Context, auth.Principal, string, string) (string, error) {
	return "", nil
}
func (f *fakeRepository) Claim(context.Context) (ClaimedJob, error) {
	return f.claimed, nil
}
func (f *fakeRepository) LoadData(context.Context, ClaimedJob) (Data, error) {
	return f.data, nil
}
func (f *fakeRepository) Complete(context.Context, string, StoredArtifact) (bool, error) {
	f.completed = true
	return true, nil
}
func (*fakeRepository) Fail(context.Context, string, string) error {
	return nil
}
func (f *fakeRepository) Expire(context.Context, time.Time) ([]string, error) {
	expired := f.expired
	f.expired = nil
	return expired, nil
}
func (*fakeRepository) ClearArtifact(context.Context, string) error {
	return nil
}

type memoryStore struct {
	body []byte
}

func (s *memoryStore) Put(_ context.Context, _ string, body []byte) error {
	s.body = append([]byte(nil), body...)
	return nil
}
func (s *memoryStore) Open(context.Context, string) (io.ReadSeekCloser, error) {
	return nil, errors.New("unused")
}
func (*memoryStore) Delete(context.Context, string) error {
	return nil
}

func TestCreateValidatesAndNormalizesRequest(t *testing.T) {
	repository := &fakeRepository{job: Job{ID: exportTestID}}
	service := NewService(repository, &memoryStore{})
	from := time.Date(2026, 7, 1, 0, 0, 0, 0, time.FixedZone("test", 3600))
	_, err := service.Create(
		context.Background(), auth.Principal{UserID: "owner"},
		CreateRequest{
			Format: "json", Datasets: []string{"visits", "raw_samples"},
			From: &from,
		},
		"request-key-123456",
	)
	if err != nil {
		t.Fatal(err)
	}
	if repository.createUser != "owner" {
		t.Fatalf("owner = %q", repository.createUser)
	}
	if got := repository.createRequest.Datasets; got[0] != "raw_samples" || got[1] != "visits" {
		t.Fatalf("datasets not normalized: %#v", got)
	}
	if repository.createRequest.To == nil || repository.createRequest.From.Location() != time.UTC {
		t.Fatalf("open range not normalized: %#v", repository.createRequest)
	}

	_, err = service.Create(
		context.Background(), auth.Principal{},
		CreateRequest{Format: "gpx", Datasets: []string{"tracks", "tracks"}},
		"request-key-123456",
	)
	if !errors.Is(err, ErrValidation) {
		t.Fatalf("duplicate datasets error = %v", err)
	}
}

func TestArtifactFormatsAreValidAndDatasetScoped(t *testing.T) {
	now := time.Date(2026, 7, 21, 12, 0, 0, 0, time.UTC)
	data := Data{
		Samples: []Sample{{
			ID: "sample", CapturedAt: now, Longitude: 2.3, Latitude: 48.8,
			Metadata: json.RawMessage(`{}`),
		}},
		Tracks: []Track{{
			ID: "track", Geometry: json.RawMessage(`{"type":"LineString","coordinates":[[2.3,48.8],[2.4,48.9]]}`),
		}},
		Corrections: []Correction{{
			ID: "correction", CorrectedActivity: "walking",
			SegmentStartedAt: now, SegmentEndedAt: now.Add(time.Minute),
		}},
	}
	jsonBody, err := encodeArtifact(ClaimedJob{
		Format: "json", Datasets: []string{"raw_samples"},
	}, data, now)
	if err != nil {
		t.Fatal(err)
	}
	var document struct {
		Datasets map[string]json.RawMessage `json:"datasets"`
	}
	if err := json.Unmarshal(jsonBody, &document); err != nil {
		t.Fatal(err)
	}
	if _, ok := document.Datasets["tracks"]; ok || document.Datasets["raw_samples"] == nil {
		t.Fatalf("JSON datasets leaked or missing: %s", jsonBody)
	}

	geoJSON, err := encodeArtifact(ClaimedJob{
		Format: "geojson", Datasets: []string{"raw_samples", "corrections"},
	}, data, now)
	if err != nil {
		t.Fatal(err)
	}
	var collection struct {
		Type     string            `json:"type"`
		Datasets []string          `json:"datasets"`
		Features []json.RawMessage `json:"features"`
	}
	if err := json.Unmarshal(geoJSON, &collection); err != nil {
		t.Fatal(err)
	}
	if collection.Type != "FeatureCollection" || len(collection.Features) != 2 {
		t.Fatalf("invalid GeoJSON export: %s", geoJSON)
	}

	gpx, err := encodeArtifact(ClaimedJob{
		Format: "gpx", Datasets: []string{"tracks", "corrections"},
	}, data, now)
	if err != nil {
		t.Fatal(err)
	}
	decoder := xml.NewDecoder(strings.NewReader(string(gpx)))
	for {
		if _, err := decoder.Token(); errors.Is(err, io.EOF) {
			break
		} else if err != nil {
			t.Fatalf("invalid GPX XML: %v\n%s", err, gpx)
		}
	}
	if !strings.Contains(string(gpx), "xmlns:paru=") ||
		!strings.Contains(string(gpx), "<trk>") ||
		!strings.Contains(string(gpx), "paru:correction") {
		t.Fatalf("GPX omitted requested data: %s", gpx)
	}
}

func TestWorkerProducesArtifact(t *testing.T) {
	repository := &fakeRepository{claimed: ClaimedJob{
		ID: exportTestID, Format: "json", Datasets: []string{"places"},
	}}
	store := &memoryStore{}
	worker := NewWorker(repository, store, time.Hour)
	processed, err := worker.ProcessOne(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	if !processed || !repository.completed || len(store.body) == 0 {
		t.Fatalf("worker did not complete artifact")
	}
}

func TestByteRangeParsing(t *testing.T) {
	start, end, partial, err := parseByteRange("bytes=3-99", 10)
	if err != nil || start != 3 || end != 9 || !partial {
		t.Fatalf("range = %d-%d partial=%v err=%v", start, end, partial, err)
	}
	if _, _, _, err := parseByteRange("bytes=10-", 10); err == nil {
		t.Fatal("expected unsatisfiable range")
	}
}
