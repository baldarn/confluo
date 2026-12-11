<div align="center">
  <img src="app/src/main/res/drawable/confluo_logo.png" alt="Confluo Logo" width="112" height="112" />
  <h1>Confluo</h1>
  <p><strong>One unified, self-hosted inbox for all your chats, marketplaces, and AI assistants, powered by Matrix.</strong></p>

  <p>
    <a href="https://getconfluo.it"><img src="https://img.shields.io/badge/Website-getconfluo.it-7B61FF?style=flat-square" alt="Website" /></a>
    <img src="https://img.shields.io/badge/Android-Kotlin%20%2F%20Compose-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android" />
    <img src="https://img.shields.io/badge/Linux-Rust%20%2F%20GTK4-FCC624?style=flat-square&logo=linux&logoColor=black" alt="Linux" />
    <img src="https://img.shields.io/badge/macOS%20%26%20iOS-SwiftUI-000000?style=flat-square&logo=apple&logoColor=white" alt="macOS and iOS" />
    <img src="https://img.shields.io/badge/Windows-WinUI%203%20%2F%20.NET%208-0078D4?style=flat-square&logo=windows&logoColor=white" alt="Windows" />
    <img src="https://img.shields.io/badge/Matrix-Sliding%20Sync-0DBD8B?style=flat-square&logo=matrix&logoColor=white" alt="Matrix" />
    <a href="LICENSE"><img src="https://img.shields.io/badge/License-MIT-blue?style=flat-square" alt="MIT License" /></a>
  </p>
</div>

---

> [!CAUTION]
> **Confluo is in alpha.** Expect rough edges, especially when installing on setups we haven't tried yet. If something goes wrong, please [open an issue](https://github.com/getconfluo/confluo/issues) with what you ran and what you saw, or send a pull request. Every report helps make Confluo install flawlessly for everyone.

**Confluo** is a cross-platform, self-hosted Matrix messaging suite with native clients for **Android, Linux, macOS, iOS, and Windows**, paired with a modular Docker backend. Connect directly to your own Matrix homeserver (Synapse with native Sliding Sync, MSC4186), Mautrix bridges, custom marketplace & email bridges, and AI assistants—no central message servers, no telemetry, full control over your data.

