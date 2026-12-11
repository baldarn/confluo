# Confluo — Guida Self-Hosting Backend

> [!CAUTION]
> **Confluo è in alpha.** Aspettati qualche spigolo vivo, soprattutto durante l'installazione su configurazioni che non abbiamo ancora provato. Se qualcosa va storto, [apri una issue](https://github.com/getconfluo/confluo/issues) indicando cosa hai eseguito e cosa è successo, oppure invia una pull request. Ogni segnalazione aiuta a far sì che Confluo si installi senza intoppi per tutti.

Confluo non usa server centralizzati: ogni utente gestisce il proprio homeserver Matrix e i bridge desiderati sul proprio PC di casa o ufficio (Linux, Windows o macOS) tramite **Docker** e **Tailscale**.

## Setup rapido guidato (consigliato)

Prerequisiti: **Docker** (Docker Desktop su Windows/macOS, Docker Engine su Linux) e **Tailscale** connesso sul PC e sul telefono.

- **Linux / macOS**:
  ```bash
  cd backend
  ./setup.sh
  ```
- **Windows** (serve Python 3, ad es. `winget install Python.Python.3.12`): doppio click su `backend\setup.bat` oppure da terminale:
  ```cmd
  cd backend
  setup.bat
  ```

Lo script genera `.env` con password e token casuali, configura **Synapse + PostgreSQL + Sliding Sync nativo** (`max_upload_size: 100M` e `doublepuppet.yaml`), registra i bridge scelti (`whatsapp`, `telegram`, `signal`, `meta`, `instagram`, `discord`, `ai`, `custom`) con `thread_backfill.batch_count: -1` su `meta`/`instagram`, crea l'utente admin e configura **Tailscale Serve** (o **Confluo Relay**) per accedere in HTTPS dall'app senza aprire porte sul router.

Opzioni utili:
- `./setup.sh --no-tailscale` — se hai già `tailscale serve` attivo su alcune porte e vuoi esporre manualmente solo Synapse (`tailscale serve --bg 8008`).
- `./setup.sh --check` — verifica che Synapse e Sliding Sync MSC4186 rispondano localmente.

---

## Setup manuale (avanzato)
- Un server Linux / VPS con Docker e Docker Compose v2
- Un dominio con i record DNS verso il server: `example.com` (server name) e `matrix.example.com` (Synapse)
- Un reverse proxy HTTPS (es. Caddy o Nginx)

## 1. Configurazione iniziale
```bash
cd backend
cp .env.example .env
# Modifica .env: MATRIX_DOMAIN e POSTGRES_PASSWORD
```

Genera la configurazione iniziale di Synapse:
```bash
docker compose run --rm synapse generate
```

Il file generato usa SQLite. Per usare il Postgres dello stack, in `data/synapse/homeserver.yaml` sostituisci il blocco `database` con questo (valori presi da `.env`):
```yaml
database:
  name: psycopg2
  args:
    user: synapse            # POSTGRES_USER
    password: "<POSTGRES_PASSWORD>"
    dbname: synapse          # POSTGRES_DB
    host: postgres
    cp_min: 5
    cp_max: 10
```
Fallo prima del primo avvio: i dati scritti su SQLite non vengono migrati.

Avvia lo stack:
```bash
docker compose up -d
```

Crea il tuo utente Matrix:
```bash
docker compose exec synapse register_new_matrix_user -c /data/homeserver.yaml http://localhost:8008
```

## 2. Sliding Sync nativo
Confluo usa il Sliding Sync nativo di Synapse (MSC4186); il vecchio `sliding-sync-proxy` non serve più e non è supportato dal client. Verifica che il server lo annunci:
```bash
curl -s https://matrix.example.com/_matrix/client/versions | grep -o 'org.matrix.simplified_msc3575'
```
Se la riga non compare (Synapse vecchio), aggiorna Synapse oppure aggiungi a `data/synapse/homeserver.yaml`:
```yaml
experimental_features:
  msc4186_enabled: true
```
(le versioni di Synapse più vecchie usavano `msc3575_enabled`) e riavvia Synapse.

