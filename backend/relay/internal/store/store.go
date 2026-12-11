package store

import (
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/hex"
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"sort"
	"sync"
	"time"
)

const (
	DefaultTrialDays          = 30
	DefaultMaxAccounts        = 5000
	DefaultNeverConnectedTTL  = 24 * time.Hour
	DefaultExpiredAccountTTL  = 30 * 24 * time.Hour
	MonthlyPriceEUR           = 2.99
	YearlyPriceEUR            = 29.00
	DefaultCurrency           = "EUR"
)

var ErrStoreFull = errors.New("relay account capacity reached")

type Pricing struct {
	TrialDays  int     `json:"trial_days"`
	MonthlyEUR float64 `json:"monthly_eur"`
	YearlyEUR  float64 `json:"yearly_eur"`
	Currency   string  `json:"currency"`
}

func DefaultPricing() Pricing {
	return Pricing{
		TrialDays:  DefaultTrialDays,
		MonthlyEUR: MonthlyPriceEUR,
		YearlyEUR:  YearlyPriceEUR,
		Currency:   DefaultCurrency,
	}
}

type Account struct {
	Slug            string    `json:"slug"`
	TokenHash       string    `json:"token_hash"`
	CreatedAt       time.Time `json:"created_at"`
	LastConnectedAt time.Time `json:"last_connected_at,omitempty"`
	LastSeenAt      time.Time `json:"last_seen_at,omitempty"`
	TrialExpiresAt  time.Time `json:"trial_expires_at"`
	PaidUntil       time.Time `json:"paid_until,omitempty"`
	Suspended       bool      `json:"suspended,omitempty"`
	RequestsTotal   int64     `json:"requests_total,omitempty"`
	BytesIn         int64     `json:"bytes_in,omitempty"`
	BytesOut        int64     `json:"bytes_out,omitempty"`
}

type AccountStats struct {
	LastSeenAt    time.Time
	RequestsTotal int64
	BytesIn       int64
	BytesOut      int64
}

// EffectiveStatus returns "suspended", "active", "trial", or "expired".
func (a Account) EffectiveStatus(now time.Time) string {
	if a.Suspended {
		return "suspended"
	}
	if !a.PaidUntil.IsZero() && now.Before(a.PaidUntil) {
		return "active"
	}
	if now.Before(a.TrialExpiresAt) {
		return "trial"
	}
	return "expired"
}

func (a Account) DaysRemaining(now time.Time) int {
	var until time.Time
	if !a.PaidUntil.IsZero() && a.PaidUntil.After(a.TrialExpiresAt) {
		until = a.PaidUntil
	} else {
		until = a.TrialExpiresAt
	}
	if !now.Before(until) {
		return 0
	}
	d := until.Sub(now)
	days := int(d.Hours() / 24)
	if d%(24*time.Hour) > 0 {
		days++
	}
	return days
}

type Store struct {
	mu                sync.RWMutex
	path              string
	accounts          map[string]Account // keyed by slug
	nowFunc           func() time.Time
	maxAccounts       int
	neverConnectedTTL time.Duration
	expiredAccountTTL time.Duration
}

func New(path string) (*Store, error) {
	s := &Store{
		path:              path,
		accounts:          make(map[string]Account),
		nowFunc:           time.Now,
		maxAccounts:       DefaultMaxAccounts,
		neverConnectedTTL: DefaultNeverConnectedTTL,
		expiredAccountTTL: DefaultExpiredAccountTTL,
	}
	if path != "" {
		if err := s.load(); err != nil && !os.IsNotExist(err) {
			return nil, err
		}
	}
	return s, nil
}

func (s *Store) SetMaxAccounts(n int) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if n > 0 {
		s.maxAccounts = n
	}
}

func (s *Store) SetPruneTTLs(neverConnectedTTL, expiredAccountTTL time.Duration) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if neverConnectedTTL > 0 {
		s.neverConnectedTTL = neverConnectedTTL
	}
	if expiredAccountTTL > 0 {
		s.expiredAccountTTL = expiredAccountTTL
	}
}

func (s *Store) SetClock(fn func() time.Time) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.nowFunc = fn
}

func (s *Store) Now() time.Time {
	s.mu.RLock()
	fn := s.nowFunc
	s.mu.RUnlock()
	return fn().UTC()
}

func (s *Store) load() error {
	data, err := os.ReadFile(s.path)
	if err != nil {
		return err
	}
	var list []Account
	if err := json.Unmarshal(data, &list); err != nil {
		return err
	}
	for _, acc := range list {
		s.accounts[acc.Slug] = acc
	}
	return nil
}

