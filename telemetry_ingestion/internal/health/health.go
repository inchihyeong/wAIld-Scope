package health

import (
	"encoding/json"
	"net/http"
	"sync/atomic"
	"time"
)

type State struct {
	startedAt     time.Time
	lastSQSPollNS atomic.Int64
	lastDBPingNS  atomic.Int64
	shuttingDown  atomic.Bool
	maxStale      time.Duration
}

func NewState(maxStale time.Duration) *State {
	now := time.Now()
	state := &State{startedAt: now, maxStale: maxStale}
	state.lastSQSPollNS.Store(now.UnixNano())
	state.lastDBPingNS.Store(now.UnixNano())
	return state
}

func (s *State) MarkSQSPoll()     { s.lastSQSPollNS.Store(time.Now().UnixNano()) }
func (s *State) MarkDBPing()      { s.lastDBPingNS.Store(time.Now().UnixNano()) }
func (s *State) SetShuttingDown() { s.shuttingDown.Store(true) }

func (s *State) Handler() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("/health/live", func(w http.ResponseWriter, _ *http.Request) {
		if s.shuttingDown.Load() {
			writeJSON(w, http.StatusServiceUnavailable, map[string]any{"status": "shutting_down"})
			return
		}
		writeJSON(w, http.StatusOK, map[string]any{"status": "ok", "uptime_seconds": int64(time.Since(s.startedAt).Seconds())})
	})
	mux.HandleFunc("/health/ready", func(w http.ResponseWriter, _ *http.Request) {
		now := time.Now()
		lastSQS := time.Unix(0, s.lastSQSPollNS.Load())
		lastDB := time.Unix(0, s.lastDBPingNS.Load())
		ready := !s.shuttingDown.Load() && now.Sub(lastSQS) <= s.maxStale && now.Sub(lastDB) <= s.maxStale
		status := http.StatusOK
		text := "ready"
		if !ready {
			status = http.StatusServiceUnavailable
			text = "not_ready"
		}
		writeJSON(w, status, map[string]any{"status": text, "last_sqs_poll": lastSQS.UTC(), "last_db_success": lastDB.UTC()})
	})
	return mux
}

func writeJSON(w http.ResponseWriter, status int, value any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(value)
}
