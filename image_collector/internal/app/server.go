package app

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"mime/multipart"
	"net/http"
	"path"
	"regexp"
	"strconv"
	"strings"
	"time"

	"waild-scope-go-collector/internal/storage"
)

const multipartOverheadAllowance int64 = 1024 * 1024

var safeIdentifierPattern = regexp.MustCompile(`^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$`)

type imageStore interface {
	PutImage(ctx context.Context, input storage.PutImageInput) (storage.PutImageOutput, error)
}

type Server struct {
	cfg    Config
	store  imageStore
	logger *slog.Logger
}

type eventMetadata struct {
	EventID             string
	DeviceID            string
	TemperatureC        float64
	HumidityPct         float64
	DetectionConfidence float64
	Latitude            float64
	Longitude           float64
	CapturedAt          time.Time
	FirstSeenAt         time.Time
	LastSeenAt          time.Time
	DurationMS          int64
	ReceivedAt          time.Time
	ImageType           string
	ImageExtension      string
}

type uploadResponse struct {
	EventID   string `json:"event_id"`
	ObjectKey string `json:"object_key"`
	ETag      string `json:"etag,omitempty"`
	Duplicate bool   `json:"duplicate"`
}

type errorResponse struct {
	Error string `json:"error"`
}

func NewServer(cfg Config, store imageStore, logger *slog.Logger) *Server {
	return &Server{cfg: cfg, store: store, logger: logger}
}

func (s *Server) Handler() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /healthz", s.handleHealth)
	mux.HandleFunc("POST /v1/detection-events", s.handleDetectionEvent)
	return s.recoverMiddleware(s.requestLogMiddleware(mux))
}

func (s *Server) handleHealth(w http.ResponseWriter, _ *http.Request) {
	writeJSON(w, http.StatusOK, map[string]string{"status": "ok"})
}

func (s *Server) handleDetectionEvent(w http.ResponseWriter, r *http.Request) {
	r.Body = http.MaxBytesReader(w, r.Body, s.cfg.MaxImageBytes+multipartOverheadAllowance)

	if err := r.ParseMultipartForm(s.cfg.MaxImageBytes); err != nil {
		s.logger.Warn("failed to parse multipart request", "error", err)
		writeJSON(w, http.StatusBadRequest, errorResponse{Error: "invalid multipart request or request too large"})
		return
	}
	if r.MultipartForm != nil {
		defer r.MultipartForm.RemoveAll()
	}

	metadata, err := parseEventMetadata(r)
	if err != nil {
		writeJSON(w, http.StatusBadRequest, errorResponse{Error: err.Error()})
		return
	}

	image, imageHeader, err := r.FormFile("image")
	if err != nil {
		writeJSON(w, http.StatusBadRequest, errorResponse{Error: "image file is required"})
		return
	}
	defer image.Close()

	if imageHeader.Size <= 0 {
		writeJSON(w, http.StatusBadRequest, errorResponse{Error: "image file is empty"})
		return
	}
	if imageHeader.Size > s.cfg.MaxImageBytes {
		writeJSON(w, http.StatusRequestEntityTooLarge, errorResponse{Error: "image exceeds MAX_IMAGE_BYTES"})
		return
	}

	contentType, extension, err := inspectImage(image)
	if err != nil {
		writeJSON(w, http.StatusUnsupportedMediaType, errorResponse{Error: err.Error()})
		return
	}
	metadata.ImageType = contentType
	metadata.ImageExtension = extension

	objectKey := buildObjectKey(s.cfg.S3Prefix, metadata)

	uploadCtx, cancel := context.WithTimeout(r.Context(), s.cfg.UploadTimeout)
	defer cancel()

	result, err := s.store.PutImage(uploadCtx, storage.PutImageInput{
		Bucket:        s.cfg.S3Bucket,
		Key:           objectKey,
		Body:          image,
		ContentLength: imageHeader.Size,
		ContentType:   contentType,
		Metadata:      buildS3Metadata(metadata),
	})
	if err != nil {
		switch {
		case errors.Is(err, storage.ErrAlreadyExists):
			writeJSON(w, http.StatusOK, uploadResponse{
				EventID:   metadata.EventID,
				ObjectKey: objectKey,
				Duplicate: true,
			})
		case errors.Is(err, storage.ErrWriteConflict):
			writeJSON(w, http.StatusConflict, errorResponse{Error: "concurrent upload conflict; retry the same event_id"})
		case errors.Is(err, context.DeadlineExceeded):
			writeJSON(w, http.StatusGatewayTimeout, errorResponse{Error: "S3 upload timed out"})
		default:
			s.logger.Error("S3 upload failed", "error", err, "event_id", metadata.EventID, "device_id", metadata.DeviceID)
			writeJSON(w, http.StatusBadGateway, errorResponse{Error: "failed to upload image"})
		}
		return
	}

	s.logger.Info("detection event uploaded",
		"event_id", metadata.EventID,
		"device_id", metadata.DeviceID,
		"object_key", objectKey,
		"image_bytes", imageHeader.Size,
	)

	writeJSON(w, http.StatusCreated, uploadResponse{
		EventID:   metadata.EventID,
		ObjectKey: objectKey,
		ETag:      result.ETag,
		Duplicate: false,
	})
}

