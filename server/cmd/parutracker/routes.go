package main

import (
	"context"
	"fmt"
	"log/slog"
	"net/http"
	"strings"
	"sync"
	"time"

	"github.com/go-chi/chi/v5"
	"github.com/jackc/pgx/v5/pgxpool"

	"github.com/bee-san/ParuTracker/server/internal/apiutil"
	"github.com/bee-san/ParuTracker/server/internal/auth"
	"github.com/bee-san/ParuTracker/server/internal/circles"
	"github.com/bee-san/ParuTracker/server/internal/deletion"
	exports "github.com/bee-san/ParuTracker/server/internal/export"
	"github.com/bee-san/ParuTracker/server/internal/geocode"
	"github.com/bee-san/ParuTracker/server/internal/ingest"
	"github.com/bee-san/ParuTracker/server/internal/jobs"
	"github.com/bee-san/ParuTracker/server/internal/latest"
	"github.com/bee-san/ParuTracker/server/internal/places"
	"github.com/bee-san/ParuTracker/server/internal/platform/config"
	platformmetrics "github.com/bee-san/ParuTracker/server/internal/platform/metrics"
	"github.com/bee-san/ParuTracker/server/internal/processor"
	"github.com/bee-san/ParuTracker/server/internal/realtime"
	"github.com/bee-san/ParuTracker/server/internal/timeline"
	"github.com/bee-san/ParuTracker/server/internal/tracks"
	"github.com/bee-san/ParuTracker/server/internal/visits"
)

type domainRuntime struct {
	cfg             config.Config
	authService     *auth.Service
	authHTTP        *auth.HTTPHandler
	circleHTTP      *circles.HTTPHandler
	ingestHTTP      *ingest.HTTPHandler
	latestHTTP      *latest.HTTPHandler
	realtimeHTTP    *realtime.HTTPHandler
	tracksHTTP      *tracks.HTTPHandler
	placesHTTP      *places.HTTPHandler
	visitsHTTP      *visits.HTTPHandler
	timelineHTTP    *timeline.HTTPHandler
	exportHTTP      *exports.HTTPHandler
	deletionHTTP    *deletion.HTTPHandler
	realtimeHub     *realtime.Hub
	deriveProcessor *processor.Processor
	exportWorker    *exports.Worker
	deletionWorker  *deletion.Worker
	geocodeWorker   *geocode.Worker
	geocoder        *geocode.Service

	startOnce sync.Once
	stopOnce  sync.Once
	cancel    context.CancelFunc
	workers   sync.WaitGroup
}

func newDomainRuntime(
	pool *pgxpool.Pool,
	cfg config.Config,
	runtimeMetrics *platformmetrics.Metrics,
) (*domainRuntime, error) {
	exportStore, err := exports.NewDiskStore(cfg.ExportDir)
	if err != nil {
		return nil, fmt.Errorf("configure export artifact store: %w", err)
	}
	geocoder, err := newGeocoder(cfg)
	if err != nil {
		return nil, err
	}
	authService := auth.NewService(auth.NewPostgresRepository(pool))
	realtimeHub := realtime.NewHub(
		realtime.NewPostgresAuthorizer(pool), realtime.DefaultHubConfig(),
		realtime.WithMetrics(runtimeMetrics),
	)
	exportRepository := exports.NewPostgresRepository(pool)
	deletionRepository := deletion.NewPostgresRepository(pool)
	return &domainRuntime{
		cfg:         cfg,
		authService: authService,
		authHTTP:    auth.NewHTTPHandler(authService),
		circleHTTP: circles.NewHTTPHandler(
			circles.NewService(
				circles.NewPostgresRepository(pool),
				circles.WithSharingPublisher(realtimeHub),
			),
		),
		ingestHTTP: ingest.NewHTTPHandler(ingest.NewService(
			ingest.NewPostgresRepository(pool),
			jobs.NewPostgresDeriveQueue(pool),
			realtimeHub,
			ingest.WithMetrics(runtimeMetrics),
		)),
		latestHTTP: latest.NewHTTPHandler(
			latest.NewService(latest.NewPostgresRepository(pool)),
		),
		realtimeHTTP: realtime.NewHTTPHandler(realtimeHub),
		tracksHTTP: tracks.NewHTTPHandler(
			tracks.NewService(tracks.NewPostgresRepository(pool)),
		),
		placesHTTP: places.NewHTTPHandler(
			places.NewService(places.NewPostgresRepository(pool)),
		),
		visitsHTTP: visits.NewHTTPHandler(
			visits.NewService(visits.NewPostgresRepository(pool)),
		),
		timelineHTTP: timeline.NewHTTPHandler(
			timeline.NewService(timeline.NewPostgresRepository(pool)),
		),
		exportHTTP: exports.NewHTTPHandler(
			exports.NewService(exportRepository, exportStore),
		),
		deletionHTTP: deletion.NewHTTPHandler(
			deletion.NewService(deletionRepository),
		),
		realtimeHub:     realtimeHub,
		deriveProcessor: processor.New(pool),
		exportWorker:    exports.NewWorker(exportRepository, exportStore, exports.DefaultArtifactTTL),
		deletionWorker:  deletion.NewWorker(deletionRepository),
		geocodeWorker:   geocode.NewWorker(pool, geocoder),
		geocoder:        geocoder,
	}, nil
}