> **Se arrivi dal proxy:** togli il servizio `sliding-sync` e il database `slidingsync`
> (`docker compose exec postgres psql -U synapse -c "DROP DATABASE slidingsync;"`) e la voce
> `org.matrix.msc3575.proxy` dal `.well-known`.

## 3. Reverse proxy e `.well-known`
Il dominio `example.com` deve esporre `/.well-known/matrix/client` con l'URL del homeserver: così nell'app basta scrivere `example.com` come server. Vedi [`Caddyfile.example`](Caddyfile.example).

La federazione è **disattivata di default** (lo script imposta `federation_domain_whitelist: []` in `homeserver.yaml`), quindi `/.well-known/matrix/server` non serve: nel `Caddyfile.example` è commentato. Se vuoi federare con altri server togli la whitelist vuota e pubblica anche quel file.

## 4. Bridge Mautrix
Avvia solo i bridge che ti servono usando i profili Docker Compose:
```bash
docker compose --profile whatsapp --profile telegram up -d
```
Profili disponibili: `whatsapp`, `telegram`, `signal`, `meta`, `instagram`, `discord`, `ai` (bot AI), `subito` / `custom` (bridge custom es. Subito.it / eBay / Email), `stt` (trascrizione vocali), `relay` (Confluo Relay).

Per ogni bridge:
1. Avvialo una prima volta per generare `./data/bridges/<rete>/config.yaml`.
2. Configura l'URL del homeserver (`http://synapse:8008`), il dominio e i permessi nel `config.yaml` del bridge; per `meta` e `instagram` imposta anche `network.thread_backfill.batch_count: -1` (altrimenti sincronizza solo la prima pagina di chat).
3. Per il double puppeting, crea `./data/synapse/appservices/doublepuppet.yaml`, registralo in `homeserver.yaml` e imposta `<dominio>: as_token:<token>` sotto `double_puppet.secrets` nel `config.yaml` del bridge (e `max_upload_size: 100M` in `homeserver.yaml`).
4. Genera `registration.yaml` e registralo in `./data/synapse/homeserver.yaml` sotto `app_service_config_files`.
5. Riavvia Synapse e il bridge.

Una volta collegato, apri **Aggiungi Account & Bridge** nell'app Confluo e premi **Connetti** per avviare la chat col bot (es. `@whatsappbot:example.com`) e fare il login (QR / codice).

### Credenziali API per Telegram (passo passo)
Per il solo bridge **Telegram**, Telegram richiede che ogni server self-hosted usi una propria app su `my.telegram.org` (è gratuito e si fa una sola volta):

