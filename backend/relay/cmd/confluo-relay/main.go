package main

import (
	"context"
	"flag"
	"fmt"
	"log"
	"net/http"
	"os"
	"os/signal"
	"strconv"
	"syscall"
	"time"

	"github.com/baldarn/confluo/relay/internal/client"
	"github.com/baldarn/confluo/relay/internal/server"
	"github.com/baldarn/confluo/relay/internal/store"
)

func main() {
	if len(os.Args) < 2 {
		fmt.Fprintf(os.Stderr, "usage: confluo-relay <server|client> [flags]\n")
		os.Exit(2)
	}

	ctx, cancel := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer cancel()

	switch os.Args[1] {
	case "server":
		runServer(ctx, os.Args[2:])
	case "client":
		runClient(ctx, os.Args[2:])
	default:
		fmt.Fprintf(os.Stderr, "unknown subcommand %q (expected server or client)\n", os.Args[1])
		os.Exit(2)
	}
}

func runServer(ctx context.Context, args []string) {
	fs := flag.NewFlagSet("server", flag.ExitOnError)
	listen := fs.String("listen", envOr("RELAY_LISTEN", ":8443"), "listen address")
	adminListen := fs.String("admin-listen", os.Getenv("RELAY_ADMIN_LISTEN"), "optional admin/ops listen address (bind to private/Tailscale interface only)")
	adminToken := fs.String("admin-token", os.Getenv("RELAY_ADMIN_TOKEN"), "bearer token protecting the admin/ops endpoints")
	baseDomain := fs.String("base-domain", envOr("RELAY_BASE_DOMAIN", "relay.confluo.app"), "wildcard base domain")
	dataFile := fs.String("data", envOr("RELAY_DATA_FILE", "/data/accounts.json"), "accounts store path")
	checkoutBase := fs.String("checkout-base", envOr("RELAY_CHECKOUT_BASE", "https://confluo.app/relay/checkout?slug="), "billing checkout base URL")
	webhookSecret := fs.String("webhook-secret", os.Getenv("RELAY_WEBHOOK_SECRET"), "HMAC secret for billing webhooks")
	powDifficulty := fs.Int("pow-difficulty", envIntOr("RELAY_POW_DIFFICULTY", server.DefaultPoWDifficulty), "PoW leading zero bits required to create a trial")
	maxAccounts := fs.Int("max-accounts", envIntOr("RELAY_MAX_ACCOUNTS", store.DefaultMaxAccounts), "maximum total accounts stored before rejecting new trials")
	maxPerIPHour := fs.Int("max-trials-per-ip-hour", envIntOr("RELAY_MAX_TRIALS_PER_IP_HOUR", server.DefaultMaxTrialsPerIPPerHour), "max new trials per client IP per hour")
	maxGlobalHour := fs.Int("max-trials-global-hour", envIntOr("RELAY_MAX_TRIALS_GLOBAL_HOUR", server.DefaultMaxTrialsGlobalPerHour), "global max new trials per hour")
	maxGlobalDay := fs.Int("max-trials-global-day", envIntOr("RELAY_MAX_TRIALS_GLOBAL_DAY", server.DefaultMaxTrialsGlobalPerDay), "global max new trials per 24h")
	_ = fs.Parse(args)

	st, err := store.New(*dataFile)
	if err != nil {
		log.Fatalf("store init failed: %v", err)
	}
	st.SetMaxAccounts(*maxAccounts)
	srv := server.New(server.Config{
		BaseDomain:             *baseDomain,
		CheckoutBase:           *checkoutBase,
		WebhookSecret:          *webhookSecret,
		PoWDifficulty:          *powDifficulty,
		MaxTrialsPerIPPerHour:  *maxPerIPHour,
		MaxTrialsGlobalPerHour: *maxGlobalHour,
		MaxTrialsGlobalPerDay:  *maxGlobalDay,
	}, st)
	srv.StartGC(ctx, time.Hour)
	srv.StartStatsFlusher(ctx, 30*time.Second)

	httpSrv := &http.Server{
		Addr:              *listen,
		Handler:           srv,
		ReadHeaderTimeout: 10 * time.Second,
	}

	var adminSrv *http.Server
	if *adminListen != "" {
		if *adminToken == "" {
			log.Fatal("RELAY_ADMIN_TOKEN (or --admin-token) is required when --admin-listen is enabled")
		}
		adminSrv = &http.Server{
			Addr:              *adminListen,
			Handler:           srv.AdminHandler(*adminToken),
			ReadHeaderTimeout: 10 * time.Second,
		}
		go func() {
			log.Printf("confluo-relay admin listening on %s", *adminListen)
			if err := adminSrv.ListenAndServe(); err != nil && err != http.ErrServerClosed {
				log.Fatalf("admin server error: %v", err)
			}
		}()
	}

	shutdownDone := make(chan struct{})
	go func() {
		defer close(shutdownDone)
		<-ctx.Done()
		shutdownCtx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		_ = httpSrv.Shutdown(shutdownCtx)
		if adminSrv != nil {
			_ = adminSrv.Shutdown(shutdownCtx)
		}
		if err := srv.FlushStats(); err != nil {
			log.Printf("relay: failed to flush stats on shutdown: %v", err)
		}
	}()

	log.Printf("confluo-relay server listening on %s (base domain: %s)", *listen, *baseDomain)
	if err := httpSrv.ListenAndServe(); err != nil && err != http.ErrServerClosed {
		log.Fatalf("server error: %v", err)
	}
	<-shutdownDone
}

func runClient(ctx context.Context, args []string) {
	fs := flag.NewFlagSet("client", flag.ExitOnError)
	relayURL := fs.String("relay-url", envOr("CONFLUO_RELAY_URL", "https://relay.confluo.app"), "Confluo Relay server URL")
	token := fs.String("token", os.Getenv("CONFLUO_RELAY_TOKEN"), "Confluo Relay authentication token")
	synapse := fs.String("synapse", envOr("SYNAPSE_UPSTREAM", "http://synapse:8008"), "local Synapse upstream URL")
	stt := fs.String("stt", envOr("STT_UPSTREAM", "http://confluo-stt:8092"), "local STT upstream URL")
	_ = fs.Parse(args)

	if *token == "" {
		log.Fatal("CONFLUO_RELAY_TOKEN (or --token) is required")
	}

	cl := client.New(client.Config{
		RelayURL:        *relayURL,
		Token:           *token,
		SynapseUpstream: *synapse,
		SttUpstream:     *stt,
	})
	if err := cl.Run(ctx); err != nil && ctx.Err() == nil {
		log.Fatalf("client error: %v", err)
	}
}

func envOr(key, fallback string) string {
	if v := os.Getenv(key); v != "" {
		return v
	}
	return fallback
}

func envIntOr(key string, fallback int) int {
	if v := os.Getenv(key); v != "" {
		if n, err := strconv.Atoi(v); err == nil {
			return n
		}
	}
	return fallback
}
