package auth

import (
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"errors"
	"strings"
)

const (
	deviceTokenPrefix     = "ptd_"
	enrollmentCodePrefix  = "pte_"
	storedTokenPrefixSize = 12
	deviceTokenBytes      = 32
	enrollmentCodeBytes   = 20
)

func newDeviceToken() (string, []byte, string, error) {
	token, err := randomCredential(deviceTokenPrefix, deviceTokenBytes)
	if err != nil {
		return "", nil, "", err
	}
	hash := credentialHash(token)
	return token, hash[:], token[:storedTokenPrefixSize], nil
}

func newEnrollmentCode() (string, []byte, error) {
	code, err := randomCredential(enrollmentCodePrefix, enrollmentCodeBytes)
	if err != nil {
		return "", nil, err
	}
	hash := credentialHash(code)
	return code, hash[:], nil
}

func randomCredential(prefix string, byteCount int) (string, error) {
	random := make([]byte, byteCount)
	if _, err := rand.Read(random); err != nil {
		return "", err
	}
	return prefix + base64.RawURLEncoding.EncodeToString(random), nil
}

func credentialHash(value string) [sha256.Size]byte {
	return sha256.Sum256([]byte(value))
}

func tokenLookupPrefix(token string) (string, error) {
	if !validCredential(token, deviceTokenPrefix, deviceTokenBytes) ||
		len(token) < storedTokenPrefixSize {
		return "", errors.New("invalid device token")
	}
	return token[:storedTokenPrefixSize], nil
}

func validCredential(value, prefix string, byteCount int) bool {
	if !strings.HasPrefix(value, prefix) ||
		len(value) != len(prefix)+base64.RawURLEncoding.EncodedLen(byteCount) {
		return false
	}
	decoded, err := base64.RawURLEncoding.DecodeString(strings.TrimPrefix(value, prefix))
	return err == nil && len(decoded) == byteCount
}