- **Website & downloads:** [getconfluo.it](https://getconfluo.it) · [Latest GitHub Release](https://github.com/getconfluo/confluo/releases/latest)
- **Home Assistant add-ons & HACS integration:** [getconfluo/confluo-ha](https://github.com/getconfluo/confluo-ha)

## Native Clients

| Platform | Stack | Highlights | Docs |
| --- | --- | --- | --- |
| **Android** (`app/`) | Kotlin 2.2, Jetpack Compose (Material 3), `matrix-rust-sdk` (`26.12.02`), API 26+ | Full E2EE & Recovery Key unlock, Sliding Sync, instant FCM push via Sygnal, Glance home-screen widget, biometric lock, QR pairing, voice note recording & STT, merged chats, reminders & scheduled messages | [Build below](#building--testing) |
| **Linux** (`linux/`) | Rust, GTK4, Libadwaita, WebKitGTK 6.0, Secret Service (`oo7`) | 3-pane Obsidian Violet UI, `Ctrl+K` search, ephemeral marketplace login WebViews, native desktop notifications, XDG autostart, `.deb` / `.rpm` / `.pkg.tar.zst` / Flatpak packages | [`linux/README.md`](linux/README.md) |
| **macOS & iOS** (`apple/`) | SwiftUI, `ConfluoCore` Swift Package, Apple Keychain | Adaptive iPhone/iPad UI, 3-pane macOS split view with menu bar extra, keyboard shortcuts (`⌘K`, `⌘N`, `⌘1–4`), drag-and-drop attachments, local & SSH backend provisioning | [`apple/README.md`](apple/README.md) |
| **Windows** (`windows/`) | WinUI 3, Windows App SDK 1.6, .NET 8, WebView2, DPAPI | 3-pane Fluent shell with Mica backdrop, `Ctrl+K` search, ephemeral WebView2 marketplace logins, native Windows App Notifications, installer packaging | [`windows/README.md`](windows/README.md) |

## Key Features

- **Unified Multi-Network Inbox**: Aggregate all conversations in one place with `Inbox`, `Unread`, and `Archive` tabs, network filter chips, instant room/message search, and pin/archive/mark-unread actions (plus merged multi-network chats on Android).
- **Automatic Network & Bridge Detection**: Identifies bridged chats by ghost users, bot localparts, and room metadata (`BridgeNetworkDetector`), keeping bridge management bots separated from your main inbox.
- **Bridge Hub & Guided Provisioning**: Categorized directory (`Messaging`, `Social`, `Marketplace`, `AI Assistants`) with quick-command chips (`help`, `login`, `login-qr`, `list-logins`, `ping`), ephemeral in-app login WebViews for marketplace portals, and guided backend setup directly from desktop clients.
- **Rich Messaging, Media & Productivity**:
  - Markdown messages, quoted replies, message editing, redaction (delete), emoji reactions, typing indicators, read receipts, and backwards timeline pagination.
  - Image/file uploads, in-app voice note recording (Android), and optional self-hosted **voice-note transcription (STT)** (`backend/stt/`).
  - Message reminders and scheduled sending on Android.
- **AI Assistant Channels**: First-class Matrix chat threads for Claude Duet, ChatGPT, Grok Bot, and Muse via `backend/ai-bot/`.
- **End-to-End Encryption & Recovery**: Cross-signing and key backup status with one-step **Recovery Key** unlock on Android (`matrix-rust-sdk`).
- **Instant Push Notifications**: Zero-config FCM push through a stateless Sygnal Matrix push gateway (`event_id_only`, never message content), with a 15-minute `WorkManager` fallback on Android.

## Supported Networks & Channels

| Category | Networks |
| --- | --- |
| **Messaging** | WhatsApp, Messenger, Telegram, Signal, Google Messages (SMS/RCS), Google Chat, Google Voice, Discord, Slack, LINE, Viber, WeChat, GroupMe, Email (IMAP/SMTP, currently Android + `custom-bridge`), Matrix |
| **Social** | Instagram, LinkedIn, X (Twitter), Reddit, Tumblr, Snapchat |
| **Marketplace** (`custom-bridge`) | Subito.it, Vinted, eBay, Airbnb, Wallapop |
| **AI Assistants** (`ai-bot`) | Claude Duet, ChatGPT, Grok Bot, Muse |

## Self-Hosting Your Backend

Confluo connects to **your own** Matrix homeserver (Synapse with native Sliding Sync, MSC4186) and the bridges you choose. At login you can enter either your server name (resolved via `.well-known`) or the homeserver URL.

### Quick Guided Setup

Requires **Docker** (Docker Engine on Linux, Docker Desktop on macOS/Windows):

- **Linux / macOS**:
  ```bash
  cd backend
  ./setup.sh
  ```
- **Windows** (Python 3 required):
  ```cmd
  cd backend
  setup.bat
  ```

The setup wizard (`backend/confluo_setup.py`) generates random credentials, configures Synapse + PostgreSQL + native Sliding Sync, registers only the bridges you select, creates your admin user, and configures remote HTTPS access via **Tailscale Serve**, **Confluo Relay** (optional zero-config HTTPS reverse tunnel), or your own reverse proxy. Desktop installers also bundle the setup stack for guided local or SSH provisioning.

### Backend Guides & Services

- Quick-start Docker stack & profiles: [`backend/README.md`](backend/README.md) · [`backend/docker-compose.yml`](backend/docker-compose.yml)
- Custom marketplace & email bridges: [`backend/custom-bridge/README.md`](backend/custom-bridge/README.md)
- Optional HTTPS reverse tunnel: [`backend/relay/README.md`](backend/relay/README.md)
- Stateless FCM push gateway: [`backend/sygnal/README.md`](backend/sygnal/README.md)
- Automated deployment runbook for AI agents: [`backend/AGENT_INSTALL.md`](backend/AGENT_INSTALL.md)
- Full server-side architecture & bridge guide: [`SERVER_SETUP.md`](SERVER_SETUP.md)
- Running on Home Assistant OS / Supervised: [getconfluo/confluo-ha](https://github.com/getconfluo/confluo-ha)

## Repository Structure

```text
confluo/
├── app/                     # Android client (Kotlin, Jetpack Compose, matrix-rust-sdk)
├── linux/                   # Linux desktop client (Rust, GTK4, Libadwaita, WebKitGTK 6.0)
├── apple/                   # macOS & iOS clients (SwiftUI, ConfluoCore Swift Package)
├── windows/                 # Windows desktop client (WinUI 3, .NET 8, Confluo.Core)
├── backend/
│   ├── confluo_setup.py     # Guided backend installer (setup.sh / setup.bat)
│   ├── docker-compose.yml   # Synapse, PostgreSQL, Mautrix bridges & optional profiles
│   ├── custom-bridge/       # Matrix appservice for Subito, Vinted, eBay, Airbnb, Wallapop, Email
│   ├── ai-bot/              # Matrix bots for Claude, ChatGPT, Grok, Muse
│   ├── stt/                 # Voice-note Speech-to-Text service (whisper.cpp / OpenAI-compatible)
│   ├── relay/               # Optional zero-config HTTPS reverse tunnel (Go)
│   └── sygnal/              # Stateless FCM push gateway config
├── mise.toml                # Unified local check tasks (Android, backend, relay, Linux)
├── SERVER_SETUP.md          # Full server-side architecture & bridge guide
├── PRIVACY.md               # Privacy policy
└── TRADEMARK.md             # Brand & trademark guidelines
```

## Building & Testing

### Unified Local Verification (`mise`)

If you use [mise](https://mise.jdx.dev), run all Linux-host checks (Android tests + debug APK, backend Python suites, relay Go tests, Linux Rust tests):

```bash
mise run check
```

### Per-Platform Commands

- **Android** (requires JDK 17 and Android SDK `compileSdk 36`):
  ```bash
  ./gradlew testDebugUnitTest assembleDebug
  ```
  Debug APK output: `app/build/outputs/apk/debug/`.
- **Linux** (requires GTK4, Libadwaita, WebKitGTK 6.0, and libsecret headers—see [`linux/README.md`](linux/README.md)):
  ```bash
  cd linux && cargo test && cargo build --release
  ```
- **macOS & iOS** (requires macOS 14+, Xcode 16+, and XcodeGen—see [`apple/README.md`](apple/README.md)):
  ```bash
  cd apple && swift test && xcodegen generate
  ```
- **Windows** (requires .NET 8 SDK; WinUI 3 app build requires Windows 10/11—see [`windows/README.md`](windows/README.md)):
  ```bash
  dotnet test windows/tests/Confluo.Core.Tests/Confluo.Core.Tests.csproj
  ```
- **Backend & Relay**:
  ```bash
  mise run check:backend
  mise run check:relay
  ```

## Privacy

Confluo communicates exclusively with the Matrix homeserver you configure at login (and, optionally, the stateless Sygnal push gateway sending `event_id_only` wake-ups without message content). See [`PRIVACY.md`](PRIVACY.md) for details.

## License & Trademarks

The source code of this project is licensed under the [MIT License](LICENSE).

The **Confluo** name, logo, and app icons are **All Rights Reserved** and are not covered by the MIT License. See [`TRADEMARK.md`](TRADEMARK.md) for permitted and restricted uses (forks must change the app name and replace the brand assets).
