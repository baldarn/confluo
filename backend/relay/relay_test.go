package relay_test

import (
	"bytes"
	"context"
	"crypto/hmac"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/baldarn/confluo/relay/internal/client"
	"github.com/baldarn/confluo/relay/internal/policy"
	"github.com/baldarn/confluo/relay/internal/server"
	"github.com/baldarn/confluo/relay/internal/store"
)

func TestPolicyAllowlist(t *testing.T) {
	cases := []struct {
		in     string
		target policy.Target
		out    string
	}{
		{"/_matrix/client/versions", policy.TargetSynapse, "/_matrix/client/versions"},
		{"/_matrix/client/v3/sync", policy.TargetSynapse, "/_matrix/client/v3/sync"},
		{"/_matrix/media/v3/download/a/b", policy.TargetSynapse, "/_matrix/media/v3/download/a/b"},
		{"/.well-known/matrix/client", policy.TargetSynapse, "/.well-known/matrix/client"},
		{"/_confluo/stt/transcribe", policy.TargetStt, "/transcribe"},
		{"/_confluo/stt/transcriptions/$ev1", policy.TargetStt, "/transcriptions/$ev1"},
		{"/_matrix/federation/v1/version", policy.TargetDeny, ""},
		{"/_synapse/admin/v1/users", policy.TargetDeny, ""},
		{"/index.html", policy.TargetDeny, ""},
		{"/_matrix/client/../../etc/passwd", policy.TargetDeny, ""},
	}
	for _, tc := range cases {
		gotTarget, gotPath := policy.RoutePath(tc.in)
		if gotTarget != tc.target || gotPath != tc.out {
			t.Errorf("RoutePath(%q) = (%q, %q), want (%q, %q)", tc.in, gotTarget, gotPath, tc.target, tc.out)
		}
	}
}