1. Apri [https://my.telegram.org/apps](https://my.telegram.org/apps) dal browser.
2. Inserisci il tuo numero di telefono Telegram con prefisso internazionale (es. `+39...`) e clicca **Next**.
3. Apri l'app Telegram sul telefono o desktop, copia il codice di conferma inviato dal canale ufficiale **Telegram** e incollalo nel browser.
4. Clicca su **API development tools**.
5. Compila il modulo **Create new application**:
   - **App title**: un nome a scelta (es. `Confluo`).
   - **Short name**: un nome breve senza spazi (es. `confluo`).
   - **URL**: puoi lasciarlo vuoto.
   - **Platform**: `Desktop`.
   - Clicca **Create application**. *(Se compare un generico `ERROR`, disattiva temporaneamente eventuali VPN o ad-blocker e riprova.)*
6. Copia **App api_id** (un numero) e **App api_hash** (stringa esadecimale) e inseriscili durante `./setup.sh` (oppure passali con `--telegram-api-id <ID> --telegram-api-hash <HASH>`, o impostali sotto `telegram.api_id` / `telegram.api_hash` in `./data/bridges/telegram/config.yaml` e riavvia `mautrix-telegram`).

## 5. Notifiche push istantanee
Non serve alcun container aggiuntivo nel tuo stack: l'app Confluo registra automaticamente un pusher Matrix (`event_id_only`) verso il gateway Sygnal (`https://push.getconfluo.it/_matrix/push/v1/notify`), che invia solo sveglie vuote senza contenuto dei messaggi. Senza servizi push sul dispositivo resta attivo il controllo periodico ogni 15 minuti.

## 6. Bot AI (profilo `ai`)
Il servizio [`ai-bot`](ai-bot/) gestisce `@claudebot`, `@chatgptbot`, `@grokbot` e `@musebot` in un solo processo. Ogni bot è un normale utente Matrix:

```bash
for bot in claudebot chatgptbot grokbot musebot; do
  docker compose exec synapse register_new_matrix_user -c /data/homeserver.yaml \
    --no-admin -u "$bot" http://localhost:8008
done
mkdir -p data/ai-bot && sudo chown 1000 data/ai-bot
```

In `.env` imposta `ALLOWED_USERS` (chi può usare i bot: protegge le tue chiavi API) e, per ogni bot che vuoi, la sua password e la chiave o l'URL del modello. I bot senza configurazione non partono.

```bash
docker compose --profile ai up -d --build
```

Da Confluo apri **Aggiungi Account & Bridge → Assistenti AI → Connetti**: il bot accetta l'invito e risponde. `!reset` azzera la conversazione. La cronologia sta in memoria e si perde al riavvio del servizio. Le stanze cifrate non sono supportate: Confluo crea le DM con i bot senza cifratura.

## 7. Bridge custom (Subito.it, Vinted, eBay, Email — profilo `custom`, alias `subito`)
Il servizio [`custom-bridge`](custom-bridge/) implementa un Application Service Matrix per portali senza bridge Mautrix ufficiale (`@subitobot`, `@vintedbot`, `@ebaybot`, `@emailbot` e i ghost `@subito_<id>`, `@vinted_<id>`, `@ebay_<id>`, `@email_<indirizzo>`).

1. Crea `./data/bridges/custom` di proprietà dell'utente `1000` (`sudo chown 1000:1000 data/bridges/custom`) e copia [`custom-bridge/registration.yaml.example`](custom-bridge/registration.yaml.example) in `./data/bridges/custom/registration.yaml` e in `./data/synapse/appservices/custom-bridge-registration.yaml`, sostituendo `as_token` e `hs_token` con token casuali.
2. Aggiungi `- /data/appservices/custom-bridge-registration.yaml` sotto `app_service_config_files` in `./data/synapse/homeserver.yaml`.
3. Imposta `ALLOWED_USERS` in `.env` (vuoto = nessuno può usare il bridge) e avvia:
   ```bash
   docker compose --profile custom up -d --build
   docker compose restart synapse
   ```
4. Vedi [`custom-bridge/README.md`](custom-bridge/README.md) per i login, i limiti (un solo utente, credenziali in chiaro in `bridge.db`) e come aggiungere nuovi portali.

## 8. Trascrizione messaggi vocali (profilo `stt`)
Il servizio [`stt`](stt/) espone `/_confluo/stt/*` (porta `127.0.0.1:8092`), verifica il token Matrix su Synapse, trascrive l'audio decifrato dai client (supporta anche stanze E2EE) tramite `whisper.cpp` (`/inference`) o un'API OpenAI-compatible (`/v1/audio/transcriptions`), e salva la cache per utente in SQLite (`/data/transcriptions.db`).

```bash
mkdir -p data/stt && sudo chown 1000:1000 data/stt
# in .env: imposta STT_URL (es. http://192.0.2.10:8080/inference) e, se serve, STT_API_KEY
docker compose --profile stt up -d --build
```

Nel reverse proxy (vedi [`Caddyfile.example`](Caddyfile.example)) inoltra `/_confluo/stt/*` a `127.0.0.1:8092`. Con Tailscale Serve: `tailscale serve --bg --set-path=/_confluo/stt 8092`. Con Confluo Relay il routing verso `/_confluo/stt/*` è già automatico.

## Versioni delle immagini
`docker-compose.yml` usa diversi tag `:latest`. Su un server che deve restare stabile fissa le versioni delle immagini (es. `matrixdotorg/synapse:vX.Y.Z`) dopo averle provate, e aggiornale quando decidi tu.
