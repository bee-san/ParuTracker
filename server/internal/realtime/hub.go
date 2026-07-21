package realtime

import (
	"context"
	"crypto/rand"
	"encoding/base64"
	"sync"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/auth"
	"github.com/bee-san/ParuTracker/server/internal/ingest"
	"github.com/bee-san/ParuTracker/server/internal/latest"
)

type Hub struct {
	authorizer Authorizer
	config     HubConfig
	now        func() time.Time
	metrics    Metrics

	mu      sync.Mutex
	clients map[string]*client
	replay  []Event
	recent  map[string]struct{}
}

type client struct {
	id        string
	principal auth.Principal
	circleID  string
	events    chan Event
	done      chan struct{}

	mu     sync.Mutex
	closed bool
}

type Subscription struct {
	Events <-chan Event
	close  func()
	once   sync.Once
}

func (s *Subscription) Close() {
	if s != nil && s.close != nil {
		s.once.Do(s.close)
	}
}

func NewHub(authorizer Authorizer, config HubConfig, options ...HubOption) *Hub {
	defaults := DefaultHubConfig()
	if config.MaxClients <= 0 {
		config.MaxClients = defaults.MaxClients
	}
	if config.ClientBuffer <= 0 {
		config.ClientBuffer = defaults.ClientBuffer
	}
	if config.ReplaySize <= 0 {
		config.ReplaySize = defaults.ReplaySize
	}
	if config.AuthorizationCheckInterval <= 0 {
		config.AuthorizationCheckInterval = defaults.AuthorizationCheckInterval
	}
	hub := &Hub{
		authorizer: authorizer, config: config,
		now:     func() time.Time { return time.Now().UTC() },
		clients: make(map[string]*client), recent: make(map[string]struct{}),
	}
	for _, option := range options {
		if option != nil {
			option(hub)
		}
	}
	return hub
}

func (h *Hub) Subscribe(
	ctx context.Context,
	principal auth.Principal,
	circleID string,
	sinceEventID string,
) (*Subscription, error) {
	if err := h.authorizer.AuthorizeConnect(ctx, principal, circleID); err != nil {
		return nil, err
	}
	item := &client{
		id: newEventID("client_"), principal: principal, circleID: circleID,
		events: make(chan Event, h.config.ClientBuffer),
		done:   make(chan struct{}),
	}

	h.mu.Lock()
	if len(h.clients) >= h.config.MaxClients {
		h.mu.Unlock()
		return nil, ErrCapacity
	}
	replay, cursorFound := h.replayAfterLocked(circleID, sinceEventID)
	h.clients[item.id] = item
	h.mu.Unlock()
	if h.metrics != nil {
		h.metrics.RealtimeConnected()
	}
	go h.revalidateConnection(ctx, item)

	if sinceEventID != "" && !cursorFound {
		item.enqueue(Event{
			EventID: newEventID("evt_"), Type: "resync_required",
			CircleID: circleID, MemberID: principal.UserID, OccurredAt: h.now(),
			Payload: ResyncPayload{Reason: "cursor_expired"},
		})
	} else {
		for _, event := range replay {
			event = refreshLocationAge(event, h.now())
			allowed, err := h.authorizer.AuthorizeEvent(ctx, principal, event)
			if err != nil || !allowed {
				h.terminateClient(item, "authorization_changed")
				break
			}
			if !item.enqueue(event) {
				h.terminateClient(item, "buffer_overflow")
				break
			}
		}
	}
	return &Subscription{
		Events: item.events,
		close:  func() { h.removeClient(item.id) },
	}, nil
}

func (h *Hub) revalidateConnection(ctx context.Context, item *client) {
	ticker := time.NewTicker(h.config.AuthorizationCheckInterval)
	defer ticker.Stop()
	for {
		select {
		case <-ticker.C:
			if err := h.authorizer.AuthorizeConnect(
				ctx,
				item.principal,
				item.circleID,
			); err != nil {
				h.terminateClient(item, "authorization_changed")
				return
			}
		case <-item.done:
			return
		case <-ctx.Done():
			return
		}
	}
}

func (h *Hub) Publish(ctx context.Context, event Event) {
	if event.EventID == "" {
		event.EventID = newEventID("evt_")
	}
	if event.OccurredAt.IsZero() {
		event.OccurredAt = h.now()
	}

	h.mu.Lock()
	if _, duplicate := h.recent[event.EventID]; duplicate {
		h.mu.Unlock()
		return
	}
	h.replay = append(h.replay, event)
	h.recent[event.EventID] = struct{}{}
	if len(h.replay) > h.config.ReplaySize {
		delete(h.recent, h.replay[0].EventID)
		h.replay = h.replay[1:]
	}
	clients := make([]*client, 0, len(h.clients))
	for _, item := range h.clients {
		if item.circleID == event.CircleID {
			clients = append(clients, item)
		}
	}
	h.mu.Unlock()

	for _, item := range clients {
		allowed, err := h.authorizer.AuthorizeEvent(ctx, item.principal, event)
		if err != nil || !allowed {
			h.terminateClient(item, "authorization_changed")
			continue
		}
		if !item.enqueue(event) {
			h.terminateClient(item, "buffer_overflow")
		}
	}
}

