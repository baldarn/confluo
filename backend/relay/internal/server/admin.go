package server

import (
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/hex"
	"errors"
	"fmt"
	"net/http"
	"net/url"
	"os"
	"sort"
	"strings"
	"sync"
	"time"
)

const (
	adminCookieName = "confluo_admin_session"
	adminSessionTTL = 7 * 24 * time.Hour
)

type AdminCounts struct {
	AccountsTotal int `json:"accounts_total"`
	Connected     int `json:"connected"`
	Trial         int `json:"trial"`
	Active        int `json:"active"`
	Expired       int `json:"expired"`
	Suspended     int `json:"suspended"`
}

type AdminTotals struct {
	Requests int64 `json:"requests"`
	BytesIn  int64 `json:"bytes_in"`
	BytesOut int64 `json:"bytes_out"`
}

type AdminAccountView struct {
	Slug           string `json:"slug"`
	Domain         string `json:"domain"`
	Status         string `json:"status"`
	Suspended      bool   `json:"suspended"`
	HasToken       bool   `json:"has_token"`
	Connected      bool   `json:"connected"`
	ConnectedSince string `json:"connected_since,omitempty"`
	LastSeenAt     string `json:"last_seen_at,omitempty"`
	CreatedAt      string `json:"created_at"`
	TrialExpiresAt string `json:"trial_expires_at"`
	PaidUntil      string `json:"paid_until,omitempty"`
	DaysRemaining  int    `json:"days_remaining"`
	RequestsTotal  int64  `json:"requests_total"`
	BytesIn        int64  `json:"bytes_in"`
	BytesOut       int64  `json:"bytes_out"`
}

type AdminSummary struct {
	BaseDomain    string             `json:"base_domain"`
	Now           string             `json:"now"`
	StartedAt     string             `json:"started_at"`
	UptimeSeconds int64              `json:"uptime_seconds"`
	Counts        AdminCounts        `json:"counts"`
	Totals        AdminTotals        `json:"totals"`
	Accounts      []AdminAccountView `json:"accounts"`
}

func (s *Server) BuildAdminSummary() AdminSummary {
	now := s.store.Now()
	accounts := s.store.List()

	s.mu.RLock()
	connectedSet := make(map[string]bool, len(s.sessions))
	for slug := range s.sessions {
		connectedSet[slug] = true
	}
	statsCopy := make(map[string]slugStats, len(s.stats))
	for slug, st := range s.stats {
		statsCopy[slug] = *st
	}
	s.mu.RUnlock()

	var counts AdminCounts
	var totals AdminTotals
	views := make([]AdminAccountView, 0, len(accounts))

	for _, acc := range accounts {
		status := acc.EffectiveStatus(now)
		connected := connectedSet[acc.Slug]
		st := statsCopy[acc.Slug]

		counts.AccountsTotal++
		if connected {
			counts.Connected++
		}
		switch status {
		case "trial":
			counts.Trial++
		case "active":
			counts.Active++
		case "expired":
			counts.Expired++
		case "suspended":
			counts.Suspended++
		}

		totals.Requests += st.RequestsTotal
		totals.BytesIn += st.BytesIn
		totals.BytesOut += st.BytesOut

		v := AdminAccountView{
			Slug:           acc.Slug,
			Domain:         fmt.Sprintf("%s.%s", acc.Slug, s.cfg.BaseDomain),
			Status:         status,
			Suspended:      acc.Suspended,
			HasToken:       acc.TokenHash != "",
			Connected:      connected,
			CreatedAt:      acc.CreatedAt.UTC().Format(time.RFC3339),
			TrialExpiresAt: acc.TrialExpiresAt.UTC().Format(time.RFC3339),
			DaysRemaining:  acc.DaysRemaining(now),
			RequestsTotal:  st.RequestsTotal,
			BytesIn:        st.BytesIn,
			BytesOut:       st.BytesOut,
		}
		if connected && !st.ConnectedSince.IsZero() {
			v.ConnectedSince = st.ConnectedSince.UTC().Format(time.RFC3339)
		}
		if !st.LastSeenAt.IsZero() {
			v.LastSeenAt = st.LastSeenAt.UTC().Format(time.RFC3339)
		}
		if !acc.PaidUntil.IsZero() {
			v.PaidUntil = acc.PaidUntil.UTC().Format(time.RFC3339)
		}
		views = append(views, v)
	}

	sort.SliceStable(views, func(i, j int) bool {
		if views[i].Connected != views[j].Connected {
			return views[i].Connected
		}
		return views[i].CreatedAt > views[j].CreatedAt
	})

	uptime := int64(now.Sub(s.startedAt).Seconds())
	if uptime < 0 {
		uptime = 0
	}

	return AdminSummary{
		BaseDomain:    s.cfg.BaseDomain,
		Now:           now.UTC().Format(time.RFC3339),
		StartedAt:     s.startedAt.UTC().Format(time.RFC3339),
		UptimeSeconds: uptime,
		Counts:        counts,
		Totals:        totals,
		Accounts:      views,
	}
}

