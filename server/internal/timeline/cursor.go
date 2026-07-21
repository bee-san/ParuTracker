package timeline

import (
	"encoding/base64"
	"encoding/json"
	"regexp"
	"time"
)

var uuidPattern = regexp.MustCompile(`^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$`)

type cursorEnvelope struct {
	Endpoint string    `json:"e"`
	UserID   string    `json:"u"`
	Date     string    `json:"d"`
	Timezone string    `json:"z"`
	Started  time.Time `json:"t"`
	Type     string    `json:"k"`
	ID       string    `json:"i"`
}

func validUUID(value string) bool {
	return uuidPattern.MatchString(value)
}

func encodeCursor(userID, date, timezone string, started time.Time, itemType, id string) string {
	payload, _ := json.Marshal(cursorEnvelope{
		Endpoint: "timeline", UserID: userID, Date: date, Timezone: timezone,
		Started: started, Type: itemType, ID: id,
	})
	return base64.RawURLEncoding.EncodeToString(payload)
}

func decodeCursor(value, userID, date, timezone string) (*Cursor, error) {
	if value == "" {
		return nil, nil
	}
	if len(value) > 2048 {
		return nil, ErrValidation
	}
	payload, err := base64.RawURLEncoding.DecodeString(value)
	if err != nil {
		return nil, ErrValidation
	}
	var envelope cursorEnvelope
	if err := json.Unmarshal(payload, &envelope); err != nil ||
		envelope.Endpoint != "timeline" || envelope.UserID != userID ||
		envelope.Date != date || envelope.Timezone != timezone ||
		envelope.Started.IsZero() || !validUUID(envelope.ID) ||
		(envelope.Type != "journey" && envelope.Type != "visit") {
		return nil, ErrValidation
	}
	return &Cursor{
		StartedAt: envelope.Started, Type: envelope.Type, ID: envelope.ID,
	}, nil
}
