package repository

import (
	"context"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"

	"waildscope/telemetry-ingestion/internal/config"
	"waildscope/telemetry-ingestion/internal/model"
)

func TestClickHouseHTTPIngest(t *testing.T) {
	var mu sync.Mutex
	queries := []string{}
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		username, password, ok := r.BasicAuth()
		if !ok || username != "telemetry" || password != "secret" {
			t.Errorf("bad basic auth")
		}
		body, _ := io.ReadAll(r.Body)
		text := string(body)
		mu.Lock()
		queries = append(queries, text)
		mu.Unlock()
		if strings.Contains(text, "FORMAT JSONEachRow") && strings.Contains(text, "SELECT") {
			return
		}
		w.WriteHeader(http.StatusOK)
	}))
	defer server.Close()

	cfg := config.Config{
		ClickHouseBaseURL: server.URL, ClickHouseDatabase: "core_ai", ClickHouseTable: "bronze_robot_telemetry_events",
		ClickHouseUsername: "telemetry", ClickHousePassword: "secret", ClickHouseTimeout: 5 * time.Second, ClickHouseAutoMigrate: true,
	}
	repo, err := Open(context.Background(), cfg)
	if err != nil {
		t.Fatal(err)
	}
	defer repo.Close()

	batch, err := model.DecodeMessage(`{"deviceId":"JIRI-CAM-01","capturedAt":"2026-08-05T16:00:00+09:00","temperatureC":21.5}`)
	if err != nil {
		t.Fatal(err)
	}
	batch, samples, err := model.Resolve(batch)
	if err != nil {
		t.Fatal(err)
	}
	result, err := repo.Ingest(context.Background(), batch, samples)
	if err != nil {
		t.Fatal(err)
	}
	if result.AcceptedCount != 1 {
		t.Fatalf("result=%+v", result)
	}

	mu.Lock()
	all := strings.Join(queries, "\n---\n")
	mu.Unlock()
	if !strings.Contains(all, "CREATE TABLE IF NOT EXISTS") {
		t.Fatal("missing migration query")
	}
	if !strings.Contains(all, "INSERT INTO `core_ai`.`bronze_robot_telemetry_events`") {
		t.Fatal("missing insert query")
	}
	if !strings.Contains(all, `\"temperature_c\":21.5`) {
		t.Fatalf("missing canonical payload; queries=%s", all)
	}
}
