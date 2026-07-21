package ingest

import (
	"bytes"
	"encoding/json"
	"fmt"
	"math"
	"regexp"
	"strings"
	"time"
)

var (
	uuidPattern     = regexp.MustCompile(`^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$`)
	timezonePattern = regexp.MustCompile(`^[A-Za-z0-9._+-]+(?:/[A-Za-z0-9._+-]+)*$`)
	metadataKey     = regexp.MustCompile(`^[a-z][a-z0-9_]{0,31}$`)
)

type sampleWire struct {
	ID                 *string                    `json:"id"`
	SequenceNumber     *int64                     `json:"sequence_number"`
	CapturedAt         *string                    `json:"captured_at"`
	Latitude           *float64                   `json:"latitude"`
	Longitude          *float64                   `json:"longitude"`
	AccuracyM          *float64                   `json:"accuracy_m"`
	AltitudeM          *float64                   `json:"altitude_m"`
	VerticalAccuracyM  *float64                   `json:"vertical_accuracy_m"`
	SpeedMPS           *float64                   `json:"speed_mps"`
	BearingDeg         *float64                   `json:"bearing_deg"`
	BearingAccuracyDeg *float64                   `json:"bearing_accuracy_deg"`
	Activity           *activityWire              `json:"activity"`
	BatteryPercent     *int                       `json:"battery_percent"`
	IsCharging         *bool                      `json:"is_charging"`
	IsMock             *bool                      `json:"is_mock"`
	Provider           *string                    `json:"provider"`
	ClientTimezone     *string                    `json:"client_timezone"`
	Metadata           map[string]json.RawMessage `json:"metadata"`
}

type activityWire struct {
	Type       *string  `json:"type"`
	Confidence *float64 `json:"confidence"`
	Source     *string  `json:"source"`
}

func decodeAndValidateBatch(body []byte, now time.Time) ([]Sample, []Rejection, error) {
	var batch rawBatch
	decoder := json.NewDecoder(bytes.NewReader(body))
	decoder.DisallowUnknownFields()
	if err := decoder.Decode(&batch); err != nil {
		return nil, nil, fmt.Errorf("%w: %v", ErrInvalidRequest, err)
	}
	if err := decoder.Decode(&struct{}{}); err == nil {
		return nil, nil, fmt.Errorf("%w: multiple JSON values", ErrInvalidRequest)
	}
	if batch.Samples == nil || len(batch.Samples) < 1 || len(batch.Samples) > 500 {
		return nil, nil, fmt.Errorf("%w: samples must contain between 1 and 500 rows", ErrInvalidRequest)
	}

	samples := make([]Sample, 0, len(batch.Samples))
	rejections := make([]Rejection, 0)
	seenIDs := make(map[string]struct{}, len(batch.Samples))
	seenSequences := make(map[int64]string, len(batch.Samples))
	for index, raw := range batch.Samples {
		sample, rejection, fatal := validateSample(raw, index, now)
		if fatal != nil {
			return nil, nil, fatal
		}
		if rejection != nil {
			if _, exists := seenIDs[rejection.ID]; exists {
				continue
			}
			seenIDs[rejection.ID] = struct{}{}
			rejections = append(rejections, *rejection)
			continue
		}
		if _, exists := seenIDs[sample.ID]; exists {
			continue
		}
		seenIDs[sample.ID] = struct{}{}
		if firstID, exists := seenSequences[sample.SequenceNumber]; exists {
			rejections = append(rejections, Rejection{
				ID:      sample.ID,
				Code:    "duplicate_sequence",
				Message: fmt.Sprintf("sequence_number %d is also used by sample %s", sample.SequenceNumber, firstID),
			})
			continue
		}
		seenSequences[sample.SequenceNumber] = sample.ID
		samples = append(samples, sample)
	}
	return samples, rejections, nil
}

