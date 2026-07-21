package circles

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"strings"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/auth"
)

type Service struct {
	repository Repository
	publisher  SharingPublisher
	now        func() time.Time
}

type SharingPublisher interface {
	PublishSharing(context.Context, string, string, bool, time.Time)
}

type Option func(*Service)

func WithSharingPublisher(publisher SharingPublisher) Option {
	return func(service *Service) {
		service.publisher = publisher
	}
}

func NewService(repository Repository, options ...Option) *Service {
	service := &Service{
		repository: repository,
		now:        func() time.Time { return time.Now().UTC() },
	}
	for _, option := range options {
		if option != nil {
			option(service)
		}
	}
	return service
}

func (s *Service) List(
	ctx context.Context,
	principal auth.Principal,
	cursor string,
	limit int,
) (Page[Circle], string, error) {
	decoded, err := decodeCursor(cursor)
	if err != nil {
		return Page[Circle]{}, "", ErrInvalidCursor
	}
	if limit < 1 || limit > 100 {
		return Page[Circle]{}, "", ErrValidation
	}
	page, err := s.repository.List(ctx, principal.UserID, decoded, limit)
	return page, encodedNext(page), err
}

func (s *Service) Get(
	ctx context.Context,
	principal auth.Principal,
	circleID string,
) (Circle, error) {
	if !validUUID(circleID) {
		return Circle{}, ErrNotFound
	}
	return s.repository.Get(ctx, principal.UserID, circleID)
}

func (s *Service) Create(ctx context.Context, principal auth.Principal, name string) (Circle, error) {
	name = strings.TrimSpace(name)
	if name == "" || len(name) > 80 {
		return Circle{}, ErrValidation
	}
	return s.repository.Create(ctx, principal, name)
}

func (s *Service) Update(
	ctx context.Context,
	principal auth.Principal,
	circleID, name string,
) (Circle, error) {
	name = strings.TrimSpace(name)
	if !validUUID(circleID) {
		return Circle{}, ErrNotFound
	}
	if name == "" || len(name) > 80 {
		return Circle{}, ErrValidation
	}
	return s.repository.Update(ctx, principal, circleID, name)
}

func (s *Service) Delete(ctx context.Context, principal auth.Principal, circleID string) error {
	if !validUUID(circleID) {
		return ErrNotFound
	}
	return s.repository.Delete(ctx, principal, circleID)
}

func (s *Service) Members(
	ctx context.Context,
	principal auth.Principal,
	circleID, cursor string,
	limit int,
) (Page[Member], string, error) {
	decoded, err := decodeCursor(cursor)
	if !validUUID(circleID) {
		return Page[Member]{}, "", ErrNotFound
	}
	if err != nil {
		return Page[Member]{}, "", ErrInvalidCursor
	}
	if limit < 1 || limit > 100 {
		return Page[Member]{}, "", ErrValidation
	}
	page, err := s.repository.Members(ctx, principal, circleID, decoded, limit)
	return page, encodedNext(page), err
}

func (s *Service) UpdateMember(
	ctx context.Context,
	principal auth.Principal,
	circleID, userID, role string,
) (Member, error) {
	if !validUUID(circleID) || !validUUID(userID) {
		return Member{}, ErrNotFound
	}
	if role != "owner" && role != "member" {
		return Member{}, ErrValidation
	}
	return s.repository.UpdateMember(ctx, principal, circleID, userID, role)
}

func (s *Service) RemoveMember(
	ctx context.Context,
	principal auth.Principal,
	circleID, userID string,
) error {
	if !validUUID(circleID) || !validUUID(userID) {
		return ErrNotFound
	}
	return s.repository.RemoveMember(ctx, principal, circleID, userID)
}

func (s *Service) CreateInvitation(
	ctx context.Context,
	principal auth.Principal,
	circleID string,
	expiresAt time.Time,
	maxUses int,
) (CreatedInvitation, error) {
	now := s.now()
	if !validUUID(circleID) {
		return CreatedInvitation{}, ErrNotFound
	}
	if !expiresAt.After(now.Add(time.Minute)) ||
		expiresAt.After(now.Add(30*24*time.Hour)) || maxUses < 1 || maxUses > 100 {
		return CreatedInvitation{}, ErrValidation
	}
	token, hash, prefix, err := newInvitationToken()
	if err != nil {
		return CreatedInvitation{}, err
	}
	invitation, err := s.repository.CreateInvitation(
		ctx, principal, circleID, hash, prefix, expiresAt, maxUses,
	)
	if err != nil {
		return CreatedInvitation{}, err
	}
	return CreatedInvitation{Invitation: invitation, InvitationToken: token}, nil
}

