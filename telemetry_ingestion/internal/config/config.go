package config

import (
	"errors"
	"fmt"
	"os"
	"strconv"
	"strings"
	"time"
)

type Config struct {
	AWSRegion string
	QueueURL  string

	SQSWaitTime       time.Duration
	SQSVisibilityTime time.Duration
	SQSMaxMessages    int
	RetryMinBackoff   time.Duration
	RetryMaxBackoff   time.Duration

	ClickHouseBaseURL       string
	ClickHouseDatabase      string
	ClickHouseUsername      string
	ClickHousePassword      string
	ClickHouseTLSSkipVerify bool
	ClickHouseCAFile        string
	ClickHouseTable         string
	ClickHouseAutoMigrate   bool
	ClickHouseTimeout       time.Duration

	HealthAddr          string
	ReadinessMaxStale   time.Duration
	ShutdownGracePeriod time.Duration
	LogLevel            string
}

func Load() (Config, error) {
	cfg := Config{
		AWSRegion:               getEnv("AWS_REGION", "ap-northeast-2"),
		QueueURL:                strings.TrimSpace(os.Getenv("TELEMETRY_QUEUE_URL")),
		SQSWaitTime:             secondsEnv("SQS_WAIT_TIME_SECONDS", 20),
		SQSVisibilityTime:       secondsEnv("SQS_VISIBILITY_TIMEOUT_SECONDS", 60),
		SQSMaxMessages:          intEnv("SQS_MAX_MESSAGES", 10),
		RetryMinBackoff:         secondsEnv("RETRY_MIN_BACKOFF_SECONDS", 1),
		RetryMaxBackoff:         secondsEnv("RETRY_MAX_BACKOFF_SECONDS", 60),
		ClickHouseBaseURL:       strings.TrimRight(strings.TrimSpace(os.Getenv("CLICKHOUSE_URL")), "/"),
		ClickHouseDatabase:      getEnv("CLICKHOUSE_DATABASE", "core_ai"),
		ClickHouseUsername:      getEnv("CLICKHOUSE_USERNAME", "default"),
		ClickHousePassword:      os.Getenv("CLICKHOUSE_PASSWORD"),
		ClickHouseTLSSkipVerify: boolEnv("CLICKHOUSE_TLS_SKIP_VERIFY", false),
		ClickHouseCAFile:        strings.TrimSpace(os.Getenv("CLICKHOUSE_CA_FILE")),
		ClickHouseTable:         getEnv("CLICKHOUSE_TABLE", "bronze_robot_telemetry_events"),
		ClickHouseAutoMigrate:   boolEnv("CLICKHOUSE_AUTO_MIGRATE", true),
		ClickHouseTimeout:       secondsEnv("CLICKHOUSE_TIMEOUT_SECONDS", 20),
		HealthAddr:              getEnv("HEALTH_ADDR", ":8080"),
		ReadinessMaxStale:       secondsEnv("READINESS_MAX_STALE_SECONDS", 90),
		ShutdownGracePeriod:     secondsEnv("SHUTDOWN_GRACE_PERIOD_SECONDS", 20),
		LogLevel:                strings.ToLower(getEnv("LOG_LEVEL", "info")),
	}
	if err := cfg.Validate(); err != nil {
		return Config{}, err
	}
	return cfg, nil
}

func (c Config) Validate() error {
	var errs []error
	if c.QueueURL == "" {
		errs = append(errs, errors.New("TELEMETRY_QUEUE_URL is required"))
	}
	if c.ClickHouseBaseURL == "" {
		errs = append(errs, errors.New("CLICKHOUSE_URL is required, e.g. https://host:8443"))
	}
	if !strings.HasPrefix(c.ClickHouseBaseURL, "https://") && !strings.HasPrefix(c.ClickHouseBaseURL, "http://") {
		errs = append(errs, errors.New("CLICKHOUSE_URL must start with http:// or https://"))
	}
	if c.SQSWaitTime < 0 || c.SQSWaitTime > 20*time.Second {
		errs = append(errs, errors.New("SQS_WAIT_TIME_SECONDS must be between 0 and 20"))
	}
	if c.SQSVisibilityTime <= 0 || c.SQSVisibilityTime > 12*time.Hour {
		errs = append(errs, errors.New("SQS_VISIBILITY_TIMEOUT_SECONDS must be between 1 and 43200"))
	}
	if c.SQSMaxMessages < 1 || c.SQSMaxMessages > 10 {
		errs = append(errs, errors.New("SQS_MAX_MESSAGES must be between 1 and 10"))
	}
	if c.RetryMinBackoff <= 0 || c.RetryMaxBackoff < c.RetryMinBackoff {
		errs = append(errs, errors.New("retry backoff settings are invalid"))
	}
	if c.ClickHouseDatabase == "" || c.ClickHouseTable == "" {
		errs = append(errs, errors.New("CLICKHOUSE_DATABASE and CLICKHOUSE_TABLE cannot be empty"))
	}
	if c.ClickHouseTimeout <= 0 {
		errs = append(errs, errors.New("CLICKHOUSE_TIMEOUT_SECONDS must be positive"))
	}
	if c.ReadinessMaxStale <= c.SQSWaitTime {
		errs = append(errs, errors.New("READINESS_MAX_STALE_SECONDS must exceed SQS_WAIT_TIME_SECONDS"))
	}
	if c.AWSRegion == "" {
		errs = append(errs, fmt.Errorf("AWS_REGION cannot be empty"))
	}
	return errors.Join(errs...)
}

func getEnv(key, fallback string) string {
	if value := strings.TrimSpace(os.Getenv(key)); value != "" {
		return value
	}
	return fallback
}
func boolEnv(key string, fallback bool) bool {
	value := strings.TrimSpace(os.Getenv(key))
	if value == "" {
		return fallback
	}
	parsed, err := strconv.ParseBool(value)
	if err != nil {
		return fallback
	}
	return parsed
}
func intEnv(key string, fallback int) int {
	value := strings.TrimSpace(os.Getenv(key))
	if value == "" {
		return fallback
	}
	parsed, err := strconv.Atoi(value)
	if err != nil {
		return fallback
	}
	return parsed
}
func secondsEnv(key string, fallback int) time.Duration {
	return time.Duration(intEnv(key, fallback)) * time.Second
}
