package model

import (
	"strings"
	"testing"
)

func TestDecodeFlatIoTMessageAndResolve(t *testing.T) {
	body := `{
      "deviceId":"JIRI-CAM-01",
      "temperatureC":23.5,
      "humidityPercent":61.2,
      "latitude":37.5665,
      "longitude":126.9780,
      "batteryPercent":87,
      "capturedAt":"2026-07-31T12:57:00+09:00"
    }`
	batch, err := DecodeMessage(body)
	if err != nil {
		t.Fatal(err)
	}
	batch, samples, err := Resolve(batch)
	if err != nil {
		t.Fatal(err)
	}
	if batch.DeviceID != "JIRI-CAM-01" {
		t.Fatalf("device=%q", batch.DeviceID)
	}
	if len(samples) != 1 {
		t.Fatalf("samples=%d", len(samples))
	}
	if got := samples[0].TelemetryID.String(); got != "f5678942-ea0e-5002-b445-d1ed476c462a" {
		t.Fatalf("telemetry id=%s", got)
	}
	if got := batch.BatchID.String(); got != "bb2d4798-f53e-5526-a406-beb064daacc6" {
		t.Fatalf("batch id=%s", got)
	}
	if !strings.Contains(samples[0].PayloadJSON, `"temperature_c":23.5`) {
		t.Fatalf("payload=%s", samples[0].PayloadJSON)
	}
}

func TestDecodeExistingBatchContract(t *testing.T) {
	body := `{
      "device_id":"JIRI-ROBOT-01",
      "schema_version":1,
      "samples":[{
        "sequence":12,
        "captured_at":"2026-08-05T16:00:00+09:00",
        "location":{"latitude":35.1,"longitude":127.2,"altitude_m":null,"accuracy_m":2.5,"heading_deg":90},
        "power":{"battery_percent":82.5,"battery_voltage":12.1}
      }]
    }`
	batch, err := DecodeMessage(body)
	if err != nil {
		t.Fatal(err)
	}
	if _, _, err := Resolve(batch); err != nil {
		t.Fatal(err)
	}
}

func TestRejectUnknownAndInvalidValues(t *testing.T) {
	if _, err := DecodeMessage(`{"deviceId":"D","capturedAt":"2026-08-05T00:00:00Z","batteryPercent":101}`); err != nil {
		// Decode succeeds; validation happens in Resolve.
	}
	batch, err := DecodeMessage(`{"deviceId":"D","capturedAt":"2026-08-05T00:00:00Z","batteryPercent":101}`)
	if err != nil {
		t.Fatal(err)
	}
	if _, _, err := Resolve(batch); err == nil {
		t.Fatal("expected battery range validation error")
	}
	if _, err := DecodeMessage(`{"deviceId":"D","capturedAt":"2026-08-05T00:00:00Z","batteryPercent":50,"unexpected":1}`); err == nil {
		t.Fatal("expected unknown field error")
	}
}

func TestJSONEquivalentIgnoresObjectOrderAndNumericLexicalForm(t *testing.T) {
	if !JSONEquivalent(`{"a":1.0,"b":2}`, `{"b":2.0,"a":1}`) {
		t.Fatal("expected equivalent JSON")
	}
}

func TestPythonTimestampCompatibilityForIDsAndPayload(t *testing.T) {
	batch, err := DecodeMessage(`{"deviceId":"D","capturedAt":"2026-08-05T07:00:00.123456789Z","batteryPercent":50}`)
	if err != nil {
		t.Fatal(err)
	}
	_, samples, err := Resolve(batch)
	if err != nil {
		t.Fatal(err)
	}
	if got := samples[0].TelemetryID.String(); got != "d5e631f3-497d-5168-bf76-603137186371" {
		t.Fatalf("id=%s", got)
	}
	if !strings.Contains(samples[0].PayloadJSON, `"captured_at":"2026-08-05T07:00:00.123456Z"`) {
		t.Fatalf("payload=%s", samples[0].PayloadJSON)
	}
}