func TestEndToEndRelayTunnelAndBilling(t *testing.T) {
	// Mock local Synapse and STT backends on user's home PC.
	mockSynapse := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path == "/_matrix/client/versions" {
			w.Header().Set("Content-Type", "application/json")
			_, _ = w.Write([]byte(`{"versions":["v1.11"],"unstable_features":{"org.matrix.simplified_msc3575":true}}`))
			return
		}
		http.NotFound(w, r)
	}))
	defer mockSynapse.Close()

	mockStt := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("X-Stt-Path", r.URL.Path)
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write([]byte(`{"text":"ciao"}`))
	}))
	defer mockStt.Close()

	now := time.Date(2026, 12, 11, 10, 0, 0, 0, time.UTC)
	st, err := store.New("")
	if err != nil {
		t.Fatal(err)
	}
	st.SetClock(func() time.Time { return now })

	webhookSecret := "test-billing-secret"
	relaySrv := server.New(server.Config{
		BaseDomain:    "relay.confluo.app",
		WebhookSecret: webhookSecret,
		PoWDifficulty: 8,
	}, st)
	ts := httptest.NewServer(relaySrv)
	defer ts.Close()

	// 1. Provision a 30-day free trial via PoW challenge.
	resp, err := postTrialWithPoW(ts.URL, "")
	if err != nil {
		t.Fatal(err)
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusCreated {
		t.Fatalf("expected 201 Created, got %d", resp.StatusCode)
	}
	var trial struct {
		Slug           string        `json:"slug"`
		Domain         string        `json:"domain"`
		Token          string        `json:"token"`
		TrialExpiresAt string        `json:"trial_expires_at"`
		Pricing        store.Pricing `json:"pricing"`
	}
	if err := json.NewDecoder(resp.Body).Decode(&trial); err != nil {
		t.Fatal(err)
	}
	if trial.Pricing.TrialDays != 30 || trial.Pricing.MonthlyEUR != 2.99 || trial.Pricing.YearlyEUR != 29.00 {
		t.Fatalf("unexpected pricing: %+v", trial.Pricing)
	}

	// Before the tunnel ever connects, /internal/tls-ask must deny cert issuance for ghost trials.
	askBefore, err := http.Get(ts.URL + "/internal/tls-ask?domain=" + url.QueryEscape(trial.Domain))
	if err != nil {
		t.Fatal(err)
	}
	_ = askBefore.Body.Close()
	if askBefore.StatusCode != http.StatusForbidden {
		t.Fatalf("expected 403 on /internal/tls-ask before first tunnel connect, got %d", askBefore.StatusCode)
	}

	// 2. Start the home-PC relay client.
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	cl := client.New(client.Config{
		RelayURL:        ts.URL,
		Token:           trial.Token,
		SynapseUpstream: mockSynapse.URL,
		SttUpstream:     mockStt.URL,
		PingInterval:    5 * time.Second,
	})
	go func() { _ = cl.Run(ctx) }()

	// Wait until status reports connected=true.
	deadline := time.Now().Add(3 * time.Second)
	connected := false
	for time.Now().Before(deadline) {
		req, _ := http.NewRequest(http.MethodGet, ts.URL+"/api/v1/status", nil)
		req.Header.Set("Authorization", "Bearer "+trial.Token)
		r, err := http.DefaultClient.Do(req)
		if err == nil {
			var stResp struct {
				Connected bool `json:"connected"`
			}
			_ = json.NewDecoder(r.Body).Decode(&stResp)
			_ = r.Body.Close()
			if stResp.Connected {
				connected = true
				break
			}
		}
		time.Sleep(50 * time.Millisecond)
	}
	if !connected {
		t.Fatal("relay client did not connect in time")
	}

	// Once connected, /internal/tls-ask allows certificate issuance.
	askAfter, err := http.Get(ts.URL + "/internal/tls-ask?domain=" + url.QueryEscape(trial.Domain))
	if err != nil {
		t.Fatal(err)
	}
	_ = askAfter.Body.Close()
	if askAfter.StatusCode != http.StatusOK {
		t.Fatalf("expected 200 on /internal/tls-ask after tunnel connect, got %d", askAfter.StatusCode)
	}

	// 3. Mobile app hits Matrix client endpoint through subdomain.
	req, _ := http.NewRequest(http.MethodGet, ts.URL+"/_matrix/client/versions", nil)
	req.Host = trial.Domain
	mResp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	body, _ := io.ReadAll(mResp.Body)
	_ = mResp.Body.Close()
	if mResp.StatusCode != http.StatusOK || !bytes.Contains(body, []byte("simplified_msc3575")) {
		t.Fatalf("unexpected matrix response (%d): %s", mResp.StatusCode, string(body))
	}

	// 4. STT route works and strips /_confluo/stt prefix.
	sttReq, _ := http.NewRequest(http.MethodPost, ts.URL+"/_confluo/stt/transcribe", bytes.NewBufferString("audio"))
	sttReq.Host = trial.Domain
	sResp, err := http.DefaultClient.Do(sttReq)
	if err != nil {
		t.Fatal(err)
	}
	_ = sResp.Body.Close()
	if sResp.StatusCode != http.StatusOK || sResp.Header.Get("X-Stt-Path") != "/transcribe" {
		t.Fatalf("unexpected stt response: status=%d path=%q", sResp.StatusCode, sResp.Header.Get("X-Stt-Path"))
	}

	// 5. Federation, double-encoded traversal, and arbitrary web paths are blocked.
	badReq, _ := http.NewRequest(http.MethodGet, ts.URL+"/_matrix/federation/v1/version", nil)
	badReq.Host = trial.Domain
	bResp, err := http.DefaultClient.Do(badReq)
	if err != nil {
		t.Fatal(err)
	}
	_ = bResp.Body.Close()
	if bResp.StatusCode != http.StatusForbidden {
		t.Fatalf("expected 403 Forbidden for federation path, got %d", bResp.StatusCode)
	}

	dblReq, _ := http.NewRequest(http.MethodGet, ts.URL+"/_matrix/client/%252e%252e/%252e%252e/_synapse/admin/v1/users", nil)
	dblReq.Host = trial.Domain
	dResp, err := http.DefaultClient.Do(dblReq)
	if err != nil {
		t.Fatal(err)
	}
	_ = dResp.Body.Close()
	if dResp.StatusCode == http.StatusOK {
		t.Fatalf("double-encoded traversal must not succeed, got %d", dResp.StatusCode)
	}

	// 6. After 31 days without payment, relay returns 402 Payment Required.
	now = now.Add(31 * 24 * time.Hour)
	expReq, _ := http.NewRequest(http.MethodGet, ts.URL+"/_matrix/client/versions", nil)
	expReq.Host = trial.Domain
	eResp, err := http.DefaultClient.Do(expReq)
	if err != nil {
		t.Fatal(err)
	}
	_ = eResp.Body.Close()
	if eResp.StatusCode != http.StatusPaymentRequired {
		t.Fatalf("expected 402 Payment Required after trial expiry, got %d", eResp.StatusCode)
	}

	// 7. Verified billing webhook reactivates the account.
	paidUntil := now.Add(365 * 24 * time.Hour)
	whBody, _ := json.Marshal(map[string]any{
		"event_id":   "evt_1",
		"slug":       trial.Slug,
		"event":      "subscription.active",
		"paid_until": paidUntil.Format(time.RFC3339),
	})
	sendWebhook := func(body []byte, sentAt time.Time, secret string) (int, map[string]any) {
		t.Helper()
		tsHeader := strconv.FormatInt(sentAt.Unix(), 10)
		mac := hmac.New(sha256.New, []byte(secret))
		mac.Write([]byte(tsHeader + "."))
		mac.Write(body)
		req, _ := http.NewRequest(http.MethodPost, ts.URL+"/api/v1/webhooks/billing", bytes.NewReader(body))
		req.Header.Set("Content-Type", "application/json")
		req.Header.Set("X-Confluo-Timestamp", tsHeader)
		req.Header.Set("X-Confluo-Signature", "sha256="+hex.EncodeToString(mac.Sum(nil)))
		resp, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		defer resp.Body.Close()
		var out map[string]any
		_ = json.NewDecoder(resp.Body).Decode(&out)
		return resp.StatusCode, out
	}

	// Wrong secret, stale and future timestamps are rejected before anything is applied.
	if code, _ := sendWebhook(whBody, now, "wrong-secret"); code != http.StatusUnauthorized {
		t.Fatalf("expected 401 for bad signature, got %d", code)
	}
	if code, _ := sendWebhook(whBody, now.Add(-10*time.Minute), webhookSecret); code != http.StatusUnauthorized {
		t.Fatalf("expected 401 for stale webhook, got %d", code)
	}
	if code, _ := sendWebhook(whBody, now.Add(10*time.Minute), webhookSecret); code != http.StatusUnauthorized {
		t.Fatalf("expected 401 for future webhook, got %d", code)
	}
	noID, _ := json.Marshal(map[string]any{"slug": trial.Slug, "event": "subscription.active"})
	if code, _ := sendWebhook(noID, now, webhookSecret); code != http.StatusBadRequest {
		t.Fatalf("expected 400 for webhook without event_id, got %d", code)
	}

	if code, out := sendWebhook(whBody, now, webhookSecret); code != http.StatusOK || out["duplicate"] == true {
		t.Fatalf("expected 200 OK from billing webhook, got %d %v", code, out)
	}
	// Replaying the same signed event is acknowledged but not applied again.
	if code, out := sendWebhook(whBody, now, webhookSecret); code != http.StatusOK || out["duplicate"] != true {
		t.Fatalf("expected duplicate ack for replayed webhook, got %d %v", code, out)
	}

	// 8. Access is restored immediately.
	okReq, _ := http.NewRequest(http.MethodGet, ts.URL+"/_matrix/client/versions", nil)
	okReq.Host = trial.Domain
	rResp, err := http.DefaultClient.Do(okReq)
	if err != nil {
		t.Fatal(err)
	}
	_ = rResp.Body.Close()
	if rResp.StatusCode != http.StatusOK {
		t.Fatalf("expected 200 OK after billing activation, got %d", rResp.StatusCode)
	}

	// 9. Admin endpoints are not exposed on the public listener.
	pubAdminResp, err := http.Get(ts.URL + "/admin/summary")
	if err != nil {
		t.Fatal(err)
	}
	_ = pubAdminResp.Body.Close()
	if pubAdminResp.StatusCode != http.StatusNotFound {
		t.Fatalf("expected 404 on public /admin/summary, got %d", pubAdminResp.StatusCode)
	}

	// 10. Dedicated AdminHandler requires token and reports live stats and UI.
	adminToken := "super-secret-admin-token"
	adminTS := httptest.NewServer(relaySrv.AdminHandler(adminToken))
	defer adminTS.Close()

	unauthResp, err := http.Get(adminTS.URL + "/admin/summary")
	if err != nil {
		t.Fatal(err)
	}
	_ = unauthResp.Body.Close()
	if unauthResp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("expected 401 without admin token, got %d", unauthResp.StatusCode)
	}

	sumReq, _ := http.NewRequest(http.MethodGet, adminTS.URL+"/admin/summary", nil)
	sumReq.Header.Set("Authorization", "Bearer "+adminToken)
	sumResp, err := http.DefaultClient.Do(sumReq)
	if err != nil {
		t.Fatal(err)
	}
	defer sumResp.Body.Close()
	if sumResp.StatusCode != http.StatusOK {
		t.Fatalf("expected 200 from /admin/summary, got %d", sumResp.StatusCode)
	}
	var summary server.AdminSummary
	if err := json.NewDecoder(sumResp.Body).Decode(&summary); err != nil {
		t.Fatal(err)
	}
	if summary.Counts.AccountsTotal != 1 || summary.Counts.Connected != 1 || summary.Counts.Active != 1 {
		t.Fatalf("unexpected admin counts: %+v", summary.Counts)
	}
	if summary.Totals.Requests < 3 || summary.Totals.BytesOut == 0 {
		t.Fatalf("unexpected admin totals: %+v", summary.Totals)
	}
	if len(summary.Accounts) != 1 || summary.Accounts[0].Slug != trial.Slug || !summary.Accounts[0].Connected {
		t.Fatalf("unexpected admin accounts: %+v", summary.Accounts)
	}

	// Login flow for /admin/ui sets cookie and serves dashboard HTML.
	noRedirectClient := &http.Client{
		CheckRedirect: func(req *http.Request, via []*http.Request) error {
			return http.ErrUseLastResponse
		},
	}
	form := url.Values{"token": {adminToken}}
	loginResp, err := noRedirectClient.PostForm(adminTS.URL+"/admin/login", form)
	if err != nil {
		t.Fatal(err)
	}
	_ = loginResp.Body.Close()
	if loginResp.StatusCode != http.StatusSeeOther || len(loginResp.Cookies()) == 0 {
		t.Fatalf("expected 303 + cookie on /admin/login, got %d", loginResp.StatusCode)
	}
	uiReq, _ := http.NewRequest(http.MethodGet, adminTS.URL+"/admin/ui", nil)
	for _, c := range loginResp.Cookies() {
		uiReq.AddCookie(c)
	}
	uiResp, err := http.DefaultClient.Do(uiReq)
	if err != nil {
		t.Fatal(err)
	}
	uiBody, _ := io.ReadAll(uiResp.Body)
	_ = uiResp.Body.Close()
	if uiResp.StatusCode != http.StatusOK || !strings.Contains(string(uiBody), "Confluo Relay Ops") {
		t.Fatalf("unexpected /admin/ui response: status=%d", uiResp.StatusCode)
	}

	summaryWithCookie := func() int {
		t.Helper()
		req, _ := http.NewRequest(http.MethodGet, adminTS.URL+"/admin/summary", nil)
		for _, c := range loginResp.Cookies() {
			req.AddCookie(c)
		}
		resp, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		_ = resp.Body.Close()
		return resp.StatusCode
	}
	if code := summaryWithCookie(); code != http.StatusOK {
		t.Fatalf("expected session cookie to authorize /admin/summary, got %d", code)
	}

	// Cross-site form posts are rejected even with a valid session cookie.
	csrfReq, _ := http.NewRequest(http.MethodPost, adminTS.URL+"/admin/accounts/"+trial.Slug+"/pause", nil)
	csrfReq.Header.Set("Origin", "https://evil.example")
	for _, c := range loginResp.Cookies() {
		csrfReq.AddCookie(c)
	}
	csrfResp, err := http.DefaultClient.Do(csrfReq)
	if err != nil {
		t.Fatal(err)
	}
	_ = csrfResp.Body.Close()
	if csrfResp.StatusCode != http.StatusForbidden {
		t.Fatalf("expected 403 for cross-origin admin action, got %d", csrfResp.StatusCode)
	}

	// Logout revokes the session server-side: the old cookie stops working.
	logoutReq, _ := http.NewRequest(http.MethodPost, adminTS.URL+"/admin/logout", nil)
	for _, c := range loginResp.Cookies() {
		logoutReq.AddCookie(c)
	}
	logoutResp, err := noRedirectClient.Do(logoutReq)
	if err != nil {
		t.Fatal(err)
	}
	_ = logoutResp.Body.Close()
	if code := summaryWithCookie(); code != http.StatusUnauthorized {
		t.Fatalf("expected revoked session cookie to be rejected, got %d", code)
	}

	// Disconnect client and confirm connected count drops to 0.
	cancel()
	deadline = time.Now().Add(3 * time.Second)
	disconnected := false
	for time.Now().Before(deadline) {
		if relaySrv.BuildAdminSummary().Counts.Connected == 0 {
			disconnected = true
			break
		}
		time.Sleep(50 * time.Millisecond)
	}
	if !disconnected {
		t.Fatal("expected connected count to drop to 0 after client cancel")
	}
}

