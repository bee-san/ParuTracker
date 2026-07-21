package admin

import (
	"context"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"errors"
	"fmt"
	"strings"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgxpool"
)

type EnrollmentRequest struct {
	DisplayName string
	Timezone    string
	TTL         time.Duration
}

type Enrollment struct {
	Code      string    `json:"code"`
	UserID    string    `json:"user_id"`
	ExpiresAt time.Time `json:"expires_at"`
}

type EnrollmentCreator interface {
	CreateEnrollment(context.Context, EnrollmentRequest) (Enrollment, error)
}

type EnrollmentService struct {
	pool *pgxpool.Pool
	now  func() time.Time
}

func NewEnrollmentService(pool *pgxpool.Pool) *EnrollmentService {
	return &EnrollmentService{pool: pool, now: func() time.Time { return time.Now().UTC() }}
}

func (s *EnrollmentService) CreateEnrollment(ctx context.Context, request EnrollmentRequest) (Enrollment, error) {
	request.DisplayName = strings.TrimSpace(request.DisplayName)
	request.Timezone = strings.TrimSpace(request.Timezone)
	if request.DisplayName == "" || len(request.DisplayName) > 200 || request.Timezone == "" ||
		request.TTL < time.Minute || request.TTL > 24*time.Hour {
		return Enrollment{}, errors.New("invalid enrollment parameters")
	}
	random := make([]byte, 20)
	if _, err := rand.Read(random); err != nil {
		return Enrollment{}, fmt.Errorf("generate enrollment code: %w", err)
	}
	code := "pte_" + base64.RawURLEncoding.EncodeToString(random)
	hash := sha256.Sum256([]byte(code))
	expiresAt := s.now().Add(request.TTL)

	tx, err := s.pool.BeginTx(ctx, pgx.TxOptions{IsoLevel: pgx.Serializable})
	if err != nil {
		return Enrollment{}, fmt.Errorf("begin enrollment creation: %w", err)
	}
	defer func() {
		rollbackCtx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		_ = tx.Rollback(rollbackCtx)
	}()
	var userID string
	if err := tx.QueryRow(ctx, `
		INSERT INTO users (display_name, timezone)
		VALUES ($1, $2)
		RETURNING id::text`,
		request.DisplayName, request.Timezone,
	).Scan(&userID); err != nil {
		return Enrollment{}, fmt.Errorf("create enrollment user: %w", err)
	}
	var enrollmentID string
	if err := tx.QueryRow(ctx, `
		INSERT INTO enrollment_codes (code_hash, intended_user_id, expires_at)
		VALUES ($1, $2::uuid, $3)
		RETURNING id::text`,
		hash[:], userID, expiresAt,
	).Scan(&enrollmentID); err != nil {
		return Enrollment{}, fmt.Errorf("create enrollment code: %w", err)
	}
	if _, err := tx.Exec(ctx, `
		INSERT INTO audit_events (action, subject_type, subject_id, metadata)
		VALUES ('enrollment.created', 'enrollment', $1::uuid, jsonb_build_object('user_id', $2::text))`,
		enrollmentID, userID,
	); err != nil {
		return Enrollment{}, fmt.Errorf("audit enrollment creation: %w", err)
	}
	if err := tx.Commit(ctx); err != nil {
		return Enrollment{}, fmt.Errorf("commit enrollment creation: %w", err)
	}
	return Enrollment{Code: code, UserID: userID, ExpiresAt: expiresAt}, nil
}
