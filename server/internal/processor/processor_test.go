package processor

import (
	"context"
	"errors"
	"reflect"
	"testing"
	"time"

	"github.com/jackc/pgx/v5"

	"github.com/bee-san/ParuTracker/server/internal/derive/model"
	"github.com/bee-san/ParuTracker/server/internal/geo"
)

type fakeStore struct {
	job        Job
	claimErr   error
	processErr error
	tx         Transaction
	retriedAt  time.Time
	retryCode  string
	failedCode string
}

func (s *fakeStore) Claim(context.Context) (Job, error) {
	if s.claimErr != nil {
		return Job{}, s.claimErr
	}
	return s.job, nil
}

func (s *fakeStore) Transact(
	ctx context.Context,
	job Job,
	fn func(context.Context, Transaction) (Result, error),
) (Result, error) {
	if s.processErr != nil {
		return Result{}, s.processErr
	}
	return fn(ctx, s.tx)
}

func (s *fakeStore) Retry(_ context.Context, _ Job, at time.Time, code string) error {
	s.retriedAt, s.retryCode = at, code
	return nil
}

func (s *fakeStore) Fail(_ context.Context, _ Job, code string) error {
	s.failedCode = code
	return nil
}

type fakeTransaction struct {
	samples       []Sample
	marks         []AnomalyMark
	corrections   []Correction
	tracks        []DerivedTrack
	visits        []DerivedVisit
	places        []ExistingPlace
	placeVisits   []PlaceVisit
	savedPlaces   []DerivedPlace
	watermarks    map[Pipeline]string
	derivedMarked bool
}

func (t *fakeTransaction) ExpandWindow(_ context.Context, _ string, window Window, _ time.Duration) (Window, error) {
	return window, nil
}

func (t *fakeTransaction) LoadSamples(context.Context, string, Window) ([]Sample, error) {
	return append([]Sample(nil), t.samples...), nil
}

func (t *fakeTransaction) SaveAnomalies(_ context.Context, _ string, marks []AnomalyMark) error {
	t.marks = append([]AnomalyMark(nil), marks...)
	return nil
}

func (t *fakeTransaction) LoadCorrections(context.Context, string, Window) ([]Correction, error) {
	return append([]Correction(nil), t.corrections...), nil
}

func (t *fakeTransaction) ReplaceTracks(_ context.Context, _ string, _ Window, tracks []DerivedTrack) (int64, int64, error) {
	t.tracks = append([]DerivedTrack(nil), tracks...)
	var segments int64
	for _, track := range tracks {
		segments += int64(len(track.Segments))
	}
	return int64(len(tracks)), segments, nil
}

func (t *fakeTransaction) ReplaceVisits(_ context.Context, _ string, _ Window, visits []DerivedVisit) (int64, error) {
	t.visits = append([]DerivedVisit(nil), visits...)
	return int64(len(visits)), nil
}

func (t *fakeTransaction) LoadPlaces(context.Context, string) ([]ExistingPlace, error) {
	return append([]ExistingPlace(nil), t.places...), nil
}

func (t *fakeTransaction) LoadPlaceVisits(context.Context, string) ([]PlaceVisit, *time.Location, error) {
	return append([]PlaceVisit(nil), t.placeVisits...), time.UTC, nil
}

func (t *fakeTransaction) SavePlaces(_ context.Context, _ string, places []DerivedPlace) (int64, int64, error) {
	t.savedPlaces = append([]DerivedPlace(nil), places...)
	var matched, suggested int64
	for _, place := range places {
		if place.IsNew {
			suggested++
		} else {
			matched++
		}
	}
	return matched, suggested, nil
}

func (t *fakeTransaction) MarkSamplesDerived(context.Context, string, Window) error {
	t.derivedMarked = true
	return nil
}

func (t *fakeTransaction) SaveWatermark(_ context.Context, _ string, pipeline Pipeline, _ time.Time, version string) error {
	if t.watermarks == nil {
		t.watermarks = make(map[Pipeline]string)
	}
	t.watermarks[pipeline] = version
	return nil
}

