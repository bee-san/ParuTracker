package track

import (
	"sort"
	"time"

	"github.com/bee-san/ParuTracker/server/internal/derive/model"
)

type RebuildWindow struct {
	ReadStart    time.Time
	ReadEnd      time.Time
	ReplaceStart time.Time
	ReplaceEnd   time.Time
}

// WindowForLateData expands both sides so a late point can merge or split a
// neighboring track. Callers replace every canonical track overlapping the
// replacement interval with the deterministic result from the read interval.
func WindowForLateData(newSamples []model.Sample, overlap time.Duration) (RebuildWindow, bool) {
	if len(newSamples) == 0 {
		return RebuildWindow{}, false
	}
	start, end := newSamples[0].CapturedAt, newSamples[0].CapturedAt
	for _, sample := range newSamples[1:] {
		if sample.CapturedAt.Before(start) {
			start = sample.CapturedAt
		}
		if sample.CapturedAt.After(end) {
			end = sample.CapturedAt
		}
	}
	return RebuildWindow{
		ReadStart:    start.Add(-overlap),
		ReadEnd:      end.Add(overlap),
		ReplaceStart: start.Add(-overlap),
		ReplaceEnd:   end.Add(overlap),
	}, true
}

func SelectWindow(samples []model.Sample, window RebuildWindow) []model.Sample {
	selected := make([]model.Sample, 0, len(samples))
	for _, sample := range samples {
		if !sample.CapturedAt.Before(window.ReadStart) && !sample.CapturedAt.After(window.ReadEnd) {
			selected = append(selected, sample)
		}
	}
	sort.SliceStable(selected, func(i, j int) bool {
		if !selected[i].CapturedAt.Equal(selected[j].CapturedAt) {
			return selected[i].CapturedAt.Before(selected[j].CapturedAt)
		}
		if selected[i].DeviceID != selected[j].DeviceID {
			return selected[i].DeviceID < selected[j].DeviceID
		}
		return selected[i].ID < selected[j].ID
	})
	return selected
}
