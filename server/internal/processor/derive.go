package processor

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"sort"
	"strings"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/derive/activity"
	"github.com/bee-san/ParuTracker/server/internal/derive/anomaly"
	"github.com/bee-san/ParuTracker/server/internal/derive/model"
	"github.com/bee-san/ParuTracker/server/internal/derive/place"
	"github.com/bee-san/ParuTracker/server/internal/derive/stay"
	"github.com/bee-san/ParuTracker/server/internal/derive/track"
	"github.com/bee-san/ParuTracker/server/internal/geo"
)

type Sample = model.Sample

type AnomalyMark struct {
	SampleID string
	Excluded bool
	Reason   string
}

type Correction struct {
	ID                string
	StartedAt         time.Time
	EndedAt           time.Time
	CorrectedActivity model.Activity
}

type DerivedTrack struct {
	ID               string
	StartedAt        time.Time
	EndedAt          time.Time
	SampleIDs        []string
	DominantActivity model.Activity
	Confidence       float64
	AlgorithmVersion string
	Segments         []DerivedSegment
}

type DerivedSegment struct {
	ID               string
	StartedAt        time.Time
	EndedAt          time.Time
	SampleIDs        []string
	Activity         model.Activity
	Confidence       float64
	Source           string
	AlgorithmVersion string
}

type DerivedVisit struct {
	ID               string
	DerivationKey    string
	PlaceID          string
	StartedAt        time.Time
	EndedAt          time.Time
	Center           geo.Point
	Radius           geo.Meters
	Confidence       float64
	SampleIDs        []string
	AlgorithmVersion string
}

type ExistingPlace struct {
	ID               string
	Name             string
	Category         string
	Center           geo.Point
	Radius           geo.Meters
	Source           string
	ManuallyEditedAt time.Time
}

type PlaceVisit struct {
	ID        string
	PlaceID   string
	Center    geo.Point
	StartedAt time.Time
	EndedAt   time.Time
}

type DerivedPlace struct {
	ID          string
	Center      geo.Point
	Radius      geo.Meters
	Category    string
	VisitIDs    []string
	VisitCount  int
	FirstSeenAt time.Time
	LastSeenAt  time.Time
	IsNew       bool
}

func (p *Processor) rebuild(ctx context.Context, tx Transaction, job Job) (Result, error) {
	requested := pipelineSet(job.Pipelines)
	window := Window{
		ReplaceStart: job.From.Add(-p.config.Overlap),
		ReplaceEnd:   job.To.Add(p.config.Overlap),
		ReadStart:    job.From.Add(-2 * p.config.Overlap),
		ReadEnd:      job.To.Add(2 * p.config.Overlap),
	}
	expanded, err := tx.ExpandWindow(ctx, job.UserID, window, p.config.Overlap)
	if err != nil {
		return Result{}, err
	}
	window = expanded

	needsSamples := requested[PipelineAnomaly] || requested[PipelineTracks] ||
		requested[PipelineActivity] || requested[PipelineVisits]
	var samples []Sample
	if needsSamples {
		samples, err = tx.LoadSamples(ctx, job.UserID, window)
		if err != nil {
			return Result{}, err
		}
	}

	var result Result
	if requested[PipelineAnomaly] {
		marks := anomaly.MarkSamples(samples, anomaly.DefaultConfig())
		persisted := make([]AnomalyMark, len(marks))
		for i, mark := range marks {
			reasons := make([]string, len(mark.Findings))
			for j, finding := range mark.Findings {
				reasons[j] = string(finding.Reason)
			}
			sort.Strings(reasons)
			persisted[i] = AnomalyMark{
				SampleID: mark.Sample.ID,
				Excluded: mark.Excluded,
				Reason:   strings.Join(reasons, ","),
			}
			samples[i].Excluded = mark.Excluded
		}
		if err := tx.SaveAnomalies(ctx, job.UserID, persisted); err != nil {
			return Result{}, err
		}
		result.SamplesMarked = int64(len(persisted))
	}

	if requested[PipelineTracks] || requested[PipelineActivity] {
		corrections, err := tx.LoadCorrections(ctx, job.UserID, window)
		if err != nil {
			return Result{}, err
		}
		tracks := deriveTracks(job.UserID, samples, corrections, window)
		result.TracksBuilt, result.SegmentsBuilt, err =
			tx.ReplaceTracks(ctx, job.UserID, window, tracks)
		if err != nil {
			return Result{}, err
		}
	}

	if requested[PipelineVisits] {
		places, err := tx.LoadPlaces(ctx, job.UserID)
		if err != nil {
			return Result{}, err
		}
		visits := deriveVisits(job.UserID, samples, places, window)
		result.VisitsBuilt, err = tx.ReplaceVisits(ctx, job.UserID, window, visits)
		if err != nil {
			return Result{}, err
		}
		for _, visit := range visits {
			if visit.PlaceID != "" {
				result.PlacesMatched++
			}
		}
	}

	if requested[PipelinePlaces] {
		places, err := tx.LoadPlaces(ctx, job.UserID)
		if err != nil {
			return Result{}, err
		}
		visits, location, err := tx.LoadPlaceVisits(ctx, job.UserID)
		if err != nil {
			return Result{}, err
		}
		suggestions := derivePlaces(job.UserID, visits, places, location)
		matched, suggested, err := tx.SavePlaces(ctx, job.UserID, suggestions)
		if err != nil {
			return Result{}, err
		}
		result.PlacesMatched += matched
		result.PlacesSuggested = suggested
	}

	if requested[PipelineTracks] || requested[PipelineActivity] || requested[PipelineVisits] {
		if err := tx.MarkSamplesDerived(ctx, job.UserID, window); err != nil {
			return Result{}, err
		}
	}
	for _, pipeline := range job.Pipelines {
		if err := tx.SaveWatermark(ctx, job.UserID, pipeline, job.To, algorithmVersion(pipeline)); err != nil {
			return Result{}, err
		}
	}
	return result, nil
}

