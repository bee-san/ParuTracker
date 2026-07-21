package timeline_test

import (
	"bytes"
	"context"
	"errors"
	"os"
	"testing"
	"time"

	"github.com/jackc/pgx/v5/pgxpool"

	"github.com/bee-san/ParuTracker/server/internal/auth"
	"github.com/bee-san/ParuTracker/server/internal/geo"
	"github.com/bee-san/ParuTracker/server/internal/places"
	"github.com/bee-san/ParuTracker/server/internal/realtime"
	"github.com/bee-san/ParuTracker/server/internal/timeline"
	"github.com/bee-san/ParuTracker/server/internal/tracks"
	"github.com/bee-san/ParuTracker/server/internal/visits"
)

const (
	integrationOwnerID          = "018f5f8c-7f3b-7d1a-9a31-2b9979af1202"
	integrationViewerID         = "018f5f8c-7f3b-7d1a-9a31-2b9979af1203"
	integrationDeviceID         = "018f5f8c-7f3b-7d1a-9a31-2b9979af1204"
	integrationCircleID         = "018f5f8c-7f3b-7d1a-9a31-2b9979af1205"
	integrationFormerID         = "018f5f8c-7f3b-7d1a-9a31-2b9979af1206"
	integrationStrangerID       = "018f5f8c-7f3b-7d1a-9a31-2b9979af1207"
	integrationViewerDeviceID   = "018f5f8c-7f3b-7d1a-9a31-2b9979af1208"
	integrationFormerDeviceID   = "018f5f8c-7f3b-7d1a-9a31-2b9979af1209"
	integrationStrangerDeviceID = "018f5f8c-7f3b-7d1a-9a31-2b9979af1210"
	integrationRevokedDeviceID  = "018f5f8c-7f3b-7d1a-9a31-2b9979af1211"
	integrationTrackID          = "018f5f8c-7f3b-7d1a-9a31-2b9979af1230"
	integrationSegmentID        = "018f5f8c-7f3b-7d1a-9a31-2b9979af1231"
	integrationVisitID          = "018f5f8c-7f3b-7d1a-9a31-2b9979af1250"
)