func (s *Store) saveLocked() error {
	if s.path == "" {
		return nil
	}
	if err := os.MkdirAll(filepath.Dir(s.path), 0o700); err != nil {
		return err
	}
	list := make([]Account, 0, len(s.accounts))
	for _, acc := range s.accounts {
		list = append(list, acc)
	}
	data, err := json.MarshalIndent(list, "", "  ")
	if err != nil {
		return err
	}
	tmp := s.path + ".tmp"
	if err := os.WriteFile(tmp, data, 0o600); err != nil {
		return err
	}
	return os.Rename(tmp, s.path)
}

func randomHex(n int) (string, error) {
	b := make([]byte, n)
	if _, err := rand.Read(b); err != nil {
		return "", err
	}
	return hex.EncodeToString(b), nil
}

func hashToken(token string) string {
	sum := sha256.Sum256([]byte(token))
	return hex.EncodeToString(sum[:])
}

// CreateTrial allocates a new relay slug with a 30-day free trial.
func (s *Store) CreateTrial() (Account, string, error) {
	s.mu.Lock()
	defer s.mu.Unlock()

	now := s.nowFunc().UTC()
	if s.maxAccounts > 0 && len(s.accounts) >= s.maxAccounts {
		s.pruneStaleLocked(now, s.neverConnectedTTL, s.expiredAccountTTL)
		if len(s.accounts) >= s.maxAccounts {
			return Account{}, "", ErrStoreFull
		}
	}

	var slug string
	for range 10 {
		suffix, err := randomHex(5)
		if err != nil {
			return Account{}, "", err
		}
		candidate := "u-" + suffix
		if _, exists := s.accounts[candidate]; !exists {
			slug = candidate
			break
		}
	}
	if slug == "" {
		return Account{}, "", errors.New("could not allocate unique slug")
	}

	rawToken, err := randomHex(32)
	if err != nil {
		return Account{}, "", err
	}
	token := "cfr_" + rawToken
	acc := Account{
		Slug:           slug,
		TokenHash:      hashToken(token),
		CreatedAt:      now,
		TrialExpiresAt: now.Add(DefaultTrialDays * 24 * time.Hour),
	}
	s.accounts[slug] = acc
	if err := s.saveLocked(); err != nil {
		delete(s.accounts, slug)
		return Account{}, "", err
	}
	return acc, token, nil
}

// MarkConnected records the latest tunnel connection timestamp for an account.
func (s *Store) MarkConnected(slug string) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	acc, ok := s.accounts[slug]
	if !ok {
		return os.ErrNotExist
	}
	prev := acc
	now := s.nowFunc().UTC()
	acc.LastConnectedAt = now
	if acc.LastSeenAt.Before(now) {
		acc.LastSeenAt = now
	}
	s.accounts[slug] = acc
	if err := s.saveLocked(); err != nil {
		s.accounts[slug] = prev
		return err
	}
	return nil
}

