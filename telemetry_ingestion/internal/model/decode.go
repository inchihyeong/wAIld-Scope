package model

import (
	"encoding/json"
	"errors"
	"fmt"
	"strings"
	"time"

	"waildscope/telemetry-ingestion/internal/uuidx"
)

type batchDTO struct {
	BatchID       *string     `json:"batch_id"`
	SchemaVersion *uint64     `json:"schema_version"`
	DeviceID      string      `json:"device_id"`
	Samples       []sampleDTO `json:"samples"`
}

type sampleDTO struct {
	TelemetryID *string      `json:"telemetry_id"`
	Sequence    *uint64      `json:"sequence"`
	CapturedAt  string       `json:"captured_at"`
	Location    *Location    `json:"location"`
	IMU         *IMU         `json:"imu"`
	Orientation *Orientation `json:"orientation"`
	Motion      *Motion      `json:"motion"`
	Environment *Environment `json:"environment"`
	Power       *Power       `json:"power"`
	System      *System      `json:"system"`
}

func decodeBatch(root map[string]json.RawMessage) (Batch, error) {
	normalized := normalizeObjectKeys(root)
	raw, err := json.Marshal(normalized)
	if err != nil {
		return Batch{}, err
	}
	var dto batchDTO
	decoder := json.NewDecoder(strings.NewReader(string(raw)))
	decoder.DisallowUnknownFields()
	if err := decoder.Decode(&dto); err != nil {
		return Batch{}, fmt.Errorf("invalid telemetry batch: %w", err)
	}
	batch := Batch{DeviceID: dto.DeviceID, SchemaVersion: 1}
	if dto.SchemaVersion != nil {
		batch.SchemaVersion = *dto.SchemaVersion
	}
	if dto.BatchID != nil && *dto.BatchID != "" {
		parsed, err := uuidx.Parse(*dto.BatchID)
		if err != nil {
			return Batch{}, fmt.Errorf("batch_id is not a UUID: %w", err)
		}
		batch.BatchID = parsed
	}
	batch.Samples = make([]Sample, 0, len(dto.Samples))
	for i, item := range dto.Samples {
		sample, err := dtoToSample(item)
		if err != nil {
			return Batch{}, fmt.Errorf("samples[%d]: %w", i, err)
		}
		batch.Samples = append(batch.Samples, sample)
	}
	return batch, nil
}

