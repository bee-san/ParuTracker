package circles

import (
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"errors"
	"strings"
)

const (
	invitationPrefix   = "pti_"
	storedPrefixLength = 12
	invitationBytes    = 24
)

func newInvitationToken() (string, []byte, string, error) {
	random := make([]byte, invitationBytes)
	if _, err := rand.Read(random); err != nil {
		return "", nil, "", err
	}
	token := invitationPrefix + base64.RawURLEncoding.EncodeToString(random)
	hash := sha256.Sum256([]byte(token))
	return token, hash[:], token[:storedPrefixLength], nil
}

func invitationHash(token string) ([]byte, error) {
	token = strings.TrimSpace(token)
	if !strings.HasPrefix(token, invitationPrefix) ||
		len(token) != len(invitationPrefix)+base64.RawURLEncoding.EncodedLen(invitationBytes) {
		return nil, errors.New("invalid invitation token")
	}
	decoded, err := base64.RawURLEncoding.DecodeString(strings.TrimPrefix(token, invitationPrefix))
	if err != nil || len(decoded) != invitationBytes {
		return nil, errors.New("invalid invitation token")
	}
	hash := sha256.Sum256([]byte(token))
	return hash[:], nil
}
