package model

import (
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"math"
	"strings"
	"time"

	"waildscope/telemetry-ingestion/internal/uuidx"
)

var (
	TelemetryNamespace = uuidx.MustParse("7d9a4248-c00e-4c19-ab43-1966129b7f1b")
	BatchNamespace     = uuidx.MustParse("9ef2bf5e-e72b-41a0-822c-9a3021246538")
)

type Vector3 struct {
	X float64 `json:"x"`
	Y float64 `json:"y"`
	Z float64 `json:"z"`
}
type Location struct {
	Latitude   float64  `json:"latitude"`
	Longitude  float64  `json:"longitude"`
	AltitudeM  *float64 `json:"altitude_m"`
	AccuracyM  *float64 `json:"accuracy_m"`
	HeadingDeg *float64 `json:"heading_deg"`
}
type IMU struct {
	AccelerationMPS2   *Vector3 `json:"acceleration_mps2"`
	AngularVelocityDPS *Vector3 `json:"angular_velocity_dps"`
	MagneticFieldUT    *Vector3 `json:"magnetic_field_ut"`
}
type Orientation struct {
	RollDeg  *float64 `json:"roll_deg"`
	PitchDeg *float64 `json:"pitch_deg"`
	YawDeg   *float64 `json:"yaw_deg"`
	SlopeDeg *float64 `json:"slope_deg"`
}
type Motion struct {
	SpeedMPS               *float64 `json:"speed_mps"`
	LinearAccelerationMPS2 *float64 `json:"linear_acceleration_mps2"`
	DistanceM              *float64 `json:"distance_m"`
	MotionState            string   `json:"motion_state"`
}
type Environment struct {
	TemperatureC    *float64 `json:"temperature_c"`
	HumidityPercent *float64 `json:"humidity_percent"`
}
type Power struct {
	BatteryPercent *float64 `json:"battery_percent"`
	BatteryVoltage *float64 `json:"battery_voltage"`
}
type System struct {
	CPUTemperatureC   *float64 `json:"cpu_temperature_c"`
	SignalStrengthDBM *float64 `json:"signal_strength_dbm"`
	SensorStatus      string   `json:"sensor_status"`
}

type Sample struct {
	TelemetryID uuidx.UUID
	Sequence    uint64
	CapturedAt  time.Time
	Location    *Location
	IMU         *IMU
	Orientation *Orientation
	Motion      *Motion
	Environment *Environment
	Power       *Power
	System      *System
}

type Batch struct {
	BatchID       uuidx.UUID
	SchemaVersion uint64
	DeviceID      string
	Samples       []Sample
}
type ResolvedSample struct {
	TelemetryID uuidx.UUID
	Sample      Sample
	PayloadJSON string
}

func DecodeMessage(body string) (Batch, error) {
	body = strings.TrimSpace(body)
	if body == "" {
		return Batch{}, errors.New("empty message body")
	}
	var root map[string]json.RawMessage
	if err := json.Unmarshal([]byte(body), &root); err != nil {
		return Batch{}, fmt.Errorf("message body is not valid JSON: %w", err)
	}
	if rawMessage, ok := root["Message"]; ok {
		var inner string
		if err := json.Unmarshal(rawMessage, &inner); err == nil && strings.HasPrefix(strings.TrimSpace(inner), "{") {
			return DecodeMessage(inner)
		}
	}
	if _, ok := root["samples"]; ok {
		return decodeBatch(root)
	}
	if _, ok := root["device_id"]; ok {
		if _, captured := root["captured_at"]; !captured {
			return decodeBatch(root)
		}
	}
	return decodeFlat(root)
}

