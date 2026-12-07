package repository

import (
	"bufio"
	"bytes"
	"context"
	"crypto/tls"
	"crypto/x509"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"regexp"
	"sort"
	"strings"
	"time"

	"waildscope/telemetry-ingestion/internal/config"
	"waildscope/telemetry-ingestion/internal/model"
	"waildscope/telemetry-ingestion/internal/uuidx"
)

var identifierPattern = regexp.MustCompile(`^[A-Za-z_][A-Za-z0-9_]*$`)

type ClickHouse struct {
	baseURL  string
	database string
	table    string
	username string
	password string
	client   *http.Client
	timeout  time.Duration
}

type InsertResult struct {
	BatchID        uuidx.UUID
	AcceptedCount  int
	DuplicateCount int
}

func Open(ctx context.Context, cfg config.Config) (*ClickHouse, error) {
	if !identifierPattern.MatchString(cfg.ClickHouseDatabase) || !identifierPattern.MatchString(cfg.ClickHouseTable) {
		return nil, errors.New("ClickHouse database/table names may contain only letters, digits, and underscores")
	}

	transport := http.DefaultTransport.(*http.Transport).Clone()
	transport.MaxIdleConns = 16
	transport.MaxIdleConnsPerHost = 8
	transport.IdleConnTimeout = 90 * time.Second

	if strings.HasPrefix(cfg.ClickHouseBaseURL, "https://") {
		tlsConfig := &tls.Config{
			MinVersion:         tls.VersionTLS12,
			InsecureSkipVerify: cfg.ClickHouseTLSSkipVerify, //nolint:gosec // explicit local-only escape hatch.
		}
		if cfg.ClickHouseCAFile != "" {
			certificate, err := os.ReadFile(cfg.ClickHouseCAFile)
			if err != nil {
				return nil, fmt.Errorf("read CLICKHOUSE_CA_FILE: %w", err)
			}
			pool, err := x509.SystemCertPool()
			if err != nil || pool == nil {
				pool = x509.NewCertPool()
			}
			if !pool.AppendCertsFromPEM(certificate) {
				return nil, errors.New("CLICKHOUSE_CA_FILE contains no valid PEM certificate")
			}
			tlsConfig.RootCAs = pool
		}
		transport.TLSClientConfig = tlsConfig
	}

	repo := &ClickHouse{
		baseURL:  cfg.ClickHouseBaseURL,
		database: cfg.ClickHouseDatabase,
		table:    cfg.ClickHouseTable,
		username: cfg.ClickHouseUsername,
		password: cfg.ClickHousePassword,
		client:   &http.Client{Transport: transport, Timeout: cfg.ClickHouseTimeout},
		timeout:  cfg.ClickHouseTimeout,
	}

	if err := repo.Ping(ctx); err != nil {
		return nil, fmt.Errorf("ping ClickHouse: %w", err)
	}
	if cfg.ClickHouseAutoMigrate {
		if err := repo.EnsureSchema(ctx); err != nil {
			return nil, err
		}
	}
	return repo, nil
}

func (r *ClickHouse) Close() error {
	if transport, ok := r.client.Transport.(*http.Transport); ok {
		transport.CloseIdleConnections()
	}
	return nil
}

func (r *ClickHouse) qualifiedTable() string {
	return fmt.Sprintf("`%s`.`%s`", r.database, r.table)
}

func (r *ClickHouse) Ping(ctx context.Context) error {
	_, err := r.execute(ctx, "SELECT 1")
	return err
}

func (r *ClickHouse) EnsureSchema(ctx context.Context) error {
	query := fmt.Sprintf(`CREATE TABLE IF NOT EXISTS %s (
    telemetry_id UUID,
    batch_id UUID,
    received_at DateTime64(3, 'UTC'),
    device_id String,
    captured_at DateTime64(3, 'UTC'),
    sequence UInt64,
    payload String
) ENGINE = MergeTree
PARTITION BY toYYYYMM(received_at)
ORDER BY (toDate(received_at), device_id, captured_at, telemetry_id)`, r.qualifiedTable())
	if _, err := r.execute(ctx, query); err != nil {
		return fmt.Errorf("ensure telemetry table: %w", err)
	}
	return nil
}

func (r *ClickHouse) Ingest(ctx context.Context, batch model.Batch, samples []model.ResolvedSample) (InsertResult, error) {
	unique := make(map[uuidx.UUID]model.ResolvedSample, len(samples))
	duplicateCount := 0
	for _, item := range samples {
		previous, exists := unique[item.TelemetryID]
		if exists {
			if !model.JSONEquivalent(previous.PayloadJSON, item.PayloadJSON) {
				return InsertResult{}, fmt.Errorf("telemetry_id %s was reused with different content in the same message", item.TelemetryID.String())
			}
			duplicateCount++
			continue
		}
		unique[item.TelemetryID] = item
	}

	ids := make([]uuidx.UUID, 0, len(unique))
	for id := range unique {
		ids = append(ids, id)
	}
	existing, err := r.getExistingPayloads(ctx, ids)
	if err != nil {
		return InsertResult{}, err
	}

	pending := make([]model.ResolvedSample, 0, len(unique))
	for id, item := range unique {
		old, exists := existing[id]
		if !exists {
			pending = append(pending, item)
			continue
		}
		if !model.JSONEquivalent(old, item.PayloadJSON) {
			return InsertResult{}, fmt.Errorf("telemetry_id %s already exists with different content", id.String())
		}
		duplicateCount++
	}
	sort.Slice(pending, func(i, j int) bool {
		if pending[i].Sample.CapturedAt.Equal(pending[j].Sample.CapturedAt) {
			return pending[i].TelemetryID.String() < pending[j].TelemetryID.String()
		}
		return pending[i].Sample.CapturedAt.Before(pending[j].Sample.CapturedAt)
	})

	if len(pending) > 0 {
		if err := r.insertBatch(ctx, batch, pending); err != nil {
			return InsertResult{}, err
		}
	}
	return InsertResult{BatchID: batch.BatchID, AcceptedCount: len(pending), DuplicateCount: duplicateCount}, nil
}