func parseEventMetadata(r *http.Request) (eventMetadata, error) {
	deviceID, err := requiredField(r, "device_id")
	if err != nil {
		return eventMetadata{}, err
	}
	if !safeIdentifierPattern.MatchString(deviceID) {
		return eventMetadata{}, fmt.Errorf("device_id may contain only letters, digits, '.', '_' and '-' and must be at most 128 characters")
	}

	eventID, err := requiredField(r, "event_id")
	if err != nil {
		return eventMetadata{}, err
	}
	if !safeIdentifierPattern.MatchString(eventID) {
		return eventMetadata{}, fmt.Errorf("event_id may contain only letters, digits, '.', '_' and '-' and must be at most 128 characters")
	}

	temperature, err := requiredFloat(r, "temperature_c")
	if err != nil {
		return eventMetadata{}, err
	}
	if temperature < -80 || temperature > 80 {
		return eventMetadata{}, fmt.Errorf("temperature_c must be between -80 and 80")
	}

	humidity, err := requiredFloat(r, "humidity_percent")
	if err != nil {
		return eventMetadata{}, err
	}
	if humidity < 0 || humidity > 100 {
		return eventMetadata{}, fmt.Errorf("humidity_percent must be between 0 and 100")
	}

	detectionConfidence, err := requiredFloat(r, "detection_confidence")
	if err != nil {
		return eventMetadata{}, err
	}
	if detectionConfidence < 0 || detectionConfidence > 1 {
		return eventMetadata{}, fmt.Errorf("detection_confidence must be between 0 and 1")
	}

	latitude, err := requiredFloat(r, "latitude")
	if err != nil {
		return eventMetadata{}, err
	}
	if latitude < -90 || latitude > 90 {
		return eventMetadata{}, fmt.Errorf("latitude must be between -90 and 90")
	}

	longitude, err := requiredFloat(r, "longitude")
	if err != nil {
		return eventMetadata{}, err
	}
	if longitude < -180 || longitude > 180 {
		return eventMetadata{}, fmt.Errorf("longitude must be between -180 and 180")
	}

	capturedAtRaw, err := requiredField(r, "captured_at")
	if err != nil {
		return eventMetadata{}, err
	}
	capturedAt, err := time.Parse(time.RFC3339Nano, capturedAtRaw)
	if err != nil {
		return eventMetadata{}, fmt.Errorf("captured_at must be RFC3339, for example 2026-07-30T13:20:00+09:00")
	}

	firstSeenAtRaw, err := requiredField(r, "first_seen_at")
	if err != nil {
		return eventMetadata{}, err
	}
	firstSeenAt, err := time.Parse(time.RFC3339Nano, firstSeenAtRaw)
	if err != nil {
		return eventMetadata{}, fmt.Errorf("first_seen_at must be ISO 8601/RFC3339 with timezone offset, for example 2026-08-06T23:41:12.345+09:00")
	}

	lastSeenAtRaw, err := requiredField(r, "last_seen_at")
	if err != nil {
		return eventMetadata{}, err
	}
	lastSeenAt, err := time.Parse(time.RFC3339Nano, lastSeenAtRaw)
	if err != nil {
		return eventMetadata{}, fmt.Errorf("last_seen_at must be ISO 8601/RFC3339 with timezone offset, for example 2026-08-06T23:41:14.106+09:00")
	}
	if lastSeenAt.Before(firstSeenAt) {
		return eventMetadata{}, fmt.Errorf("last_seen_at must not be earlier than first_seen_at")
	}

	durationMS, err := requiredInt64(r, "duration_ms")
	if err != nil {
		return eventMetadata{}, err
	}
	if durationMS < 0 {
		return eventMetadata{}, fmt.Errorf("duration_ms must be 0 or greater")
	}

	return eventMetadata{
		EventID:             eventID,
		DeviceID:            deviceID,
		TemperatureC:        temperature,
		HumidityPct:         humidity,
		DetectionConfidence: detectionConfidence,
		Latitude:            latitude,
		Longitude:           longitude,
		CapturedAt:          capturedAt,
		FirstSeenAt:         firstSeenAt,
		LastSeenAt:          lastSeenAt,
		DurationMS:          durationMS,
		ReceivedAt:          time.Now().UTC(),
	}, nil
}

