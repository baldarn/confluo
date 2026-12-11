package server

import (
	"context"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/baldarn/confluo/relay/internal/policy"
	"github.com/baldarn/confluo/relay/internal/protocol"
	"github.com/baldarn/confluo/relay/internal/store"
)

type Config struct {
	BaseDomain               string // e.g. "relay.confluo.app" (subdomains: <slug>.relay.confluo.app)
	CheckoutBase             string // e.g. "https://confluo.app/relay/checkout?slug="
	WebhookSecret            string
	RequestTimeout           time.Duration
	PoWDifficulty            int // leading zero bits (default 20)
	PoWSecret                string
	PoWTTL                   time.Duration
	DisablePoW               bool
	MaxTrialsPerIPPerHour    int
	MaxTrialsPerSubnetPerDay int
	MaxTrialsGlobalPerHour   int
	MaxTrialsGlobalPerDay    int
	NeverConnectedTTL        time.Duration
	ExpiredAccountTTL        time.Duration
}

type tunnelSession struct {
	slug    string
	conn    *protocol.Conn
	mu      sync.Mutex
	pending map[string]chan protocol.Frame
	closed  chan struct{}
}

func newTunnelSession(slug string, conn *protocol.Conn) *tunnelSession {
	return &tunnelSession{
		slug:    slug,
		conn:    conn,
		pending: make(map[string]chan protocol.Frame),
		closed:  make(chan struct{}),
	}
}

func (ts *tunnelSession) readLoop(onClose func()) {
	defer func() {
		ts.mu.Lock()
		for id, ch := range ts.pending {
			close(ch)
			delete(ts.pending, id)
		}
		ts.mu.Unlock()
		close(ts.closed)
		_ = ts.conn.Close()
		onClose()
	}()

	for {
		frame, err := ts.conn.ReadFrame()
		if err != nil {
			return
		}
		switch frame.Type {
		case protocol.FramePing:
			_ = ts.conn.WriteFrame(protocol.Frame{Type: protocol.FramePong})
		case protocol.FramePong:
			// heartbeat acknowledged
		case protocol.FrameResponse:
			ts.mu.Lock()
			ch, ok := ts.pending[frame.ID]
			if ok {
				delete(ts.pending, frame.ID)
			}
			ts.mu.Unlock()
			if ok {
				ch <- frame
				close(ch)
			}
		}
	}
}

func (ts *tunnelSession) roundTrip(req protocol.Frame, timeout time.Duration) (protocol.Frame, error) {
	ch := make(chan protocol.Frame, 1)
	ts.mu.Lock()
	select {
	case <-ts.closed:
		ts.mu.Unlock()
		return protocol.Frame{}, fmt.Errorf("tunnel closed")
	default:
		ts.pending[req.ID] = ch
	}
	ts.mu.Unlock()

	if err := ts.conn.WriteFrame(req); err != nil {
		ts.mu.Lock()
		delete(ts.pending, req.ID)
		ts.mu.Unlock()
		return protocol.Frame{}, err
	}

	timer := time.NewTimer(timeout)
	defer timer.Stop()

	select {
	case resp, ok := <-ch:
		if !ok {
			return protocol.Frame{}, fmt.Errorf("tunnel disconnected")
		}
		return resp, nil
	case <-timer.C:
		ts.mu.Lock()
		delete(ts.pending, req.ID)
		ts.mu.Unlock()
		return protocol.Frame{}, fmt.Errorf("upstream timeout")
	}
}

type slugStats struct {
	ConnectedSince time.Time
	LastSeenAt     time.Time
	RequestsTotal  int64
	BytesIn        int64
	BytesOut       int64
}

type Server struct {
	cfg            Config
	store          *store.Store
	startedAt      time.Time
	powSecret      []byte
	mu             sync.RWMutex
	sessions       map[string]*tunnelSession
	stats          map[string]*slugStats
	statsDirty     bool
	flushMu        sync.Mutex
	trialMu        sync.Mutex
	trialHits      map[string][]time.Time
	challengeHits  map[string][]time.Time
	subnetHits     map[string][]time.Time
	globalHits     []time.Time
	usedChallenges map[string]time.Time
	webhookMu      sync.Mutex
	webhookSeen    map[string]time.Time
}

// billingWebhookMaxSkew bounds how old (or how far in the future) a signed webhook may be;
// together with the event_id memory it prevents replaying captured billing events.
const billingWebhookMaxSkew = 5 * time.Minute

