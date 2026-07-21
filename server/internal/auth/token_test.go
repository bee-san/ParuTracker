package auth

import (
	"strings"
	"testing"
)

func TestDeviceTokensAreRandomAndHashable(t *testing.T) {
	first, firstHash, firstPrefix, err := newDeviceToken()
	if err != nil {
		t.Fatal(err)
	}
	second, secondHash, _, err := newDeviceToken()
	if err != nil {
		t.Fatal(err)
	}
	if first == second || string(firstHash) == string(secondHash) {
		t.Fatal("independent device tokens must differ")
	}
	if !strings.HasPrefix(first, deviceTokenPrefix) || firstPrefix != first[:storedTokenPrefixSize] {
		t.Fatalf("unexpected device token format: %q", first)
	}
	calculated := credentialHash(first)
	if string(calculated[:]) != string(firstHash) {
		t.Fatal("stored hash does not match token")
	}
	if _, err := tokenLookupPrefix("not-a-token"); err == nil {
		t.Fatal("invalid token should not yield a lookup prefix")
	}
}

func TestEnrollmentCodesHaveDedicatedPrefix(t *testing.T) {
	code, hash, err := newEnrollmentCode()
	if err != nil {
		t.Fatal(err)
	}
	if !strings.HasPrefix(code, enrollmentCodePrefix) {
		t.Fatalf("unexpected enrollment code format: %q", code)
	}
	calculated := credentialHash(code)
	if string(calculated[:]) != string(hash) {
		t.Fatal("stored hash does not match enrollment code")
	}
}
