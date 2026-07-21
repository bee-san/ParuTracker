package latest

import (
	"context"
	"testing"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/auth"
)

type latestRepository struct {
	records []MemberRecord
	err     error
}

const latestCircleID = "018f5f8c-7f3b-7d1a-9a31-2b9979af1210"

func (r *latestRepository) ListCircleMembers(context.Context, string, string) ([]MemberRecord, error) {
	return r.records, r.err
}

func TestCircleMembersIncludesPausedMemberWithoutLocation(t *testing.T) {
	now := time.Date(2026, 7, 21, 12, 0, 0, 0, time.UTC)
	sampleID := "sample"
	captured := now.Add(-2 * time.Minute)
	received := captured.Add(time.Second)
	latitude, longitude, accuracy := 1.0, 2.0, 3.0
	repository := &latestRepository{records: []MemberRecord{
		{UserID: "paused", DisplayName: "Paused", SharingEnabled: false},
		{
			UserID: "sharing", DisplayName: "Sharing", SharingEnabled: true,
			SampleID: &sampleID, CapturedAt: &captured, ReceivedAt: &received,
			Latitude: &latitude, Longitude: &longitude, AccuracyM: &accuracy,
		},
	}}
	service := NewService(repository)
	service.now = func() time.Time { return now }
	response, err := service.CircleMembers(
		context.Background(),
		auth.Principal{UserID: "viewer"},
		latestCircleID,
	)
	if err != nil {
		t.Fatal(err)
	}
	if len(response.Data) != 2 || response.Data[0].Location != nil {
		t.Fatalf("response = %#v", response)
	}
	if response.Data[1].Location == nil || response.Data[1].Location.Freshness != "stale" ||
		response.Data[1].Location.AgeSeconds != 120 {
		t.Fatalf("sharing location = %#v", response.Data[1].Location)
	}
}

func TestCircleMembersHidesMalformedCircleID(t *testing.T) {
	_, err := NewService(&latestRepository{}).CircleMembers(
		context.Background(),
		auth.Principal{UserID: "viewer"},
		"not-a-uuid",
	)
	if err != ErrNotFound {
		t.Fatalf("error = %v, want not found", err)
	}
}

func TestFreshnessBoundaries(t *testing.T) {
	service := NewService(&latestRepository{})
	tests := []struct {
		age  time.Duration
		want string
	}{
		{time.Minute, "fresh"},
		{time.Minute + time.Second, "stale"},
		{15 * time.Minute, "stale"},
		{15*time.Minute + time.Second, "lost"},
	}
	for _, test := range tests {
		if got := service.freshness(test.age); got != test.want {
			t.Errorf("freshness(%s) = %q, want %q", test.age, got, test.want)
		}
	}
}