func New(cfg Config, st *store.Store) *Server {
	if cfg.BaseDomain == "" {
		cfg.BaseDomain = "relay.confluo.app"
	}
	if cfg.CheckoutBase == "" {
		cfg.CheckoutBase = "https://confluo.app/relay/checkout?slug="
	}
	if cfg.RequestTimeout <= 0 {
		cfg.RequestTimeout = 125 * time.Second // accommodates Matrix long-poll and STT transcriptions
	}
	if cfg.PoWDifficulty <= 0 {
		cfg.PoWDifficulty = DefaultPoWDifficulty
	}
	if cfg.PoWTTL <= 0 {
		cfg.PoWTTL = DefaultPoWTTL
	}
	if cfg.MaxTrialsPerIPPerHour <= 0 {
		cfg.MaxTrialsPerIPPerHour = DefaultMaxTrialsPerIPPerHour
	}
	if cfg.MaxTrialsPerSubnetPerDay <= 0 {
		cfg.MaxTrialsPerSubnetPerDay = DefaultMaxTrialsPerSubnetPerDay
	}
	if cfg.MaxTrialsGlobalPerHour <= 0 {
		cfg.MaxTrialsGlobalPerHour = DefaultMaxTrialsGlobalPerHour
	}
	if cfg.MaxTrialsGlobalPerDay <= 0 {
		cfg.MaxTrialsGlobalPerDay = DefaultMaxTrialsGlobalPerDay
	}
	if cfg.NeverConnectedTTL <= 0 {
		cfg.NeverConnectedTTL = store.DefaultNeverConnectedTTL
	}
	if cfg.ExpiredAccountTTL <= 0 {
		cfg.ExpiredAccountTTL = store.DefaultExpiredAccountTTL
	}
	st.SetPruneTTLs(cfg.NeverConnectedTTL, cfg.ExpiredAccountTTL)
	var powSecret []byte
	if cfg.PoWSecret != "" {
		powSecret = []byte(cfg.PoWSecret)
	} else {
		powSecret = generateRandomSecret()
	}
	initialStats := make(map[string]*slugStats)
	for _, acc := range st.List() {
		lastSeen := acc.LastSeenAt
		if lastSeen.IsZero() && !acc.LastConnectedAt.IsZero() {
			lastSeen = acc.LastConnectedAt
		}
		if !lastSeen.IsZero() || acc.RequestsTotal > 0 || acc.BytesIn > 0 || acc.BytesOut > 0 {
			initialStats[acc.Slug] = &slugStats{
				LastSeenAt:    lastSeen,
				RequestsTotal: acc.RequestsTotal,
				BytesIn:       acc.BytesIn,
				BytesOut:      acc.BytesOut,
			}
		}
	}
	return &Server{
		cfg:            cfg,
		store:          st,
		startedAt:      st.Now(),
		powSecret:      powSecret,
		sessions:       make(map[string]*tunnelSession),
		webhookSeen:    make(map[string]time.Time),
		stats:          initialStats,
		trialHits:      make(map[string][]time.Time),
		challengeHits:  make(map[string][]time.Time),
		subnetHits:     make(map[string][]time.Time),
		usedChallenges: make(map[string]time.Time),
	}
}

func (s *Server) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	host := stripPort(r.Host)
	if slug, ok := s.extractSlug(host); ok {
		s.handleSubdomainProxy(w, r, slug)
		return
	}

	switch {
	case r.URL.Path == "/healthz" && r.Method == http.MethodGet:
		writeJSON(w, http.StatusOK, map[string]any{"ok": true})
	case r.URL.Path == "/internal/tls-ask" && r.Method == http.MethodGet:
		s.handleTLSAsk(w, r)
	case r.URL.Path == "/api/v1/trials/challenge" && r.Method == http.MethodGet:
		s.handleTrialChallenge(w, r)
	case r.URL.Path == "/api/v1/trials" && r.Method == http.MethodPost:
		s.handleCreateTrial(w, r)
	case r.URL.Path == "/api/v1/status" && r.Method == http.MethodGet:
		s.handleStatus(w, r)
	case r.URL.Path == "/api/v1/webhooks/billing" && r.Method == http.MethodPost:
		s.handleBillingWebhook(w, r)
	case r.URL.Path == "/tunnel/connect" && r.Method == http.MethodGet:
		s.handleTunnelConnect(w, r)
	default:
		http.NotFound(w, r)
	}
}

