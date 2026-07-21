package ingest

import (
	"fmt"
	"strings"
	"testing"
	"time"
)

const validSample = `{
  "id":"018f5f8c-7f3b-7d1a-9a31-2b9979af1220",
  "sequence_number":8142,
  "captured_at":"2026-07-21T11:59:45Z",
  "latitude":48.85672,
  "longitude":2.35231,
  "accuracy_m":8.4,
  "is_mock":false,
  "provider":"fused"
}`

func TestDecodeBatchKeepsValidRowsAndRejectsInvalidRows(t *testing.T) {
	now := time.Date(2026, 7, 21, 12, 0, 0, 0, time.UTC)
	invalid := strings.Replace(validSample,
		`"018f5f8c-7f3b-7d1a-9a31-2b9979af1220"`,
		`"018f5f8c-7f3b-7d1a-9a31-2b9979af1221"`, 1)
	invalid = strings.Replace(invalid, `"latitude":48.85672`, `"latitude":91`, 1)
	samples, rejected, err := decodeAndValidateBatch(
		[]byte(fmt.Sprintf(`{"samples":[%s,%s]}`, validSample, invalid)), now,
	)
	if err != nil {
		t.Fatal(err)
	}
	if len(samples) != 1 || samples[0].ID != "018f5f8c-7f3b-7d1a-9a31-2b9979af1220" {
		t.Fatalf("valid samples = %#v", samples)
	}
	if len(rejected) != 1 || rejected[0].Code != "coordinate_out_of_range" {
		t.Fatalf("rejections = %#v", rejected)
	}
}

func TestDecodeBatchRejectsDuplicateSequenceButKeepsFirst(t *testing.T) {
	now := time.Date(2026, 7, 21, 12, 0, 0, 0, time.UTC)
	second := strings.Replace(validSample,
		`"018f5f8c-7f3b-7d1a-9a31-2b9979af1220"`,
		`"018f5f8c-7f3b-7d1a-9a31-2b9979af1221"`, 1)
	samples, rejected, err := decodeAndValidateBatch(
		[]byte(fmt.Sprintf(`{"samples":[%s,%s]}`, validSample, second)), now,
	)
	if err != nil {
		t.Fatal(err)
	}
	if len(samples) != 1 || len(rejected) != 1 || rejected[0].Code != "duplicate_sequence" {
		t.Fatalf("samples=%d rejected=%#v", len(samples), rejected)
	}
}

func TestDecodeBatchRejectsUnknownAndNestedMetadataPerRow(t *testing.T) {
	now := time.Date(2026, 7, 21, 12, 0, 0, 0, time.UTC)
	withMetadata := strings.Replace(validSample, `"provider":"fused"`,
		`"provider":"fused","metadata":{"nested":{"secret":"value"}}`, 1)
	_, rejected, err := decodeAndValidateBatch(
		[]byte(`{"samples":[`+withMetadata+`]}`), now,
	)
	if err != nil {
		t.Fatal(err)
	}
	if len(rejected) != 1 || rejected[0].Code != "metadata_not_allowed" {
		t.Fatalf("rejections = %#v", rejected)
	}
}

func TestDecodeBatchRequiresOneToFiveHundredRows(t *testing.T) {
	_, _, err := decodeAndValidateBatch([]byte(`{"samples":[]}`), time.Now())
	if err == nil {
		t.Fatal("empty batch accepted")
	}
	rows := strings.Repeat(validSample+",", 500) + validSample
	_, _, err = decodeAndValidateBatch([]byte(`{"samples":[`+rows+`]}`), time.Now())
	if err == nil {
		t.Fatal("501-row batch accepted")
	}
}

func TestDecodeBatchRejectsTimestampAndNonFiniteNumber(t *testing.T) {
	now := time.Date(2026, 7, 21, 12, 0, 0, 0, time.UTC)
	old := strings.Replace(validSample, `"2026-07-21T11:59:45Z"`, `"1999-12-31T23:59:59Z"`, 1)
	_, rejected, err := decodeAndValidateBatch([]byte(`{"samples":[`+old+`]}`), now)
	if err != nil {
		t.Fatal(err)
	}
	if len(rejected) != 1 || rejected[0].Code != "timestamp_out_of_range" {
		t.Fatalf("timestamp rejection = %#v", rejected)
	}

	overflow := strings.Replace(validSample, `"accuracy_m":8.4`, `"accuracy_m":1e400`, 1)
	_, rejected, err = decodeAndValidateBatch([]byte(`{"samples":[`+overflow+`]}`), now)
	if err != nil {
		t.Fatal(err)
	}
	if len(rejected) != 1 || rejected[0].Code != "non_finite_number" {
		t.Fatalf("number rejection = %#v", rejected)
	}
}

func TestDecodeBatchCollapsesRepeatedSampleID(t *testing.T) {
	now := time.Date(2026, 7, 21, 12, 0, 0, 0, time.UTC)
	samples, rejected, err := decodeAndValidateBatch(
		[]byte(fmt.Sprintf(`{"samples":[%s,%s]}`, validSample, validSample)), now,
	)
	if err != nil {
		t.Fatal(err)
	}
	if len(samples) != 1 || len(rejected) != 0 {
		t.Fatalf("samples=%d rejected=%#v", len(samples), rejected)
	}
}