func validateSample(raw json.RawMessage, index int, now time.Time) (Sample, *Rejection, error) {
	var identity struct {
		ID *string `json:"id"`
	}
	if err := json.Unmarshal(raw, &identity); err != nil || identity.ID == nil || !uuidPattern.MatchString(*identity.ID) {
		return Sample{}, nil, fmt.Errorf("%w: samples.%d.id must be a UUID", ErrInvalidRequest, index)
	}
	id := strings.ToLower(*identity.ID)
	var wire sampleWire
	decoder := json.NewDecoder(bytes.NewReader(raw))
	decoder.DisallowUnknownFields()
	if err := decoder.Decode(&wire); err != nil {
		code := "invalid_sample"
		if strings.Contains(err.Error(), "value out of range") ||
			(strings.Contains(err.Error(), "cannot unmarshal number") &&
				strings.Contains(err.Error(), "type float64")) {
			code = "non_finite_number"
		}
		return Sample{}, &Rejection{
			ID: id, Code: code, Message: "The sample does not match the required schema.",
			Errors: []FieldError{{
				Path: fmt.Sprintf("samples.%d", index), Code: "invalid", Message: err.Error(),
			}},
		}, nil
	}

	var fields []FieldError
	add := func(name, code, message string) {
		fields = append(fields, FieldError{
			Path: fmt.Sprintf("samples.%d.%s", index, name), Code: code, Message: message,
		})
	}
	if wire.SequenceNumber == nil {
		add("sequence_number", "required", "sequence_number is required")
	} else if *wire.SequenceNumber < 0 {
		add("sequence_number", "out_of_range", "sequence_number must be non-negative")
	}
	var capturedAt time.Time
	timestampOutOfRange := false
	if wire.CapturedAt == nil {
		add("captured_at", "required", "captured_at is required")
	} else {
		parsed, err := time.Parse(time.RFC3339Nano, *wire.CapturedAt)
		if err != nil {
			add("captured_at", "invalid_format", "captured_at must be an RFC 3339 instant")
		} else {
			capturedAt = parsed.UTC()
			minimum := time.Date(2000, 1, 1, 0, 0, 0, 0, time.UTC)
			if capturedAt.Before(minimum) || capturedAt.After(now.Add(24*time.Hour)) {
				timestampOutOfRange = true
				add("captured_at", "out_of_range", "captured_at must be between 2000-01-01 and 24 hours in the future")
			}
		}
	}

	coordinateOutOfRange := false
	validateRequiredFloat := func(name string, value *float64, minimum, maximum float64, exclusiveMaximum bool) {
		if value == nil {
			add(name, "required", name+" is required")
			return
		}
		if !finite(*value) {
			add(name, "non_finite", name+" must be finite")
			return
		}
		if *value < minimum || *value > maximum || (exclusiveMaximum && *value == maximum) {
			add(name, "out_of_range", fmt.Sprintf("%s is out of range", name))
			if name == "latitude" || name == "longitude" {
				coordinateOutOfRange = true
			}
		}
	}
	validateOptionalFloat := func(name string, value *float64, minimum, maximum float64, exclusiveMaximum bool) {
		if value == nil {
			return
		}
		if !finite(*value) {
			add(name, "non_finite", name+" must be finite")
		} else if *value < minimum || *value > maximum || (exclusiveMaximum && *value == maximum) {
			add(name, "out_of_range", fmt.Sprintf("%s is out of range", name))
		}
	}
	validateRequiredFloat("latitude", wire.Latitude, -90, 90, false)
	validateRequiredFloat("longitude", wire.Longitude, -180, 180, false)
	validateRequiredFloat("accuracy_m", wire.AccuracyM, 0, 100000, false)
	validateOptionalFloat("altitude_m", wire.AltitudeM, -12000, 100000, false)
	validateOptionalFloat("vertical_accuracy_m", wire.VerticalAccuracyM, 0, 100000, false)
	validateOptionalFloat("speed_mps", wire.SpeedMPS, 0, 1000, false)
	validateOptionalFloat("bearing_deg", wire.BearingDeg, 0, 360, true)
	validateOptionalFloat("bearing_accuracy_deg", wire.BearingAccuracyDeg, 0, 180, false)

	if wire.IsMock == nil {
		add("is_mock", "required", "is_mock is required")
	}
	providers := map[string]bool{"fused": true, "gps": true, "network": true, "passive": true, "simulated": true, "other": true}
	if wire.Provider == nil {
		add("provider", "required", "provider is required")
	} else if !providers[*wire.Provider] {
		add("provider", "invalid_enum", "provider is not supported")
	}
	if wire.BatteryPercent != nil && (*wire.BatteryPercent < 0 || *wire.BatteryPercent > 100) {
		add("battery_percent", "out_of_range", "battery_percent must be between 0 and 100")
	}
	if wire.ClientTimezone != nil &&
		(len(*wire.ClientTimezone) < 1 || len(*wire.ClientTimezone) > 64 || !timezonePattern.MatchString(*wire.ClientTimezone)) {
		add("client_timezone", "invalid_format", "client_timezone is invalid")
	}

	var activity *ActivityEvidence
	if wire.Activity != nil {
		types := map[string]bool{"still": true, "walking": true, "running": true, "on_bicycle": true, "in_vehicle": true, "unknown": true}
		sources := map[string]bool{"client_activity_recognition": true, "provider_speed": true}
		if wire.Activity.Type == nil || !types[valueOrEmpty(wire.Activity.Type)] {
			add("activity.type", "invalid_enum", "activity.type is required and must be supported")
		}
		if wire.Activity.Confidence == nil || !finite(valueOrZero(wire.Activity.Confidence)) ||
			valueOrZero(wire.Activity.Confidence) < 0 || valueOrZero(wire.Activity.Confidence) > 1 {
			add("activity.confidence", "out_of_range", "activity.confidence must be finite and between 0 and 1")
		}
		if wire.Activity.Source == nil || !sources[valueOrEmpty(wire.Activity.Source)] {
			add("activity.source", "invalid_enum", "activity.source is required and must be supported")
		}
		if wire.Activity.Type != nil && wire.Activity.Confidence != nil && wire.Activity.Source != nil {
			activity = &ActivityEvidence{
				Type: *wire.Activity.Type, Confidence: *wire.Activity.Confidence, Source: *wire.Activity.Source,
			}
		}
	}

	metadata, metadataInvalid := validateMetadata(wire.Metadata, func(name, code, message string) {
		add("metadata."+name, code, message)
	})
	if len(fields) != 0 {
		code := "invalid_sample"
		switch {
		case timestampOutOfRange:
			code = "timestamp_out_of_range"
		case coordinateOutOfRange:
			code = "coordinate_out_of_range"
		case containsCode(fields, "non_finite"):
			code = "non_finite_number"
		case metadataInvalid:
			code = "metadata_not_allowed"
		}
		return Sample{}, &Rejection{
			ID: id, Code: code, Message: "One or more sample fields are invalid.", Errors: fields,
		}, nil
	}

	return Sample{
		ID: id, SequenceNumber: *wire.SequenceNumber, CapturedAt: capturedAt,
		Latitude: *wire.Latitude, Longitude: *wire.Longitude, AccuracyM: *wire.AccuracyM,
		AltitudeM: wire.AltitudeM, VerticalAccuracyM: wire.VerticalAccuracyM,
		SpeedMPS: wire.SpeedMPS, BearingDeg: wire.BearingDeg,
		BearingAccuracyDeg: wire.BearingAccuracyDeg, Activity: activity,
		BatteryPercent: wire.BatteryPercent, IsCharging: wire.IsCharging,
		IsMock: *wire.IsMock, Provider: *wire.Provider,
		ClientTimezone: wire.ClientTimezone, Metadata: metadata,
	}, nil, nil
}

