<div align="center">
  <img src="app/src/main/res/drawable/confluo_logo.png" alt="Confluo Logo" width="112" height="112" />
  <h1>Confluo</h1>
  <p><strong>One unified Android inbox for all your chats and AI assistants, powered by Matrix.</strong></p>

  <p>
    <img src="https://img.shields.io/badge/Kotlin-2.2-7F52FF?style=flat-square&logo=kotlin&logoColor=white" alt="Kotlin" />
    <img src="https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?style=flat-square&logo=jetpackcompose&logoColor=white" alt="Jetpack Compose" />
    <img src="https://img.shields.io/badge/Matrix-Rust%20SDK-0DBD8B?style=flat-square&logo=matrix&logoColor=white" alt="Matrix Rust SDK" />
    <img src="https://img.shields.io/badge/Android-API%2026%2B-3DDC84?style=flat-square&logo=android&logoColor=white" alt="Android API 26+" />
  </p>
</div>

---

> [!CAUTION]
> **Confluo is in alpha.** Expect rough edges, especially when installing on setups we haven't tried yet. If something goes wrong, please [open an issue](https://github.com/getconfluo/confluo/issues) with what you ran and what you saw, or send a pull request. Every report helps make Confluo install flawlessly for everyone.

**Confluo** is a self-hosted, Android Matrix client built with **Kotlin**, **Jetpack Compose**, and the official **`matrix-rust-sdk`** (with Sliding Sync). Connect directly to your own Matrix homeserver and Mautrix bridges—no central servers, no telemetry, full end-to-end encryption.

## Features

- **Unified Multi-Network Inbox**: Aggregate all conversations in one place with `Inbox`, `Unread`, and `Archive` tabs, network filter chips, and full-text room/message search.
- **Automatic Network & Bridge Detection**: Automatically identifies bridged chats by ghost users, bot localparts, and room metadata (`BridgeNetworkDetector`) and keeps bridge management bots neatly separated from your main inbox.
- **AI Assistant Channels**: First-class support for Matrix-connected AI bots (Claude Duet, ChatGPT, Grok Bot, Muse) right alongside your messaging threads.
- **Rich Messaging & Media**:
  - Markdown text messages, replies with quoted context, message editing, redaction (delete), and emoji reactions.
  - Image attachments, generic file uploads, and **in-app voice note recording** (M4A) with inline audio playback.
  - Typing indicators, read receipts, and backwards timeline pagination.
- **Inbox Power Actions**: Long-press any chat to **Pin/Unpin**, **Archive/Restore**, or **Mark as Unread/Read**, plus a **New Chat** dialog with user search for DMs and group rooms.
- **Add Account & Bridge Hub**: Categorized directory (`AI Assistants`, `Messaging`, `Social`) to open or start a direct management chat with any bridge bot, complete with quick-command chips (`help`, `login`, `login-qr`, `list-logins`, `ping`).
- **End-to-End Encryption & Recovery**: Cross-signing and key backup status in Settings with one-step **Recovery Key** unlock.
- **Instant Push Notifications**: Zero-config push via FCM/APNs through a stateless Sygnal Matrix push gateway (`event_id_only`, never message content); a 15-minute `WorkManager` check (`PushSyncWorker`) stays on as a fallback.

## Supported Networks & Channels

| Category | Networks |
|---|---|
| **Messaging** | WhatsApp, Messenger, Telegram, Signal, Google Messages (SMS/RCS), Google Chat, Google Voice, Discord, Slack, LINE, Viber, WeChat, GroupMe, Matrix |
| **Social** | Instagram, LinkedIn, X (Twitter), Reddit, Tumblr, Snapchat |
| **AI Assistants** | Claude Duet, ChatGPT, Grok Bot, Muse |

## Tech Stack

- **UI**: Jetpack Compose (Material 3), Navigation Compose, Coil
- **Matrix Core**: `org.matrix.rustcomponents:sdk-android` (`26.12.02`) with `SyncService`, `RoomListService`, and `Timeline`
- **Persistence & Background**: AndroidX DataStore Preferences (`SessionStore`), WorkManager (`PushSyncWorker`), Firebase Cloud Messaging (`ConfluoFcmService`)
- **Language & Build**: Kotlin `2.2.21`, AGP `8.13.2`, Java `17`, `minSdk 26`, `targetSdk 36`

## Project Structure

```text
confluo/
├── app/src/main/java/it/farnararo/confluo/
│   ├── MainActivity.kt              # Navigation host & permission handling
│   ├── data/
│   │   ├── MatrixClientManager.kt   # matrix-rust-sdk client, sync, timeline & media
│   │   └── SessionStore.kt          # DataStore session & push preferences
│   ├── model/
│   │   └── ConfluoModels.kt          # BridgeNetwork, BridgeNetworkDetector, UI models
│   ├── push/
│   │   ├── ConfluoFcmService.kt     # FCM token & silent event_id_only wake-ups
│   │   ├── PushRegistrar.kt         # FCM registration & Matrix Sygnal pusher
│   │   ├── NotificationHelper.kt    # Android notification channel & builder
│   │   └── PushSyncWorker.kt        # Unread check (periodic and on push)
│   └── ui/
│       ├── ConfluoViewModel.kt       # State & actions for inbox, chat, bridges, settings
│       ├── InboxScreen.kt           # Tabs, network filters, room actions, new chat
│       ├── ChatScreen.kt            # Timeline, media, voice notes, reactions, replies
│       ├── BridgesScreen.kt         # Categorized network & AI directory
│       ├── SettingsScreen.kt        # E2EE recovery, notifications, logout
│       └── LoginScreen.kt           # Homeserver login
├── backend/                         # Self-hosted Docker Compose stack
│   └── ai-bot/                      # Matrix bots for Claude, ChatGPT, Grok, Muse
├── SERVER_SETUP.md                  # Full server-side architecture & bridge guide
└── PRIVACY.md                       # Privacy policy
```

## Building from Source

### Prerequisites
- JDK 17
- Android SDK (`compileSdk 36`)

### Run Tests & Build Debug APK
```bash
./gradlew test assembleDebug
```
The generated APK will be at `app/build/outputs/apk/debug/app-debug.apk`.

## Self-Hosting Your Backend

Confluo connects to **your own** Matrix homeserver (Synapse with native Sliding Sync, MSC4186) and Mautrix bridges. At login you can enter either your server name (resolved via `.well-known`) or the homeserver URL.

- Quick-start Docker stack: [`backend/README.md`](backend/README.md) & [`backend/docker-compose.yml`](backend/docker-compose.yml)
- Automated deployment runbook for AI agents: [`backend/AGENT_INSTALL.md`](backend/AGENT_INSTALL.md)
- Full architecture, push (Sygnal + FCM/APNs), and AI bot setup: [`SERVER_SETUP.md`](SERVER_SETUP.md)

## Privacy

Confluo communicates exclusively with the Matrix homeserver you configure at login. See [`PRIVACY.md`](PRIVACY.md) for details.

## License & Trademarks

The source code of this project is licensed under the [MIT License](LICENSE).

The **Confluo** name, logo, and app icons are **All Rights Reserved** and are not covered by the MIT License. See [`TRADEMARK.md`](TRADEMARK.md) for permitted and restricted uses (forks must change the app name and replace the brand assets).