// AdminHandler returns a dedicated HTTP handler for operational inspection and UI.
// It is meant to be bound only on a private/Tailscale interface.
func (s *Server) AdminHandler(token string) http.Handler {
	token = strings.TrimSpace(token)
	var tokenDigest [32]byte
	authEnabled := token != ""
	if authEnabled {
		tokenDigest = sha256.Sum256([]byte(token))
	}

	// Admin UI sessions are random IDs kept server-side (by SHA-256 digest) with an expiry,
	// so logout revokes them and a leaked cookie does not outlive its session.
	var sessionsMu sync.Mutex
	sessions := make(map[[32]byte]time.Time)
	newSession := func() (string, error) {
		buf := make([]byte, 32)
		if _, err := rand.Read(buf); err != nil {
			return "", err
		}
		id := hex.EncodeToString(buf)
		now := s.store.Now()
		sessionsMu.Lock()
		for k, exp := range sessions {
			if !now.Before(exp) {
				delete(sessions, k)
			}
		}
		sessions[sha256.Sum256([]byte(id))] = now.Add(adminSessionTTL)
		sessionsMu.Unlock()
		return id, nil
	}
	dropSession := func(id string) {
		sessionsMu.Lock()
		delete(sessions, sha256.Sum256([]byte(id)))
		sessionsMu.Unlock()
	}

	checkToken := func(candidate string) bool {
		if !authEnabled {
			return true
		}
		if candidate == "" {
			return false
		}
		d := sha256.Sum256([]byte(candidate))
		return subtle.ConstantTimeCompare(d[:], tokenDigest[:]) == 1
	}

	checkCookie := func(val string) bool {
		if !authEnabled {
			return true
		}
		if val == "" {
			return false
		}
		key := sha256.Sum256([]byte(val))
		sessionsMu.Lock()
		defer sessionsMu.Unlock()
		exp, ok := sessions[key]
		if !ok {
			return false
		}
		if !s.store.Now().Before(exp) {
			delete(sessions, key)
			return false
		}
		return true
	}

	// sameOrigin rejects cross-site form posts: browsers always send Origin on POST.
	sameOrigin := func(r *http.Request) bool {
		origin := r.Header.Get("Origin")
		if origin == "" {
			return true
		}
		u, err := url.Parse(origin)
		if err != nil || u.Host == "" {
			return false
		}
		// Behind a reverse proxy that rewrites Host, the public host is in X-Forwarded-Host.
		return strings.EqualFold(u.Host, r.Host) ||
			strings.EqualFold(u.Host, strings.TrimSpace(strings.Split(r.Header.Get("X-Forwarded-Host"), ",")[0]))
	}

	isAuthed := func(r *http.Request) bool {
		if !authEnabled {
			return true
		}
		if checkToken(bearerToken(r)) {
			return true
		}
		if c, err := r.Cookie(adminCookieName); err == nil && checkCookie(c.Value) {
			return true
		}
		return false
	}

	isSecureReq := func(r *http.Request) bool {
		return r.TLS != nil || strings.EqualFold(r.Header.Get("X-Forwarded-Proto"), "https")
	}

	mux := http.NewServeMux()
	mux.HandleFunc("/healthz", func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodGet {
			http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
			return
		}
		writeJSON(w, http.StatusOK, map[string]any{"ok": true})
	})

	mux.HandleFunc("/admin/summary", func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodGet {
			http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
			return
		}
		if !isAuthed(r) {
			w.Header().Set("WWW-Authenticate", `Bearer realm="confluo-relay-admin"`)
			writeJSON(w, http.StatusUnauthorized, map[string]any{"error": "unauthorized"})
			return
		}
		w.Header().Set("Cache-Control", "no-store")
		writeJSON(w, http.StatusOK, s.BuildAdminSummary())
	})

	handleAccountAction := func(action string) http.HandlerFunc {
		return func(w http.ResponseWriter, r *http.Request) {
			if r.Method != http.MethodPost {
				http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
				return
			}
			if !sameOrigin(r) {
				writeJSON(w, http.StatusForbidden, map[string]any{"error": "cross-origin request rejected"})
				return
			}
			if !isAuthed(r) {
				w.Header().Set("WWW-Authenticate", `Bearer realm="confluo-relay-admin"`)
				writeJSON(w, http.StatusUnauthorized, map[string]any{"error": "unauthorized"})
				return
			}
			slug := strings.TrimSpace(r.PathValue("slug"))
			if slug == "" {
				writeJSON(w, http.StatusBadRequest, map[string]any{"error": "missing account slug"})
				return
			}

			var (
				slugOut      string
				statusOut    string
				suspendedOut bool
				hasTokenOut  bool
				disconnected bool
				err          error
			)
			now := s.store.Now()
			switch action {
			case "pause":
				a, disc, e := s.PauseAccount(slug)
				disconnected, err = disc, e
				if err == nil {
					slugOut, statusOut, suspendedOut, hasTokenOut = a.Slug, a.EffectiveStatus(now), a.Suspended, a.TokenHash != ""
				}
			case "resume":
				a, e := s.ResumeAccount(slug)
				err = e
				if err == nil {
					slugOut, statusOut, suspendedOut, hasTokenOut = a.Slug, a.EffectiveStatus(now), a.Suspended, a.TokenHash != ""
				}
			case "deauth":
				a, disc, e := s.DeauthAccount(slug)
				disconnected, err = disc, e
				if err == nil {
					slugOut, statusOut, suspendedOut, hasTokenOut = a.Slug, a.EffectiveStatus(now), a.Suspended, a.TokenHash != ""
				}
			case "delete":
				a, disc, e := s.DeleteAccount(slug)
				disconnected, err = disc, e
				if err == nil {
					slugOut, statusOut, suspendedOut, hasTokenOut = a.Slug, "deleted", false, false
				}
			default:
				http.NotFound(w, r)
				return
			}
			if err != nil {
				if errors.Is(err, os.ErrNotExist) {
					writeJSON(w, http.StatusNotFound, map[string]any{"error": "account not found"})
					return
				}
				writeJSON(w, http.StatusInternalServerError, map[string]any{"error": "failed to update account"})
				return
			}
			w.Header().Set("Cache-Control", "no-store")
			writeJSON(w, http.StatusOK, map[string]any{
				"ok":           true,
				"action":       action,
				"slug":         slugOut,
				"status":       statusOut,
				"suspended":    suspendedOut,
				"has_token":    hasTokenOut,
				"disconnected": disconnected,
			})
		}
	}

	mux.HandleFunc("/admin/accounts/{slug}/pause", handleAccountAction("pause"))
	mux.HandleFunc("/admin/accounts/{slug}/resume", handleAccountAction("resume"))
	mux.HandleFunc("/admin/accounts/{slug}/deauth", handleAccountAction("deauth"))
	mux.HandleFunc("/admin/accounts/{slug}/delete", handleAccountAction("delete"))

	mux.HandleFunc("/admin/login", func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodPost {
			http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
			return
		}
		if !sameOrigin(r) {
			http.Error(w, "cross-origin request rejected", http.StatusForbidden)
			return
		}
		if err := r.ParseForm(); err != nil {
			http.Error(w, "invalid form", http.StatusBadRequest)
			return
		}
		submitted := strings.TrimSpace(r.FormValue("token"))
		if !checkToken(submitted) {
			w.Header().Set("Content-Type", "text/html; charset=utf-8")
			w.WriteHeader(http.StatusUnauthorized)
			_, _ = w.Write([]byte(strings.Replace(adminLoginHTML, "{{ERROR}}", "Invalid admin token.", 1)))
			return
		}
		sessionID, err := newSession()
		if err != nil {
			http.Error(w, "failed to create session", http.StatusInternalServerError)
			return
		}
		http.SetCookie(w, &http.Cookie{
			Name:     adminCookieName,
			Value:    sessionID,
			Path:     "/",
			MaxAge:   int(adminSessionTTL / time.Second),
			HttpOnly: true,
			Secure:   isSecureReq(r),
			SameSite: http.SameSiteStrictMode,
		})
		http.Redirect(w, r, "/admin/ui", http.StatusSeeOther)
	})

	mux.HandleFunc("/admin/logout", func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodPost {
			http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
			return
		}
		if !sameOrigin(r) {
			http.Error(w, "cross-origin request rejected", http.StatusForbidden)
			return
		}
		if c, err := r.Cookie(adminCookieName); err == nil {
			dropSession(c.Value)
		}
		http.SetCookie(w, &http.Cookie{
			Name:     adminCookieName,
			Value:    "",
			Path:     "/",
			MaxAge:   -1,
			HttpOnly: true,
			Secure:   isSecureReq(r),
			SameSite: http.SameSiteStrictMode,
		})
		http.Redirect(w, r, "/admin/ui", http.StatusSeeOther)
	})

	serveUI := func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodGet {
			http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
			return
		}
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		w.Header().Set("Cache-Control", "no-store")
		if !isAuthed(r) {
			_, _ = w.Write([]byte(strings.Replace(adminLoginHTML, "{{ERROR}}", "", 1)))
			return
		}
		_, _ = w.Write([]byte(adminDashboardHTML))
	}

	mux.HandleFunc("/admin/ui", serveUI)
	mux.HandleFunc("/", func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/" {
			http.NotFound(w, r)
			return
		}
		http.Redirect(w, r, "/admin/ui", http.StatusFound)
	})

	return mux
}