func TestHistoryRepositoriesAgainstPostGIS(t *testing.T) {
	databaseURL := os.Getenv("PARUTRACKER_TEST_DATABASE_URL")
	if databaseURL == "" {
		t.Skip("PARUTRACKER_TEST_DATABASE_URL is not set")
	}
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	pool, err := pgxpool.New(ctx, databaseURL)
	if err != nil {
		t.Fatal(err)
	}
	defer pool.Close()

	now := time.Now().UTC().Truncate(time.Second)
	startedAt := now.Add(-time.Hour)
	endedAt := now.Add(time.Hour)
	seedHistory(t, ctx, pool, startedAt, endedAt)
	principal := auth.Principal{
		UserID: integrationOwnerID, DeviceID: integrationDeviceID,
	}

	placeService := places.NewService(places.NewPostgresRepository(pool))
	createdPlace, err := placeService.Create(ctx, principal, places.CreateInput{
		Name: "Family", Category: "family",
		Center:  geo.Point{Latitude: 48.8567, Longitude: 2.3523},
		RadiusM: 75,
	}, "integration-create-place-key")
	if err != nil {
		t.Fatal(err)
	}
	if createdPlace.Category != "family" || createdPlace.Source != "manual" {
		t.Fatalf("manual API fields did not round trip: %#v", createdPlace)
	}
	replayed, err := placeService.Create(ctx, principal, places.CreateInput{
		Name: "Family", Category: "family",
		Center:  geo.Point{Latitude: 48.8567, Longitude: 2.3523},
		RadiusM: 75,
	}, "integration-create-place-key")
	if err != nil || replayed.ID != createdPlace.ID {
		t.Fatalf("idempotent create = %#v, %v", replayed, err)
	}
	updatedPlace, err := placeService.Update(ctx, principal, createdPlace.ID, places.Patch{
		SetCategory: true, Category: "recreation",
		SetRadiusM: true, RadiusM: 90,
	})
	if err != nil || updatedPlace.Category != "recreation" ||
		updatedPlace.RadiusM != 90 || updatedPlace.ManuallyEditedAt == nil {
		t.Fatalf("manual place update = %#v, %v", updatedPlace, err)
	}

	visitService := visits.NewService(visits.NewPostgresRepository(pool))
	reviewedVisit, err := visitService.Review(ctx, principal, integrationVisitID, visits.Review{
		SetStatus: true, Status: "confirmed",
		SetPlaceID: true, PlaceID: &createdPlace.ID,
		ApplyPlaceToSimilarVisits: true,
	})
	if err != nil {
		t.Fatal(err)
	}
	if reviewedVisit.PlaceID == nil || *reviewedVisit.PlaceID != createdPlace.ID ||
		!reviewedVisit.ManualOverride {
		t.Fatalf("visit review did not persist: %#v", reviewedVisit)
	}

	trackRepository := tracks.NewPostgresRepository(pool)
	trackService := tracks.NewService(trackRepository)
	page, err := trackService.List(ctx, principal, integrationOwnerID, tracks.PageRequest{
		From: startedAt.Add(-time.Hour), To: endedAt.Add(time.Hour), Limit: 50,
	})
	if err != nil || len(page.Data) != 1 || page.Data[0].Bounds == nil {
		t.Fatalf("owner track page = %#v, %v", page, err)
	}
	detail, err := trackService.Get(ctx, principal, integrationTrackID)
	if err != nil || len(detail.Segments) != 1 {
		t.Fatalf("track detail = %#v, %v", detail, err)
	}
	geoJSON, err := trackService.GeoJSON(ctx, principal, integrationTrackID, 10)
	if err != nil || len(geoJSON.Features) != 1 || len(geoJSON.BBox) != 4 {
		t.Fatalf("track geojson = %#v, %v", geoJSON, err)
	}
	corrected, err := trackService.CorrectActivity(
		ctx, principal, integrationSegmentID, "cycling",
	)
	if err != nil || !corrected.Activity.Corrected || corrected.Activity.Source != "manual" {
		t.Fatalf("activity correction = %#v, %v", corrected, err)
	}
	reverted, err := trackService.RevertActivity(ctx, principal, integrationSegmentID)
	if err != nil || reverted.Activity.Corrected || reverted.Activity.Type != "walking" {
		t.Fatalf("activity reversion = %#v, %v", reverted, err)
	}

	viewer := auth.Principal{UserID: integrationViewerID}
	sharedPage, err := trackService.List(ctx, viewer, integrationOwnerID, tracks.PageRequest{
		From: startedAt.Add(-time.Hour), To: endedAt.Add(time.Hour), Limit: 50,
	})
	if err != nil || len(sharedPage.Data) != 1 || sharedPage.Data[0].StartedAt.Before(now) {
		t.Fatalf("shared boundary was not clipped: %#v, %v", sharedPage, err)
	}
	if _, err := visitService.Get(ctx, viewer, integrationVisitID); err != visits.ErrForbidden {
		t.Fatalf("cross-boundary visit error = %v, want forbidden", err)
	}

	timelineService := timeline.NewService(timeline.NewPostgresRepository(pool))
	day, err := timelineService.Get(ctx, principal, integrationOwnerID, timeline.Request{
		Date: now.Format("2006-01-02"), Timezone: "UTC", Limit: 50,
	})
	if err != nil || len(day.Data) != 2 || day.Bounds == nil ||
		day.Summary.ConfirmedPlaces != 1 {
		t.Fatalf("timeline response = %#v, %v", day, err)
	}

	assertHistoryAuthorizationMatrix(
		t, ctx, pool, now, startedAt, endedAt,
		trackService, visitService, timelineService,
	)

	if err := placeService.Delete(
		ctx, principal, createdPlace.ID, "integration-delete-place-key",
	); err != nil {
		t.Fatal(err)
	}
	unlinked, err := visitService.Get(ctx, principal, integrationVisitID)
	if err != nil || unlinked.PlaceID != nil || unlinked.Name == nil || *unlinked.Name != "Family" {
		t.Fatalf("deleted place did not leave a visit snapshot: %#v, %v", unlinked, err)
	}
}