func TestProcessOneRunsRequestedPipelines(t *testing.T) {
	base := time.Date(2026, 4, 1, 10, 0, 0, 0, time.UTC)
	sample := func(id string, at time.Time, latitude, longitude float64) Sample {
		return Sample{
			ID: id, DeviceID: "phone", CapturedAt: at, ReceivedAt: at,
			Position: geo.Point{Latitude: geo.Degrees(latitude), Longitude: geo.Degrees(longitude)},
			Accuracy: 5,
		}
	}
	tx := &fakeTransaction{samples: []Sample{
		sample("a", base, 52, 0),
		sample("b", base.Add(5*time.Minute), 52, .00001),
		sample("null", base.Add(7*time.Minute), 0, 0),
		sample("c", base.Add(10*time.Minute), 52, -.00001),
	}}
	store := &fakeStore{
		job: Job{
			ID: "job", UserID: "user", From: base, To: base.Add(10 * time.Minute),
			Pipelines: []Pipeline{PipelineAnomaly, PipelineTracks, PipelineActivity, PipelineVisits},
			Attempts:  1,
		},
		tx: tx,
	}
	processor := NewWithStore(store)
	processed, err := processor.ProcessOne(context.Background())
	if err != nil {
		t.Fatalf("ProcessOne() error = %v", err)
	}
	if !processed {
		t.Fatal("ProcessOne() did not claim work")
	}
	if len(tx.marks) != 4 || !tx.marks[2].Excluded || tx.marks[2].Reason != "null_island" {
		t.Fatalf("anomaly marks = %#v", tx.marks)
	}
	if len(tx.tracks) != 1 || len(tx.tracks[0].Segments) == 0 {
		t.Fatalf("tracks = %#v", tx.tracks)
	}
	if len(tx.visits) != 1 || len(tx.visits[0].SampleIDs) != 3 {
		t.Fatalf("visits = %#v", tx.visits)
	}
	if !tx.derivedMarked || len(tx.watermarks) != 4 {
		t.Fatalf("derived=%v watermarks=%#v", tx.derivedMarked, tx.watermarks)
	}
	status := processor.Status()
	if status.Running || status.Succeeded != 1 || status.Processed != 1 || status.LastErrorCode != "" {
		t.Fatalf("status = %#v", status)
	}
}

func TestDeriveTracksIsDeterministicAndKeepsCorrectionBoundary(t *testing.T) {
	base := time.Date(2026, 4, 2, 10, 0, 0, 0, time.UTC)
	samples := []Sample{
		testSample("c", base.Add(2*time.Minute), .002),
		testSample("a", base, 0),
		testSample("d", base.Add(3*time.Minute), .003),
		testSample("b", base.Add(time.Minute), .001),
	}
	window := Window{ReplaceStart: base.Add(-time.Hour), ReplaceEnd: base.Add(time.Hour)}
	corrections := []Correction{{
		ID: "correction", StartedAt: base.Add(time.Minute), EndedAt: base.Add(2 * time.Minute),
		CorrectedActivity: model.ActivityWalking,
	}}
	first := deriveTracks("user", samples, corrections, window)
	for left, right := 0, len(samples)-1; left < right; left, right = left+1, right-1 {
		samples[left], samples[right] = samples[right], samples[left]
	}
	second := deriveTracks("user", samples, corrections, window)
	if !reflect.DeepEqual(first, second) {
		t.Fatalf("derivation changed after reorder:\n%#v\n%#v", first, second)
	}
	if len(first) != 1 || len(first[0].Segments) < 2 {
		t.Fatalf("correction boundaries were not retained: %#v", first)
	}
	foundBoundary := false
	for _, segment := range first[0].Segments {
		if segment.StartedAt.Equal(corrections[0].StartedAt) ||
			segment.EndedAt.Equal(corrections[0].EndedAt) {
			foundBoundary = true
		}
	}
	if !foundBoundary {
		t.Fatalf("no segment aligns to correction: %#v", first[0].Segments)
	}
}