type testChallenge struct {
	Challenge  string `json:"challenge"`
	Difficulty int    `json:"difficulty"`
	ExpiresAt  int64  `json:"expires_at"`
	Signature  string `json:"signature"`
}

func solveTestPoW(challenge string, difficulty int) string {
	if difficulty <= 0 {
		return "0"
	}
	fullBytes := difficulty / 8
	remBits := difficulty % 8
	mask := byte(0xFF << (8 - remBits))
	for n := 0; ; n++ {
		nonce := fmt.Sprintf("%d", n)
		d := sha256.Sum256([]byte(challenge + ":" + nonce))
		ok := true
		for i := 0; i < fullBytes; i++ {
			if d[i] != 0 {
				ok = false
				break
			}
		}
		if ok && remBits > 0 && d[fullBytes]&mask != 0 {
			ok = false
		}
		if ok {
			return nonce
		}
	}
}

func fetchTestChallenge(baseURL, xff string) (testChallenge, error) {
	req, _ := http.NewRequest(http.MethodGet, baseURL+"/api/v1/trials/challenge", nil)
	if xff != "" {
		req.Header.Set("X-Forwarded-For", xff)
	}
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		return testChallenge{}, err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return testChallenge{}, fmt.Errorf("challenge status %d", resp.StatusCode)
	}
	var ch testChallenge
	if err := json.NewDecoder(resp.Body).Decode(&ch); err != nil {
		return testChallenge{}, err
	}
	return ch, nil
}