func deriveTracks(userID string, samples []Sample, corrections []Correction, window Window) []DerivedTrack {
	groups := track.Segment(samples, track.DefaultConfig())
	result := make([]DerivedTrack, 0, len(groups))
	for _, group := range groups {
		if !group.IsJourney || !overlaps(group.StartedAt, group.EndedAt, window.ReplaceStart, window.ReplaceEnd) {
			continue
		}
		sampleIDs := sampleIDs(group.Samples)
		id := deterministicUUID("track", userID, strings.Join(sampleIDs, "\x00"))
		evidence := clientEvidence(group.Samples)
		segments := activity.Derive(id, group.Samples, evidence, activity.DefaultConfig())
		segments = splitSegmentsAtCorrections(segments, group.Samples, corrections)
		derivedSegments := make([]DerivedSegment, 0, len(segments))
		for _, segment := range segments {
			ids := samplesForInterval(group.Samples, segment.StartedAt, segment.EndedAt)
			if len(ids) < 2 {
				continue
			}
			derivedSegments = append(derivedSegments, DerivedSegment{
				ID:               deterministicUUID("segment", id, segment.StartedAt.UTC().Format(time.RFC3339Nano), segment.EndedAt.UTC().Format(time.RFC3339Nano)),
				StartedAt:        segment.StartedAt,
				EndedAt:          segment.EndedAt,
				SampleIDs:        ids,
				Activity:         segment.Activity,
				Confidence:       segment.Confidence,
				Source:           databaseActivitySource(segment.Source),
				AlgorithmVersion: activity.AlgorithmVersion,
			})
		}
		dominant, confidence := dominantActivity(derivedSegments, corrections)
		result = append(result, DerivedTrack{
			ID:               id,
			StartedAt:        group.StartedAt,
			EndedAt:          group.EndedAt,
			SampleIDs:        sampleIDs,
			DominantActivity: dominant,
			Confidence:       confidence,
			AlgorithmVersion: track.AlgorithmVersion,
			Segments:         derivedSegments,
		})
	}
	return result
}

func clientEvidence(samples []Sample) []activity.Evidence {
	var result []activity.Evidence
	for i := 0; i+1 < len(samples); i++ {
		if samples[i].ClientActivity == "" || samples[i].ClientActivity == model.ActivityUnknown {
			continue
		}
		result = append(result, activity.Evidence{
			Start:      samples[i].CapturedAt,
			End:        samples[i+1].CapturedAt,
			Activity:   samples[i].ClientActivity,
			Confidence: samples[i].ActivityConfidence,
			Source:     model.SourceClient,
		})
	}
	return result
}

