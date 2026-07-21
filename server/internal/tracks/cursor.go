package tracks

import (
	"encoding/base64"
	"encoding/json"
	"regexp"
	"time"
)

var uuidPattern = regexp.MustCompile(`^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$`)

type cursorEnvelope struct {
	Endpoint  string    `json:"e"`
	UserID    string    `json:"u"`
	From      time.Time `json:"f"`
	To        time.Time `json:"o"`
	StartedAt time.Time `json:"t"`
	ID        string    `json:"i"`
}

func validUUID(value string) bool {
	return uuidPattern.MatchString(value)
}

func encodeCursor(
	endpoint string,
	userID string,
	from time.Time,
	to time.Time,
	startedAt time.Time,
	id string,
) string {
	payload, _ := json.Marshal(cursorEnvelope{
		Endpoint: endpoint, UserID: userID, From: from, To: to,
		StartedAt: startedAt, ID: id,
	})
	return base64.RawURLEncoding.EncodeToString(payload)
}

func decodeCursor(
	value string,
	endpoint string,
	userID string,
	from time.Time,
	to time.Time,
) (*Cursor, error) {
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
		envelope.Endpoint != endpoint || envelope.UserID != userID ||
		!envelope.From.Equal(from) || !envelope.To.Equal(to) ||
		envelope.StartedAt.IsZero() || !validUUID(envelope.ID) {
		return nil, ErrValidation
	}
	return &Cursor{StartedAt: envelope.StartedAt, ID: envelope.ID}, nil
}
