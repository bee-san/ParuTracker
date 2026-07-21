package realtime

import (
	"context"
	"errors"
	"testing"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/auth"
	"github.com/bee-san/ParuTracker/server/internal/latest"
)

type hubAuthorizer struct {
	connectErr     error
	allowEvents    bool
	eventAuthCalls int
}

func (a *hubAuthorizer) AuthorizeConnect(context.Context, auth.Principal, string) error {
	return a.connectErr
}

func (a *hubAuthorizer) AuthorizeEvent(context.Context, auth.Principal, Event) (bool, error) {
	a.eventAuthCalls++
	return a.allowEvents, nil
}

func (*hubAuthorizer) CirclesForSample(context.Context, string, time.Time) ([]string, error) {
	return nil, nil
}

type hubMetrics struct {
	connected    int
	disconnected map[string]int
}

func (m *hubMetrics) RealtimeConnected() {
	m.connected++
}

func (m *hubMetrics) RealtimeDisconnected(reason string) {
	m.disconnected[reason]++
}

func TestHubDeduplicatesEventIDsAndAuthorizesPublication(t *testing.T) {
	authorizer := &hubAuthorizer{allowEvents: true}
	hub := NewHub(authorizer, HubConfig{MaxClients: 2, ClientBuffer: 2, ReplaySize: 2})
	subscription, err := hub.Subscribe(context.Background(), auth.Principal{}, "circle", "")
	if err != nil {
		t.Fatal(err)
	}
	defer subscription.Close()
	event := Event{EventID: "evt_1", Type: "sharing.changed", CircleID: "circle", MemberID: "member"}
	hub.Publish(context.Background(), event)
	hub.Publish(context.Background(), event)
	select {
	case got := <-subscription.Events:
		if got.EventID != event.EventID {
			t.Fatalf("event = %#v", got)
		}
	case <-time.After(time.Second):
		t.Fatal("event was not published")
	}
	select {
	case duplicate := <-subscription.Events:
		t.Fatalf("duplicate event published: %#v", duplicate)
	default:
	}
	if authorizer.eventAuthCalls != 1 {
		t.Fatalf("publication authorization calls = %d, want 1", authorizer.eventAuthCalls)
	}
}

func TestHubReplaysAfterCursor(t *testing.T) {
	authorizer := &hubAuthorizer{allowEvents: true}
	hub := NewHub(authorizer, HubConfig{MaxClients: 2, ClientBuffer: 2, ReplaySize: 3})
	hub.Publish(context.Background(), Event{EventID: "evt_1", CircleID: "circle"})
	hub.Publish(context.Background(), Event{EventID: "evt_2", CircleID: "circle"})
	subscription, err := hub.Subscribe(context.Background(), auth.Principal{}, "circle", "evt_1")
	if err != nil {
		t.Fatal(err)
	}
	defer subscription.Close()
	if got := <-subscription.Events; got.EventID != "evt_2" {
		t.Fatalf("replayed event = %#v", got)
	}
}

func TestHubRefreshesLocationFreshnessDuringReplay(t *testing.T) {
	authorizer := &hubAuthorizer{allowEvents: true}
	hub := NewHub(authorizer, HubConfig{MaxClients: 2, ClientBuffer: 2, ReplaySize: 3})
	now := time.Date(2026, 7, 21, 12, 30, 0, 0, time.UTC)
	hub.now = func() time.Time { return now }
	captured := now.Add(-20 * time.Minute)
	hub.Publish(context.Background(), Event{EventID: "evt_1", CircleID: "circle"})
	hub.Publish(context.Background(), Event{
		EventID: "evt_2", Type: "location.updated", CircleID: "circle",
		CapturedAt: &captured,
		Payload: latest.Location{
			CapturedAt: captured, AgeSeconds: 1, Freshness: "fresh",
		},
	})
	subscription, err := hub.Subscribe(context.Background(), auth.Principal{}, "circle", "evt_1")
	if err != nil {
		t.Fatal(err)
	}
	defer subscription.Close()
	location := (<-subscription.Events).Payload.(latest.Location)
	if location.AgeSeconds != 1200 || location.Freshness != "lost" {
		t.Fatalf("replayed location = %#v", location)
	}
}

func TestHubSignalsExpiredCursor(t *testing.T) {
	authorizer := &hubAuthorizer{allowEvents: true}
	hub := NewHub(authorizer, HubConfig{MaxClients: 1, ClientBuffer: 1, ReplaySize: 1})
	subscription, err := hub.Subscribe(context.Background(), auth.Principal{UserID: "viewer"}, "circle", "expired")
	if err != nil {
		t.Fatal(err)
	}
	defer subscription.Close()
	event := <-subscription.Events
	if event.Type != "resync_required" || event.Payload.(ResyncPayload).Reason != "cursor_expired" {
		t.Fatalf("event = %#v", event)
	}
}

func TestHubBackpressureTerminatesWithResync(t *testing.T) {
	authorizer := &hubAuthorizer{allowEvents: true}
	hub := NewHub(authorizer, HubConfig{MaxClients: 1, ClientBuffer: 1, ReplaySize: 2})
	subscription, err := hub.Subscribe(context.Background(), auth.Principal{UserID: "viewer"}, "circle", "")
	if err != nil {
		t.Fatal(err)
	}
	hub.Publish(context.Background(), Event{EventID: "evt_1", CircleID: "circle"})
	hub.Publish(context.Background(), Event{EventID: "evt_2", CircleID: "circle"})
	event, ok := <-subscription.Events
	if !ok || event.Type != "resync_required" ||
		event.Payload.(ResyncPayload).Reason != "buffer_overflow" {
		t.Fatalf("overflow event = %#v, open=%v", event, ok)
	}
	if _, ok := <-subscription.Events; ok {
		t.Fatal("overflowed subscription remained open")
	}
}