func stripPort(host string) string {
	h, _, err := net.SplitHostPort(host)
	if err == nil {
		return strings.ToLower(h)
	}
	return strings.ToLower(host)
}

func (s *Server) extractSlug(host string) (string, bool) {
	suffix := "." + strings.ToLower(s.cfg.BaseDomain)
	if !strings.HasSuffix(host, suffix) {
		return "", false
	}
	slug := strings.TrimSuffix(host, suffix)
	if slug == "" || strings.Contains(slug, ".") {
		return "", false
	}
	return slug, true
}

func bearerToken(r *http.Request) string {
	auth := r.Header.Get("Authorization")
	if len(auth) > 7 && strings.EqualFold(auth[:7], "Bearer ") {
		return strings.TrimSpace(auth[7:])
	}
	return ""
}

func (s *Server) handleTLSAsk(w http.ResponseWriter, r *http.Request) {
	domain := strings.ToLower(strings.TrimSpace(r.URL.Query().Get("domain")))
	if domain == strings.ToLower(s.cfg.BaseDomain) {
		w.WriteHeader(http.StatusOK)
		return
	}
	slug, ok := s.extractSlug(domain)
	if !ok {
		w.WriteHeader(http.StatusForbidden)
		return
	}
	acc, exists := s.store.GetBySlug(slug)
	if !exists || acc.Suspended || acc.TokenHash == "" {
		w.WriteHeader(http.StatusForbidden)
		return
	}
	if acc.EffectiveStatus(s.store.Now()) == "expired" {
		w.WriteHeader(http.StatusForbidden)
		return
	}
	s.mu.RLock()
	_, connected := s.sessions[slug]
	s.mu.RUnlock()
	if acc.LastConnectedAt.IsZero() && !connected && acc.PaidUntil.IsZero() {
		w.WriteHeader(http.StatusForbidden)
		return
	}
	w.WriteHeader(http.StatusOK)
}

func (s *Server) handleStatus(w http.ResponseWriter, r *http.Request) {
	acc, ok := s.store.Authenticate(bearerToken(r))
	if !ok {
		writeJSON(w, http.StatusUnauthorized, map[string]any{"error": "invalid relay token"})
		return
	}
	now := s.store.Now()
	s.mu.RLock()
	_, connected := s.sessions[acc.Slug]
	s.mu.RUnlock()

	domain := fmt.Sprintf("%s.%s", acc.Slug, s.cfg.BaseDomain)
	writeJSON(w, http.StatusOK, map[string]any{
		"slug":             acc.Slug,
		"domain":           domain,
		"status":           acc.EffectiveStatus(now),
		"connected":        connected,
		"days_remaining":   acc.DaysRemaining(now),
		"trial_expires_at": acc.TrialExpiresAt.Format(time.RFC3339),
		"checkout_url":     s.cfg.CheckoutBase + acc.Slug,
		"pricing":          store.DefaultPricing(),
	})
}

type billingWebhookPayload struct {
	EventID   string    `json:"event_id"`
	Slug      string    `json:"slug"`
	Event     string    `json:"event"`
	PaidUntil time.Time `json:"paid_until,omitempty"`
}