// UpdateStats persists accumulated traffic and last-seen counters for existing accounts.
func (s *Store) UpdateStats(updates map[string]AccountStats) error {
	if len(updates) == 0 {
		return nil
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	changed := false
	prev := make(map[string]Account, len(updates))
	for slug, st := range updates {
		acc, ok := s.accounts[slug]
		if !ok {
			continue
		}
		updated := acc
		if st.LastSeenAt.After(updated.LastSeenAt) {
			updated.LastSeenAt = st.LastSeenAt.UTC()
		}
		if st.RequestsTotal > updated.RequestsTotal {
			updated.RequestsTotal = st.RequestsTotal
		}
		if st.BytesIn > updated.BytesIn {
			updated.BytesIn = st.BytesIn
		}
		if st.BytesOut > updated.BytesOut {
			updated.BytesOut = st.BytesOut
		}
		if updated != acc {
			prev[slug] = acc
			s.accounts[slug] = updated
			changed = true
		}
	}
	if !changed {
		return nil
	}
	if err := s.saveLocked(); err != nil {
		for slug, acc := range prev {
			s.accounts[slug] = acc
		}
		return err
	}
	return nil
}

// PruneStale removes trial accounts that never connected within neverConnectedTTL
// and expired accounts older than expiredTTL. Returns the removed slugs.
func (s *Store) PruneStale(neverConnectedTTL, expiredTTL time.Duration) []string {
	s.mu.Lock()
	defer s.mu.Unlock()
	removed := s.pruneStaleLocked(s.nowFunc().UTC(), neverConnectedTTL, expiredTTL)
	if len(removed) > 0 {
		_ = s.saveLocked()
	}
	return removed
}

func (s *Store) pruneStaleLocked(now time.Time, neverConnectedTTL, expiredTTL time.Duration) []string {
	var removed []string
	for slug, acc := range s.accounts {
		if acc.Suspended {
			continue
		}
		if acc.LastConnectedAt.IsZero() && acc.PaidUntil.IsZero() && neverConnectedTTL > 0 && now.Sub(acc.CreatedAt) > neverConnectedTTL {
			delete(s.accounts, slug)
			removed = append(removed, slug)
			continue
		}
		if acc.EffectiveStatus(now) == "expired" && expiredTTL > 0 {
			expiredAt := acc.TrialExpiresAt
			if !acc.PaidUntil.IsZero() && acc.PaidUntil.After(expiredAt) {
				expiredAt = acc.PaidUntil
			}
			if now.Sub(expiredAt) > expiredTTL {
				delete(s.accounts, slug)
				removed = append(removed, slug)
			}
		}
	}
	return removed
}

func (s *Store) GetBySlug(slug string) (Account, bool) {
	s.mu.RLock()
	defer s.mu.RUnlock()
	acc, ok := s.accounts[slug]
	return acc, ok
}

// List returns a copy of all accounts sorted by creation time (newest first).
func (s *Store) List() []Account {
	s.mu.RLock()
	list := make([]Account, 0, len(s.accounts))
	for _, acc := range s.accounts {
		list = append(list, acc)
	}
	s.mu.RUnlock()
	sort.Slice(list, func(i, j int) bool {
		if !list[i].CreatedAt.Equal(list[j].CreatedAt) {
			return list[i].CreatedAt.After(list[j].CreatedAt)
		}
		return list[i].Slug < list[j].Slug
	})
	return list
}

func (s *Store) Authenticate(token string) (Account, bool) {
	if token == "" {
		return Account{}, false
	}
	target := []byte(hashToken(token))
	s.mu.RLock()
	defer s.mu.RUnlock()
	for _, acc := range s.accounts {
		if acc.TokenHash == "" {
			continue
		}
		if subtle.ConstantTimeCompare([]byte(acc.TokenHash), target) == 1 {
			return acc, true
		}
	}
	return Account{}, false
}

// SetSuspended pauses or resumes an account and persists the change.
func (s *Store) SetSuspended(slug string, suspended bool) (Account, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	acc, ok := s.accounts[slug]
	if !ok {
		return Account{}, os.ErrNotExist
	}
	prev := acc
	acc.Suspended = suspended
	s.accounts[slug] = acc
	if err := s.saveLocked(); err != nil {
		s.accounts[slug] = prev
		return Account{}, err
	}
	return acc, nil
}

// RevokeToken invalidates an account's relay token so its client can no longer authenticate.
func (s *Store) RevokeToken(slug string) (Account, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	acc, ok := s.accounts[slug]
	if !ok {
		return Account{}, os.ErrNotExist
	}
	prev := acc
	acc.TokenHash = ""
	s.accounts[slug] = acc
	if err := s.saveLocked(); err != nil {
		s.accounts[slug] = prev
		return Account{}, err
	}
	return acc, nil
}

// Delete permanently removes an account from the store and persists the change.
func (s *Store) Delete(slug string) (Account, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	acc, ok := s.accounts[slug]
	if !ok {
		return Account{}, os.ErrNotExist
	}
	delete(s.accounts, slug)
	if err := s.saveLocked(); err != nil {
		s.accounts[slug] = acc
		return Account{}, err
	}
	return acc, nil
}

// ApplyBillingEvent updates paid status from a verified billing webhook.
func (s *Store) ApplyBillingEvent(slug, event string, paidUntil time.Time) (Account, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	acc, ok := s.accounts[slug]
	if !ok {
		return Account{}, os.ErrNotExist
	}
	switch event {
	case "subscription.active", "subscription.renewed":
		if paidUntil.IsZero() {
			paidUntil = s.nowFunc().UTC().Add(30 * 24 * time.Hour)
		}
		acc.PaidUntil = paidUntil.UTC()
		acc.Suspended = false
	case "subscription.canceled":
		acc.PaidUntil = time.Time{}
	case "account.suspended":
		acc.Suspended = true
	default:
		return Account{}, errors.New("unsupported billing event")
	}
	s.accounts[slug] = acc
	if err := s.saveLocked(); err != nil {
		return Account{}, err
	}
	return acc, nil
}