func buildS3Metadata(metadata eventMetadata) map[string]string {
	return map[string]string{
		"event-id":             metadata.EventID,
		"device-id":            metadata.DeviceID,
		"temperature-c":        strconv.FormatFloat(metadata.TemperatureC, 'f', -1, 64),
		"humidity-percent":     strconv.FormatFloat(metadata.HumidityPct, 'f', -1, 64),
		"detection-confidence": strconv.FormatFloat(metadata.DetectionConfidence, 'f', -1, 64),
		"latitude":             strconv.FormatFloat(metadata.Latitude, 'f', 7, 64),
		"longitude":            strconv.FormatFloat(metadata.Longitude, 'f', 7, 64),
		"captured-at":          metadata.CapturedAt.UTC().Format(time.RFC3339Nano),
		"first-seen-at":        metadata.FirstSeenAt.Format(time.RFC3339Nano),
		"last-seen-at":         metadata.LastSeenAt.Format(time.RFC3339Nano),
		"duration-ms":          strconv.FormatInt(metadata.DurationMS, 10),
		"received-at":          metadata.ReceivedAt.UTC().Format(time.RFC3339Nano),
	}
}

func inspectImage(file multipart.File) (contentType, extension string, err error) {
	buffer := make([]byte, 512)
	n, readErr := file.Read(buffer)
	if readErr != nil && !errors.Is(readErr, io.EOF) {
		return "", "", fmt.Errorf("read image header: %w", readErr)
	}
	if n == 0 {
		return "", "", fmt.Errorf("image file is empty")
	}
	if _, err := file.Seek(0, io.SeekStart); err != nil {
		return "", "", fmt.Errorf("rewind image: %w", err)
	}

	contentType = http.DetectContentType(buffer[:n])
	switch contentType {
	case "image/jpeg":
		return contentType, ".jpg", nil
	case "image/png":
		return contentType, ".png", nil
	case "image/webp":
		return contentType, ".webp", nil
	default:
		return "", "", fmt.Errorf("unsupported image type %q; allowed types are JPEG, PNG and WebP", contentType)
	}
}

func buildObjectKey(prefix string, metadata eventMetadata) string {
	datePath := metadata.CapturedAt.UTC().Format("2006/01/02")
	filename := metadata.EventID + metadata.ImageExtension
	if prefix == "" {
		return path.Join(datePath, metadata.DeviceID, filename)
	}
	return path.Join(prefix, datePath, metadata.DeviceID, filename)
}

func requiredField(r *http.Request, name string) (string, error) {
	value := strings.TrimSpace(r.FormValue(name))
	if value == "" {
		return "", fmt.Errorf("%s is required", name)
	}
	return value, nil
}

func requiredFloat(r *http.Request, name string) (float64, error) {
	value, err := requiredField(r, name)
	if err != nil {
		return 0, err
	}
	parsed, err := strconv.ParseFloat(value, 64)
	if err != nil {
		return 0, fmt.Errorf("%s must be a number", name)
	}
	return parsed, nil
}

func requiredInt64(r *http.Request, name string) (int64, error) {
	value, err := requiredField(r, name)
	if err != nil {
		return 0, err
	}
	parsed, err := strconv.ParseInt(value, 10, 64)
	if err != nil {
		return 0, fmt.Errorf("%s must be an integer", name)
	}
	return parsed, nil
}

func writeJSON(w http.ResponseWriter, status int, value any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(value)
}

func (s *Server) requestLogMiddleware(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		started := time.Now()
		next.ServeHTTP(w, r)
		s.logger.Info("request completed",
			"method", r.Method,
			"path", r.URL.Path,
			"remote_addr", r.RemoteAddr,
			"duration_ms", time.Since(started).Milliseconds(),
		)
	})
}

func (s *Server) recoverMiddleware(next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		defer func() {
			if recovered := recover(); recovered != nil {
				s.logger.Error("panic recovered", "panic", recovered)
				writeJSON(w, http.StatusInternalServerError, errorResponse{Error: "internal server error"})
			}
		}()
		next.ServeHTTP(w, r)
	})
}