func (r *ClickHouse) getExistingPayloads(ctx context.Context, ids []uuidx.UUID) (map[uuidx.UUID]string, error) {
	result := make(map[uuidx.UUID]string)
	if len(ids) == 0 {
		return result, nil
	}
	values := make([]string, 0, len(ids))
	for _, id := range ids {
		values = append(values, "toUUID('"+id.String()+"')")
	}
	query := fmt.Sprintf(`SELECT
    toString(telemetry_id) AS telemetry_id,
    argMax(payload, received_at) AS payload
FROM %s
WHERE telemetry_id IN (%s)
GROUP BY telemetry_id
FORMAT JSONEachRow`, r.qualifiedTable(), strings.Join(values, ","))

	body, err := r.execute(ctx, query)
	if err != nil {
		return nil, fmt.Errorf("query existing telemetry IDs: %w", err)
	}
	scanner := bufio.NewScanner(bytes.NewReader(body))
	scanner.Buffer(make([]byte, 64*1024), 2<<20)
	for scanner.Scan() {
		if strings.TrimSpace(scanner.Text()) == "" {
			continue
		}
		var row struct {
			TelemetryID string `json:"telemetry_id"`
			Payload     string `json:"payload"`
		}
		if err := json.Unmarshal(scanner.Bytes(), &row); err != nil {
			return nil, fmt.Errorf("decode ClickHouse existing row: %w", err)
		}
		id, err := uuidx.Parse(row.TelemetryID)
		if err != nil {
			return nil, fmt.Errorf("parse ClickHouse telemetry_id: %w", err)
		}
		result[id] = row.Payload
	}
	if err := scanner.Err(); err != nil {
		return nil, fmt.Errorf("scan ClickHouse response: %w", err)
	}
	return result, nil
}

func (r *ClickHouse) insertBatch(ctx context.Context, batch model.Batch, samples []model.ResolvedSample) error {
	var requestBody bytes.Buffer
	fmt.Fprintf(&requestBody, "INSERT INTO %s (telemetry_id, batch_id, received_at, device_id, captured_at, sequence, payload) FORMAT JSONEachRow\n", r.qualifiedTable())
	encoder := json.NewEncoder(&requestBody)
	receivedAt := time.Now().UTC()
	for _, item := range samples {
		row := map[string]any{
			"telemetry_id": item.TelemetryID.String(),
			"batch_id":     batch.BatchID.String(),
			"received_at":  formatDateTime64(receivedAt),
			"device_id":    batch.DeviceID,
			"captured_at":  formatDateTime64(item.Sample.CapturedAt.UTC()),
			"sequence":     item.Sample.Sequence,
			"payload":      item.PayloadJSON,
		}
		if err := encoder.Encode(row); err != nil {
			return fmt.Errorf("encode ClickHouse JSONEachRow: %w", err)
		}
	}
	if _, err := r.execute(ctx, requestBody.String()); err != nil {
		return fmt.Errorf("insert ClickHouse telemetry batch: %w", err)
	}
	return nil
}

func (r *ClickHouse) execute(ctx context.Context, query string) ([]byte, error) {
	queryCtx, cancel := context.WithTimeout(ctx, r.timeout)
	defer cancel()

	req, err := http.NewRequestWithContext(queryCtx, http.MethodPost, r.baseURL+"/", strings.NewReader(query))
	if err != nil {
		return nil, err
	}
	req.Header.Set("Content-Type", "text/plain; charset=utf-8")
	req.Header.Set("User-Agent", "waildscope-telemetry-ingestion/1.0")
	if r.username != "" {
		req.SetBasicAuth(r.username, r.password)
	}

	response, err := r.client.Do(req)
	if err != nil {
		return nil, fmt.Errorf("ClickHouse HTTP request: %w", err)
	}
	defer response.Body.Close()
	body, readErr := io.ReadAll(io.LimitReader(response.Body, 8<<20))
	if readErr != nil {
		return nil, fmt.Errorf("read ClickHouse response: %w", readErr)
	}
	if response.StatusCode < 200 || response.StatusCode >= 300 {
		message := strings.TrimSpace(string(body))
		if len(message) > 4096 {
			message = message[:4096] + "..."
		}
		return nil, fmt.Errorf("ClickHouse HTTP %d: %s", response.StatusCode, message)
	}
	return body, nil
}

func formatDateTime64(value time.Time) string {
	return value.UTC().Format("2006-01-02 15:04:05.000")
}