func (s *Server) handleBillingWebhook(w http.ResponseWriter, r *http.Request) {
	if s.cfg.WebhookSecret == "" {
		writeJSON(w, http.StatusServiceUnavailable, map[string]any{"error": "webhook secret not configured"})
		return
	}
	body, err := io.ReadAll(io.LimitReader(r.Body, 1<<20))
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": "invalid body"})
		return
	}
	// Signature covers "<unix timestamp>.<body>" so captured requests cannot be replayed later.
	tsHeader := strings.TrimSpace(r.Header.Get("X-Confluo-Timestamp"))
	sentAt, tsErr := strconv.ParseInt(tsHeader, 10, 64)
	sig := strings.TrimPrefix(r.Header.Get("X-Confluo-Signature"), "sha256=")
	mac := hmac.New(sha256.New, []byte(s.cfg.WebhookSecret))
	mac.Write([]byte(tsHeader))
	mac.Write([]byte("."))
	mac.Write(body)
	expected := hex.EncodeToString(mac.Sum(nil))
	if tsErr != nil || !hmac.Equal([]byte(sig), []byte(expected)) {
		writeJSON(w, http.StatusUnauthorized, map[string]any{"error": "invalid signature"})
		return
	}
	now := s.store.Now()
	if skew := now.Sub(time.Unix(sentAt, 0)); skew > billingWebhookMaxSkew || skew < -billingWebhookMaxSkew {
		writeJSON(w, http.StatusUnauthorized, map[string]any{"error": "stale webhook timestamp"})
		return
	}

	var payload billingWebhookPayload
	if err := json.Unmarshal(body, &payload); err != nil || payload.EventID == "" || payload.Slug == "" || payload.Event == "" {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": "invalid webhook payload"})
		return
	}
	if !s.rememberWebhookEvent(payload.EventID, now) {
		// Already applied: acknowledge so the sender stops retrying, but change nothing.
		writeJSON(w, http.StatusOK, map[string]any{"slug": payload.Slug, "duplicate": true})
		return
	}
	acc, err := s.store.ApplyBillingEvent(payload.Slug, payload.Event, payload.PaidUntil)
	if err != nil {
		s.forgetWebhookEvent(payload.EventID)
		writeJSON(w, http.StatusNotFound, map[string]any{"error": err.Error()})
		return
	}
	if acc.Suspended {
		s.DisconnectSlug(acc.Slug)
	}
	writeJSON(w, http.StatusOK, map[string]any{
		"slug":   acc.Slug,
		"status": acc.EffectiveStatus(s.store.Now()),
	})
}

// rememberWebhookEvent records an event ID and reports whether it was new. IDs are kept for
// twice the allowed clock skew, which covers every timestamp the handler still accepts.
func (s *Server) rememberWebhookEvent(id string, now time.Time) bool {
	s.webhookMu.Lock()
	defer s.webhookMu.Unlock()
	for k, exp := range s.webhookSeen {
		if !now.Before(exp) {
			delete(s.webhookSeen, k)
		}
	}
	if _, seen := s.webhookSeen[id]; seen {
		return false
	}
	s.webhookSeen[id] = now.Add(2 * billingWebhookMaxSkew)
	return true
}

func (s *Server) forgetWebhookEvent(id string) {
	s.webhookMu.Lock()
	delete(s.webhookSeen, id)
	s.webhookMu.Unlock()
}

func (s *Server) handleTunnelConnect(w http.ResponseWriter, r *http.Request) {
	if !strings.EqualFold(r.Header.Get("Upgrade"), protocol.UpgradeProtocol) {
		writeJSON(w, http.StatusUpgradeRequired, map[string]any{"error": "upgrade required"})
		return
	}
	acc, ok := s.store.Authenticate(bearerToken(r))
	if !ok {
		writeJSON(w, http.StatusUnauthorized, map[string]any{"error": "invalid relay token"})
		return
	}
	status := acc.EffectiveStatus(s.store.Now())
	if status == "expired" {
		writeJSON(w, http.StatusPaymentRequired, map[string]any{
			"error":        "relay trial or subscription expired",
			"checkout_url": s.cfg.CheckoutBase + acc.Slug,
		})
		return
	}
	if status == "suspended" {
		writeJSON(w, http.StatusForbidden, map[string]any{
			"error": "relay account suspended",
		})
		return
	}

	hj, ok := w.(http.Hijacker)
	if !ok {
		http.Error(w, "hijacking not supported", http.StatusInternalServerError)
		return
	}
	rawConn, rw, err := hj.Hijack()
	if err != nil {
		return
	}

	_, _ = rw.WriteString("HTTP/1.1 101 Switching Protocols\r\n" +
		"Connection: Upgrade\r\n" +
		"Upgrade: " + protocol.UpgradeProtocol + "\r\n\r\n")
	if err := rw.Flush(); err != nil {
		_ = rawConn.Close()
		return
	}

	session := newTunnelSession(acc.Slug, protocol.NewConn(rawConn, rw.Reader))

	now := s.store.Now()
	s.mu.Lock()
	fresh, exists := s.store.GetBySlug(acc.Slug)
	if !exists || fresh.Suspended || fresh.TokenHash == "" || fresh.TokenHash != acc.TokenHash || fresh.EffectiveStatus(now) == "expired" {
		s.mu.Unlock()
		_ = rawConn.Close()
		return
	}
	if prev, exists := s.sessions[acc.Slug]; exists {
		_ = prev.conn.Close()
	}
	s.sessions[acc.Slug] = session
	st := s.statsLocked(acc.Slug)
	st.ConnectedSince = now
	st.LastSeenAt = now
	s.statsDirty = true
	s.mu.Unlock()
	if err := s.store.MarkConnected(acc.Slug); err != nil {
		log.Printf("relay: failed to persist last_connected_at slug=%s: %v", acc.Slug, err)
	}

	log.Printf("relay: tunnel connected slug=%s", acc.Slug)
	go session.readLoop(func() {
		discAt := s.store.Now()
		s.mu.Lock()
		if s.sessions[acc.Slug] == session {
			delete(s.sessions, acc.Slug)
			st := s.statsLocked(acc.Slug)
			st.ConnectedSince = time.Time{}
			st.LastSeenAt = discAt
			s.statsDirty = true
		}
		s.mu.Unlock()
		log.Printf("relay: tunnel disconnected slug=%s", acc.Slug)
	})
}

