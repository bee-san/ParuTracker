package realtime

import (
	"context"
	"errors"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/auth"
)

const Subprotocol = "parutracker.realtime.v1"

var (
	ErrForbidden = errors.New("realtime circle access forbidden")
	ErrCapacity  = errors.New("realtime client capacity reached")
)

type Event struct {
	EventID    string     `json:"event_id"`
	Type       string     `json:"type"`
	CircleID   string     `json:"circle_id"`
	MemberID   string     `json:"member_id"`
	OccurredAt time.Time  `json:"occurred_at"`
	CapturedAt *time.Time `json:"captured_at,omitempty"`
	Payload    any        `json:"payload"`
}

type ResyncPayload struct {
	Reason string `json:"reason"`
}

type SharingPayload struct {
	SharingEnabled bool `json:"sharing_enabled"`
}

type Authorizer interface {
	AuthorizeConnect(context.Context, auth.Principal, string) error
	AuthorizeEvent(context.Context, auth.Principal, Event) (bool, error)
	CirclesForSample(context.Context, string, time.Time) ([]string, error)
}

type Metrics interface {
	RealtimeConnected()
	RealtimeDisconnected(reason string)
}

type HubOption func(*Hub)

func WithMetrics(metrics Metrics) HubOption {
	return func(hub *Hub) {
		hub.metrics = metrics
	}
}

type HubConfig struct {
	MaxClients                 int
	ClientBuffer               int
	ReplaySize                 int
	AuthorizationCheckInterval time.Duration
}

func DefaultHubConfig() HubConfig {
	return HubConfig{
		MaxClients:                 100,
		ClientBuffer:               32,
		ReplaySize:                 1024,
		AuthorizationCheckInterval: 30 * time.Second,
	}
}
