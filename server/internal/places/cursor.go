package places

import (
	"encoding/base64"
	"encoding/json"
	"regexp"
	"strings"
)

var uuidPattern = regexp.MustCompile(`^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$`)

type cursorEnvelope struct {
	Endpoint string `json:"e"`
	Category string `json:"c"`
	Name     string `json:"n"`
	ID       string `json:"i"`
}

func validUUID(value string) bool {
	return uuidPattern.MatchString(value)
}

func encodeCursor(category, name, id string) string {
	payload, _ := json.Marshal(cursorEnvelope{
		Endpoint: "places", Category: category,
		Name: strings.ToLower(name), ID: id,
	})
	return base64.RawURLEncoding.EncodeToString(payload)
}

func decodeCursor(value, category string) (*Cursor, error) {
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
		envelope.Endpoint != "places" || envelope.Category != category ||
		!validUUID(envelope.ID) {
		return nil, ErrValidation
	}
	return &Cursor{Name: envelope.Name, ID: envelope.ID}, nil
}

func validIdempotencyKey(value string) bool {
	if len(value) < 16 || len(value) > 128 {
		return false
	}
	for _, character := range value {
		if (character >= 'a' && character <= 'z') ||
			(character >= 'A' && character <= 'Z') ||
			(character >= '0' && character <= '9') ||
			strings.ContainsRune("._~-", character) {
			continue
		}
		return false
	}
	return true
}
