package app

import (
	"net/http/httptest"
	"net/url"
	"strings"
	"testing"
	"time"
)

func TestBuildObjectKey(t *testing.T) {
	capturedAt := time.Date(2026, time.July, 30, 13, 20, 0, 0, time.FixedZone("KST", 9*60*60))
	key := buildObjectKey("events", eventMetadata{
		EventID:        "evt-001",
		DeviceID:       "device-01",
		CapturedAt:     capturedAt,
		ImageExtension: ".jpg",
	})

	want := "events/2026/07/30/device-01/evt-001.jpg"
	if key != want {
		t.Fatalf("buildObjectKey() = %q, want %q", key, want)
	}
}

func TestSafeIdentifierPattern(t *testing.T) {
	valid := []string{"device-01", "DEV_A.2", "a"}
	invalid := []string{"", "../device", "device/01", "한글", "-starts-with-dash"}

	for _, value := range valid {
		if !safeIdentifierPattern.MatchString(value) {
			t.Errorf("expected %q to be valid", value)
		}
	}
	for _, value := range invalid {
		if safeIdentifierPattern.MatchString(value) {
			t.Errorf("expected %q to be invalid", value)
		}
	}
}

func TestParseEventMetadataWithTrackFields(t *testing.T) {
	form := url.Values{
		"device_id":            {"device-01"},
		"event_id":             {"evt-001"},
		"temperature_c":        {"26.4"},
		"humidity_percent":     {"71.2"},
		"detection_confidence": {"0.91"},
		"latitude":             {"37.5665"},
		"longitude":            {"126.9780"},
		"captured_at":          {"2026-08-06T23:41:14.106+09:00"},
		"first_seen_at":        {"2026-08-06T23:41:12.345+09:00"},
		"last_seen_at":         {"2026-08-06T23:41:14.106+09:00"},
		"duration_ms":          {"1761"},
	}
	req := httptest.NewRequest("POST", "/v1/detection-events", strings.NewReader(form.Encode()))
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")

	metadata, err := parseEventMetadata(req)
	if err != nil {
		t.Fatalf("parseEventMetadata() error = %v", err)
	}

	if got := metadata.DurationMS; got != 1761 {
		t.Fatalf("DurationMS = %d, want 1761", got)
	}
	if got := metadata.FirstSeenAt.Format(time.RFC3339Nano); got != "2026-08-06T23:41:12.345+09:00" {
		t.Fatalf("FirstSeenAt = %q", got)
	}
	if got := metadata.LastSeenAt.Format(time.RFC3339Nano); got != "2026-08-06T23:41:14.106+09:00" {
		t.Fatalf("LastSeenAt = %q", got)
	}
}

func TestParseEventMetadataRejectsNegativeDuration(t *testing.T) {
	form := url.Values{
		"device_id":            {"device-01"},
		"event_id":             {"evt-001"},
		"temperature_c":        {"26.4"},
		"humidity_percent":     {"71.2"},
		"detection_confidence": {"0.91"},
		"latitude":             {"37.5665"},
		"longitude":            {"126.9780"},
		"captured_at":          {"2026-08-06T23:41:14.106+09:00"},
		"first_seen_at":        {"2026-08-06T23:41:12.345+09:00"},
		"last_seen_at":         {"2026-08-06T23:41:14.106+09:00"},
		"duration_ms":          {"-1"},
	}
	req := httptest.NewRequest("POST", "/v1/detection-events", strings.NewReader(form.Encode()))
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")

	_, err := parseEventMetadata(req)
	if err == nil || !strings.Contains(err.Error(), "duration_ms must be 0 or greater") {
		t.Fatalf("parseEventMetadata() error = %v, want negative duration error", err)
	}
}

func TestBuildS3MetadataIncludesTrackFields(t *testing.T) {
	firstSeenAt, _ := time.Parse(time.RFC3339Nano, "2026-08-06T23:41:12.345+09:00")
	lastSeenAt, _ := time.Parse(time.RFC3339Nano, "2026-08-06T23:41:14.106+09:00")

	metadata := buildS3Metadata(eventMetadata{
		FirstSeenAt: firstSeenAt,
		LastSeenAt:  lastSeenAt,
		DurationMS:  1761,
	})

	if metadata["first-seen-at"] != "2026-08-06T23:41:12.345+09:00" {
		t.Fatalf("first-seen-at = %q", metadata["first-seen-at"])
	}
	if metadata["last-seen-at"] != "2026-08-06T23:41:14.106+09:00" {
		t.Fatalf("last-seen-at = %q", metadata["last-seen-at"])
	}
	if metadata["duration-ms"] != "1761" {
		t.Fatalf("duration-ms = %q", metadata["duration-ms"])
	}
}