func assertHistoryAuthorizationMatrix(
	t *testing.T,
	ctx context.Context,
	pool *pgxpool.Pool,
	now time.Time,
	startedAt time.Time,
	endedAt time.Time,
	trackService *tracks.Service,
	visitService *visits.Service,
	timelineService *timeline.Service,
) {
	t.Helper()
	viewer := auth.Principal{
		UserID: integrationViewerID, DeviceID: integrationViewerDeviceID,
	}
	timelineRepository := timeline.NewPostgresRepository(pool)
	oldAccess, err := timelineRepository.Access(ctx, viewer.UserID, integrationOwnerID)
	if err != nil || oldAccess.ShareStart == nil {
		t.Fatalf("shared timeline access = %#v, %v", oldAccess, err)
	}

	authorizer := realtime.NewPostgresAuthorizer(pool)
	if err := authorizer.AuthorizeConnect(ctx, viewer, integrationCircleID); err != nil {
		t.Fatalf("sharing member WebSocket connect error = %v", err)
	}
	captured := *oldAccess.ShareStart
	locationEvent := realtime.Event{
		Type: "location.updated", CircleID: integrationCircleID,
		MemberID: integrationOwnerID, CapturedAt: &captured,
	}
	if allowed, err := authorizer.AuthorizeEvent(ctx, viewer, locationEvent); err != nil || !allowed {
		t.Fatalf("sharing member WebSocket event = %v, %v", allowed, err)
	}

	for name, principal := range map[string]auth.Principal{
		"former": {
			UserID: integrationFormerID, DeviceID: integrationFormerDeviceID,
		},
		"stranger": {
			UserID: integrationStrangerID, DeviceID: integrationStrangerDeviceID,
		},
		"revoked": {
			UserID: integrationViewerID, DeviceID: integrationRevokedDeviceID,
		},
	} {
		if err := authorizer.AuthorizeConnect(ctx, principal, integrationCircleID); !errors.Is(err, realtime.ErrForbidden) {
			t.Fatalf("%s WebSocket connect error = %v, want forbidden", name, err)
		}
	}

	for name, principal := range map[string]auth.Principal{
		"former":   {UserID: integrationFormerID},
		"stranger": {UserID: integrationStrangerID},
	} {
		if _, err := trackService.List(ctx, principal, integrationOwnerID, tracks.PageRequest{
			From: startedAt.Add(-time.Hour), To: endedAt.Add(time.Hour), Limit: 50,
		}); !errors.Is(err, tracks.ErrNotFound) {
			t.Fatalf("%s track list error = %v, want not found", name, err)
		}
		if _, err := timelineService.Get(ctx, principal, integrationOwnerID, timeline.Request{
			Date: now.Format("2006-01-02"), Timezone: "UTC", Limit: 50,
		}); !errors.Is(err, timeline.ErrNotFound) {
			t.Fatalf("%s timeline error = %v, want not found", name, err)
		}
		if _, err := visitService.Get(ctx, principal, integrationVisitID); !errors.Is(err, visits.ErrNotFound) {
			t.Fatalf("%s visit error = %v, want not found", name, err)
		}
	}

	if _, err := pool.Exec(ctx, `
		UPDATE circle_memberships
		SET sharing_enabled = false
		WHERE circle_id = $1 AND user_id = $2
	`, integrationCircleID, integrationOwnerID); err != nil {
		t.Fatal(err)
	}
	if _, err := trackService.List(ctx, viewer, integrationOwnerID, tracks.PageRequest{
		From: startedAt.Add(-time.Hour), To: endedAt.Add(time.Hour), Limit: 50,
	}); !errors.Is(err, tracks.ErrForbidden) {
		t.Fatalf("paused track list error = %v, want forbidden", err)
	}
	if _, err := timelineService.Get(ctx, viewer, integrationOwnerID, timeline.Request{
		Date: now.Format("2006-01-02"), Timezone: "UTC", Limit: 50,
	}); !errors.Is(err, timeline.ErrForbidden) {
		t.Fatalf("paused timeline error = %v, want forbidden", err)
	}
	if _, err := visitService.Get(ctx, viewer, integrationVisitID); !errors.Is(err, visits.ErrForbidden) {
		t.Fatalf("paused visit error = %v, want forbidden", err)
	}
	if allowed, err := authorizer.AuthorizeEvent(ctx, viewer, locationEvent); err != nil || allowed {
		t.Fatalf("paused WebSocket location event = %v, %v", allowed, err)
	}

	if _, err := pool.Exec(ctx, `
		UPDATE circle_memberships
		SET sharing_enabled = true
		WHERE circle_id = $1 AND user_id = $2
	`, integrationCircleID, integrationOwnerID); err != nil {
		t.Fatal(err)
	}
	trackRows, visitRows, err := timelineRepository.LoadDay(
		ctx, integrationOwnerID, oldAccess,
		time.Date(now.Year(), now.Month(), now.Day(), 0, 0, 0, 0, time.UTC),
		time.Date(now.Year(), now.Month(), now.Day()+1, 0, 0, 0, 0, time.UTC),
	)
	if err != nil {
		t.Fatal(err)
	}
	if len(trackRows) != 0 || len(visitRows) != 0 {
		t.Fatalf("stale sharing access returned %d tracks and %d visits", len(trackRows), len(visitRows))
	}
	if allowed, err := authorizer.AuthorizeEvent(ctx, viewer, locationEvent); err != nil || allowed {
		t.Fatalf("old-boundary WebSocket event = %v, %v", allowed, err)
	}
	newAccess, err := timelineRepository.Access(ctx, viewer.UserID, integrationOwnerID)
	if err != nil || newAccess.ShareStart == nil ||
		!newAccess.ShareStart.After(*oldAccess.ShareStart) {
		t.Fatalf("renewed timeline access = %#v, %v", newAccess, err)
	}
	newCaptured := newAccess.ShareStart.Add(time.Second)
	locationEvent.CapturedAt = &newCaptured
	if allowed, err := authorizer.AuthorizeEvent(ctx, viewer, locationEvent); err != nil || !allowed {
		t.Fatalf("new-boundary WebSocket event = %v, %v", allowed, err)
	}
}