func (s *Server) handleSubdomainProxy(w http.ResponseWriter, r *http.Request, slug string) {
	acc, ok := s.store.GetBySlug(slug)
	if !ok {
		writeJSON(w, http.StatusNotFound, map[string]any{"error": "unknown relay endpoint"})
		return
	}

	status := acc.EffectiveStatus(s.store.Now())
	if status == "expired" {
		writeJSON(w, http.StatusPaymentRequired, map[string]any{
			"error":        "Confluo Relay trial expired. Renew to restore remote access.",
			"checkout_url": s.cfg.CheckoutBase + acc.Slug,
			"pricing":      store.DefaultPricing(),
		})
		return
	}
	if status == "suspended" {
		writeJSON(w, http.StatusForbidden, map[string]any{"error": "relay endpoint suspended"})
		return
	}
	if acc.TokenHash == "" {
		writeJSON(w, http.StatusForbidden, map[string]any{"error": "relay endpoint deauthenticated"})
		return
	}

	target, routedPath := policy.RoutePath(r.URL.Path)
	if target == policy.TargetDeny {
		writeJSON(w, http.StatusForbidden, map[string]any{
			"error": "path not permitted through Confluo Relay (Matrix client API and STT only)",
		})
		return
	}

	s.mu.RLock()
	session, connected := s.sessions[slug]
	s.mu.RUnlock()
	if !connected {
		writeJSON(w, http.StatusServiceUnavailable, map[string]any{
			"error": "home server is currently offline",
		})
		return
	}

	body, err := io.ReadAll(io.LimitReader(r.Body, protocol.MaxBodyBytes+1))
	if err != nil {
		writeJSON(w, http.StatusBadRequest, map[string]any{"error": "failed to read request body"})
		return
	}
	if len(body) > protocol.MaxBodyBytes {
		writeJSON(w, http.StatusRequestEntityTooLarge, map[string]any{"error": "request body exceeds 20 MiB relay limit"})
		return
	}

	reqID := randomID()
	headers := make(map[string][]string, len(r.Header))
	for k, v := range r.Header {
		if isHopByHop(k) {
			continue
		}
		headers[k] = append([]string(nil), v...)
	}

	resp, err := session.roundTrip(protocol.Frame{
		Type:    protocol.FrameRequest,
		ID:      reqID,
		Target:  string(target),
		Method:  r.Method,
		Path:    routedPath,
		Query:   r.URL.RawQuery,
		Headers: headers,
		Body:    body,
	}, s.cfg.RequestTimeout)
	if err != nil {
		writeJSON(w, http.StatusBadGateway, map[string]any{"error": err.Error()})
		return
	}
	if resp.Error != "" {
		writeJSON(w, http.StatusBadGateway, map[string]any{"error": resp.Error})
		return
	}

	for k, vals := range resp.Headers {
		if isHopByHop(k) {
			continue
		}
		for _, v := range vals {
			w.Header().Add(k, v)
		}
	}
	if resp.Status == 0 {
		resp.Status = http.StatusOK
	}
	s.recordProxyTraffic(slug, int64(len(body)), int64(len(resp.Body)))
	w.WriteHeader(resp.Status)
	_, _ = w.Write(resp.Body)
}

func (s *Server) DisconnectSlug(slug string) bool {
	now := s.store.Now()
	s.mu.Lock()
	session, exists := s.sessions[slug]
	if exists {
		delete(s.sessions, slug)
		st := s.statsLocked(slug)
		st.ConnectedSince = time.Time{}
		st.LastSeenAt = now
		s.statsDirty = true
	}
	s.mu.Unlock()
	if !exists {
		return false
	}
	_ = session.conn.Close()
	return true
}