func decodeFlat(root map[string]json.RawMessage) (Batch, error) {
	values := normalizeFlatKeys(root)
	allowed := map[string]bool{
		"schema_version": true, "batch_id": true, "telemetry_id": true, "device_id": true, "sequence": true, "captured_at": true,
		"latitude": true, "longitude": true, "altitude_m": true, "accuracy_m": true, "heading_deg": true,
		"temperature_c": true, "humidity_percent": true, "battery_percent": true, "battery_voltage": true,
		"cpu_temperature_c": true, "signal_strength_dbm": true, "sensor_status": true,
		"speed_mps": true, "linear_acceleration_mps2": true, "distance_m": true, "motion_state": true,
		"roll_deg": true, "pitch_deg": true, "yaw_deg": true, "slope_deg": true,
		"acceleration_x_mps2": true, "acceleration_y_mps2": true, "acceleration_z_mps2": true,
		"angular_velocity_x_dps": true, "angular_velocity_y_dps": true, "angular_velocity_z_dps": true,
		"magnetic_field_x_ut": true, "magnetic_field_y_ut": true, "magnetic_field_z_ut": true,
	}
	for key := range values {
		if !allowed[key] {
			return Batch{}, fmt.Errorf("unknown flat telemetry field %q", key)
		}
	}
	deviceID, err := requiredString(values, "device_id")
	if err != nil {
		return Batch{}, err
	}
	capturedAt, err := requiredString(values, "captured_at")
	if err != nil {
		return Batch{}, err
	}
	sequence, err := optionalUint64(values, "sequence", 0)
	if err != nil {
		return Batch{}, err
	}
	dto := sampleDTO{Sequence: &sequence, CapturedAt: capturedAt}
	if raw, ok := values["telemetry_id"]; ok {
		var text string
		if err := json.Unmarshal(raw, &text); err != nil {
			return Batch{}, errors.New("telemetry_id must be a UUID string")
		}
		dto.TelemetryID = &text
	}

	latitude, hasLat, err := optionalFloat(values, "latitude")
	if err != nil {
		return Batch{}, err
	}
	longitude, hasLng, err := optionalFloat(values, "longitude")
	if err != nil {
		return Batch{}, err
	}
	if hasLat != hasLng {
		return Batch{}, errors.New("latitude and longitude must be supplied together")
	}
	if hasLat {
		altitude, _, err := optionalFloatPtr(values, "altitude_m")
		if err != nil {
			return Batch{}, err
		}
		accuracy, _, err := optionalFloatPtr(values, "accuracy_m")
		if err != nil {
			return Batch{}, err
		}
		heading, _, err := optionalFloatPtr(values, "heading_deg")
		if err != nil {
			return Batch{}, err
		}
		dto.Location = &Location{Latitude: latitude, Longitude: longitude, AltitudeM: altitude, AccuracyM: accuracy, HeadingDeg: heading}
	}

	temp, hasTemp, err := optionalFloatPtr(values, "temperature_c")
	if err != nil {
		return Batch{}, err
	}
	humidity, hasHumidity, err := optionalFloatPtr(values, "humidity_percent")
	if err != nil {
		return Batch{}, err
	}
	if hasTemp || hasHumidity {
		dto.Environment = &Environment{TemperatureC: temp, HumidityPercent: humidity}
	}
	battery, hasBattery, err := optionalFloatPtr(values, "battery_percent")
	if err != nil {
		return Batch{}, err
	}
	voltage, hasVoltage, err := optionalFloatPtr(values, "battery_voltage")
	if err != nil {
		return Batch{}, err
	}
	if hasBattery || hasVoltage {
		dto.Power = &Power{BatteryPercent: battery, BatteryVoltage: voltage}
	}
	cpu, hasCPU, err := optionalFloatPtr(values, "cpu_temperature_c")
	if err != nil {
		return Batch{}, err
	}
	signal, hasSignal, err := optionalFloatPtr(values, "signal_strength_dbm")
	if err != nil {
		return Batch{}, err
	}
	status, hasStatus, err := optionalString(values, "sensor_status")
	if err != nil {
		return Batch{}, err
	}
	if hasCPU || hasSignal || hasStatus {
		if !hasStatus {
			status = "UNKNOWN"
		}
		dto.System = &System{CPUTemperatureC: cpu, SignalStrengthDBM: signal, SensorStatus: strings.ToUpper(status)}
	}
	speed, hasSpeed, err := optionalFloatPtr(values, "speed_mps")
	if err != nil {
		return Batch{}, err
	}
	linear, hasLinear, err := optionalFloatPtr(values, "linear_acceleration_mps2")
	if err != nil {
		return Batch{}, err
	}
	distance, hasDistance, err := optionalFloatPtr(values, "distance_m")
	if err != nil {
		return Batch{}, err
	}
	motionState, hasMotion, err := optionalString(values, "motion_state")
	if err != nil {
		return Batch{}, err
	}
	if hasSpeed || hasLinear || hasDistance || hasMotion {
		if !hasMotion {
			motionState = "UNKNOWN"
		}
		dto.Motion = &Motion{SpeedMPS: speed, LinearAccelerationMPS2: linear, DistanceM: distance, MotionState: strings.ToUpper(motionState)}
	}
	roll, hasRoll, err := optionalFloatPtr(values, "roll_deg")
	if err != nil {
		return Batch{}, err
	}
	pitch, hasPitch, err := optionalFloatPtr(values, "pitch_deg")
	if err != nil {
		return Batch{}, err
	}
	yaw, hasYaw, err := optionalFloatPtr(values, "yaw_deg")
	if err != nil {
		return Batch{}, err
	}
	slope, hasSlope, err := optionalFloatPtr(values, "slope_deg")
	if err != nil {
		return Batch{}, err
	}
	if hasRoll || hasPitch || hasYaw || hasSlope {
		dto.Orientation = &Orientation{RollDeg: roll, PitchDeg: pitch, YawDeg: yaw, SlopeDeg: slope}
	}
	acceleration, hasAcceleration, err := vectorFromFlat(values, "acceleration_x_mps2", "acceleration_y_mps2", "acceleration_z_mps2")
	if err != nil {
		return Batch{}, err
	}
	angular, hasAngular, err := vectorFromFlat(values, "angular_velocity_x_dps", "angular_velocity_y_dps", "angular_velocity_z_dps")
	if err != nil {
		return Batch{}, err
	}
	magnetic, hasMagnetic, err := vectorFromFlat(values, "magnetic_field_x_ut", "magnetic_field_y_ut", "magnetic_field_z_ut")
	if err != nil {
		return Batch{}, err
	}
	if hasAcceleration || hasAngular || hasMagnetic {
		dto.IMU = &IMU{AccelerationMPS2: acceleration, AngularVelocityDPS: angular, MagneticFieldUT: magnetic}
	}

	sample, err := dtoToSample(dto)
	if err != nil {
		return Batch{}, err
	}
	batch := Batch{DeviceID: deviceID, SchemaVersion: 1, Samples: []Sample{sample}}
	if schemaVersion, err := optionalUint64(values, "schema_version", 1); err != nil {
		return Batch{}, err
	} else {
		batch.SchemaVersion = schemaVersion
	}
	if raw, ok := values["batch_id"]; ok {
		var text string
		if err := json.Unmarshal(raw, &text); err != nil {
			return Batch{}, errors.New("batch_id must be a UUID string")
		}
		parsed, err := uuidx.Parse(text)
		if err != nil {
			return Batch{}, fmt.Errorf("batch_id is not a UUID: %w", err)
		}
		batch.BatchID = parsed
	}
	return batch, nil
}

