package places

import (
	"context"
	"testing"

	"github.com/bee-san/ParuTracker/server/internal/auth"
	"github.com/bee-san/ParuTracker/server/internal/geo"
)

const testPlaceID = "018f5f8c-7f3b-7d1a-9a31-2b9979af1240"

type fakeRepository struct {
	place Place
	input CreateInput
}

func (*fakeRepository) List(context.Context, string, ListRequest) ([]Place, error) {
	return nil, nil
}
func (f *fakeRepository) Create(_ context.Context, _ auth.Principal, input CreateInput, _, _ string) (Place, error) {
	f.input = input
	return Place{ID: testPlaceID}, nil
}
func (f *fakeRepository) Get(context.Context, string, string) (Place, error) {
	return f.place, nil
}
func (f *fakeRepository) Update(_ context.Context, _ auth.Principal, _ string, input CreateInput) (Place, error) {
	f.input = input
	return Place{ID: testPlaceID}, nil
}
func (*fakeRepository) Delete(context.Context, auth.Principal, string, string) error {
	return nil
}

func TestCreateAcceptsEveryOpenAPICategory(t *testing.T) {
	for _, category := range []string{"home", "work", "school", "family", "food", "shopping", "recreation", "travel", "other"} {
		repository := &fakeRepository{}
		_, err := NewService(repository).Create(
			context.Background(), auth.Principal{UserID: testPlaceID},
			CreateInput{
				Name: "Place", Category: category,
				Center: geo.Point{Latitude: 48, Longitude: 2}, RadiusM: 50,
			},
			"test-idempotency-key-123",
		)
		if err != nil {
			t.Fatalf("category %q rejected: %v", category, err)
		}
	}
}

func TestPatchPreservesOmittedManualFields(t *testing.T) {
	repository := &fakeRepository{place: Place{
		ID: testPlaceID, Name: "Home", Category: "home",
		Center: geo.Point{Latitude: 48, Longitude: 2}, RadiusM: 50,
	}}
	_, err := NewService(repository).Update(
		context.Background(), auth.Principal{UserID: testPlaceID}, testPlaceID,
		Patch{SetRadiusM: true, RadiusM: 75},
	)
	if err != nil {
		t.Fatal(err)
	}
	if repository.input.Name != "Home" || repository.input.Category != "home" ||
		repository.input.RadiusM != 75 {
		t.Fatalf("unexpected merged update: %#v", repository.input)
	}
}