func postTrialWithPoW(baseURL, xff string) (*http.Response, error) {
	ch, err := fetchTestChallenge(baseURL, xff)
	if err != nil {
		return nil, err
	}
	nonce := solveTestPoW(ch.Challenge, ch.Difficulty)
	payload, _ := json.Marshal(map[string]any{
		"challenge":  ch.Challenge,
		"difficulty": ch.Difficulty,
		"expires_at": ch.ExpiresAt,
		"signature":  ch.Signature,
		"nonce":      nonce,
	})
	req, _ := http.NewRequest(http.MethodPost, baseURL+"/api/v1/trials", bytes.NewReader(payload))
	req.Header.Set("Content-Type", "application/json")
	if xff != "" {
		req.Header.Set("X-Forwarded-For", xff)
	}
	return http.DefaultClient.Do(req)
}

func TestTrialPoWValidationAndReplayProtection(t *testing.T) {
	now := time.Date(2026, 12, 11, 12, 0, 0, 0, time.UTC)
	st, err := store.New("")
	if err != nil {
		t.Fatal(err)
	}
	st.SetClock(func() time.Time { return now })

	srv := server.New(server.Config{
		BaseDomain:            "relay.confluo.app",
		PoWDifficulty:         10,
		MaxTrialsPerIPPerHour: 10,
	}, st)
	ts := httptest.NewServer(srv)
	defer ts.Close()

	// Missing PoW body must be rejected.
	r, err := http.Post(ts.URL+"/api/v1/trials", "application/json", strings.NewReader("{}"))
	if err != nil {
		t.Fatal(err)
	}
	_ = r.Body.Close()
	if r.StatusCode != http.StatusBadRequest {
		t.Fatalf("expected 400 for empty PoW, got %d", r.StatusCode)
	}

	ch, err := fetchTestChallenge(ts.URL, "")
	if err != nil {
		t.Fatal(err)
	}
	nonce := solveTestPoW(ch.Challenge, ch.Difficulty)
	validBody, _ := json.Marshal(map[string]any{
		"challenge":  ch.Challenge,
		"difficulty": ch.Difficulty,
		"expires_at": ch.ExpiresAt,
		"signature":  ch.Signature,
		"nonce":      nonce,
	})

	// Tampered signature must fail.
	badSigBody, _ := json.Marshal(map[string]any{
		"challenge":  ch.Challenge,
		"difficulty": ch.Difficulty,
		"expires_at": ch.ExpiresAt,
		"signature":  "deadbeef",
		"nonce":      nonce,
	})
	r, _ = http.Post(ts.URL+"/api/v1/trials", "application/json", bytes.NewReader(badSigBody))
	_ = r.Body.Close()
	if r.StatusCode != http.StatusBadRequest {
		t.Fatalf("expected 400 for invalid signature, got %d", r.StatusCode)
	}

	// Valid PoW succeeds.
	r, _ = http.Post(ts.URL+"/api/v1/trials", "application/json", bytes.NewReader(validBody))
	_ = r.Body.Close()
	if r.StatusCode != http.StatusCreated {
		t.Fatalf("expected 201 for valid PoW, got %d", r.StatusCode)
	}

	// Replaying the exact same PoW must fail.
	r, _ = http.Post(ts.URL+"/api/v1/trials", "application/json", bytes.NewReader(validBody))
	_ = r.Body.Close()
	if r.StatusCode != http.StatusBadRequest {
		t.Fatalf("expected 400 for replayed PoW, got %d", r.StatusCode)
	}

	// Expired challenge must fail.
	ch2, err := fetchTestChallenge(ts.URL, "")
	if err != nil {
		t.Fatal(err)
	}
	nonce2 := solveTestPoW(ch2.Challenge, ch2.Difficulty)
	now = now.Add(10 * time.Minute)
	expBody, _ := json.Marshal(map[string]any{
		"challenge":  ch2.Challenge,
		"difficulty": ch2.Difficulty,
		"expires_at": ch2.ExpiresAt,
		"signature":  ch2.Signature,
		"nonce":      nonce2,
	})
	r, _ = http.Post(ts.URL+"/api/v1/trials", "application/json", bytes.NewReader(expBody))
	_ = r.Body.Close()
	if r.StatusCode != http.StatusBadRequest {
		t.Fatalf("expected 400 for expired PoW, got %d", r.StatusCode)
	}
}