func (s *Server) PauseAccount(slug string) (store.Account, bool, error) {
	acc, err := s.store.SetSuspended(slug, true)
	if err != nil {
		return store.Account{}, false, err
	}
	disconnected := s.DisconnectSlug(slug)
	log.Printf("relay: admin paused account slug=%s disconnected=%v", slug, disconnected)
	return acc, disconnected, nil
}

func (s *Server) ResumeAccount(slug string) (store.Account, error) {
	acc, err := s.store.SetSuspended(slug, false)
	if err != nil {
		return store.Account{}, err
	}
	log.Printf("relay: admin resumed account slug=%s", slug)
	return acc, nil
}

func (s *Server) DeauthAccount(slug string) (store.Account, bool, error) {
	acc, err := s.store.RevokeToken(slug)
	if err != nil {
		return store.Account{}, false, err
	}
	disconnected := s.DisconnectSlug(slug)
	log.Printf("relay: admin deauthenticated account slug=%s disconnected=%v", slug, disconnected)
	return acc, disconnected, nil
}

func (s *Server) DeleteAccount(slug string) (store.Account, bool, error) {
	acc, err := s.store.Delete(slug)
	if err != nil {
		return store.Account{}, false, err
	}
	s.mu.Lock()
	session, disconnected := s.sessions[slug]
	if disconnected {
		delete(s.sessions, slug)
	}
	delete(s.stats, slug)
	s.mu.Unlock()
	if disconnected {
		_ = session.conn.Close()
	}
	log.Printf("relay: admin deleted account slug=%s disconnected=%v", slug, disconnected)
	return acc, disconnected, nil
}

func (s *Server) statsLocked(slug string) *slugStats {
	st, ok := s.stats[slug]
	if !ok {
		st = &slugStats{}
		s.stats[slug] = st
	}
	return st
}

func (s *Server) recordProxyTraffic(slug string, bytesIn, bytesOut int64) {
	now := s.store.Now()
	s.mu.Lock()
	if st, ok := s.stats[slug]; ok {
		st.RequestsTotal++
		st.BytesIn += bytesIn
		st.BytesOut += bytesOut
		st.LastSeenAt = now
		s.statsDirty = true
	}
	s.mu.Unlock()
}

// FlushStats writes accumulated in-memory traffic and last-seen counters to the persistent store.
func (s *Server) FlushStats() error {
	s.flushMu.Lock()
	defer s.flushMu.Unlock()

	s.mu.Lock()
	if !s.statsDirty {
		s.mu.Unlock()
		return nil
	}
	snapshot := make(map[string]store.AccountStats, len(s.stats))
	for slug, st := range s.stats {
		snapshot[slug] = store.AccountStats{
			LastSeenAt:    st.LastSeenAt,
			RequestsTotal: st.RequestsTotal,
			BytesIn:       st.BytesIn,
			BytesOut:      st.BytesOut,
		}
	}
	s.statsDirty = false
	s.mu.Unlock()

	if err := s.store.UpdateStats(snapshot); err != nil {
		s.mu.Lock()
		s.statsDirty = true
		s.mu.Unlock()
		return err
	}
	return nil
}

// StartStatsFlusher periodically flushes accumulated traffic stats to disk until ctx is canceled.
func (s *Server) StartStatsFlusher(ctx context.Context, interval time.Duration) {
	if interval <= 0 {
		interval = 30 * time.Second
	}
	go func() {
		ticker := time.NewTicker(interval)
		defer ticker.Stop()
		for {
			select {
			case <-ctx.Done():
				return
			case <-ticker.C:
				if err := s.FlushStats(); err != nil {
					log.Printf("relay: failed to flush stats: %v", err)
				}
			}
		}
	}()
}

func randomID() string {
	var b [8]byte
	_, _ = rand.Read(b[:])
	return hex.EncodeToString(b[:])
}

func isHopByHop(h string) bool {
	switch strings.ToLower(h) {
	case "connection", "keep-alive", "proxy-authenticate", "proxy-authorization", "te", "trailers", "transfer-encoding", "upgrade":
		return true
	default:
		return false
	}
}

func writeJSON(w http.ResponseWriter, status int, payload any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(payload)
}
