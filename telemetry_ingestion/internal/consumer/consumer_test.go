package consumer

import (
	"context"
	"io"
	"log/slog"
	"testing"
	"time"

	"waildscope/telemetry-ingestion/internal/config"
	"waildscope/telemetry-ingestion/internal/health"
	"waildscope/telemetry-ingestion/internal/model"
	"waildscope/telemetry-ingestion/internal/repository"
	"waildscope/telemetry-ingestion/internal/sqsclient"
)

type fakeQueue struct {
	messages []sqsclient.Message
	deleted  []string
}

func (f *fakeQueue) Receive(context.Context, int, time.Duration, time.Duration) ([]sqsclient.Message, error) {
	messages := f.messages
	f.messages = nil
	return messages, nil
}
func (f *fakeQueue) Delete(_ context.Context, receipt string) error {
	f.deleted = append(f.deleted, receipt)
	return nil
}

type fakeRepo struct{}

func (fakeRepo) Ping(context.Context) error { return nil }
func (fakeRepo) Ingest(_ context.Context, batch model.Batch, samples []model.ResolvedSample) (repository.InsertResult, error) {
	return repository.InsertResult{BatchID: batch.BatchID, AcceptedCount: len(samples)}, nil
}

func TestPollDeletesOnlySuccessfulMessages(t *testing.T) {
	queue := &fakeQueue{messages: []sqsclient.Message{
		{MessageID: "ok", ReceiptHandle: "rh-ok", Body: `{"deviceId":"D","capturedAt":"2026-08-05T00:00:00Z","batteryPercent":50}`},
		{MessageID: "bad", ReceiptHandle: "rh-bad", Body: `not-json`},
	}}
	cfg := config.Config{SQSMaxMessages: 10, SQSWaitTime: 0, SQSVisibilityTime: time.Minute}
	service := New(queue, fakeRepo{}, cfg, health.NewState(time.Minute), slog.New(slog.NewTextHandler(io.Discard, nil)))
	if err := service.pollOnce(context.Background()); err != nil {
		t.Fatal(err)
	}
	if len(queue.deleted) != 1 || queue.deleted[0] != "rh-ok" {
		t.Fatalf("deleted=%v", queue.deleted)
	}
}
