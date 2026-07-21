package deletion

import (
	"context"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"regexp"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/auth"
)

const PreviewTTL = 15 * time.Minute

var (
	uuidPattern           = regexp.MustCompile(`^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$`)
	idempotencyKeyPattern = regexp.MustCompile(`^[A-Za-z0-9._~-]{16,128}$`)
	previewTokenPattern   = regexp.MustCompile(`^ptp_[A-Za-z0-9_-]{43}$`)
)

type Service struct {
	repository Repository
	now        func() time.Time
}

func NewService(repository Repository) *Service {
	return &Service{
		repository: repository,
		now:        func() time.Time { return time.Now().UTC() },
	}
}

func (s *Service) Preview(
	ctx context.Context,
	principal auth.Principal,
	scope Scope,
) (Preview, error) {
	scope, err := validateScope(scope)
	if err != nil {
		return Preview{}, err
	}
	token, err := newPreviewToken()
	if err != nil {
		return Preview{}, err
	}
	expiresAt := s.now().Add(PreviewTTL)
	record, err := s.repository.CreatePreview(
		ctx, principal, scope, tokenHash(token), scopeHash(scope), expiresAt,
	)
	if err != nil {
		return Preview{}, err
	}
	warnings := []string{"Existing backups are not modified."}
	if record.RebuildRequired {
		warnings = append([]string{
			"Affected tracks and visits will be rebuilt from remaining samples.",
		}, warnings...)
	}
	return Preview{
		PreviewToken: token, Scope: scope, Counts: record.Counts,
		RebuildRequired: record.RebuildRequired, ExpiresAt: expiresAt,
		Warnings: warnings,
	}, nil
}

func (s *Service) Execute(
	ctx context.Context,
	principal auth.Principal,
	request ExecuteRequest,
	idempotencyKey string,
) (Job, error) {
	scope, err := validateScope(request.Scope)
	if err != nil || request.Confirmation != "DELETE" ||
		!previewTokenPattern.MatchString(request.PreviewToken) ||
		!idempotencyKeyPattern.MatchString(idempotencyKey) {
		return Job{}, ErrValidation
	}
	body, _ := json.Marshal(struct {
		Scope        Scope  `json:"scope"`
		Confirmation string `json:"confirmation"`
		TokenHash    string `json:"token_hash"`
	}{scope, request.Confirmation, tokenHash(request.PreviewToken)})
	sum := sha256.Sum256(body)
	return s.repository.Confirm(
		ctx, principal, scope, tokenHash(request.PreviewToken), scopeHash(scope),
		idempotencyKey, hex.EncodeToString(sum[:]), s.now(),
	)
}

func (s *Service) Get(ctx context.Context, principal auth.Principal, id string) (Job, error) {
	if !uuidPattern.MatchString(id) {
		return Job{}, ErrNotFound
	}
	return s.repository.Get(ctx, principal.UserID, id)
}

func validateScope(scope Scope) (Scope, error) {
	switch scope.Kind {
	case "range":
		if scope.From == nil || scope.To == nil || scope.DeviceID != nil {
			return Scope{}, ErrValidation
		}
		from, to := scope.From.UTC(), scope.To.UTC()
		if !to.After(from) {
			return Scope{}, ErrValidation
		}
		scope.From, scope.To = &from, &to
	case "device":
		if scope.DeviceID == nil || !uuidPattern.MatchString(*scope.DeviceID) ||
			scope.From != nil || scope.To != nil {
			return Scope{}, ErrValidation
		}
	case "all_location_data", "account":
		if scope.From != nil || scope.To != nil || scope.DeviceID != nil {
			return Scope{}, ErrValidation
		}
	default:
		return Scope{}, ErrValidation
	}
	return scope, nil
}

func newPreviewToken() (string, error) {
	var raw [32]byte
	if _, err := rand.Read(raw[:]); err != nil {
		return "", err
	}
	return "ptp_" + base64.RawURLEncoding.EncodeToString(raw[:]), nil
}

func tokenHash(token string) string {
	sum := sha256.Sum256([]byte(token))
	return hex.EncodeToString(sum[:])
}

func scopeHash(scope Scope) string {
	body, _ := json.Marshal(scope)
	sum := sha256.Sum256(body)
	return hex.EncodeToString(sum[:])
}
