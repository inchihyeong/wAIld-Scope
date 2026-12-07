package consumer

import (
	"context"
	"fmt"
	"log/slog"
	"math/rand/v2"
	"strings"
	"time"

	"waildscope/telemetry-ingestion/internal/config"
	"waildscope/telemetry-ingestion/internal/health"
	"waildscope/telemetry-ingestion/internal/model"
	"waildscope/telemetry-ingestion/internal/repository"
	"waildscope/telemetry-ingestion/internal/sqsclient"
)

type Queue interface {
	Receive(context.Context, int, time.Duration, time.Duration) ([]sqsclient.Message, error)
	Delete(context.Context, string) error
}

type Repository interface {
	Ingest(context.Context, model.Batch, []model.ResolvedSample) (repository.InsertResult, error)
	Ping(context.Context) error
}

type Consumer struct {
	queue  Queue
	repo   Repository
	cfg    config.Config
	health *health.State
	logger *slog.Logger
}

func New(queue Queue, repo Repository, cfg config.Config, state *health.State, logger *slog.Logger) *Consumer {
	return &Consumer{queue: queue, repo: repo, cfg: cfg, health: state, logger: logger}
}

func (c *Consumer) Run(ctx context.Context) error {
	backoff := c.cfg.RetryMinBackoff
	for {
		if ctx.Err() != nil {
			return nil
		}
		err := c.pollOnce(ctx)
		if err == nil {
			backoff = c.cfg.RetryMinBackoff
			continue
		}
		if ctx.Err() != nil {
			return nil
		}
		delay := jitter(backoff)
		c.logger.Error("SQS poll failed", "error", err, "retry_in", delay.String())
		timer := time.NewTimer(delay)
		select {
		case <-ctx.Done():
			timer.Stop()
			return nil
		case <-timer.C:
		}
		backoff *= 2
		if backoff > c.cfg.RetryMaxBackoff {
			backoff = c.cfg.RetryMaxBackoff
		}
	}
}

func (c *Consumer) pollOnce(ctx context.Context) error {
	messages, err := c.queue.Receive(ctx, c.cfg.SQSMaxMessages, c.cfg.SQSWaitTime, c.cfg.SQSVisibilityTime)
	if err != nil {
		return fmt.Errorf("receive SQS messages: %w", err)
	}
	c.health.MarkSQSPoll()

	for _, message := range messages {
		if err := c.processMessage(ctx, message); err != nil {
			c.logger.Error("telemetry message processing failed; message was not deleted and will be retried or moved to DLQ",
				"message_id", message.MessageID,
				"receive_count", message.ReceiveCount,
				"error", err,
				"body_preview", preview(message.Body, 2048),
			)
			continue
		}
		if err := c.queue.Delete(ctx, message.ReceiptHandle); err != nil {
			return fmt.Errorf("delete processed SQS message %s: %w", message.MessageID, err)
		}
	}
	return nil
}

func (c *Consumer) processMessage(ctx context.Context, message sqsclient.Message) error {
	batch, err := model.DecodeMessage(message.Body)
	if err != nil {
		return fmt.Errorf("decode telemetry: %w", err)
	}
	batch, samples, err := model.Resolve(batch)
	if err != nil {
		return fmt.Errorf("validate telemetry: %w", err)
	}
	result, err := c.repo.Ingest(ctx, batch, samples)
	if err != nil {
		return fmt.Errorf("ingest telemetry: %w", err)
	}
	c.health.MarkDBPing()
	c.logger.Info("telemetry batch ingested",
		"message_id", message.MessageID,
		"batch_id", result.BatchID.String(),
		"device_id", batch.DeviceID,
		"accepted", result.AcceptedCount,
		"duplicates", result.DuplicateCount,
	)
	return nil
}

func (c *Consumer) RunDBProbe(ctx context.Context) {
	ticker := time.NewTicker(30 * time.Second)
	defer ticker.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
			probeCtx, cancel := context.WithTimeout(ctx, c.cfg.ClickHouseTimeout)
			err := c.repo.Ping(probeCtx)
			cancel()
			if err != nil {
				c.logger.Warn("ClickHouse readiness probe failed", "error", err)
				continue
			}
			c.health.MarkDBPing()
		}
	}
}

func jitter(base time.Duration) time.Duration {
	if base <= 0 {
		return time.Second
	}
	factor := 0.8 + rand.Float64()*0.4
	return time.Duration(float64(base) * factor)
}

func preview(value string, max int) string {
	value = strings.ReplaceAll(value, "\n", " ")
	if len(value) <= max {
		return value
	}
	return value[:max] + "..."
}
