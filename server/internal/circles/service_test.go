package circles

import (
	"context"
	"strings"
	"testing"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/auth"
)

const testCircleID = "018f5f8c-7f3b-7d1a-9a31-2b9979af1210"

type fakeRepository struct {
	invitationHash   []byte
	invitationPrefix string
	expiresAt        time.Time
}

type fakeSharingPublisher struct {
	circleID string
	userID   string
	enabled  bool
	at       time.Time
}

func (f *fakeSharingPublisher) PublishSharing(
	_ context.Context,
	circleID string,
	userID string,
	enabled bool,
	at time.Time,
) {
	f.circleID = circleID
	f.userID = userID
	f.enabled = enabled
	f.at = at
}

func (*fakeRepository) List(context.Context, string, *Cursor, int) (Page[Circle], error) {
	return Page[Circle]{}, nil
}
func (*fakeRepository) Get(context.Context, string, string) (Circle, error) {
	return Circle{}, nil
}
func (*fakeRepository) Create(context.Context, auth.Principal, string) (Circle, error) {
	return Circle{}, nil
}
func (*fakeRepository) Update(context.Context, auth.Principal, string, string) (Circle, error) {
	return Circle{}, nil
}
func (*fakeRepository) Delete(context.Context, auth.Principal, string) error { return nil }
func (*fakeRepository) Members(context.Context, auth.Principal, string, *Cursor, int) (Page[Member], error) {
	return Page[Member]{}, nil
}
func (*fakeRepository) UpdateMember(context.Context, auth.Principal, string, string, string) (Member, error) {
	return Member{}, nil
}
func (*fakeRepository) RemoveMember(context.Context, auth.Principal, string, string) error {
	return nil
}
func (f *fakeRepository) CreateInvitation(
	_ context.Context,
	_ auth.Principal,
	_ string,
	hash []byte,
	prefix string,
	expiresAt time.Time,
	_ int,
) (Invitation, error) {
	f.invitationHash = append([]byte(nil), hash...)
	f.invitationPrefix = prefix
	f.expiresAt = expiresAt
	return Invitation{ID: "invitation-1"}, nil
}
func (*fakeRepository) Invitations(context.Context, auth.Principal, string, *Cursor, int) (Page[Invitation], error) {
	return Page[Invitation]{}, nil
}
func (*fakeRepository) Invitation(context.Context, auth.Principal, string, string) (Invitation, error) {
	return Invitation{}, nil
}
func (*fakeRepository) RevokeInvitation(context.Context, auth.Principal, string, string) error {
	return nil
}
func (*fakeRepository) Preview(context.Context, []byte) (InvitationPreview, error) {
	return InvitationPreview{}, nil
}
func (*fakeRepository) Join(context.Context, auth.Principal, []byte, bool) (Circle, error) {
	return Circle{}, nil
}
func (*fakeRepository) Leave(context.Context, auth.Principal, string) error { return nil }
func (*fakeRepository) SetSharing(context.Context, auth.Principal, string, bool) (Member, error) {
	return Member{}, nil
}

func TestCreateInvitationStoresOnlyHash(t *testing.T) {
	repository := &fakeRepository{}
	service := NewService(repository)
	now := time.Date(2026, 7, 21, 12, 0, 0, 0, time.UTC)
	service.now = func() time.Time { return now }
	created, err := service.CreateInvitation(
		context.Background(),
		auth.Principal{UserID: "user-1"},
		testCircleID,
		now.Add(30*time.Minute),
		2,
	)
	if err != nil {
		t.Fatal(err)
	}
	if created.InvitationToken == "" || string(repository.invitationHash) == created.InvitationToken {
		t.Fatal("repository must receive only the token hash")
	}
	if repository.invitationPrefix != created.InvitationToken[:storedPrefixLength] {
		t.Fatal("stored invitation prefix does not match token")
	}
	if !repository.expiresAt.Equal(now.Add(30 * time.Minute)) {
		t.Fatalf("unexpected expiry %s", repository.expiresAt)
	}
}

func TestInvitationBounds(t *testing.T) {
	service := NewService(&fakeRepository{})
	now := time.Date(2026, 7, 21, 12, 0, 0, 0, time.UTC)
	service.now = func() time.Time { return now }
	_, err := service.CreateInvitation(
		context.Background(), auth.Principal{}, testCircleID, now.Add(30*time.Second), 1,
	)
	if err != ErrValidation {
		t.Fatalf("short invitation error = %v, want %v", err, ErrValidation)
	}
	_, err = service.CreateInvitation(
		context.Background(), auth.Principal{}, testCircleID, now.Add(time.Hour), 101,
	)
	if err != ErrValidation {
		t.Fatalf("excessive uses error = %v, want %v", err, ErrValidation)
	}
}

func TestCursorRoundTrip(t *testing.T) {
	cursor := &Cursor{
		CreatedAt: time.Date(2026, 7, 21, 12, 0, 0, 0, time.UTC),
		ID:        "018f5f8c-7f3b-7d1a-9a31-2b9979af1210",
	}
	encoded := encodeCursor(cursor)
	decoded, err := decodeCursor(encoded)
	if err != nil {
		t.Fatal(err)
	}
	if decoded.ID != cursor.ID || !decoded.CreatedAt.Equal(cursor.CreatedAt) {
		t.Fatalf("decoded cursor %#v does not match %#v", decoded, cursor)
	}
}

func TestSetSharingPublishesCommittedState(t *testing.T) {
	repository := &fakeRepository{}
	publisher := &fakeSharingPublisher{}
	service := NewService(repository, WithSharingPublisher(publisher))
	now := time.Date(2026, 7, 21, 12, 0, 0, 0, time.UTC)
	service.now = func() time.Time { return now }

	_, err := service.SetSharing(
		context.Background(),
		auth.Principal{UserID: "user-1"},
		testCircleID,
		true,
	)
	if err != nil {
		t.Fatal(err)
	}
	if publisher.circleID != testCircleID || publisher.userID != "user-1" ||
		!publisher.enabled || !publisher.at.Equal(now) {
		t.Fatalf("sharing publication = %#v", publisher)
	}
}

func TestInvitationTokenAndCursorBounds(t *testing.T) {
	service := NewService(&fakeRepository{})
	if _, err := service.Preview(context.Background(), "pti_short"); err != ErrInvitationInvalid {
		t.Fatalf("short invitation error = %v", err)
	}
	if _, _, err := service.List(
		context.Background(),
		auth.Principal{},
		strings.Repeat("a", 2049),
		50,
	); err != ErrInvalidCursor {
		t.Fatalf("oversized cursor error = %v", err)
	}
}

func TestMalformedResourceIDsAreHidden(t *testing.T) {
	service := NewService(&fakeRepository{})
	if _, err := service.Get(context.Background(), auth.Principal{}, "not-a-uuid"); err != ErrNotFound {
		t.Fatalf("malformed circle error = %v", err)
	}
}