func TestTrialRateLimitsAndXFFSpoofing(t *testing.T) {
	now := time.Date(2026, 12, 11, 12, 0, 0, 0, time.UTC)
	st, err := store.New("")
	if err != nil {
		t.Fatal(err)
	}
	st.SetClock(func() time.Time { return now })

	srv := server.New(server.Config{
		BaseDomain:               "relay.confluo.app",
		PoWDifficulty:            8,
		MaxTrialsPerIPPerHour:    2,
		MaxTrialsPerSubnetPerDay: 3,
		MaxTrialsGlobalPerHour:   4,
		MaxTrialsGlobalPerDay:    10,
	}, st)
	ts := httptest.NewServer(srv)
	defer ts.Close()

	// Spoofing leftmost X-Forwarded-For (single header or multiple headers) must NOT bypass per-IP limit.
	for i, xff := range []string{"1.1.1.1, 198.51.100.10", "2.2.2.2, 198.51.100.10"} {
		resp, err := postTrialWithPoW(ts.URL, xff)
		if err != nil {
			t.Fatal(err)
		}
		_ = resp.Body.Close()
		if resp.StatusCode != http.StatusCreated {
			t.Fatalf("request %d expected 201, got %d", i+1, resp.StatusCode)
		}
	}
	// Multiple X-Forwarded-For header lines: attacker sends spoofed first header, proxy appends second header.
	chMulti, err := fetchTestChallenge(ts.URL, "198.51.100.10")
	if err != nil {
		t.Fatal(err)
	}
	multiPayload, _ := json.Marshal(map[string]any{
		"challenge":  chMulti.Challenge,
		"difficulty": chMulti.Difficulty,
		"expires_at": chMulti.ExpiresAt,
		"signature":  chMulti.Signature,
		"nonce":      solveTestPoW(chMulti.Challenge, chMulti.Difficulty),
	})
	multiReq, _ := http.NewRequest(http.MethodPost, ts.URL+"/api/v1/trials", bytes.NewReader(multiPayload))
	multiReq.Header.Set("Content-Type", "application/json")
	multiReq.Header.Add("X-Forwarded-For", "3.3.3.3")
	multiReq.Header.Add("X-Forwarded-For", "198.51.100.10")
	resp, err := http.DefaultClient.Do(multiReq)
	if err != nil {
		t.Fatal(err)
	}
	_ = resp.Body.Close()
	if resp.StatusCode != http.StatusTooManyRequests {
		t.Fatalf("expected 429 on 3rd request via multi-header XFF from same real IP, got %d", resp.StatusCode)
	}

	// Another IP in the same /24 succeeds once (3rd in subnet), then 4th in subnet is blocked.
	resp, err = postTrialWithPoW(ts.URL, "198.51.100.20")
	if err != nil {
		t.Fatal(err)
	}
	_ = resp.Body.Close()
	if resp.StatusCode != http.StatusCreated {
		t.Fatalf("expected 201 for 3rd request in /24, got %d", resp.StatusCode)
	}
	resp, err = postTrialWithPoW(ts.URL, "198.51.100.21")
	if err != nil {
		t.Fatal(err)
	}
	_ = resp.Body.Close()
	if resp.StatusCode != http.StatusTooManyRequests {
		t.Fatalf("expected 429 on 4th request in same /24, got %d", resp.StatusCode)
	}

	// Different /24 hits global hourly limit (4 total allowed; 5th blocked).
	resp, err = postTrialWithPoW(ts.URL, "203.0.113.5")
	if err != nil {
		t.Fatal(err)
	}
	_ = resp.Body.Close()
	if resp.StatusCode != http.StatusCreated {
		t.Fatalf("expected 201 for 4th global request, got %d", resp.StatusCode)
	}
	resp, err = postTrialWithPoW(ts.URL, "203.0.114.5")
	if err != nil {
		t.Fatal(err)
	}
	_ = resp.Body.Close()
	if resp.StatusCode != http.StatusTooManyRequests {
		t.Fatalf("expected 429 on 5th global request in same hour, got %d", resp.StatusCode)
	}
}

func TestStoreGCAndAccountCap(t *testing.T) {
	now := time.Date(2026, 12, 11, 12, 0, 0, 0, time.UTC)
	st, err := store.New("")
	if err != nil {
		t.Fatal(err)
	}
	st.SetClock(func() time.Time { return now })
	st.SetMaxAccounts(2)

	ghost, _, err := st.CreateTrial()
	if err != nil {
		t.Fatal(err)
	}
	connected, _, err := st.CreateTrial()
	if err != nil {
		t.Fatal(err)
	}
	if err := st.MarkConnected(connected.Slug); err != nil {
		t.Fatal(err)
	}

	// Capacity reached before 24h -> CreateTrial fails with ErrStoreFull.
	if _, _, err := st.CreateTrial(); err != store.ErrStoreFull {
		t.Fatalf("expected ErrStoreFull, got %v", err)
	}

	// Advance 25h: ghost trial was never connected, so CreateTrial auto-prunes it and succeeds.
	now = now.Add(25 * time.Hour)
	replacement, _, err := st.CreateTrial()
	if err != nil {
		t.Fatalf("expected CreateTrial to succeed after auto-pruning ghost: %v", err)
	}
	if _, exists := st.GetBySlug(ghost.Slug); exists {
		t.Fatal("ghost account should have been pruned")
	}
	if _, exists := st.GetBySlug(connected.Slug); !exists {
		t.Fatal("connected account must not be pruned at 25h")
	}
	if _, exists := st.GetBySlug(replacement.Slug); !exists {
		t.Fatal("replacement account should exist")
	}

	// Advance 65 days: connected trial expired >30d ago and should be pruned by PruneStale.
	now = now.Add(65 * 24 * time.Hour)
	removed := st.PruneStale(store.DefaultNeverConnectedTTL, store.DefaultExpiredAccountTTL)
	if len(removed) != 2 {
		t.Fatalf("expected 2 pruned accounts, got %d", len(removed))
	}
	if len(st.List()) != 0 {
		t.Fatalf("expected 0 remaining accounts, got %d", len(st.List()))
	}
}

