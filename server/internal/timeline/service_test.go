package timeline

import (
	"context"
	"testing"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/auth"
	"github.com/bee-san/ParuTracker/server/internal/tracks"
)

const (
	testUserID  = "018f5f8c-7f3b-7d1a-9a31-2b9979af1202"
	testTrackID = "018f5f8c-7f3b-7d1a-9a31-2b9979af1230"
)

type fakeRepository struct {
	tracks []TrackRecord
	visits []VisitRecord
	start  time.Time
	end    time.Time
}

func (*fakeRepository) Access(context.Context, string, string) (Access, error) {
	return Access{Owner: true}, nil
}
func (f *fakeRepository) LoadDay(
	_ context.Context, _ string, _ Access, start, end time.Time,
) ([]TrackRecord, []VisitRecord, error) {
	f.start, f.end = start, end
	return f.tracks, f.visits, nil
}

func TestTimelineUsesDSTLocalDayBoundaries(t *testing.T) {
	repository := &fakeRepository{}
	service := NewService(repository)
	response, err := service.Get(
		context.Background(), auth.Principal{UserID: testUserID}, testUserID,
		Request{Date: "2026-03-29", Timezone: "Europe/Paris", Limit: 50},
	)
	if err != nil {
		t.Fatal(err)
	}
	if duration := response.DayEndedAt.Sub(response.DayStartedAt); duration != 23*time.Hour {
		t.Fatalf("spring-forward day duration = %s, want 23h", duration)
	}
	if !repository.start.Equal(response.DayStartedAt) || !repository.end.Equal(response.DayEndedAt) {
		t.Fatal("repository did not receive exact local-day UTC boundaries")
	}
}

func TestTimelineSlicesMidnightTrackAndSummarizesFraction(t *testing.T) {
	start := time.Date(2026, 7, 20, 23, 30, 0, 0, time.UTC)
	repository := &fakeRepository{tracks: []TrackRecord{{
		Track: tracks.Summary{
			ID: testTrackID, UserID: testUserID,
			StartedAt: start, EndedAt: start.Add(2 * time.Hour),
			DistanceM: 2000, DurationS: 7200,
		},
	}}}
	response, err := NewService(repository).Get(
		context.Background(), auth.Principal{UserID: testUserID}, testUserID,
		Request{Date: "2026-07-21", Timezone: "UTC", Limit: 50},
	)
	if err != nil {
		t.Fatal(err)
	}
	if len(response.Data) != 1 ||
		!response.Data[0].StartedAt.Equal(time.Date(2026, 7, 21, 0, 0, 0, 0, time.UTC)) ||
		response.Summary.DistanceM != 1500 ||
		response.Summary.MovingDurationS != 5400 {
		t.Fatalf("unexpected midnight slice: %#v", response)
	}
}
