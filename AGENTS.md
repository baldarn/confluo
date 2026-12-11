# Confluo — Agent Guide

## Repository layout
- `app/` — Android client (Kotlin, Gradle).
- `linux/` — Linux desktop client (Rust workspace).
- `apple/` — macOS and iOS native clients (Swift / XcodeGen).
- `windows/` — Windows native client (WinUI 3 / C#).
- `backend/` — Self-hosted backend components (`confluo_setup.py`, `custom-bridge`, `ai-bot`, `stt`, `relay`, `sygnal`).

## Verification commands
Run the unified local verification suite via `mise`:
```bash
mise run check
```
Individual checks:
- `mise run check:android` — Android unit tests and debug APK build (`./gradlew testDebugUnitTest assembleDebug --no-daemon`).
- `mise run check:backend` — Python test suites (`backend/tests`, `backend/stt/tests`, `backend/custom-bridge/tests`, `backend/ai-bot/tests`).
- `mise run check:relay` — Go tests for `backend/relay` (`go test ./...`).
- `mise run check:linux` — Rust workspace tests (`cargo test` in `linux/`).

`apple/` and `windows/` are built and tested on macOS and Windows runners in GitHub Actions (`.github/workflows/ci.yml`). Always wait for CI green before merging changes that touch them.

## Conventions
- **Native client parity**: UX improvements and bug fixes on `linux/` should be applied idiomatically to `apple/` and `windows/` in the same PR whenever applicable.
- **Public repository**: Keep all issues, PRs, commit messages, and comments in English. Do not include local paths, hostnames, secrets, or personal data.
- **Security**: Never disclose exploitable vulnerabilities in public issues or PRs; use private GitHub Security Advisories.
- **Workflow**: Work on a dedicated branch/worktree, run `mise run check`, review the diff, and open a PR linked to its issue.
