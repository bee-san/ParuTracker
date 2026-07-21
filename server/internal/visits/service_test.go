package visits

import (
	"context"
	"testing"

	"github.com/bee-san/ParuTracker/server/internal/auth"
)

const (
	testVisitID = "018f5f8c-7f3b-7d1a-9a31-2b9979af1250"
	testPlaceID = "018f5f8c-7f3b-7d1a-9a31-2b9979af1240"
)

type fakeRepository struct {
	review Review
}

func (*fakeRepository) Get(context.Context, string, string) (Visit, error) {
	return Visit{ID: testVisitID}, nil
}
func (f *fakeRepository) Review(_ context.Context, _ auth.Principal, _ string, review Review) (Visit, error) {
	f.review = review
	return Visit{ID: testVisitID}, nil
}

func TestReviewSupportsExplicitUnlinkAndNameClear(t *testing.T) {
	repository := &fakeRepository{}
	_, err := NewService(repository).Review(
		context.Background(), auth.Principal{UserID: testVisitID}, testVisitID,
		Review{SetName: true, Name: nil, SetPlaceID: true, PlaceID: nil},
	)
	if err != nil {
		t.Fatal(err)
	}
	if !repository.review.SetName || repository.review.Name != nil ||
		!repository.review.SetPlaceID || repository.review.PlaceID != nil {
		t.Fatalf("nullable review fields were not preserved: %#v", repository.review)
	}
}

func TestReviewAcceptsExplicitFalseLinkingOption(t *testing.T) {
	repository := &fakeRepository{}
	_, err := NewService(repository).Review(
		context.Background(), auth.Principal{UserID: testVisitID}, testVisitID,
		Review{SetApplyPlaceToSimilar: true, ApplyPlaceToSimilarVisits: false},
	)
	if err != nil {
		t.Fatal(err)
	}
}

func TestReviewValidatesStatusAndPlaceID(t *testing.T) {
	service := NewService(&fakeRepository{})
	_, err := service.Review(
		context.Background(), auth.Principal{}, testVisitID,
		Review{SetStatus: true, Status: "approved"},
	)
	if err != ErrValidation {
		t.Fatalf("status error = %v, want validation", err)
	}
	_, err = service.Review(
		context.Background(), auth.Principal{}, testVisitID,
		Review{SetPlaceID: true, PlaceID: stringPointer("not-a-uuid")},
	)
	if err != ErrValidation {
		t.Fatalf("place error = %v, want validation", err)
	}
}

func stringPointer(value string) *string {
	return &value
}