func TestAdminPauseResumeAndDeauth(t *testing.T) {
	mockSynapse := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write([]byte(`{"ok":true}`))
	}))
	defer mockSynapse.Close()

	now := time.Date(2026, 12, 11, 15, 0, 0, 0, time.UTC)
	st, err := store.New("")
	if err != nil {
		t.Fatal(err)
	}
	st.SetClock(func() time.Time { return now })

	relaySrv := server.New(server.Config{
		BaseDomain:    "relay.confluo.app",
		PoWDifficulty: 8,
	}, st)
	ts := httptest.NewServer(relaySrv)
	defer ts.Close()

	adminToken := "admin-actions-secret"
	adminTS := httptest.NewServer(relaySrv.AdminHandler(adminToken))
	defer adminTS.Close()

	acc, token, err := st.CreateTrial()
	if err != nil {
		t.Fatal(err)
	}
	domain := acc.Slug + ".relay.confluo.app"

	// Start client and wait for tunnel connection.
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	cl := client.New(client.Config{
		RelayURL:        ts.URL,
		Token:           token,
		SynapseUpstream: mockSynapse.URL,
		PingInterval:    5 * time.Second,
	})
	go func() { _ = cl.Run(ctx) }()

	waitConnected := func(want bool) {
		t.Helper()
		deadline := time.Now().Add(4 * time.Second)
		for time.Now().Before(deadline) {
			sum := relaySrv.BuildAdminSummary()
			if len(sum.Accounts) == 1 && sum.Accounts[0].Connected == want {
				return
			}
			time.Sleep(50 * time.Millisecond)
		}
		t.Fatalf("timed out waiting for connected=%v", want)
	}
	waitConnected(true)

	// Unauthenticated request must return 401.
	unauthReq, _ := http.NewRequest(http.MethodPost, adminTS.URL+"/admin/accounts/"+acc.Slug+"/pause", nil)
	unauthResp, err := http.DefaultClient.Do(unauthReq)
	if err != nil {
		t.Fatal(err)
	}
	_ = unauthResp.Body.Close()
	if unauthResp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("expected 401 for unauthenticated pause, got %d", unauthResp.StatusCode)
	}

	adminPost := func(path string) *http.Response {
		t.Helper()
		req, _ := http.NewRequest(http.MethodPost, adminTS.URL+path, nil)
		req.Header.Set("Authorization", "Bearer "+adminToken)
		resp, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		return resp
	}

	// Unknown slug must return 404.
	notFoundResp := adminPost("/admin/accounts/u-doesnotexist/pause")
	_ = notFoundResp.Body.Close()
	if notFoundResp.StatusCode != http.StatusNotFound {
		t.Fatalf("expected 404 for unknown slug, got %d", notFoundResp.StatusCode)
	}

	// 1. Pause disconnects the active tunnel and blocks proxy + tls-ask.
	pauseResp := adminPost("/admin/accounts/" + acc.Slug + "/pause")
	var pauseBody struct {
		OK           bool   `json:"ok"`
		Status       string `json:"status"`
		Suspended    bool   `json:"suspended"`
		HasToken     bool   `json:"has_token"`
		Disconnected bool   `json:"disconnected"`
	}
	if err := json.NewDecoder(pauseResp.Body).Decode(&pauseBody); err != nil {
		t.Fatal(err)
	}
	_ = pauseResp.Body.Close()
	if pauseResp.StatusCode != http.StatusOK || !pauseBody.OK || !pauseBody.Suspended || !pauseBody.Disconnected || !pauseBody.HasToken || pauseBody.Status != "suspended" {
		t.Fatalf("unexpected pause response (%d): %+v", pauseResp.StatusCode, pauseBody)
	}

	waitConnected(false)

	proxyReq, _ := http.NewRequest(http.MethodGet, ts.URL+"/_matrix/client/versions", nil)
	proxyReq.Host = domain
	proxyResp, err := http.DefaultClient.Do(proxyReq)
	if err != nil {
		t.Fatal(err)
	}
	_ = proxyResp.Body.Close()
	if proxyResp.StatusCode != http.StatusForbidden {
		t.Fatalf("expected 403 on paused subdomain, got %d", proxyResp.StatusCode)
	}

	tlsResp, err := http.Get(ts.URL + "/internal/tls-ask?domain=" + url.QueryEscape(domain))
	if err != nil {
		t.Fatal(err)
	}
	_ = tlsResp.Body.Close()
	if tlsResp.StatusCode != http.StatusForbidden {
		t.Fatalf("expected 403 on tls-ask for paused account, got %d", tlsResp.StatusCode)
	}

	// 2. Resume allows the client to reconnect and restores proxy traffic.
	resumeResp := adminPost("/admin/accounts/" + acc.Slug + "/resume")
	_ = resumeResp.Body.Close()
	if resumeResp.StatusCode != http.StatusOK {
		t.Fatalf("expected 200 on resume, got %d", resumeResp.StatusCode)
	}

	waitConnected(true)

	okReq, _ := http.NewRequest(http.MethodGet, ts.URL+"/_matrix/client/versions", nil)
	okReq.Host = domain
	okResp, err := http.DefaultClient.Do(okReq)
	if err != nil {
		t.Fatal(err)
	}
	_ = okResp.Body.Close()
	if okResp.StatusCode != http.StatusOK {
		t.Fatalf("expected 200 on resumed subdomain, got %d", okResp.StatusCode)
	}

	// 3. Deauth disconnects the tunnel and revokes the relay token permanently.
	deauthResp := adminPost("/admin/accounts/" + acc.Slug + "/deauth")
	var deauthBody struct {
		OK           bool `json:"ok"`
		HasToken     bool `json:"has_token"`
		Disconnected bool `json:"disconnected"`
	}
	if err := json.NewDecoder(deauthResp.Body).Decode(&deauthBody); err != nil {
		t.Fatal(err)
	}
	_ = deauthResp.Body.Close()
	if deauthResp.StatusCode != http.StatusOK || !deauthBody.OK || deauthBody.HasToken || !deauthBody.Disconnected {
		t.Fatalf("unexpected deauth response (%d): %+v", deauthResp.StatusCode, deauthBody)
	}

	waitConnected(false)

	// Status with old token now returns 401.
	stReq, _ := http.NewRequest(http.MethodGet, ts.URL+"/api/v1/status", nil)
	stReq.Header.Set("Authorization", "Bearer "+token)
	stResp, err := http.DefaultClient.Do(stReq)
	if err != nil {
		t.Fatal(err)
	}
	_ = stResp.Body.Close()
	if stResp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("expected 401 for revoked token on /api/v1/status, got %d", stResp.StatusCode)
	}

	// Subdomain proxy for deauthenticated account returns 403.
	deauthProxyReq, _ := http.NewRequest(http.MethodGet, ts.URL+"/_matrix/client/versions", nil)
	deauthProxyReq.Host = domain
	deauthProxyResp, err := http.DefaultClient.Do(deauthProxyReq)
	if err != nil {
		t.Fatal(err)
	}
	_ = deauthProxyResp.Body.Close()
	if deauthProxyResp.StatusCode != http.StatusForbidden {
		t.Fatalf("expected 403 on deauthenticated subdomain, got %d", deauthProxyResp.StatusCode)
	}

	// Summary shows has_token=false.
	sum := relaySrv.BuildAdminSummary()
	if len(sum.Accounts) != 1 || sum.Accounts[0].HasToken {
		t.Fatalf("expected has_token=false in admin summary, got %+v", sum.Accounts)
	}
}