func seedHistory(
	t *testing.T,
	ctx context.Context,
	pool *pgxpool.Pool,
	startedAt time.Time,
	endedAt time.Time,
) {
	t.Helper()
	if _, err := pool.Exec(ctx, `TRUNCATE audit_events, users CASCADE`); err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, `
		INSERT INTO users (id, display_name, timezone)
		VALUES
			($1, 'Owner', 'UTC'),
			($2, 'Viewer', 'UTC'),
			($3, 'Former', 'UTC'),
			($4, 'Stranger', 'UTC')
	`, integrationOwnerID, integrationViewerID,
		integrationFormerID, integrationStrangerID); err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, `
		INSERT INTO devices (
			id, user_id, name, platform, token_hash, token_prefix
		)
		VALUES
			($1, $2, 'Owner', 'android', $3, 'ptd_owner'),
			($4, $5, 'Viewer', 'android', $6, 'ptd_viewer'),
			($7, $8, 'Former', 'android', $9, 'ptd_former'),
			($10, $11, 'Stranger', 'android', $12, 'ptd_stranger'),
			($13, $5, 'Revoked', 'android', $14, 'ptd_revoked')
	`, integrationDeviceID, integrationOwnerID, bytes.Repeat([]byte{1}, 32),
		integrationViewerDeviceID, integrationViewerID, bytes.Repeat([]byte{2}, 32),
		integrationFormerDeviceID, integrationFormerID, bytes.Repeat([]byte{3}, 32),
		integrationStrangerDeviceID, integrationStrangerID, bytes.Repeat([]byte{4}, 32),
		integrationRevokedDeviceID, bytes.Repeat([]byte{5}, 32)); err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, `
		UPDATE devices
		SET revoked_at = clock_timestamp()
		WHERE id = $1
	`, integrationRevokedDeviceID); err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, `
		INSERT INTO circles (id, name, created_by)
		VALUES ($1, 'Circle', $2)
	`, integrationCircleID, integrationOwnerID); err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, `
		INSERT INTO circle_memberships (circle_id, user_id, role)
		VALUES ($1, $2, 'member'), ($1, $3, 'member')
	`, integrationCircleID, integrationViewerID, integrationFormerID); err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, `
		UPDATE circle_memberships
		SET left_at = clock_timestamp()
		WHERE circle_id = $1 AND user_id = $2
	`, integrationCircleID, integrationFormerID); err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, `
		INSERT INTO circle_memberships (
			circle_id, user_id, role, sharing_enabled, sharing_started_at
		)
		VALUES ($1, $2, 'owner', true, clock_timestamp())
	`, integrationCircleID, integrationOwnerID); err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, `
		INSERT INTO tracks (
			id, user_id, started_at, ended_at, path, distance_m, duration_s,
			dominant_activity, confidence, algorithm_version
		)
		VALUES (
			$1, $2, $3, $4,
			ST_GeomFromText('LINESTRING(2.35 48.85,2.36 48.86,2.37 48.87)', 4326),
			2800, 7200, 'walking', 0.9, 'activity-v1'
		)
	`, integrationTrackID, integrationOwnerID, startedAt, endedAt); err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, `
		INSERT INTO track_segments (
			id, track_id, started_at, ended_at, path, distance_m, duration_s,
			activity, confidence, source, algorithm_version
		)
		VALUES (
			$1, $2, $3, $4,
			ST_GeomFromText('LINESTRING(2.35 48.85,2.36 48.86,2.37 48.87)', 4326),
			2800, 7200, 'walking', 0.9, 'client_activity', 'activity-v1'
		)
	`, integrationSegmentID, integrationTrackID, startedAt, endedAt); err != nil {
		t.Fatal(err)
	}
	if _, err := pool.Exec(ctx, `
		INSERT INTO visits (
			id, user_id, started_at, ended_at, duration_s, center, radius_m,
			status, confidence, algorithm_version
		)
		VALUES (
			$1, $2, $3, $4, 7200,
			ST_SetSRID(ST_MakePoint(2.3523, 48.8567), 4326)::geography,
			30, 'suggested', 0.8, 'stay-v1'
		)
	`, integrationVisitID, integrationOwnerID, startedAt, endedAt); err != nil {
		t.Fatal(err)
	}
}