func TestHubRechecksAuthorizationBeforePublication(t *testing.T) {
	authorizer := &hubAuthorizer{allowEvents: true}
	hub := NewHub(authorizer, HubConfig{MaxClients: 1, ClientBuffer: 1, ReplaySize: 1})
	subscription, err := hub.Subscribe(context.Background(), auth.Principal{UserID: "viewer"}, "circle", "")
	if err != nil {
		t.Fatal(err)
	}
	authorizer.allowEvents = false
	hub.Publish(context.Background(), Event{
		EventID: "evt_1", Type: "location.updated", CircleID: "circle", MemberID: "subject",
	})
	event, ok := <-subscription.Events
	if !ok || event.Type != "resync_required" ||
		event.Payload.(ResyncPayload).Reason != "authorization_changed" {
		t.Fatalf("authorization event = %#v, open=%v", event, ok)
	}
}

type revokingAuthorizer struct {
	connects int
}

func (a *revokingAuthorizer) AuthorizeConnect(context.Context, auth.Principal, string) error {
	a.connects++
	if a.connects > 1 {
		return ErrForbidden
	}
	return nil
}

func (*revokingAuthorizer) AuthorizeEvent(context.Context, auth.Principal, Event) (bool, error) {
	return true, nil
}

func (*revokingAuthorizer) CirclesForSample(context.Context, string, time.Time) ([]string, error) {
	return nil, nil
}

func TestHubPeriodicallyDisconnectsRevokedIdleDevice(t *testing.T) {
	authorizer := &revokingAuthorizer{}
	hub := NewHub(authorizer, HubConfig{
		MaxClients:                 1,
		ClientBuffer:               1,
		ReplaySize:                 1,
		AuthorizationCheckInterval: time.Millisecond,
	})
	subscription, err := hub.Subscribe(
		context.Background(),
		auth.Principal{UserID: "viewer", DeviceID: "revoked-device"},
		"circle",
		"",
	)
	if err != nil {
		t.Fatal(err)
	}
	select {
	case event, ok := <-subscription.Events:
		if !ok || event.Type != "resync_required" ||
			event.Payload.(ResyncPayload).Reason != "authorization_changed" {
			t.Fatalf("revocation event = %#v, open=%v", event, ok)
		}
	case <-time.After(time.Second):
		t.Fatal("idle revoked device remained connected")
	}
}

func TestHubEnforcesCapacityAndConnectAuthorization(t *testing.T) {
	authorizer := &hubAuthorizer{allowEvents: true}
	hub := NewHub(authorizer, HubConfig{MaxClients: 1, ClientBuffer: 1, ReplaySize: 1})
	first, err := hub.Subscribe(context.Background(), auth.Principal{}, "circle", "")
	if err != nil {
		t.Fatal(err)
	}
	defer first.Close()
	if _, err := hub.Subscribe(context.Background(), auth.Principal{}, "circle", ""); !errors.Is(err, ErrCapacity) {
		t.Fatalf("capacity error = %v", err)
	}
	authorizer.connectErr = ErrForbidden
	first.Close()
	if _, err := hub.Subscribe(context.Background(), auth.Principal{}, "circle", ""); !errors.Is(err, ErrForbidden) {
		t.Fatalf("authorization error = %v", err)
	}
}

func TestHubCloseDisconnectsAllSubscribers(t *testing.T) {
	authorizer := &hubAuthorizer{allowEvents: true}
	hub := NewHub(authorizer, HubConfig{MaxClients: 2, ClientBuffer: 1, ReplaySize: 1})
	first, err := hub.Subscribe(context.Background(), auth.Principal{}, "circle", "")
	if err != nil {
		t.Fatal(err)
	}
	second, err := hub.Subscribe(context.Background(), auth.Principal{}, "circle", "")
	if err != nil {
		t.Fatal(err)
	}

	hub.Close()
	if _, ok := <-first.Events; ok {
		t.Fatal("first subscription remained open")
	}
	if _, ok := <-second.Events; ok {
		t.Fatal("second subscription remained open")
	}
}

func TestHubReportsBoundedConnectionLifecycleReasons(t *testing.T) {
	authorizer := &hubAuthorizer{allowEvents: true}
	metrics := &hubMetrics{disconnected: make(map[string]int)}
	hub := NewHub(
		authorizer,
		HubConfig{MaxClients: 3, ClientBuffer: 1, ReplaySize: 2},
		WithMetrics(metrics),
	)

	closed, err := hub.Subscribe(context.Background(), auth.Principal{}, "circle", "")
	if err != nil {
		t.Fatal(err)
	}
	closed.Close()

	revoked, err := hub.Subscribe(context.Background(), auth.Principal{}, "circle", "")
	if err != nil {
		t.Fatal(err)
	}
	authorizer.allowEvents = false
	hub.Publish(context.Background(), Event{
		EventID: "evt_denied", Type: "location.updated",
		CircleID: "circle", MemberID: "member",
	})
	<-revoked.Events

	authorizer.allowEvents = true
	shutdown, err := hub.Subscribe(context.Background(), auth.Principal{}, "circle", "")
	if err != nil {
		t.Fatal(err)
	}
	hub.Close()
	<-shutdown.Events

	if metrics.connected != 3 {
		t.Fatalf("connected metric = %d, want 3", metrics.connected)
	}
	for reason, want := range map[string]int{
		"client_closed":         1,
		"authorization_changed": 1,
		"shutdown":              1,
	} {
		if metrics.disconnected[reason] != want {
			t.Fatalf("%s disconnect metric = %d, want %d", reason, metrics.disconnected[reason], want)
		}
	}
}