func Resolve(batch Batch) (Batch, []ResolvedSample, error) {
	if err := ValidateBatch(batch); err != nil {
		return Batch{}, nil, err
	}
	resolved := make([]ResolvedSample, 0, len(batch.Samples))
	for _, sample := range batch.Samples {
		if sample.TelemetryID.IsNil() {
			sample.TelemetryID = uuidx.NewV5(TelemetryNamespace, fmt.Sprintf("%s:%d:%s", batch.DeviceID, sample.Sequence, pythonISOFormat(sample.CapturedAt)))
		}
		payload, err := canonicalPayload(sample)
		if err != nil {
			return Batch{}, nil, fmt.Errorf("canonicalize telemetry %s: %w", sample.TelemetryID.String(), err)
		}
		resolved = append(resolved, ResolvedSample{TelemetryID: sample.TelemetryID, Sample: sample, PayloadJSON: payload})
	}
	if batch.BatchID.IsNil() {
		ids := make([]string, 0, len(resolved))
		for _, item := range resolved {
			ids = append(ids, item.TelemetryID.String())
		}
		batch.BatchID = uuidx.NewV5(BatchNamespace, batch.DeviceID+":"+strings.Join(ids, ","))
	}
	batch.Samples = make([]Sample, len(resolved))
	for i := range resolved {
		batch.Samples[i] = resolved[i].Sample
	}
	return batch, resolved, nil
}

func ValidateBatch(batch Batch) error {
	var errs []error
	if strings.TrimSpace(batch.DeviceID) == "" || len(batch.DeviceID) > 128 {
		errs = append(errs, errors.New("device_id must contain 1-128 characters"))
	}
	if batch.SchemaVersion < 1 {
		errs = append(errs, errors.New("schema_version must be at least 1"))
	}
	if len(batch.Samples) == 0 || len(batch.Samples) > 300 {
		errs = append(errs, errors.New("samples must contain 1-300 items"))
	}
	for i, sample := range batch.Samples {
		if err := validateSample(sample); err != nil {
			errs = append(errs, fmt.Errorf("samples[%d]: %w", i, err))
		}
	}
	return errors.Join(errs...)
}

func validateSample(s Sample) error {
	var errs []error
	if s.CapturedAt.IsZero() {
		errs = append(errs, errors.New("captured_at is required and must include a timezone"))
	}
	if s.Location == nil && s.IMU == nil && s.Orientation == nil && s.Motion == nil && s.Environment == nil && s.Power == nil && s.System == nil {
		errs = append(errs, errors.New("at least one telemetry measurement group is required"))
	}
	if s.Location != nil {
		if !between(s.Location.Latitude, -90, 90) {
			errs = append(errs, errors.New("location.latitude must be between -90 and 90"))
		}
		if !between(s.Location.Longitude, -180, 180) {
			errs = append(errs, errors.New("location.longitude must be between -180 and 180"))
		}
		if s.Location.AccuracyM != nil && *s.Location.AccuracyM < 0 {
			errs = append(errs, errors.New("location.accuracy_m must be non-negative"))
		}
		if s.Location.HeadingDeg != nil && !betweenExclusiveUpper(*s.Location.HeadingDeg, 0, 360) {
			errs = append(errs, errors.New("location.heading_deg must be in [0, 360)"))
		}
	}
	if s.Orientation != nil {
		validateRangePtr(&errs, "orientation.roll_deg", s.Orientation.RollDeg, -180, 180)
		validateRangePtr(&errs, "orientation.pitch_deg", s.Orientation.PitchDeg, -90, 90)
		if s.Orientation.YawDeg != nil && !betweenExclusiveUpper(*s.Orientation.YawDeg, 0, 360) {
			errs = append(errs, errors.New("orientation.yaw_deg must be in [0, 360)"))
		}
		validateRangePtr(&errs, "orientation.slope_deg", s.Orientation.SlopeDeg, 0, 90)
	}
	if s.Motion != nil {
		validateNonNegativePtr(&errs, "motion.speed_mps", s.Motion.SpeedMPS)
		validateNonNegativePtr(&errs, "motion.distance_m", s.Motion.DistanceM)
		switch s.Motion.MotionState {
		case "STOPPED", "MOVING", "TURNING", "UNKNOWN":
		default:
			errs = append(errs, errors.New("motion.motion_state must be STOPPED, MOVING, TURNING, or UNKNOWN"))
		}
	}
	if s.Environment != nil {
		validateRangePtr(&errs, "environment.temperature_c", s.Environment.TemperatureC, -50, 100)
		validateRangePtr(&errs, "environment.humidity_percent", s.Environment.HumidityPercent, 0, 100)
	}
	if s.Power != nil {
		validateRangePtr(&errs, "power.battery_percent", s.Power.BatteryPercent, 0, 100)
		validateNonNegativePtr(&errs, "power.battery_voltage", s.Power.BatteryVoltage)
	}
	if s.System != nil {
		validateRangePtr(&errs, "system.cpu_temperature_c", s.System.CPUTemperatureC, -40, 150)
		validateRangePtr(&errs, "system.signal_strength_dbm", s.System.SignalStrengthDBM, -200, 0)
		switch s.System.SensorStatus {
		case "NORMAL", "WARNING", "CRITICAL", "UNKNOWN":
		default:
			errs = append(errs, errors.New("system.sensor_status must be NORMAL, WARNING, CRITICAL, or UNKNOWN"))
		}
	}
	return errors.Join(errs...)
}