func TestAdminDeleteAccount(t *testing.T) {
	mockSynapse := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write([]byte(`{"ok":true}`))
	}))
	defer mockSynapse.Close()

	now := time.Date(2026, 12, 11, 16, 0, 0, 0, time.UTC)
	storePath := filepath.Join(t.TempDir(), "accounts.json")
	st, err := store.New(storePath)
	if err != nil {
		t.Fatal(err)
	}
	st.SetClock(func() time.Time { return now })

	relaySrv := server.New(server.Config{
		BaseDomain:    "relay.confluo.app",
		PoWDifficulty: 8,
	}, st)
	ts := httptest.NewServer(relaySrv)
	defer ts.Close()

	adminToken := "admin-delete-secret"
	adminTS := httptest.NewServer(relaySrv.AdminHandler(adminToken))
	defer adminTS.Close()

	acc, token, err := st.CreateTrial()
	if err != nil {
		t.Fatal(err)
	}
	domain := acc.Slug + ".relay.confluo.app"

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	cl := client.New(client.Config{
		RelayURL:        ts.URL,
		Token:           token,
		SynapseUpstream: mockSynapse.URL,
		PingInterval:    5 * time.Second,
	})
	go func() { _ = cl.Run(ctx) }()

	deadline := time.Now().Add(4 * time.Second)
	connected := false
	for time.Now().Before(deadline) {
		sum := relaySrv.BuildAdminSummary()
		if len(sum.Accounts) == 1 && sum.Accounts[0].Connected {
			connected = true
			break
		}
		time.Sleep(50 * time.Millisecond)
	}
	if !connected {
		t.Fatal("relay client did not connect in time")
	}

	// Unauthenticated delete returns 401.
	unauthReq, _ := http.NewRequest(http.MethodPost, adminTS.URL+"/admin/accounts/"+acc.Slug+"/delete", nil)
	unauthResp, err := http.DefaultClient.Do(unauthReq)
	if err != nil {
		t.Fatal(err)
	}
	_ = unauthResp.Body.Close()
	if unauthResp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("expected 401 for unauthenticated delete, got %d", unauthResp.StatusCode)
	}

	// Cross-origin delete returns 403.
	csrfReq, _ := http.NewRequest(http.MethodPost, adminTS.URL+"/admin/accounts/"+acc.Slug+"/delete", nil)
	csrfReq.Header.Set("Authorization", "Bearer "+adminToken)
	csrfReq.Header.Set("Origin", "https://evil.example")
	csrfResp, err := http.DefaultClient.Do(csrfReq)
	if err != nil {
		t.Fatal(err)
	}
	_ = csrfResp.Body.Close()
	if csrfResp.StatusCode != http.StatusForbidden {
		t.Fatalf("expected 403 for cross-origin delete, got %d", csrfResp.StatusCode)
	}

	adminPost := func(path string) *http.Response {
		t.Helper()
		req, _ := http.NewRequest(http.MethodPost, adminTS.URL+path, nil)
		req.Header.Set("Authorization", "Bearer "+adminToken)
		resp, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		return resp
	}

	// Unknown slug returns 404.
	notFoundResp := adminPost("/admin/accounts/u-doesnotexist/delete")
	_ = notFoundResp.Body.Close()
	if notFoundResp.StatusCode != http.StatusNotFound {
		t.Fatalf("expected 404 for unknown slug, got %d", notFoundResp.StatusCode)
	}

	// Delete removes the account, disconnects the tunnel, and persists the removal.
	delResp := adminPost("/admin/accounts/" + acc.Slug + "/delete")
	var delBody struct {
		OK           bool   `json:"ok"`
		Action       string `json:"action"`
		Slug         string `json:"slug"`
		Status       string `json:"status"`
		HasToken     bool   `json:"has_token"`
		Disconnected bool   `json:"disconnected"`
	}
	if err := json.NewDecoder(delResp.Body).Decode(&delBody); err != nil {
		t.Fatal(err)
	}
	_ = delResp.Body.Close()
	if delResp.StatusCode != http.StatusOK || !delBody.OK || delBody.Action != "delete" || delBody.Slug != acc.Slug || delBody.Status != "deleted" || delBody.HasToken || !delBody.Disconnected {
		t.Fatalf("unexpected delete response (%d): %+v", delResp.StatusCode, delBody)
	}

	// Summary no longer lists the account.
	sum := relaySrv.BuildAdminSummary()
	if sum.Counts.AccountsTotal != 0 || sum.Counts.Connected != 0 || len(sum.Accounts) != 0 {
		t.Fatalf("expected empty summary after delete, got counts=%+v accounts=%+v", sum.Counts, sum.Accounts)
	}

	// Removal is persisted on disk.
	reloaded, err := store.New(storePath)
	if err != nil {
		t.Fatal(err)
	}
	if _, exists := reloaded.GetBySlug(acc.Slug); exists {
		t.Fatal("deleted account still present after reloading store")
	}

	// Old token is rejected with 401.
	stReq, _ := http.NewRequest(http.MethodGet, ts.URL+"/api/v1/status", nil)
	stReq.Header.Set("Authorization", "Bearer "+token)
	stResp, err := http.DefaultClient.Do(stReq)
	if err != nil {
		t.Fatal(err)
	}
	_ = stResp.Body.Close()
	if stResp.StatusCode != http.StatusUnauthorized {
		t.Fatalf("expected 401 for deleted account token, got %d", stResp.StatusCode)
	}

	// Subdomain proxy returns 404 and tls-ask returns 403.
	proxyReq, _ := http.NewRequest(http.MethodGet, ts.URL+"/_matrix/client/versions", nil)
	proxyReq.Host = domain
	proxyResp, err := http.DefaultClient.Do(proxyReq)
	if err != nil {
		t.Fatal(err)
	}
	_ = proxyResp.Body.Close()
	if proxyResp.StatusCode != http.StatusNotFound {
		t.Fatalf("expected 404 on deleted subdomain, got %d", proxyResp.StatusCode)
	}

	tlsResp, err := http.Get(ts.URL + "/internal/tls-ask?domain=" + url.QueryEscape(domain))
	if err != nil {
		t.Fatal(err)
	}
	_ = tlsResp.Body.Close()
	if tlsResp.StatusCode != http.StatusForbidden {
		t.Fatalf("expected 403 on tls-ask for deleted account, got %d", tlsResp.StatusCode)
	}

	// Deleting again returns 404.
	secondDelResp := adminPost("/admin/accounts/" + acc.Slug + "/delete")
	_ = secondDelResp.Body.Close()
	if secondDelResp.StatusCode != http.StatusNotFound {
		t.Fatalf("expected 404 on second delete, got %d", secondDelResp.StatusCode)
	}

	// Dashboard UI includes the Delete button and in-page confirmation modal (no window.confirm).
	uiReq, _ := http.NewRequest(http.MethodGet, adminTS.URL+"/admin/ui", nil)
	uiReq.Header.Set("Authorization", "Bearer "+adminToken)
	uiResp, err := http.DefaultClient.Do(uiReq)
	if err != nil {
		t.Fatal(err)
	}
	uiBody, _ := io.ReadAll(uiResp.Body)
	_ = uiResp.Body.Close()
	uiHTML := string(uiBody)
	if uiResp.StatusCode != http.StatusOK || !strings.Contains(uiHTML, "actionBtn('Delete'") || !strings.Contains(uiHTML, "id=\"confirmModal\"") || strings.Contains(uiHTML, "window.confirm") {
		t.Fatalf("unexpected /admin/ui delete modal markup, status=%d", uiResp.StatusCode)
	}
}

