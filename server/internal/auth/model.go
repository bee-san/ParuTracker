package auth

import (
	"context"
	"errors"
	"time"
)

var (
	ErrInvalidCode  = errors.New("invalid enrollment code")
	ErrExpiredCode  = errors.New("expired enrollment code")
	ErrUsedCode     = errors.New("used enrollment code")
	ErrInvalidToken = errors.New("invalid device token")
	ErrRevokedToken = errors.New("revoked device token")
	ErrNotFound     = errors.New("not found")
	ErrValidation   = errors.New("validation failed")
	ErrDisabledUser = errors.New("disabled user")
)

type Principal struct {
	UserID        string
	DeviceID      string
	DisplayName   string
	Timezone      string
	UserCreatedAt time.Time
}

type Device struct {
	ID         string     `json:"id"`
	Name       string     `json:"name"`
	Platform   string     `json:"platform"`
	AppVersion string     `json:"app_version"`
	LastSeenAt *time.Time `json:"last_seen_at"`
	RevokedAt  *time.Time `json:"revoked_at"`
	CreatedAt  time.Time  `json:"created_at"`
	IsCurrent  bool       `json:"is_current"`
}

type User struct {
	ID          string    `json:"id"`
	DisplayName string    `json:"display_name"`
	Timezone    string    `json:"timezone"`
	CreatedAt   time.Time `json:"created_at"`
}

type Me struct {
	User   User   `json:"user"`
	Device Device `json:"device"`
}

type DeviceList struct {
	Data []Device `json:"data"`
}

type Enrollment struct {
	Code      string    `json:"code"`
	UserID    string    `json:"user_id"`
	ExpiresAt time.Time `json:"expires_at"`
}

type ExchangeParams struct {
	Code        string
	DeviceName  string
	Platform    string
	AppVersion  string
	TokenHash   []byte
	TokenPrefix string
}

type ExchangeResult struct {
	Principal Principal
	Device    Device
}

type Repository interface {
	CreateEnrollment(context.Context, string, string, []byte, time.Time) (string, error)
	ExchangeEnrollment(context.Context, ExchangeParams) (ExchangeResult, error)
	TokenCandidates(context.Context, string) ([]TokenCandidate, error)
	TouchDevice(context.Context, string, time.Time) error
	GetMe(context.Context, string, string) (Me, error)
	ListDevices(context.Context, string, string) ([]Device, error)
	UpdateMe(context.Context, string, string, *string, *string) (Me, error)
	RevokeDevice(context.Context, string, string, string) error
}

type TokenCandidate struct {
	Principal  Principal
	TokenHash  []byte
	RevokedAt  *time.Time
	DisabledAt *time.Time
}

type RateLimitError struct {
	RetryAfter time.Duration
}

func (e *RateLimitError) Error() string {
	return "device request rate limit exceeded"
}