func newGeocoder(cfg config.Config) (*geocode.Service, error) {
	if strings.TrimSpace(cfg.GeocoderURL) == "" {
		return geocode.Disabled(), nil
	}
	var (
		provider geocode.Provider
		err      error
	)
	switch cfg.GeocoderProvider {
	case "", "photon":
		provider, err = geocode.NewPhoton(
			cfg.GeocoderURL, cfg.GeocoderUserAgent, nil,
		)
	case "nominatim":
		provider, err = geocode.NewNominatim(
			cfg.GeocoderURL, cfg.GeocoderUserAgent, nil,
		)
	default:
		return nil, fmt.Errorf(
			"configure reverse geocoder: unsupported provider %q",
			cfg.GeocoderProvider,
		)
	}
	if err != nil {
		return nil, fmt.Errorf("configure reverse geocoder: %w", err)
	}
	limiter, err := geocode.NewRateLimiter(cfg.GeocoderRate)
	if err != nil {
		return nil, fmt.Errorf("configure reverse geocoder rate limit: %w", err)
	}
	return geocode.NewService(
		provider,
		geocode.NewMemoryCache(30*24*time.Hour, 10_000),
		limiter,
	), nil
}

func (d *domainRuntime) RegisterRoutes(router chi.Router) {
	router.Get("/api/v1/server-info", serverInfo(d.cfg, d.geocoder))
	d.authHTTP.MountPublic(router)
	d.authHTTP.MountAuthenticated(router)
	router.Group(func(router chi.Router) {
		router.Use(d.authService.Middleware)
		d.circleHTTP.Mount(router)
		d.ingestHTTP.Mount(router)
		d.latestHTTP.Mount(router)
		d.realtimeHTTP.Mount(router)
		d.tracksHTTP.Mount(router)
		d.placesHTTP.Mount(router)
		d.visitsHTTP.Mount(router)
		d.timelineHTTP.Mount(router)
		d.exportHTTP.Mount(router)
		d.deletionHTTP.Mount(router)
	})
}

func (d *domainRuntime) Start(parent context.Context, logger *slog.Logger) {
	d.startOnce.Do(func() {
		var workerContext context.Context
		workerContext, d.cancel = context.WithCancel(parent)
		d.startWorker(workerContext, logger, "derivation", d.deriveProcessor.Run)
		d.startWorker(workerContext, logger, "export", func(ctx context.Context) error {
			return d.exportWorker.Run(ctx, time.Second)
		})
		d.startWorker(workerContext, logger, "deletion", func(ctx context.Context) error {
			return d.deletionWorker.Run(ctx, time.Second)
		})
		d.startWorker(workerContext, logger, "reverse_geocoding", d.geocodeWorker.Run)
	})
}

func (d *domainRuntime) startWorker(
	ctx context.Context,
	logger *slog.Logger,
	name string,
	run func(context.Context) error,
) {
	d.workers.Add(1)
	go func() {
		defer d.workers.Done()
		delay := time.Second
		for {
			err := run(ctx)
			if ctx.Err() != nil {
				return
			}
			logger.Error("background worker stopped",
				"worker", name,
				"error_type", fmt.Sprintf("%T", err),
			)
			timer := time.NewTimer(delay)
			select {
			case <-ctx.Done():
				timer.Stop()
				return
			case <-timer.C:
			}
			if delay < time.Minute {
				delay *= 2
			}
		}
	}()
}

func (d *domainRuntime) Shutdown(ctx context.Context) error {
	d.stopOnce.Do(func() {
		if d.cancel != nil {
			d.cancel()
		}
		d.realtimeHub.Close()
	})
	done := make(chan struct{})
	go func() {
		d.workers.Wait()
		close(done)
	}()
	select {
	case <-done:
		return nil
	case <-ctx.Done():
		return ctx.Err()
	}
}

func serverInfo(cfg config.Config, geocoder *geocode.Service) http.HandlerFunc {
	return func(w http.ResponseWriter, _ *http.Request) {
		var mapStyle any
		if cfg.MapStyleURL != "" {
			mapStyle = cfg.MapStyleURL
		}
		var geocoderAttribution any
		if geocoder != nil && geocoder.Attribution() != "" {
			geocoderAttribution = geocoder.Attribution()
		}
		apiutil.WriteJSON(w, http.StatusOK, map[string]any{
			"name":                   "ParuTracker",
			"server_version":         publicVersion(),
			"supported_api_versions": []string{"v1"},
			"server_time":            time.Now().UTC(),
			"capabilities": map[string]any{
				"websocket":            true,
				"exports":              true,
				"deletion":             true,
				"reverse_geocoding":    geocoder != nil && geocoder.Enabled(),
				"map_style_url":        mapStyle,
				"geocoder_attribution": geocoderAttribution,
				"insecure_http":        strings.EqualFold(cfg.PublicURL.Scheme, "http"),
			},
			"limits": map[string]any{
				"samples_per_batch":        500,
				"batch_compressed_bytes":   2 << 20,
				"batch_decompressed_bytes": 10 << 20,
				"history_range_days":       31,
				"page_size_max":            100,
				"geojson_points_max":       10000,
			},
		})
	}
}

func publicVersion() string {
	if version == "" || version == "dev" {
		return "0.1.0-dev"
	}
	return version
}
