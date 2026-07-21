package latest

import (
	"context"
	"math"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/auth"
)

const maxAgeSeconds int64 = 315576000

type Service struct {
	repository   Repository
	now          func() time.Time
	freshThrough time.Duration
	staleThrough time.Duration
}

func NewService(repository Repository) *Service {
	return &Service{
		repository:   repository,
		now:          func() time.Time { return time.Now().UTC() },
		freshThrough: time.Minute,
		staleThrough: 15 * time.Minute,
	}
}

func (s *Service) CircleMembers(
	ctx context.Context,
	principal auth.Principal,
	circleID string,
) (Response, error) {
	if !validUUID(circleID) {
		return Response{}, ErrNotFound
	}
	records, err := s.repository.ListCircleMembers(ctx, principal.UserID, circleID)
	if err != nil {
		return Response{}, err
	}
	now := s.now().UTC().Truncate(time.Second)
	response := Response{CircleID: circleID, GeneratedAt: now, Data: make([]Member, 0, len(records))}
	for _, record := range records {
		member := Member{
			Member:         UserSummary{ID: record.UserID, DisplayName: record.DisplayName},
			SharingEnabled: record.SharingEnabled,
		}
		if record.SharingEnabled && completeLocation(record) {
			age := int64(math.Floor(now.Sub(*record.CapturedAt).Seconds()))
			if age < 0 {
				age = 0
			}
			if age > maxAgeSeconds {
				age = maxAgeSeconds
			}
			member.Location = &Location{
				SampleID: *record.SampleID, CapturedAt: record.CapturedAt.UTC(),
				ReceivedAt:     record.ReceivedAt.UTC(),
				Position:       Position{Latitude: *record.Latitude, Longitude: *record.Longitude},
				AccuracyM:      *record.AccuracyM,
				Activity:       activityEstimate(record),
				BatteryPercent: record.BatteryPercent, IsCharging: record.IsCharging,
				AgeSeconds: age, Freshness: s.freshness(time.Duration(age) * time.Second),
			}
		}
		response.Data = append(response.Data, member)
	}
	return response, nil
}

func completeLocation(record MemberRecord) bool {
	return record.SampleID != nil && record.CapturedAt != nil && record.ReceivedAt != nil &&
		record.Latitude != nil && record.Longitude != nil && record.AccuracyM != nil
}

func activityEstimate(record MemberRecord) ActivityEstimate {
	activityType := "unknown"
	if record.ActivityType != nil {
		activityType = *record.ActivityType
	}
	confidence := 0.0
	if record.ActivityConfidence != nil {
		confidence = *record.ActivityConfidence
	}
	source := "server_inferred"
	if record.ActivitySource != nil {
		source = map[string]string{
			"client_activity":   "client_activity_recognition",
			"client_transition": "client_activity_recognition",
			"provider":          "provider_speed",
			"server_inferred":   "server_inferred",
		}[*record.ActivitySource]
		if source == "" {
			source = "server_inferred"
		}
	}
	return ActivityEstimate{Type: activityType, Confidence: confidence, Source: source, Corrected: false}
}

func (s *Service) freshness(age time.Duration) string {
	switch {
	case age <= s.freshThrough:
		return "fresh"
	case age <= s.staleThrough:
		return "stale"
	default:
		return "lost"
	}
}