func TestDerivePlacesMatchesManualPlaceOrCreatesStableSuggestion(t *testing.T) {
	base := time.Date(2026, 4, 3, 8, 0, 0, 0, time.UTC)
	visits := []PlaceVisit{
		{ID: "visit-a", Center: geo.Point{Latitude: 52}, StartedAt: base, EndedAt: base.Add(time.Hour)},
		{ID: "visit-b", Center: geo.Point{Latitude: 52, Longitude: .00001}, StartedAt: base.Add(24 * time.Hour), EndedAt: base.Add(25 * time.Hour)},
		{ID: "visit-c", Center: geo.Point{Latitude: 52, Longitude: -.00001}, StartedAt: base.Add(48 * time.Hour), EndedAt: base.Add(49 * time.Hour)},
	}
	manual := ExistingPlace{
		ID: "manual-place", Name: "My Place", Center: geo.Point{Latitude: 52},
		Radius: 50, Source: "manual", ManuallyEditedAt: base,
	}
	matched := derivePlaces("user", visits, []ExistingPlace{manual}, time.UTC)
	if len(matched) != 1 || matched[0].ID != manual.ID || matched[0].IsNew {
		t.Fatalf("manual place was not matched: %#v", matched)
	}
	first := derivePlaces("user", visits, nil, time.UTC)
	second := derivePlaces("user", visits, nil, time.UTC)
	if len(first) != 1 || !first[0].IsNew || !reflect.DeepEqual(first, second) {
		t.Fatalf("unstable place suggestion: %#v / %#v", first, second)
	}
}

func TestProcessOneRetriesAndEventuallyFails(t *testing.T) {
	now := time.Date(2026, 4, 4, 10, 0, 0, 0, time.UTC)
	rebuildErr := errors.New("database unavailable")
	store := &fakeStore{
		job: Job{
			ID: "job", UserID: "user", From: now, To: now,
			Pipelines: []Pipeline{PipelineTracks}, Attempts: 1,
		},
		processErr: rebuildErr,
	}
	processor := NewWithStore(store, WithClock(func() time.Time { return now }))
	processed, err := processor.ProcessOne(context.Background())
	if !processed || !errors.Is(err, rebuildErr) {
		t.Fatalf("ProcessOne() = %v, %v", processed, err)
	}
	if !store.retriedAt.Equal(now.Add(5*time.Second)) || store.retryCode == "" {
		t.Fatalf("retry = %v, %q", store.retriedAt, store.retryCode)
	}
	if status := processor.Status(); status.Retried != 1 || status.Failed != 0 || status.Running {
		t.Fatalf("retry status = %#v", status)
	}

	store.job.Attempts = DefaultConfig().MaxAttempts
	processed, err = processor.ProcessOne(context.Background())
	if !processed || !errors.Is(err, rebuildErr) || store.failedCode == "" {
		t.Fatalf("terminal ProcessOne() = %v, %v, code %q", processed, err, store.failedCode)
	}
	if status := processor.Status(); status.Failed != 1 || status.Processed != 2 {
		t.Fatalf("failure status = %#v", status)
	}
}

func TestRunStopsCleanlyOnCancellation(t *testing.T) {
	store := &fakeStore{claimErr: pgx.ErrNoRows}
	processor := NewWithStore(store, WithConfig(Config{PollInterval: time.Millisecond}))
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan error, 1)
	go func() { done <- processor.Run(ctx) }()
	time.Sleep(5 * time.Millisecond)
	cancel()
	select {
	case err := <-done:
		if err != nil {
			t.Fatalf("Run() error = %v", err)
		}
	case <-time.After(time.Second):
		t.Fatal("Run() did not stop")
	}
}

func testSample(id string, at time.Time, longitude float64) Sample {
	return Sample{
		ID: id, DeviceID: "phone", CapturedAt: at, ReceivedAt: at,
		Position: geo.Point{Latitude: 52, Longitude: geo.Degrees(longitude)},
		Accuracy: 5,
	}
}