func splitSegmentsAtCorrections(segments []activity.Segment, samples []Sample, corrections []Correction) []activity.Segment {
	for _, correction := range corrections {
		var next []activity.Segment
		for _, segment := range segments {
			pieces := []activity.Segment{segment}
			for _, boundary := range []time.Time{correction.StartedAt, correction.EndedAt} {
				var split []activity.Segment
				for _, piece := range pieces {
					if !boundary.After(piece.StartedAt) || !boundary.Before(piece.EndedAt) ||
						len(samplesForInterval(samples, piece.StartedAt, boundary)) < 2 ||
						len(samplesForInterval(samples, boundary, piece.EndedAt)) < 2 {
						split = append(split, piece)
						continue
					}
					left, right := piece, piece
					left.EndedAt = boundary
					right.StartedAt = boundary
					split = append(split, left, right)
				}
				pieces = split
			}
			next = append(next, pieces...)
		}
		segments = next
	}
	return segments
}

func dominantActivity(segments []DerivedSegment, corrections []Correction) (model.Activity, float64) {
	if len(segments) == 0 {
		return model.ActivityUnknown, 0
	}
	weights := make(map[model.Activity]float64)
	confidenceWeight := 0.0
	total := 0.0
	for _, segment := range segments {
		effective := segment.Activity
		confidence := segment.Confidence
		for _, correction := range corrections {
			if overlaps(segment.StartedAt, segment.EndedAt, correction.StartedAt, correction.EndedAt) {
				effective, confidence = correction.CorrectedActivity, 1
				break
			}
		}
		duration := segment.EndedAt.Sub(segment.StartedAt).Seconds()
		if duration <= 0 {
			duration = 1
		}
		weights[effective] += duration
		confidenceWeight += confidence * duration
		total += duration
	}
	dominant := model.ActivityUnknown
	best := -1.0
	for _, candidate := range []model.Activity{
		model.ActivityStationary, model.ActivityWalking, model.ActivityRunning,
		model.ActivityCycling, model.ActivityDriving, model.ActivityUnknown,
	} {
		if weights[candidate] > best {
			dominant, best = candidate, weights[candidate]
		}
	}
	return dominant, confidenceWeight / total
}

func deriveVisits(userID string, samples []Sample, existing []ExistingPlace, window Window) []DerivedVisit {
	detected := stay.Detect(samples, stay.DefaultConfig())
	places := placeModels(existing)
	result := make([]DerivedVisit, 0, len(detected))
	for _, visit := range detected {
		if !overlaps(visit.StartedAt, visit.EndedAt, window.ReplaceStart, window.ReplaceEnd) {
			continue
		}
		ids := append([]string(nil), visit.SampleIDs...)
		sort.Strings(ids)
		keyHash := sha256.Sum256([]byte(strings.Join(ids, "\x00")))
		key := "stay-v1:" + hex.EncodeToString(keyHash[:16])
		derived := DerivedVisit{
			ID:               deterministicUUID("visit", userID, key),
			DerivationKey:    key,
			StartedAt:        visit.StartedAt,
			EndedAt:          visit.EndedAt,
			Center:           visit.Center,
			Radius:           visit.Radius,
			Confidence:       visit.Confidence.Overall,
			SampleIDs:        ids,
			AlgorithmVersion: stay.AlgorithmVersion,
		}
		if match, ok := place.MatchVisit(place.Visit{
			ID: derived.ID, Center: derived.Center, StartedAt: derived.StartedAt, EndedAt: derived.EndedAt,
		}, places); ok {
			derived.PlaceID = match.Place.ID
		}
		result = append(result, derived)
	}
	return result
}