func canonicalPayload(s Sample) (string, error) {
	value := map[string]any{"captured_at": pydanticJSONTime(s.CapturedAt), "environment": s.Environment, "imu": s.IMU, "location": s.Location, "motion": s.Motion, "orientation": s.Orientation, "power": s.Power, "sequence": s.Sequence, "system": s.System, "telemetry_id": s.TelemetryID.String()}
	encoded, err := json.Marshal(value)
	if err != nil {
		return "", err
	}
	return string(encoded), nil
}

func pythonISOFormat(value time.Time) string {
	value = value.Truncate(time.Microsecond)
	base := value.Format("2006-01-02T15:04:05")
	if value.Nanosecond() != 0 {
		base += fmt.Sprintf(".%06d", value.Nanosecond()/1000)
	}
	_, offset := value.Zone()
	sign := "+"
	if offset < 0 {
		sign = "-"
		offset = -offset
	}
	return fmt.Sprintf("%s%s%02d:%02d", base, sign, offset/3600, (offset%3600)/60)
}

func pydanticJSONTime(value time.Time) string {
	value = value.Truncate(time.Microsecond)
	base := value.Format("2006-01-02T15:04:05")
	if value.Nanosecond() != 0 {
		base += fmt.Sprintf(".%06d", value.Nanosecond()/1000)
	}
	_, offset := value.Zone()
	if offset == 0 {
		return base + "Z"
	}
	sign := "+"
	if offset < 0 {
		sign = "-"
		offset = -offset
	}
	return fmt.Sprintf("%s%s%02d:%02d", base, sign, offset/3600, (offset%3600)/60)
}

func JSONEquivalent(left, right string) bool {
	var a, b any
	if json.Unmarshal([]byte(left), &a) != nil || json.Unmarshal([]byte(right), &b) != nil {
		return left == right
	}
	normalizedA, errA := json.Marshal(a)
	normalizedB, errB := json.Marshal(b)
	return errA == nil && errB == nil && bytes.Equal(normalizedA, normalizedB)
}
func between(v, low, high float64) bool {
	return !math.IsNaN(v) && !math.IsInf(v, 0) && v >= low && v <= high
}
func betweenExclusiveUpper(v, low, high float64) bool {
	return !math.IsNaN(v) && !math.IsInf(v, 0) && v >= low && v < high
}
func validateRangePtr(errs *[]error, name string, value *float64, low, high float64) {
	if value != nil && !between(*value, low, high) {
		*errs = append(*errs, fmt.Errorf("%s must be between %g and %g", name, low, high))
	}
}
func validateNonNegativePtr(errs *[]error, name string, value *float64) {
	if value != nil && (math.IsNaN(*value) || math.IsInf(*value, 0) || *value < 0) {
		*errs = append(*errs, fmt.Errorf("%s must be non-negative", name))
	}
}