func dtoToSample(dto sampleDTO) (Sample, error) {
	if dto.Sequence == nil {
		return Sample{}, errors.New("sequence is required")
	}
	capturedAt, err := time.Parse(time.RFC3339Nano, dto.CapturedAt)
	if err != nil {
		return Sample{}, fmt.Errorf("captured_at must be RFC3339 with timezone: %w", err)
	}
	sample := Sample{Sequence: *dto.Sequence, CapturedAt: capturedAt, Location: dto.Location, IMU: dto.IMU, Orientation: dto.Orientation, Motion: dto.Motion, Environment: dto.Environment, Power: dto.Power, System: dto.System}
	if sample.Motion != nil && sample.Motion.MotionState == "" {
		sample.Motion.MotionState = "UNKNOWN"
	}
	if sample.System != nil && sample.System.SensorStatus == "" {
		sample.System.SensorStatus = "UNKNOWN"
	}
	if dto.TelemetryID != nil && *dto.TelemetryID != "" {
		parsed, err := uuidx.Parse(*dto.TelemetryID)
		if err != nil {
			return Sample{}, fmt.Errorf("telemetry_id is not a UUID: %w", err)
		}
		sample.TelemetryID = parsed
	}
	return sample, nil
}

func normalizeObjectKeys(input map[string]json.RawMessage) map[string]json.RawMessage {
	output := make(map[string]json.RawMessage, len(input))
	for key, value := range input {
		normalized := aliasKey(key)
		if normalized == "samples" {
			var samples []map[string]json.RawMessage
			if json.Unmarshal(value, &samples) == nil {
				normalizedSamples := make([]map[string]json.RawMessage, 0, len(samples))
				for _, sample := range samples {
					normalizedSamples = append(normalizedSamples, normalizeNestedSample(sample))
				}
				value, _ = json.Marshal(normalizedSamples)
			}
		}
		output[normalized] = value
	}
	return output
}
func normalizeNestedSample(input map[string]json.RawMessage) map[string]json.RawMessage {
	output := make(map[string]json.RawMessage, len(input))
	for key, value := range input {
		normalized := aliasKey(key)
		if normalized == "location" || normalized == "imu" || normalized == "orientation" || normalized == "motion" || normalized == "environment" || normalized == "power" || normalized == "system" {
			var nested map[string]json.RawMessage
			if json.Unmarshal(value, &nested) == nil {
				mapped := make(map[string]json.RawMessage, len(nested))
				for nestedKey, nestedValue := range nested {
					mapped[aliasKey(nestedKey)] = nestedValue
				}
				value, _ = json.Marshal(mapped)
			}
		}
		output[normalized] = value
	}
	return output
}
func normalizeFlatKeys(input map[string]json.RawMessage) map[string]json.RawMessage {
	output := make(map[string]json.RawMessage, len(input))
	for key, value := range input {
		output[aliasKey(key)] = value
	}
	return output
}
func aliasKey(key string) string {
	aliases := map[string]string{
		"batchId": "batch_id", "schemaVersion": "schema_version", "deviceId": "device_id", "telemetryId": "telemetry_id", "capturedAt": "captured_at",
		"altitudeM": "altitude_m", "accuracyM": "accuracy_m", "locationAccuracyM": "accuracy_m", "headingDeg": "heading_deg", "temperatureC": "temperature_c", "humidityPercent": "humidity_percent", "batteryPercent": "battery_percent", "batteryVoltage": "battery_voltage", "cpuTemperatureC": "cpu_temperature_c", "signalStrengthDbm": "signal_strength_dbm", "sensorStatus": "sensor_status", "speedMps": "speed_mps", "linearAccelerationMps2": "linear_acceleration_mps2", "distanceM": "distance_m", "motionState": "motion_state", "rollDeg": "roll_deg", "pitchDeg": "pitch_deg", "yawDeg": "yaw_deg", "slopeDeg": "slope_deg", "accelerationMps2": "acceleration_mps2", "angularVelocityDps": "angular_velocity_dps", "magneticFieldUt": "magnetic_field_ut", "accelerationXMps2": "acceleration_x_mps2", "accelerationYMps2": "acceleration_y_mps2", "accelerationZMps2": "acceleration_z_mps2", "angularVelocityXDps": "angular_velocity_x_dps", "angularVelocityYDps": "angular_velocity_y_dps", "angularVelocityZDps": "angular_velocity_z_dps", "magneticFieldXUt": "magnetic_field_x_ut", "magneticFieldYUt": "magnetic_field_y_ut", "magneticFieldZUt": "magnetic_field_z_ut"}
	if value, ok := aliases[key]; ok {
		return value
	}
	return key
}
func requiredString(values map[string]json.RawMessage, key string) (string, error) {
	raw, ok := values[key]
	if !ok {
		return "", fmt.Errorf("%s is required", key)
	}
	var value string
	if err := json.Unmarshal(raw, &value); err != nil || strings.TrimSpace(value) == "" {
		return "", fmt.Errorf("%s must be a non-empty string", key)
	}
	return value, nil
}
func optionalString(values map[string]json.RawMessage, key string) (string, bool, error) {
	raw, ok := values[key]
	if !ok || string(raw) == "null" {
		return "", false, nil
	}
	var value string
	if err := json.Unmarshal(raw, &value); err != nil {
		return "", false, fmt.Errorf("%s must be a string", key)
	}
	return value, true, nil
}
func optionalUint64(values map[string]json.RawMessage, key string, fallback uint64) (uint64, error) {
	raw, ok := values[key]
	if !ok || string(raw) == "null" {
		return fallback, nil
	}
	var value uint64
	if err := json.Unmarshal(raw, &value); err != nil {
		return 0, fmt.Errorf("%s must be a non-negative integer", key)
	}
	return value, nil
}
func optionalFloat(values map[string]json.RawMessage, key string) (float64, bool, error) {
	raw, ok := values[key]
	if !ok || string(raw) == "null" {
		return 0, false, nil
	}
	var value float64
	if err := json.Unmarshal(raw, &value); err != nil {
		return 0, false, fmt.Errorf("%s must be a number", key)
	}
	return value, true, nil
}
func optionalFloatPtr(values map[string]json.RawMessage, key string) (*float64, bool, error) {
	value, ok, err := optionalFloat(values, key)
	if err != nil || !ok {
		return nil, ok, err
	}
	return &value, true, nil
}
func vectorFromFlat(values map[string]json.RawMessage, xKey, yKey, zKey string) (*Vector3, bool, error) {
	x, hx, err := optionalFloat(values, xKey)
	if err != nil {
		return nil, false, err
	}
	y, hy, err := optionalFloat(values, yKey)
	if err != nil {
		return nil, false, err
	}
	z, hz, err := optionalFloat(values, zKey)
	if err != nil {
		return nil, false, err
	}
	if !hx && !hy && !hz {
		return nil, false, nil
	}
	if !(hx && hy && hz) {
		return nil, false, fmt.Errorf("%s, %s, and %s must be supplied together", xKey, yKey, zKey)
	}
	return &Vector3{X: x, Y: y, Z: z}, true, nil
}