func validateMetadata(raw map[string]json.RawMessage, add func(string, string, string)) (map[string]any, bool) {
	if raw == nil {
		return map[string]any{}, false
	}
	invalid := false
	if len(raw) > 20 {
		add("", "too_many_properties", "metadata may contain at most 20 properties")
		invalid = true
	}
	result := make(map[string]any, len(raw))
	for key, value := range raw {
		if !metadataKey.MatchString(key) {
			add(key, "invalid_key", "metadata key is invalid")
			invalid = true
			continue
		}
		var scalar any
		decoder := json.NewDecoder(bytes.NewReader(value))
		decoder.UseNumber()
		if err := decoder.Decode(&scalar); err != nil {
			add(key, "invalid_value", "metadata value is invalid")
			invalid = true
			continue
		}
		switch typed := scalar.(type) {
		case string:
			if len(typed) > 256 {
				add(key, "too_long", "metadata string must contain at most 256 bytes")
				invalid = true
			} else {
				result[key] = typed
			}
		case bool:
			result[key] = typed
		case json.Number:
			number, err := typed.Float64()
			if err != nil || !finite(number) || number < -1e9 || number > 1e9 {
				add(key, "out_of_range", "metadata number must be finite and between -1000000000 and 1000000000")
				invalid = true
			} else {
				result[key] = number
			}
		default:
			add(key, "invalid_type", "metadata values must be strings, numbers, or booleans")
			invalid = true
		}
	}
	return result, invalid
}

func finite(value float64) bool {
	return !math.IsNaN(value) && !math.IsInf(value, 0)
}

func valueOrEmpty(value *string) string {
	if value == nil {
		return ""
	}
	return *value
}

func valueOrZero(value *float64) float64 {
	if value == nil {
		return 0
	}
	return *value
}

func containsCode(errors []FieldError, code string) bool {
	for _, field := range errors {
		if field.Code == code {
			return true
		}
	}
	return false
}
