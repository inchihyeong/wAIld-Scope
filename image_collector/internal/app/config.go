package app

import (
	"fmt"
	"os"
	"strconv"
	"strings"
	"time"
)

type Config struct {
	Port           string
	AWSRegion      string
	S3Bucket       string
	S3Prefix       string
	MaxImageBytes  int64
	UploadTimeout  time.Duration
	ShutdownPeriod time.Duration
}

func LoadConfig() (Config, error) {
	maxImageBytes, err := envInt64("MAX_IMAGE_BYTES", 10*1024*1024)
	if err != nil {
		return Config{}, err
	}
	if maxImageBytes <= 0 {
		return Config{}, fmt.Errorf("MAX_IMAGE_BYTES must be greater than zero")
	}

	uploadTimeout, err := envDuration("UPLOAD_TIMEOUT", 30*time.Second)
	if err != nil {
		return Config{}, err
	}

	shutdownPeriod, err := envDuration("SHUTDOWN_PERIOD", 10*time.Second)
	if err != nil {
		return Config{}, err
	}

	cfg := Config{
		Port:           envString("PORT", "8080"),
		AWSRegion:      strings.TrimSpace(os.Getenv("AWS_REGION")),
		S3Bucket:       strings.TrimSpace(os.Getenv("S3_BUCKET")),
		S3Prefix:       strings.Trim(strings.TrimSpace(envString("S3_PREFIX", "events")), "/"),
		MaxImageBytes:  maxImageBytes,
		UploadTimeout:  uploadTimeout,
		ShutdownPeriod: shutdownPeriod,
	}

	if cfg.AWSRegion == "" {
		return Config{}, fmt.Errorf("AWS_REGION is required")
	}
	if cfg.S3Bucket == "" {
		return Config{}, fmt.Errorf("S3_BUCKET is required")
	}
	if cfg.Port == "" {
		return Config{}, fmt.Errorf("PORT must not be empty")
	}

	return cfg, nil
}

func envString(key, fallback string) string {
	value := strings.TrimSpace(os.Getenv(key))
	if value == "" {
		return fallback
	}
	return value
}

func envInt64(key string, fallback int64) (int64, error) {
	value := strings.TrimSpace(os.Getenv(key))
	if value == "" {
		return fallback, nil
	}

	parsed, err := strconv.ParseInt(value, 10, 64)
	if err != nil {
		return 0, fmt.Errorf("%s must be an integer: %w", key, err)
	}
	return parsed, nil
}

func envDuration(key string, fallback time.Duration) (time.Duration, error) {
	value := strings.TrimSpace(os.Getenv(key))
	if value == "" {
		return fallback, nil
	}

	parsed, err := time.ParseDuration(value)
	if err != nil {
		return 0, fmt.Errorf("%s must be a Go duration such as 30s: %w", key, err)
	}
	return parsed, nil
}