const adminLoginHTML = `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Confluo Relay Admin</title>
<style>
  :root { color-scheme: dark; }
  body { margin:0; font-family: ui-sans-serif, system-ui, -apple-system, sans-serif; background:#0b0f14; color:#e6edf3; display:grid; place-items:center; min-height:100vh; }
  .card { width:min(380px, 92vw); background:#111821; border:1px solid #223041; border-radius:12px; padding:24px; box-sizing:border-box; }
  h1 { margin:0 0 8px; font-size:18px; }
  p { margin:0 0 16px; color:#8b9bb0; font-size:13px; }
  input { width:100%; padding:10px 12px; border-radius:8px; border:1px solid #2a3a4e; background:#0b0f14; color:#e6edf3; box-sizing:border-box; font-size:14px; }
  button { margin-top:12px; width:100%; padding:10px; border-radius:8px; border:0; background:#2563eb; color:#fff; font-weight:600; cursor:pointer; }
  .err { color:#f87171; font-size:13px; margin-bottom:10px; min-height:18px; }
</style>
</head>
<body>
  <form class="card" method="post" action="/admin/login">
    <h1>Confluo Relay Admin</h1>
    <p>Enter the admin token to view active tunnels and accounts.</p>
    <div class="err">{{ERROR}}</div>
    <input type="password" name="token" placeholder="Admin token" autofocus required>
    <button type="submit">Sign in</button>
  </form>
</body>
</html>`

