// Package place matches visits and suggests recurring, cautiously categorized places.
package place

import (
	"sort"
	"strings"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/derive/model"
	"github.com/bee-san/ParuTracker/server/internal/geo"
)

const AlgorithmVersion = "place-v1"

type Place struct {
	ID               string
	Name             string
	Category         string
	Center           geo.Point
	Radius           geo.Meters
	Source           string
	ManuallyEditedAt time.Time
}

type Visit struct {
	ID                string
	Center            geo.Point
	StartedAt         time.Time
	EndedAt           time.Time
	SuggestedName     string
	SuggestedCategory string
}

type Match struct {
	Place    Place
	Distance geo.Meters
}

func MatchVisit(visit Visit, places []Place) (Match, bool) {
	type ranked struct {
		match    Match
		priority int
	}
	var candidates []ranked
	for _, candidate := range places {
		distance := geo.Distance(visit.Center, candidate.Center)
		threshold := maxMeters(candidate.Radius, 50)
		if distance > threshold {
			continue
		}
		manual := !candidate.ManuallyEditedAt.IsZero() || candidate.Source == "manual"
		exact := equalFoldNonempty(candidate.Name, visit.SuggestedName) ||
			equalFoldNonempty(candidate.Category, visit.SuggestedCategory)
		priority := 2
		if manual {
			priority = 1
		}
		if manual && exact {
			priority = 0
		}
		candidates = append(candidates, ranked{match: Match{Place: candidate, Distance: distance}, priority: priority})
	}
	sort.SliceStable(candidates, func(i, j int) bool {
		if candidates[i].priority != candidates[j].priority {
			return candidates[i].priority < candidates[j].priority
		}
		if candidates[i].match.Distance != candidates[j].match.Distance {
			return candidates[i].match.Distance < candidates[j].match.Distance
		}
		return candidates[i].match.Place.ID < candidates[j].match.Place.ID
	})
	if len(candidates) == 0 {
		return Match{}, false
	}
	return candidates[0].match, true
}

type ClusterConfig struct {
	Radius            geo.Meters
	MinimumVisits     int
	MinimumTotalDwell time.Duration
}

func DefaultClusterConfig() ClusterConfig {
	return ClusterConfig{Radius: 75, MinimumVisits: 3, MinimumTotalDwell: 12 * time.Hour}
}

type Suggestion struct {
	VisitIDs           []string
	Center             geo.Point
	Radius             geo.Meters
	VisitCount         int
	TotalDwell         time.Duration
	Category           string
	CategoryConfidence float64
	Confidence         float64
	Source             model.Source
	AlgorithmVersion   string
}

// ClusterVisits is deterministic DBSCAN over semantic visit centers.
func ClusterVisits(visits []Visit, cfg ClusterConfig) [][]Visit {
	ordered := append([]Visit(nil), visits...)
	sort.SliceStable(ordered, func(i, j int) bool {
		if !ordered[i].StartedAt.Equal(ordered[j].StartedAt) {
			return ordered[i].StartedAt.Before(ordered[j].StartedAt)
		}
		return ordered[i].ID < ordered[j].ID
	})
	labels := make([]int, len(ordered))
	clusterID := 0
	for i := range ordered {
		if labels[i] != 0 {
			continue
		}
		neighbors := region(ordered, i, cfg.Radius)
		if len(neighbors) < cfg.MinimumVisits {
			labels[i] = -1
			continue
		}
		clusterID++
		labels[i] = clusterID
		queue := append([]int(nil), neighbors...)
		for len(queue) > 0 {
			j := queue[0]
			queue = queue[1:]
			if labels[j] == -1 {
				labels[j] = clusterID
			}
			if labels[j] != 0 {
				continue
			}
			labels[j] = clusterID
			next := region(ordered, j, cfg.Radius)
			if len(next) >= cfg.MinimumVisits {
				queue = appendUnique(queue, next...)
			}
		}
	}
	clusters := make([][]Visit, clusterID)
	for i, label := range labels {
		if label > 0 {
			clusters[label-1] = append(clusters[label-1], ordered[i])
		}
	}
	return clusters
}