func (s *Service) Invitations(
	ctx context.Context,
	principal auth.Principal,
	circleID, cursor string,
	limit int,
) (Page[Invitation], string, error) {
	decoded, err := decodeCursor(cursor)
	if !validUUID(circleID) {
		return Page[Invitation]{}, "", ErrNotFound
	}
	if err != nil {
		return Page[Invitation]{}, "", ErrInvalidCursor
	}
	if limit < 1 || limit > 100 {
		return Page[Invitation]{}, "", ErrValidation
	}
	page, err := s.repository.Invitations(ctx, principal, circleID, decoded, limit)
	return page, encodedNext(page), err
}

func (s *Service) Invitation(
	ctx context.Context,
	principal auth.Principal,
	circleID, invitationID string,
) (Invitation, error) {
	if !validUUID(circleID) || !validUUID(invitationID) {
		return Invitation{}, ErrNotFound
	}
	return s.repository.Invitation(ctx, principal, circleID, invitationID)
}

func (s *Service) RevokeInvitation(
	ctx context.Context,
	principal auth.Principal,
	circleID, invitationID string,
) error {
	if !validUUID(circleID) || !validUUID(invitationID) {
		return ErrNotFound
	}
	return s.repository.RevokeInvitation(ctx, principal, circleID, invitationID)
}

func (s *Service) Preview(ctx context.Context, token string) (InvitationPreview, error) {
	hash, err := invitationHash(token)
	if err != nil {
		return InvitationPreview{}, ErrInvitationInvalid
	}
	return s.repository.Preview(ctx, hash)
}

func (s *Service) Join(
	ctx context.Context,
	principal auth.Principal,
	token string,
	sharingEnabled bool,
) (Circle, error) {
	hash, err := invitationHash(token)
	if err != nil {
		return Circle{}, ErrInvitationInvalid
	}
	return s.repository.Join(ctx, principal, hash, sharingEnabled)
}

func (s *Service) Leave(ctx context.Context, principal auth.Principal, circleID string) error {
	if !validUUID(circleID) {
		return ErrNotFound
	}
	return s.repository.Leave(ctx, principal, circleID)
}

func (s *Service) SetSharing(
	ctx context.Context,
	principal auth.Principal,
	circleID string,
	enabled bool,
) (Member, error) {
	if !validUUID(circleID) {
		return Member{}, ErrNotFound
	}
	member, err := s.repository.SetSharing(ctx, principal, circleID, enabled)
	if err != nil {
		return Member{}, err
	}
	if s.publisher != nil {
		s.publisher.PublishSharing(ctx, circleID, principal.UserID, enabled, s.now())
	}
	return member, nil
}

func decodeCursor(value string) (*Cursor, error) {
	if value == "" {
		return nil, nil
	}
	if len(value) > 2048 {
		return nil, ErrInvalidCursor
	}
	raw, err := base64.RawURLEncoding.DecodeString(value)
	if err != nil {
		return nil, ErrInvalidCursor
	}
	var cursor struct {
		CreatedAt time.Time `json:"created_at"`
		ID        string    `json:"id"`
	}
	if err := json.Unmarshal(raw, &cursor); err != nil ||
		!validUUID(cursor.ID) || cursor.CreatedAt.IsZero() {
		return nil, ErrInvalidCursor
	}
	return &Cursor{CreatedAt: cursor.CreatedAt, ID: cursor.ID}, nil
}

func encodeCursor(cursor *Cursor) string {
	if cursor == nil {
		return ""
	}
	raw, _ := json.Marshal(struct {
		CreatedAt time.Time `json:"created_at"`
		ID        string    `json:"id"`
	}{CreatedAt: cursor.CreatedAt, ID: cursor.ID})
	return base64.RawURLEncoding.EncodeToString(raw)
}

func encodedNext[T any](page Page[T]) string {
	return encodeCursor(page.NextCursor)
}