const adminDashboardHTML = `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>Confluo Relay — Ops</title>
<style>
  :root { color-scheme: dark; }
  body { margin:0; font-family: ui-sans-serif, system-ui, -apple-system, sans-serif; background:#0b0f14; color:#e6edf3; }
  .wrap { max-width:1120px; margin:0 auto; padding:24px 18px 48px; }
  header { display:flex; flex-wrap:wrap; align-items:center; justify-content:space-between; gap:12px; margin-bottom:20px; }
  h1 { margin:0; font-size:20px; display:flex; align-items:center; gap:10px; }
  .sub { color:#8b9bb0; font-size:13px; margin-top:4px; }
  .actions { display:flex; align-items:center; gap:8px; flex-wrap:wrap; }
  .btn { background:#16202c; color:#e6edf3; border:1px solid #263547; border-radius:8px; padding:7px 12px; font-size:13px; cursor:pointer; text-decoration:none; }
  .btn:hover { background:#1e2b3b; }
  .btn:disabled { opacity:.5; cursor:wait; }
  .btn-sm { padding:4px 9px; font-size:12px; border-radius:6px; }
  .btn-warn { background:#3b270c; border-color:#784d12; color:#fcd34d; }
  .btn-warn:hover { background:#4c3310; }
  .btn-ok { background:#064e3b; border-color:#0f766e; color:#6ee7b7; }
  .btn-ok:hover { background:#0a634b; }
  .btn-danger { background:#3f1515; border-color:#7f1d1d; color:#fca5a5; }
  .btn-danger:hover { background:#541b1b; }
  .row-actions { display:flex; align-items:center; gap:6px; }
  .badges { display:flex; align-items:center; gap:6px; }
  .grid { display:grid; grid-template-columns:repeat(auto-fit, minmax(150px, 1fr)); gap:12px; margin-bottom:20px; }
  .card { background:#111821; border:1px solid #1f2b3a; border-radius:10px; padding:14px 16px; }
  .label { color:#8b9bb0; font-size:12px; text-transform:uppercase; letter-spacing:.04em; }
  .val { font-size:26px; font-weight:700; margin-top:6px; font-variant-numeric:tabular-nums; }
  .val.ok { color:#34d399; }
  .table-wrap { background:#111821; border:1px solid #1f2b3a; border-radius:10px; overflow-x:auto; }
  table { width:100%; border-collapse:collapse; font-size:13px; }
  th, td { text-align:left; padding:11px 14px; border-bottom:1px solid #1a2431; white-space:nowrap; }
  th { color:#8b9bb0; font-weight:600; font-size:12px; text-transform:uppercase; letter-spacing:.03em; }
  tr:last-child td { border-bottom:0; }
  .badge { display:inline-block; padding:2px 8px; border-radius:999px; font-size:11px; font-weight:600; }
  .b-on { background:#064e3b; color:#6ee7b7; }
  .b-off { background:#1f2937; color:#9ca3af; }
  .b-revoked { background:#3b1d38; color:#f0abfc; }
  .b-trial { background:#1e3a5f; color:#93c5fd; }
  .b-active { background:#064e3b; color:#6ee7b7; }
  .b-expired { background:#451a1a; color:#fca5a5; }
  .b-suspended { background:#451a1a; color:#f87171; }
  .mono { font-family: ui-monospace, SFMono-Regular, Menlo, monospace; }
  .muted { color:#8b9bb0; }
  .err { color:#f87171; font-size:13px; margin-bottom:12px; }
  .notice { color:#6ee7b7; font-size:13px; margin-bottom:12px; }
  .modal-backdrop { position:fixed; inset:0; background:rgba(0,0,0,.65); display:none; align-items:center; justify-content:center; padding:16px; z-index:100; }
  .modal-backdrop.open { display:flex; }
  .modal { width:min(420px, 100%); background:#111821; border:1px solid #223041; border-radius:12px; padding:20px; box-sizing:border-box; }
  .modal h2 { margin:0 0 8px; font-size:16px; }
  .modal p { margin:0 0 18px; color:#8b9bb0; font-size:13px; line-height:1.45; }
  .modal-actions { display:flex; justify-content:flex-end; gap:8px; }
</style>
</head>
<body>
<div class="wrap">
  <header>
    <div>
      <h1>Confluo Relay Ops</h1>
      <div class="sub" id="meta">Loading...</div>
    </div>
    <div class="actions">
      <a class="btn" href="/admin/summary" target="_blank" rel="noopener">JSON</a>
      <button class="btn" id="refreshBtn" type="button">Refresh</button>
      <form method="post" action="/admin/logout" style="margin:0"><button class="btn" type="submit">Sign out</button></form>
    </div>
  </header>
  <div class="err" id="err"></div>
  <div class="notice" id="notice"></div>
  <div class="grid">
    <div class="card"><div class="label">Active Tunnels</div><div class="val ok" id="c-connected">-</div></div>
    <div class="card"><div class="label">Accounts</div><div class="val" id="c-total">-</div></div>
    <div class="card"><div class="label">Trial / Paid</div><div class="val" id="c-plan">-</div></div>
    <div class="card"><div class="label">Requests</div><div class="val" id="c-req">-</div></div>
    <div class="card"><div class="label">Traffic</div><div class="val" id="c-bytes">-</div></div>
    <div class="card"><div class="label">Uptime</div><div class="val" id="c-uptime">-</div></div>
  </div>
  <div class="table-wrap">
    <table>
      <thead>
        <tr>
          <th>Tunnel</th>
          <th>Slug / Domain</th>
          <th>Plan</th>
          <th>Days Left</th>
          <th>Connected Since</th>
          <th>Last Seen</th>
          <th>Requests</th>
          <th>Traffic</th>
          <th>Actions</th>
        </tr>
      </thead>
      <tbody id="rows">
        <tr><td colspan="9" class="muted">Loading...</td></tr>
      </tbody>
    </table>
  </div>
</div>
<div class="modal-backdrop" id="confirmModal">
  <div class="modal" role="alertdialog" aria-modal="true" aria-labelledby="confirmTitle" aria-describedby="confirmBody">
    <h2 id="confirmTitle"></h2>
    <p id="confirmBody"></p>
    <div class="modal-actions">
      <button class="btn" id="confirmCancel" type="button">Cancel</button>
      <button class="btn btn-danger" id="confirmOk" type="button">Confirm</button>
    </div>
  </div>
</div>
<script>
function fmtBytes(n) {
  if (!n) return '0 B';
  const u = ['B','KB','MB','GB','TB'];
  let i = 0, v = n;
  while (v >= 1024 && i < u.length - 1) { v /= 1024; i++; }
  return (i === 0 ? v : v.toFixed(1)) + ' ' + u[i];
}
function fmtUptime(s) {
  const d = Math.floor(s / 86400);
  const h = Math.floor((s % 86400) / 3600);
  const m = Math.floor((s % 3600) / 60);
  if (d > 0) return d + 'd ' + h + 'h';
  if (h > 0) return h + 'h ' + m + 'm';
  return m + 'm ' + (s % 60) + 's';
}
function fmtTime(iso) {
  if (!iso) return '—';
  const d = new Date(iso);
  if (isNaN(d.getTime())) return iso;
  return d.toLocaleString();
}
function badge(text, cls) {
  const span = document.createElement('span');
  span.className = 'badge ' + cls;
  span.textContent = text;
  return span;
}
function td(content, cls) {
  const cell = document.createElement('td');
  if (cls) cell.className = cls;
  if (typeof content === 'string') cell.textContent = content;
  else cell.appendChild(content);
  return cell;
}
let confirmResolve = null;
function closeConfirm(result) {
  const modal = document.getElementById('confirmModal');
  modal.classList.remove('open');
  if (confirmResolve) {
    const fn = confirmResolve;
    confirmResolve = null;
    fn(result);
  }
}
function confirmAction(title, body, okLabel) {
  if (confirmResolve) closeConfirm(false);
  document.getElementById('confirmTitle').textContent = title;
  document.getElementById('confirmBody').textContent = body;
  const okBtn = document.getElementById('confirmOk');
  okBtn.textContent = okLabel;
  document.getElementById('confirmModal').classList.add('open');
  document.getElementById('confirmCancel').focus();
  return new Promise((resolve) => { confirmResolve = resolve; });
}
document.getElementById('confirmCancel').addEventListener('click', () => closeConfirm(false));
document.getElementById('confirmOk').addEventListener('click', () => closeConfirm(true));
document.getElementById('confirmModal').addEventListener('click', (e) => {
  if (e.target.id === 'confirmModal') closeConfirm(false);
});
document.addEventListener('keydown', (e) => {
  if (e.key === 'Escape' && confirmResolve) closeConfirm(false);
});
async function accountAction(slug, domain, action, btn) {
  const errEl = document.getElementById('err');
  const noticeEl = document.getElementById('notice');
  if (action === 'deauth') {
    const ok = await confirmAction(
      'Deauthenticate ' + domain + '?',
      'This disconnects the active tunnel and revokes its relay token permanently.',
      'Deauthenticate'
    );
    if (!ok) return;
  }
  if (action === 'delete') {
    const ok = await confirmAction(
      'Delete ' + domain + ' permanently?',
      'This disconnects any active tunnel and removes the account from the relay. This action cannot be undone.',
      'Delete'
    );
    if (!ok) return;
  }
  btn.disabled = true;
  errEl.textContent = '';
  try {
    const res = await fetch('/admin/accounts/' + encodeURIComponent(slug) + '/' + action, {
      method: 'POST',
      cache: 'no-store'
    });
    if (res.status === 401) { window.location.reload(); return; }
    const data = await res.json().catch(() => ({}));
    if (!res.ok) throw new Error(data.error || ('HTTP ' + res.status));
    const labels = {
      pause: 'Paused ' + domain + (data.disconnected ? ' (tunnel disconnected)' : ''),
      resume: 'Resumed ' + domain,
      deauth: 'Deauthenticated ' + domain + (data.disconnected ? ' (tunnel disconnected)' : ''),
      delete: 'Deleted ' + domain + (data.disconnected ? ' (tunnel disconnected)' : '')
    };
    noticeEl.textContent = labels[action] || ('Updated ' + domain);
    await load();
  } catch (e) {
    noticeEl.textContent = '';
    errEl.textContent = 'Action failed: ' + e.message;
  } finally {
    btn.disabled = false;
  }
}
function actionBtn(label, cls, onClick) {
  const b = document.createElement('button');
  b.type = 'button';
  b.className = 'btn btn-sm ' + cls;
  b.textContent = label;
  b.addEventListener('click', () => onClick(b));
  return b;
}
async function load() {
  const errEl = document.getElementById('err');
  try {
    const res = await fetch('/admin/summary', { cache: 'no-store' });
    if (res.status === 401) { window.location.reload(); return; }
    if (!res.ok) throw new Error('HTTP ' + res.status);
    const data = await res.json();
    errEl.textContent = '';
    document.getElementById('meta').textContent = data.base_domain + ' · updated ' + fmtTime(data.now);
    document.getElementById('c-connected').textContent = String(data.counts.connected);
    document.getElementById('c-total').textContent = String(data.counts.accounts_total);
    document.getElementById('c-plan').textContent = data.counts.trial + ' / ' + data.counts.active;
    document.getElementById('c-req').textContent = String(data.totals.requests);
    document.getElementById('c-bytes').textContent = fmtBytes(data.totals.bytes_in + data.totals.bytes_out);
    document.getElementById('c-uptime').textContent = fmtUptime(data.uptime_seconds);

    const tbody = document.getElementById('rows');
    tbody.replaceChildren();
    if (!data.accounts || data.accounts.length === 0) {
      const tr = document.createElement('tr');
      const cell = td('No accounts registered yet.', 'muted');
      cell.colSpan = 9;
      tr.appendChild(cell);
      tbody.appendChild(tr);
      return;
    }
    for (const acc of data.accounts) {
      const tr = document.createElement('tr');
      const tunnelWrap = document.createElement('div');
      tunnelWrap.className = 'badges';
      tunnelWrap.appendChild(badge(acc.connected ? 'ONLINE' : 'offline', acc.connected ? 'b-on' : 'b-off'));
      if (!acc.has_token) {
        tunnelWrap.appendChild(badge('revoked', 'b-revoked'));
      }
      tr.appendChild(td(tunnelWrap));
      tr.appendChild(td(acc.domain, 'mono'));
      tr.appendChild(td(badge(acc.status, 'b-' + acc.status)));
      tr.appendChild(td(String(acc.days_remaining) + 'd'));
      tr.appendChild(td(fmtTime(acc.connected_since)));
      tr.appendChild(td(fmtTime(acc.last_seen_at)));
      tr.appendChild(td(String(acc.requests_total)));
      tr.appendChild(td(fmtBytes(acc.bytes_in + acc.bytes_out)));

      const actWrap = document.createElement('div');
      actWrap.className = 'row-actions';
      if (acc.suspended) {
        actWrap.appendChild(actionBtn('Resume', 'btn-ok', (b) => accountAction(acc.slug, acc.domain, 'resume', b)));
      } else {
        actWrap.appendChild(actionBtn('Pause', 'btn-warn', (b) => accountAction(acc.slug, acc.domain, 'pause', b)));
      }
      if (acc.has_token) {
        actWrap.appendChild(actionBtn('Deauth', 'btn-danger', (b) => accountAction(acc.slug, acc.domain, 'deauth', b)));
      } else {
        const span = document.createElement('span');
        span.className = 'muted';
        span.textContent = 'Deauthed';
        actWrap.appendChild(span);
      }
      actWrap.appendChild(actionBtn('Delete', 'btn-danger', (b) => accountAction(acc.slug, acc.domain, 'delete', b)));
      tr.appendChild(td(actWrap));
      tbody.appendChild(tr);
    }
  } catch (e) {
    errEl.textContent = 'Failed to load summary: ' + e.message;
  }
}
document.getElementById('refreshBtn').addEventListener('click', load);
load();
setInterval(load, 10000);
</script>
</body>
</html>`
