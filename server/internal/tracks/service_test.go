package tracks

import (
	"context"
	"testing"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/auth"
)

const (
	testUserID    = "018f5f8c-7f3b-7d1a-9a31-2b9979af1202"
	testTrackID   = "018f5f8c-7f3b-7d1a-9a31-2b9979af1230"
	testSegmentID = "018f5f8c-7f3b-7d1a-9a31-2b9979af1231"
)

type fakeRepository struct {
	access  Access
	rows    []Summary
	request PageRequest
}

func (f *fakeRepository) Access(context.Context, string, string) (Access, error) {
	return f.access, nil
}
func (f *fakeRepository) List(_ context.Context, _ string, _ Access, request PageRequest) ([]Summary, error) {
	f.request = request
	return f.rows, nil
}
func (*fakeRepository) TrackOwner(context.Context, string) (string, error) {
	return testUserID, nil
}
func (*fakeRepository) Get(context.Context, string, string, Access) (Detail, error) {
	return Detail{Summary: Summary{ID: testTrackID}}, nil
}
func (*fakeRepository) GeoJSON(context.Context, string, string, Access, int) (FeatureCollection, error) {
	return FeatureCollection{Type: "FeatureCollection"}, nil
}
func (*fakeRepository) CorrectActivity(context.Context, auth.Principal, string, string) (Segment, error) {
	return Segment{ID: testSegmentID}, nil
}
func (*fakeRepository) RevertActivity(context.Context, auth.Principal, string) (Segment, error) {
	return Segment{ID: testSegmentID}, nil
}

func TestListEnforcesRangeAndBuildsOpaqueCursor(t *testing.T) {
	start := time.Date(2026, 7, 1, 0, 0, 0, 0, time.UTC)
	repository := &fakeRepository{access: Access{Owner: true}, rows: []Summary{
		{ID: testTrackID, StartedAt: start},
		{ID: "018f5f8c-7f3b-7d1a-9a31-2b9979af1232", StartedAt: start.Add(time.Hour)},
	}}
	service := NewService(repository)
	result, err := service.List(context.Background(), auth.Principal{UserID: testUserID}, testUserID, PageRequest{
		From: start, To: start.Add(24 * time.Hour), Limit: 1,
	})
	if err != nil {
		t.Fatal(err)
	}
	if !result.Pagination.HasMore || result.Pagination.NextCursor == nil || len(result.Data) != 1 {
		t.Fatalf("unexpected page: %#v", result)
	}
	cursor, err := decodeCursor(
		*result.Pagination.NextCursor, "tracks", testUserID, start, start.Add(24*time.Hour),
	)
	if err != nil || cursor.ID != testTrackID {
		t.Fatalf("invalid generated cursor: %#v, %v", cursor, err)
	}
	if repository.request.Limit != 2 {
		t.Fatalf("repository limit = %d, want 2", repository.request.Limit)
	}
}

func TestListRejectsOverlongRange(t *testing.T) {
	start := time.Now().UTC()
	_, err := NewService(&fakeRepository{}).List(
		context.Background(), auth.Principal{UserID: testUserID}, testUserID,
		PageRequest{From: start, To: start.Add(MaxRange + time.Second), Limit: 50},
	)
	if err != ErrValidation {
		t.Fatalf("error = %v, want validation", err)
	}
}

func TestActivityCorrectionValidation(t *testing.T) {
	service := NewService(&fakeRepository{})
	_, err := service.CorrectActivity(
		context.Background(), auth.Principal{UserID: testUserID}, testSegmentID, "flying",
	)
	if err != ErrValidation {
		t.Fatalf("error = %v, want validation", err)
	}
}