func derivePlaces(userID string, visits []PlaceVisit, existing []ExistingPlace, location *time.Location) []DerivedPlace {
	input := make([]place.Visit, len(visits))
	for i, visit := range visits {
		input[i] = place.Visit{
			ID: visit.ID, Center: visit.Center, StartedAt: visit.StartedAt, EndedAt: visit.EndedAt,
		}
	}
	var confirmedHome *place.Place
	for _, current := range existing {
		if current.Category == "home" && (!current.ManuallyEditedAt.IsZero() || current.Source == "manual") {
			converted := placeModel(current)
			confirmedHome = &converted
			break
		}
	}
	suggestions := place.Suggest(input, place.DefaultClusterConfig(), location, confirmedHome)
	places := placeModels(existing)
	result := make([]DerivedPlace, 0, len(suggestions))
	for _, suggestion := range suggestions {
		if len(suggestion.VisitIDs) == 0 {
			continue
		}
		sort.Strings(suggestion.VisitIDs)
		candidate := place.Visit{
			ID: suggestion.VisitIDs[0], Center: suggestion.Center,
			SuggestedCategory: suggestion.Category,
		}
		id := ""
		isNew := true
		if match, ok := place.MatchVisit(candidate, places); ok {
			id, isNew = match.Place.ID, false
		} else {
			id = deterministicUUID("place", userID, suggestion.VisitIDs[0])
		}
		first, last := visitBounds(suggestion.VisitIDs, visits)
		result = append(result, DerivedPlace{
			ID: id, Center: suggestion.Center, Radius: maxMeters(suggestion.Radius, 1),
			Category: suggestion.Category, VisitIDs: suggestion.VisitIDs,
			VisitCount: suggestion.VisitCount, FirstSeenAt: first, LastSeenAt: last, IsNew: isNew,
		})
	}
	return result
}

func pipelineSet(pipelines []Pipeline) map[Pipeline]bool {
	result := make(map[Pipeline]bool, len(pipelines))
	for _, pipeline := range pipelines {
		result[pipeline] = true
	}
	return result
}

func algorithmVersion(pipeline Pipeline) string {
	switch pipeline {
	case PipelineAnomaly:
		return anomaly.AlgorithmVersion
	case PipelineTracks:
		return track.AlgorithmVersion
	case PipelineActivity:
		return activity.AlgorithmVersion
	case PipelineVisits:
		return stay.AlgorithmVersion
	case PipelinePlaces:
		return place.AlgorithmVersion
	default:
		return "unknown"
	}
}

func sampleIDs(samples []Sample) []string {
	result := make([]string, len(samples))
	for i, sample := range samples {
		result[i] = sample.ID
	}
	return result
}

func samplesForInterval(samples []Sample, start, end time.Time) []string {
	var result []string
	for _, sample := range samples {
		if !sample.CapturedAt.Before(start) && !sample.CapturedAt.After(end) {
			result = append(result, sample.ID)
		}
	}
	return result
}

func placeModels(values []ExistingPlace) []place.Place {
	result := make([]place.Place, len(values))
	for i, value := range values {
		result[i] = placeModel(value)
	}
	return result
}

func placeModel(value ExistingPlace) place.Place {
	return place.Place{
		ID: value.ID, Name: value.Name, Category: value.Category, Center: value.Center,
		Radius: value.Radius, Source: value.Source, ManuallyEditedAt: value.ManuallyEditedAt,
	}
}

func visitBounds(ids []string, visits []PlaceVisit) (time.Time, time.Time) {
	wanted := make(map[string]bool, len(ids))
	for _, id := range ids {
		wanted[id] = true
	}
	var first, last time.Time
	for _, visit := range visits {
		if !wanted[visit.ID] {
			continue
		}
		if first.IsZero() || visit.StartedAt.Before(first) {
			first = visit.StartedAt
		}
		if last.IsZero() || visit.EndedAt.After(last) {
			last = visit.EndedAt
		}
	}
	return first, last
}

func deterministicUUID(parts ...string) string {
	sum := sha256.Sum256([]byte(strings.Join(parts, "\x00")))
	bytes := sum[:16]
	bytes[6] = (bytes[6] & 0x0f) | 0x50
	bytes[8] = (bytes[8] & 0x3f) | 0x80
	return hex.EncodeToString(bytes[0:4]) + "-" +
		hex.EncodeToString(bytes[4:6]) + "-" +
		hex.EncodeToString(bytes[6:8]) + "-" +
		hex.EncodeToString(bytes[8:10]) + "-" +
		hex.EncodeToString(bytes[10:16])
}

func databaseActivitySource(source model.Source) string {
	switch source {
	case model.SourceFused:
		return "fused"
	case model.SourceClient:
		return "client_activity"
	default:
		return "server_inferred"
	}
}

func overlaps(aStart, aEnd, bStart, bEnd time.Time) bool {
	return !aStart.After(bEnd) && !aEnd.Before(bStart)
}

func maxMeters(a, b geo.Meters) geo.Meters {
	if a > b {
		return a
	}
	return b
}
