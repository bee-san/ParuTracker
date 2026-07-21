package circles

import (
	"context"
	"errors"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/auth"
)

var (
	ErrNotFound          = errors.New("circle not found")
	ErrForbidden         = errors.New("circle action forbidden")
	ErrValidation        = errors.New("circle validation failed")
	ErrInvalidCursor     = errors.New("circle cursor invalid")
	ErrInvitationInvalid = errors.New("invitation invalid")
	ErrInvitationExpired = errors.New("invitation expired")
	ErrInvitationUsed    = errors.New("invitation exhausted")
	ErrOwnerMustTransfer = errors.New("owner must transfer ownership before leaving")
	ErrLastOwner         = errors.New("circle must retain an owner")
	ErrAlreadyMember     = errors.New("user is already a member")
	ErrCircleFull        = errors.New("circle member limit reached")
)

type UserSummary struct {
	ID          string `json:"id"`
	DisplayName string `json:"display_name"`
}

type Member struct {
	User             UserSummary `json:"user"`
	Role             string      `json:"role"`
	SharingEnabled   bool        `json:"sharing_enabled"`
	SharingStartedAt *time.Time  `json:"sharing_started_at"`
	JoinedAt         time.Time   `json:"joined_at"`
}

type Circle struct {
	ID          string    `json:"id"`
	Name        string    `json:"name"`
	CreatedBy   string    `json:"created_by"`
	CreatedAt   time.Time `json:"created_at"`
	Membership  Member    `json:"membership"`
	MemberCount int       `json:"member_count"`
}

type Invitation struct {
	ID        string    `json:"id"`
	CircleID  string    `json:"circle_id"`
	ExpiresAt time.Time `json:"expires_at"`
	MaxUses   int       `json:"max_uses"`
	UseCount  int       `json:"use_count"`
	Status    string    `json:"status"`
	CreatedAt time.Time `json:"created_at"`
	CreatedBy string    `json:"created_by"`
}

type CreatedInvitation struct {
	Invitation      Invitation `json:"invitation"`
	InvitationToken string     `json:"invitation_token"`
}

type InvitationPreview struct {
	CircleID    string    `json:"circle_id"`
	CircleName  string    `json:"circle_name"`
	MemberCount int       `json:"member_count"`
	ExpiresAt   time.Time `json:"expires_at"`
}

type Cursor struct {
	CreatedAt time.Time
	ID        string
}

type Page[T any] struct {
	Data       []T
	HasMore    bool
	NextCursor *Cursor
}

type Repository interface {
	List(context.Context, string, *Cursor, int) (Page[Circle], error)
	Get(context.Context, string, string) (Circle, error)
	Create(context.Context, auth.Principal, string) (Circle, error)
	Update(context.Context, auth.Principal, string, string) (Circle, error)
	Delete(context.Context, auth.Principal, string) error
	Members(context.Context, auth.Principal, string, *Cursor, int) (Page[Member], error)
	UpdateMember(context.Context, auth.Principal, string, string, string) (Member, error)
	RemoveMember(context.Context, auth.Principal, string, string) error
	CreateInvitation(context.Context, auth.Principal, string, []byte, string, time.Time, int) (Invitation, error)
	Invitations(context.Context, auth.Principal, string, *Cursor, int) (Page[Invitation], error)
	Invitation(context.Context, auth.Principal, string, string) (Invitation, error)
	RevokeInvitation(context.Context, auth.Principal, string, string) error
	Preview(context.Context, []byte) (InvitationPreview, error)
	Join(context.Context, auth.Principal, []byte, bool) (Circle, error)
	Leave(context.Context, auth.Principal, string) error
	SetSharing(context.Context, auth.Principal, string, bool) (Member, error)
}