func Suggest(visits []Visit, cfg ClusterConfig, location *time.Location, confirmedHome *Place) []Suggestion {
	var result []Suggestion
	discoveryConfig := cfg
	discoveryConfig.MinimumVisits = 1
	for _, cluster := range ClusterVisits(visits, discoveryConfig) {
		var dwell time.Duration
		points := make([]geo.WeightedPoint, len(cluster))
		ids := make([]string, len(cluster))
		for i, visit := range cluster {
			duration := visit.EndedAt.Sub(visit.StartedAt)
			if duration < 0 {
				duration = 0
			}
			dwell += duration
			weight := duration.Seconds()
			if weight <= 0 {
				weight = 1
			}
			points[i] = geo.WeightedPoint{Point: visit.Center, Weight: weight}
			ids[i] = visit.ID
		}
		if len(cluster) < cfg.MinimumVisits && dwell < cfg.MinimumTotalDwell {
			continue
		}
		center := geo.WeightedCentroid(points)
		var radius geo.Meters
		for _, visit := range cluster {
			radius = maxMeters(radius, geo.Distance(center, visit.Center))
		}
		category, confidence := CategoryHeuristic(cluster, location, confirmedHome, center)
		recurrenceConfidence := minFloat(1, float64(len(cluster))/float64(maxInt(1, cfg.MinimumVisits)))
		if cfg.MinimumTotalDwell > 0 {
			recurrenceConfidence = maxFloat(
				recurrenceConfidence,
				minFloat(1, dwell.Seconds()/cfg.MinimumTotalDwell.Seconds()),
			)
		}
		result = append(result, Suggestion{
			VisitIDs: ids, Center: center, Radius: radius, VisitCount: len(cluster), TotalDwell: dwell,
			Category: category, CategoryConfidence: confidence,
			Confidence: recurrenceConfidence, Source: model.SourceDerived, AlgorithmVersion: AlgorithmVersion,
		})
	}
	return result
}

func CategoryHeuristic(visits []Visit, location *time.Location, confirmedHome *Place, center geo.Point) (string, float64) {
	if location == nil {
		location = time.UTC
	}
	overnightDays := map[string]bool{}
	workDays := map[string]bool{}
	for _, visit := range visits {
		for day := localMidnight(visit.StartedAt, location); day.Before(visit.EndedAt.In(location)); day = day.AddDate(0, 0, 1) {
			next := day.AddDate(0, 0, 1)
			if overlap(visit.StartedAt, visit.EndedAt, localHour(day, 22), localHour(next, 6)) >= 2*time.Hour {
				overnightDays[day.Format("2006-01-02")] = true
			}
			if day.Weekday() >= time.Monday && day.Weekday() <= time.Friday &&
				overlap(visit.StartedAt, visit.EndedAt, localHour(day, 9), localHour(day, 17)) >= 2*time.Hour {
				workDays[day.Format("2006-01-02")] = true
			}
		}
	}
	if len(overnightDays) >= 3 {
		return "home", minFloat(.95, .55+.1*float64(len(overnightDays)))
	}
	notHome := confirmedHome == nil || geo.Distance(confirmedHome.Center, center) > maxMeters(confirmedHome.Radius, 50)
	if notHome && len(workDays) >= 3 {
		return "work", minFloat(.9, .5+.08*float64(len(workDays)))
	}
	return "", 0
}

// PreserveManual overlays regenerated machine fields without replacing authoritative edits.
func PreserveManual(existing, regenerated Place) Place {
	if existing.ManuallyEditedAt.IsZero() {
		return regenerated
	}
	regenerated.ID = existing.ID
	regenerated.Name = existing.Name
	regenerated.Category = existing.Category
	regenerated.Radius = existing.Radius
	regenerated.ManuallyEditedAt = existing.ManuallyEditedAt
	regenerated.Source = "manual"
	return regenerated
}

func region(visits []Visit, index int, radius geo.Meters) []int {
	var result []int
	for i := range visits {
		if geo.Distance(visits[index].Center, visits[i].Center) <= radius {
			result = append(result, i)
		}
	}
	return result
}

func appendUnique(values []int, additions ...int) []int {
	seen := make(map[int]bool, len(values))
	for _, value := range values {
		seen[value] = true
	}
	for _, value := range additions {
		if !seen[value] {
			values = append(values, value)
			seen[value] = true
		}
	}
	return values
}

func equalFoldNonempty(a, b string) bool {
	return a != "" && b != "" && strings.EqualFold(a, b)
}

func localMidnight(at time.Time, location *time.Location) time.Time {
	local := at.In(location)
	return time.Date(local.Year(), local.Month(), local.Day(), 0, 0, 0, 0, location)
}

func localHour(day time.Time, hour int) time.Time {
	return time.Date(day.Year(), day.Month(), day.Day(), hour, 0, 0, 0, day.Location())
}

func overlap(aStart, aEnd, bStart, bEnd time.Time) time.Duration {
	if bStart.After(aStart) {
		aStart = bStart
	}
	if bEnd.Before(aEnd) {
		aEnd = bEnd
	}
	if !aEnd.After(aStart) {
		return 0
	}
	return aEnd.Sub(aStart)
}

func maxMeters(a, b geo.Meters) geo.Meters {
	if a > b {
		return a
	}
	return b
}

func minFloat(a, b float64) float64 {
	if a < b {
		return a
	}
	return b
}

func maxFloat(a, b float64) float64 {
	if a > b {
		return a
	}
	return b
}

func maxInt(a, b int) int {
	if a > b {
		return a
	}
	return b
}
