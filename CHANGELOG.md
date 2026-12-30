# Changelog

All notable changes to Orca Watch are documented in this file.

## [1.0.0] - 2026-12-30

Initial public release of **Orca Watch** (`versionCode = 100`, `versionName = "1.0.0"`) — a standalone, voice-first Wear OS 4+ companion for Orca.

### Added

- **3D furry companion (`critter/`):** OpenGL ES 3.0 instanced shell-fur mascot (`Critter`, `Stage`, `Shaders`, `Mesh`, `Look`, `Turns`) with adaptive moods, deterministic outfits, and 7 bot accent palettes.
- **Voice-first interaction (`Voice.kt`):** Speech recognition with exclusive audio focus, spoken replies with TTS retry cooldown, `onRangeStart`-based speaking timeout extension (`30s`), and quick keyboard input.
- **Standalone Wear OS UX (`PageView.kt`, `Screen.kt`, `MainActivity.kt`):** Pure Android Views (zero Jetpack Compose) covering home companion, items & chats hub, bot directory, agent approvals, context usage (`contextUsage.current.used`), queued-message edit holds, connection controls, host health (MCP servers & dictation), remote browser controls, and Linear/ops views.
- **Glanceable surfaces (`Glance.kt`, `Background.kt`):** Wear OS Tile (`15m` freshness, `10m` quiet refresh with backward-clock safety), watch-face complication (`SHORT_TEXT` / `LONG_TEXT`), periodic `CheckJob` background sync, and optional `WorkService` foreground alerts with `MAX_NOT_SENT = 10` notification reconciliation (`EXTRA_SAID` / `EXTRA_NOT_SENT`).
- **Wireless pairing script (`tools/pair-watch.sh`):** Interactive hidden-input wireless ADB pairing & APK install with stdin support, no hardcoded IPs, and `chmod 600` app-private link storage via `run-as`.
- **Protocol coverage:** **498 / 650 (76.62%)** of Orca's mobile RPC allowlist across **33 / 57** complete namespaces, while keeping **152** destructive/desktop-admin RPCs intentionally excluded.
- **Release artifacts (`v1.0.0`):** Ships **both** `orca-watch-v1.0.0-debug.apk` (for one-time `run-as` pairing) and `orca-watch-v1.0.0.apk` (3.0 MB R8 release), signed with the same key so upgrading preserves pairing data, alongside `SHA256SUMS.txt`.
- **CI & release workflow definitions:** `.github/workflows/ci.yml` (unit tests, lint, and R8 release build) and `.github/workflows/release.yml` (tag-triggered GitHub Release packaging with `SHA256SUMS.txt`) are prepared locally and pending push with GitHub `workflow` scope.

### Security & Protocol

- **E2EE v2 transport (`E2eeSession.kt`, `OrcaClient.kt`):** X25519 key agreement, transcript-bound HKDF-SHA256 key derivation, ordered AES-256-GCM framing with directional/kind IVs and 42-byte AAD, explicit UTF-8 encoding, and pre-seal size/backpressure checks (`786,304` B plaintext, `1,048,576` B sealed, `4 MiB` outbound queue cap) so frame counters never advance on dropped frames.
- **Strict pairing validation (`PairingOffer.kt`):** Canonical base64url decoding, exact 32-byte non-zero canonical base64 public key check, `v == 2` enforcement, rejection of `scope == "runtime"`, and rejection of unspecified hosts (`0.0.0.0`, `::`, `::ffff:0.0.0.0`).
- **Verified LAN discovery & relay hardening (`Finder.kt`, `Relay.kt`, `OrcaLink.kt`):** Parallel subnet scanning verifies the pinned host public key before sending any secret; relay HTTP requests set `followRedirects(false)` and enforce normalized `https://` origins; relay disconnect code `4409` triggers bounded cell re-resolution (`2` retries) with transient error handling.
- **Device-local secret storage:** `allowBackup="false"` and `@xml/data_extraction_rules` excluding both `cloud-backup` and `device-transfer`.
- **State & mutation safety (`ChatState.kt`, `Mutations.kt`):** Rewind target filtering skips rejected and queued agent-journal submissions (`isQueuedAgentJournalSubmission`) with `"orca:<id>"` submission keys, exact `BigInteger`/`BigDecimal` safe-integer parsing, and fingerprinted mutation envelopes with explicit nullable `expectedRuntimeFence`.

### Performance & Battery

- **3.0 MB release APK:** R8 minification and resource shrinking on pure Android Views + OpenGL ES 3.0.
- **Adaptive mascot pacing:** `6–30 FPS` dynamic frame rate, `10–15 FPS` cap for small spots, off-screen horizontal culling, power-save mode `10 FPS` cap, and frame-rate-independent motion.
- **Bounded reconnect concurrency (`Hub.kt`):** Caps concurrent background resumes at `6` with a `30s` slot-release timeout and clean `cancelCheck()` cancellation.
- **Unvalidated-LAN scheduling (`Background.kt`):** `CheckJob` uses `NET_CAPABILITY_INTERNET` so checks work cleanly on local Wi-Fi without hanging on captive/offline internet validation.

### Accessibility & Design

- Dark OLED palette tuned across all 7 bot accents with **7.41:1** disabled-state contrast (exceeding WCAG AA).
- `48dp` TalkBack touch delegates on compact round-screen controls and predictive back support (`enableOnBackInvokedCallback="true"`).
- Tested on Samsung Galaxy Watch 4 (`450x450`, `320dpi`, round OLED).

### Testing

- **840 passing tests** total: **764** pure-JVM unit tests (`./gradlew :wear:testDebugUnitTest`) plus **76** live E2EE/schema interop tests against `tools/fake-orca-host.ts` (Orca's real encryption, Zod schemas, and fingerprint checks).
- **0** Kotlin compiler warnings and **0** lint errors / code warnings.

[1.0.0]: https://github.com/yadavnarun/orca-watch/releases/tag/v1.0.0
