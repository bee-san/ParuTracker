package exports

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"regexp"
	"sort"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/auth"
)

const (
	DefaultArtifactTTL = 24 * time.Hour
)

var (
	uuidPattern           = regexp.MustCompile(`^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$`)
	idempotencyKeyPattern = regexp.MustCompile(`^[A-Za-z0-9._~-]{16,128}$`)
	validFormats          = map[string]bool{"geojson": true, "gpx": true, "json": true}
	validDatasets         = map[string]bool{
		"raw_samples": true, "tracks": true, "visits": true,
		"places": true, "corrections": true,
	}
)

type Service struct {
	repository Repository
	store      ArtifactStore
	now        func() time.Time
}

func NewService(repository Repository, store ArtifactStore) *Service {
	return &Service{
		repository: repository,
		store:      store,
		now:        func() time.Time { return time.Now().UTC() },
	}
}

func (s *Service) Create(
	ctx context.Context,
	principal auth.Principal,
	request CreateRequest,
	idempotencyKey string,
) (Job, error) {
	normalized, err := validateRequest(request)
	if err != nil || !idempotencyKeyPattern.MatchString(idempotencyKey) {
		return Job{}, ErrValidation
	}
	payload, _ := json.Marshal(normalized)
	sum := sha256.Sum256(payload)
	return s.repository.Create(
		ctx, principal, normalized, idempotencyKey, hex.EncodeToString(sum[:]),
	)
}

func (s *Service) Get(ctx context.Context, principal auth.Principal, id string) (Job, error) {
	if !uuidPattern.MatchString(id) {
		return Job{}, ErrNotFound
	}
	return s.repository.Get(ctx, principal.UserID, id)
}

func (s *Service) Delete(
	ctx context.Context,
	principal auth.Principal,
	id string,
	idempotencyKey string,
) error {
	if !uuidPattern.MatchString(id) || !idempotencyKeyPattern.MatchString(idempotencyKey) {
		return ErrValidation
	}
	objectKey, err := s.repository.Cancel(ctx, principal, id, idempotencyKey)
	if err != nil {
		return err
	}
	if err := s.store.Delete(ctx, objectKey); err != nil {
		return err
	}
	return s.repository.ClearArtifact(ctx, id)
}

type Download struct {
	Body        ioReadSeekCloser
	Artifact    Artifact
	ObjectKey   string
	LastUpdated time.Time
}

type ioReadSeekCloser interface {
	Read([]byte) (int, error)
	Seek(int64, int) (int64, error)
	Close() error
}

func (s *Service) Download(
	ctx context.Context,
	principal auth.Principal,
	id string,
) (Download, error) {
	job, err := s.Get(ctx, principal, id)
	if err != nil {
		return Download{}, err
	}
	if job.Expired {
		return Download{}, ErrExpired
	}
	if job.Status != "completed" || job.Artifact == nil {
		return Download{}, ErrNotReady
	}
	if !job.Artifact.ExpiresAt.After(s.now()) {
		return Download{}, ErrExpired
	}
	body, err := s.store.Open(ctx, id)
	if err != nil {
		return Download{}, err
	}
	return Download{
		Body: body, Artifact: *job.Artifact, ObjectKey: id, LastUpdated: job.UpdatedAt,
	}, nil
}

func validateRequest(request CreateRequest) (CreateRequest, error) {
	if !validFormats[request.Format] || len(request.Datasets) < 1 || len(request.Datasets) > 5 {
		return CreateRequest{}, ErrValidation
	}
	seen := make(map[string]bool, len(request.Datasets))
	for _, dataset := range request.Datasets {
		if !validDatasets[dataset] || seen[dataset] {
			return CreateRequest{}, ErrValidation
		}
		seen[dataset] = true
	}
	if request.From != nil && request.To != nil {
		from, to := request.From.UTC(), request.To.UTC()
		if !to.After(from) {
			return CreateRequest{}, ErrValidation
		}
		request.From, request.To = &from, &to
	} else if request.From != nil {
		from := request.From.UTC()
		to := time.Date(9999, 12, 31, 23, 59, 59, 0, time.UTC)
		request.From, request.To = &from, &to
	} else if request.To != nil {
		from := time.Date(1, 1, 1, 0, 0, 0, 0, time.UTC)
		to := request.To.UTC()
		request.From, request.To = &from, &to
	}
	request.Datasets = append([]string(nil), request.Datasets...)
	sort.Strings(request.Datasets)
	return request, nil
}