func (h *Hub) PublishSample(ctx context.Context, sample ingest.CommittedSample) error {
	circleIDs, err := h.authorizer.CirclesForSample(ctx, sample.UserID, sample.CapturedAt)
	if err != nil {
		return err
	}
	for _, circleID := range circleIDs {
		capturedAt := sample.CapturedAt
		h.Publish(ctx, Event{
			Type: "location.updated", CircleID: circleID, MemberID: sample.UserID,
			OccurredAt: sample.ReceivedAt, CapturedAt: &capturedAt,
			Payload: sampleLocation(sample, h.now()),
		})
	}
	return nil
}

func (h *Hub) PublishSharing(
	ctx context.Context,
	circleID string,
	memberID string,
	enabled bool,
	committedAt time.Time,
) {
	h.Publish(ctx, Event{
		Type: "sharing.changed", CircleID: circleID, MemberID: memberID,
		OccurredAt: committedAt, Payload: SharingPayload{SharingEnabled: enabled},
	})
}

// Close disconnects every foreground viewer so process shutdown does not leave
// hijacked WebSocket connections outside net/http's shutdown lifecycle.
func (h *Hub) Close() {
	h.mu.Lock()
	clients := make([]*client, 0, len(h.clients))
	for _, item := range h.clients {
		clients = append(clients, item)
	}
	clear(h.clients)
	h.mu.Unlock()

	for _, item := range clients {
		item.close()
		if h.metrics != nil {
			h.metrics.RealtimeDisconnected("shutdown")
		}
	}
}

func (h *Hub) replayAfterLocked(circleID, sinceEventID string) ([]Event, bool) {
	if sinceEventID == "" {
		return nil, true
	}
	found := false
	var result []Event
	for _, event := range h.replay {
		if event.EventID == sinceEventID && event.CircleID == circleID {
			found = true
			continue
		}
		if found && event.CircleID == circleID {
			result = append(result, event)
		}
	}
	return result, found
}

func (h *Hub) terminateClient(item *client, reason string) {
	h.mu.Lock()
	current, exists := h.clients[item.id]
	if exists && current == item {
		delete(h.clients, item.id)
	}
	h.mu.Unlock()
	if !exists || current != item {
		return
	}
	item.terminate(Event{
		EventID: newEventID("evt_"), Type: "resync_required",
		CircleID: item.circleID, MemberID: item.principal.UserID, OccurredAt: h.now(),
		Payload: ResyncPayload{Reason: reason},
	})
	if h.metrics != nil {
		h.metrics.RealtimeDisconnected(reason)
	}
}

func (h *Hub) removeClient(id string) {
	h.mu.Lock()
	item := h.clients[id]
	delete(h.clients, id)
	h.mu.Unlock()
	if item != nil {
		item.close()
		if h.metrics != nil {
			h.metrics.RealtimeDisconnected("client_closed")
		}
	}
}

func (c *client) enqueue(event Event) bool {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.closed {
		return false
	}
	select {
	case c.events <- event:
		return true
	default:
		return false
	}
}

func (c *client) terminate(event Event) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.closed {
		return
	}
	for {
		select {
		case <-c.events:
		default:
			c.events <- event
			close(c.events)
			close(c.done)
			c.closed = true
			return
		}
	}
}

func (c *client) close() {
	c.mu.Lock()
	defer c.mu.Unlock()
	if !c.closed {
		close(c.events)
		close(c.done)
		c.closed = true
	}
}

func sampleLocation(sample ingest.CommittedSample, now time.Time) latest.Location {
	age := int64(now.Sub(sample.CapturedAt).Seconds())
	if age < 0 {
		age = 0
	}
	if age > 315576000 {
		age = 315576000
	}
	activity := latest.ActivityEstimate{
		Type: "unknown", Confidence: 0, Source: "server_inferred", Corrected: false,
	}
	if sample.Activity != nil {
		activity.Type = map[string]string{
			"still": "stationary", "walking": "walking", "running": "running",
			"on_bicycle": "cycling", "in_vehicle": "driving", "unknown": "unknown",
		}[sample.Activity.Type]
		activity.Confidence = sample.Activity.Confidence
		activity.Source = sample.Activity.Source
	}
	freshness := "lost"
	if age <= 60 {
		freshness = "fresh"
	} else if age <= 900 {
		freshness = "stale"
	}
	return latest.Location{
		SampleID: sample.ID, CapturedAt: sample.CapturedAt, ReceivedAt: sample.ReceivedAt,
		Position:  latest.Position{Latitude: sample.Latitude, Longitude: sample.Longitude},
		AccuracyM: sample.AccuracyM, Activity: activity,
		BatteryPercent: sample.BatteryPercent, IsCharging: sample.IsCharging,
		AgeSeconds: age, Freshness: freshness,
	}
}

func refreshLocationAge(event Event, now time.Time) Event {
	if event.Type != "location.updated" {
		return event
	}
	location, ok := event.Payload.(latest.Location)
	if !ok {
		return event
	}
	age := int64(now.Sub(location.CapturedAt).Seconds())
	if age < 0 {
		age = 0
	}
	if age > 315576000 {
		age = 315576000
	}
	location.AgeSeconds = age
	switch {
	case age <= 60:
		location.Freshness = "fresh"
	case age <= 900:
		location.Freshness = "stale"
	default:
		location.Freshness = "lost"
	}
	event.Payload = location
	return event
}

func newEventID(prefix string) string {
	var random [18]byte
	if _, err := rand.Read(random[:]); err != nil {
		return prefix + base64.RawURLEncoding.EncodeToString([]byte(time.Now().UTC().Format(time.RFC3339Nano)))
	}
	return prefix + base64.RawURLEncoding.EncodeToString(random[:])
}