func TestStatsPersistenceAcrossRestart(t *testing.T) {
	mockSynapse := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write([]byte(`{"versions":["v1.11"]}`))
	}))
	defer mockSynapse.Close()

	var clockMu sync.Mutex
	now := time.Date(2026, 12, 11, 17, 0, 0, 0, time.UTC)
	getNow := func() time.Time {
		clockMu.Lock()
		defer clockMu.Unlock()
		return now
	}
	advance := func(d time.Duration) {
		clockMu.Lock()
		now = now.Add(d)
		clockMu.Unlock()
	}
	storePath := filepath.Join(t.TempDir(), "accounts.json")

	st1, err := store.New(storePath)
	if err != nil {
		t.Fatal(err)
	}
	st1.SetClock(getNow)

	srv1 := server.New(server.Config{
		BaseDomain:    "relay.confluo.app",
		PoWDifficulty: 8,
	}, st1)
	ts1 := httptest.NewServer(srv1)

	acc, token, err := st1.CreateTrial()
	if err != nil {
		t.Fatal(err)
	}
	domain := acc.Slug + ".relay.confluo.app"

	ctx1, cancel1 := context.WithCancel(context.Background())
	cl1 := client.New(client.Config{
		RelayURL:        ts1.URL,
		Token:           token,
		SynapseUpstream: mockSynapse.URL,
		PingInterval:    5 * time.Second,
	})
	go func() { _ = cl1.Run(ctx1) }()

	waitConn := func(srv *server.Server) {
		t.Helper()
		deadline := time.Now().Add(4 * time.Second)
		for time.Now().Before(deadline) {
			sum := srv.BuildAdminSummary()
			if len(sum.Accounts) == 1 && sum.Accounts[0].Connected {
				return
			}
			time.Sleep(50 * time.Millisecond)
		}
		t.Fatal("relay client did not connect in time")
	}
	waitConn(srv1)

	// Send 2 proxied requests through server 1.
	advance(2 * time.Minute)
	for i := 0; i < 2; i++ {
		req, _ := http.NewRequest(http.MethodPost, ts1.URL+"/_matrix/client/versions", bytes.NewBufferString("hello"))
		req.Host = domain
		resp, err := http.DefaultClient.Do(req)
		if err != nil {
			t.Fatal(err)
		}
		_ = resp.Body.Close()
		if resp.StatusCode != http.StatusOK {
			t.Fatalf("request %d expected 200, got %d", i+1, resp.StatusCode)
		}
	}

	beforeRestart := srv1.BuildAdminSummary()
	if beforeRestart.Totals.Requests != 2 || beforeRestart.Totals.BytesIn != 10 || beforeRestart.Totals.BytesOut == 0 {
		t.Fatalf("unexpected pre-restart totals: %+v", beforeRestart.Totals)
	}

	// Flush stats and shut down server 1.
	if err := srv1.FlushStats(); err != nil {
		t.Fatal(err)
	}
	cancel1()
	ts1.Close()

	// Start server 2 from the same accounts.json file.
	advance(5 * time.Minute)
	st2, err := store.New(storePath)
	if err != nil {
		t.Fatal(err)
	}
	st2.SetClock(getNow)

	srv2 := server.New(server.Config{
		BaseDomain:    "relay.confluo.app",
		PoWDifficulty: 8,
	}, st2)
	ts2 := httptest.NewServer(srv2)
	defer ts2.Close()

	// Even before the client reconnects, server 2 preserves historical stats and last_seen_at.
	afterRestart := srv2.BuildAdminSummary()
	if afterRestart.Totals.Requests != 2 || afterRestart.Totals.BytesIn != 10 || afterRestart.Totals.BytesOut != beforeRestart.Totals.BytesOut {
		t.Fatalf("stats lost after restart: before=%+v after=%+v", beforeRestart.Totals, afterRestart.Totals)
	}
	if len(afterRestart.Accounts) != 1 || afterRestart.Accounts[0].LastSeenAt == "" {
		t.Fatalf("expected last_seen_at to persist after restart, got %+v", afterRestart.Accounts)
	}

	// Reconnect client and send 1 more request: counters must accumulate (2 -> 3).
	ctx2, cancel2 := context.WithCancel(context.Background())
	defer cancel2()
	cl2 := client.New(client.Config{
		RelayURL:        ts2.URL,
		Token:           token,
		SynapseUpstream: mockSynapse.URL,
		PingInterval:    5 * time.Second,
	})
	go func() { _ = cl2.Run(ctx2) }()
	waitConn(srv2)

	req, _ := http.NewRequest(http.MethodPost, ts2.URL+"/_matrix/client/versions", bytes.NewBufferString("world!"))
	req.Host = domain
	resp, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	_ = resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		t.Fatalf("post-restart request expected 200, got %d", resp.StatusCode)
	}

	accumulated := srv2.BuildAdminSummary()
	if accumulated.Totals.Requests != 3 || accumulated.Totals.BytesIn != 16 {
		t.Fatalf("expected accumulated totals (req=3, in=16), got %+v", accumulated.Totals)
	}

	// Deleting the account and flushing (including direct UpdateStats) must not resurrect it.
	if _, _, err := srv2.DeleteAccount(acc.Slug); err != nil {
		t.Fatal(err)
	}
	if err := st2.UpdateStats(map[string]store.AccountStats{
		acc.Slug: {LastSeenAt: getNow(), RequestsTotal: 99, BytesIn: 100, BytesOut: 200},
	}); err != nil {
		t.Fatal(err)
	}
	if err := srv2.FlushStats(); err != nil {
		t.Fatal(err)
	}
	reloaded, err := store.New(storePath)
	if err != nil {
		t.Fatal(err)
	}
	if _, exists := reloaded.GetBySlug(acc.Slug); exists {
		t.Fatal("deleted account was resurrected by FlushStats")
	}
}
