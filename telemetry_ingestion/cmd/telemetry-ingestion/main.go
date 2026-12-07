package main

import (
	"context"
	"errors"
	"log/slog"
	"net/http"
	"os"
	"os/signal"
	"syscall"
	"time"

	"waildscope/telemetry-ingestion/internal/awscred"
	appconfig "waildscope/telemetry-ingestion/internal/config"
	"waildscope/telemetry-ingestion/internal/consumer"
	"waildscope/telemetry-ingestion/internal/health"
	"waildscope/telemetry-ingestion/internal/repository"
	"waildscope/telemetry-ingestion/internal/sqsclient"
)

func main() {
	cfg, err := appconfig.Load()
	if err != nil {
		fatal("invalid configuration", err)
	}
	logger := newLogger(cfg.LogLevel)
	slog.SetDefault(logger)

	rootCtx, stop := signal.NotifyContext(context.Background(), syscall.SIGINT, syscall.SIGTERM)
	defer stop()

	repo, err := repository.Open(rootCtx, cfg)
	if err != nil {
		fatal("ClickHouse initialization failed", err)
	}
	defer repo.Close()

	awsHTTPClient := &http.Client{Timeout: cfg.SQSWaitTime + 15*time.Second}
	credentials := awscred.NewProvider(&http.Client{Timeout: 3 * time.Second})
	queue, err := sqsclient.New(cfg.QueueURL, cfg.AWSRegion, awsHTTPClient, credentials)
	if err != nil {
		fatal("SQS initialization failed", err)
	}

	state := health.NewState(cfg.ReadinessMaxStale)
	service := consumer.New(queue, repo, cfg, state, logger)

	healthServer := &http.Server{
		Addr:              cfg.HealthAddr,
		Handler:           state.Handler(),
		ReadHeaderTimeout: 3 * time.Second,
	}
	go func() {
		logger.Info("health server started", "addr", cfg.HealthAddr)
		if err := healthServer.ListenAndServe(); err != nil && !errors.Is(err, http.ErrServerClosed) {
			logger.Error("health server stopped unexpectedly", "error", err)
			stop()
		}
	}()
	go service.RunDBProbe(rootCtx)

	logger.Info("telemetry ingestion started",
		"aws_region", cfg.AWSRegion,
		"queue_url", redactQueueURL(cfg.QueueURL),
		"clickhouse_url", cfg.ClickHouseBaseURL,
		"clickhouse_database", cfg.ClickHouseDatabase,
		"clickhouse_table", cfg.ClickHouseTable,
	)

	if err := service.Run(rootCtx); err != nil {
		logger.Error("consumer stopped", "error", err)
	}
	state.SetShuttingDown()

	shutdownCtx, cancel := context.WithTimeout(context.Background(), cfg.ShutdownGracePeriod)
	defer cancel()
	_ = healthServer.Shutdown(shutdownCtx)
	logger.Info("telemetry ingestion stopped")
}

func newLogger(levelText string) *slog.Logger {
	level := slog.LevelInfo
	switch levelText {
	case "debug":
		level = slog.LevelDebug
	case "warn", "warning":
		level = slog.LevelWarn
	case "error":
		level = slog.LevelError
	}
	return slog.New(slog.NewJSONHandler(os.Stdout, &slog.HandlerOptions{Level: level}))
}

func fatal(message string, err error) {
	slog.Error(message, "error", err)
	os.Exit(1)
}

func redactQueueURL(value string) string {
	if len(value) <= 32 {
		return value
	}
	return "..." + value[len(value)-32:]
}
