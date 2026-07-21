package deletion

import (
	"context"
	"encoding/json"
	"errors"
	"testing"
	"time"

	"github.com/jackc/pgx/v5"

	"github.com/bee-san/ParuTracker/server/internal/auth"
)

const deletionTestID = "018f5f8c-7f3b-7d1a-9a31-2b9979af1270"

type fakeRepository struct {
	previewScope Scope
	tokenHash    string
	claim        ClaimedRequest
	executed     bool
}

func (f *fakeRepository) CreatePreview(_ context.Context, _ auth.Principal, scope Scope, tokenHash, _ string, _ time.Time) (PreviewRecord, error) {
	f.previewScope, f.tokenHash = scope, tokenHash
	return PreviewRecord{
		ID: deletionTestID, Counts: Counts{RawSamples: 4}, RebuildRequired: true,
	}, nil
}
func (*fakeRepository) Confirm(context.Context, auth.Principal, Scope, string, string, string, string, time.Time) (Job, error) {
	return Job{ID: deletionTestID}, nil
}
func (*fakeRepository) Get(context.Context, string, string) (Job, error) {
	return Job{ID: deletionTestID}, nil
}
func (f *fakeRepository) Claim(context.Context) (ClaimedRequest, error) {
	if f.claim.ID == "" {
		return ClaimedRequest{}, pgx.ErrNoRows
	}
	claim := f.claim
	f.claim = ClaimedRequest{}
	return claim, nil
}
func (f *fakeRepository) Execute(context.Context, ClaimedRequest) error {
	f.executed = true
	return nil
}
func (*fakeRepository) ReconcileOne(context.Context) (bool, error) {
	return false, nil
}
func (*fakeRepository) Fail(context.Context, string, string) error {
	return nil
}

func TestScopeRejectsAdditionalFieldsAndInvalidRange(t *testing.T) {
	var scope Scope
	err := json.Unmarshal([]byte(`{"scope":"range","from":"2026-07-02T00:00:00Z","to":"2026-07-01T00:00:00Z","device_id":"018f5f8c-7f3b-7d1a-9a31-2b9979af1200"}`), &scope)
	if !errors.Is(err, ErrValidation) {
		t.Fatalf("additional field error = %v", err)
	}
	from := time.Now()
	to := from.Add(-time.Hour)
	_, err = validateScope(Scope{Kind: "range", From: &from, To: &to})
	if !errors.Is(err, ErrValidation) {
		t.Fatalf("backwards range error = %v", err)
	}
}

func TestPreviewUsesSingleUseTokenShapeAndWarnings(t *testing.T) {
	repository := &fakeRepository{}
	service := NewService(repository)
	from := time.Date(2026, 7, 1, 0, 0, 0, 0, time.UTC)
	to := from.Add(time.Hour)
	preview, err := service.Preview(
		context.Background(), auth.Principal{UserID: "owner"},
		Scope{Kind: "range", From: &from, To: &to},
	)
	if err != nil {
		t.Fatal(err)
	}
	if !previewTokenPattern.MatchString(preview.PreviewToken) ||
		repository.tokenHash == preview.PreviewToken {
		t.Fatalf("token was malformed or stored unhashed")
	}
	if len(preview.Warnings) != 2 ||
		preview.Warnings[1] != "Existing backups are not modified." {
		t.Fatalf("warnings = %#v", preview.Warnings)
	}
}

func TestExecuteRequiresLiteralConfirmation(t *testing.T) {
	service := NewService(&fakeRepository{})
	_, err := service.Execute(
		context.Background(), auth.Principal{},
		ExecuteRequest{
			PreviewToken: "ptp_12345678901234567890123456789012",
			Scope:        Scope{Kind: "all_location_data"}, Confirmation: "delete",
		},
		"request-key-123456",
	)
	if !errors.Is(err, ErrValidation) {
		t.Fatalf("confirmation error = %v", err)
	}
}

func TestWorkerExecutesClaimedDeletion(t *testing.T) {
	repository := &fakeRepository{claim: ClaimedRequest{ID: deletionTestID}}
	processed, err := NewWorker(repository).ProcessOne(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	if !processed || !repository.executed {
		t.Fatal("worker did not execute claimed request")
	}
}
