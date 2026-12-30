# Orca Watch v1.0.0

Initial public release of **Orca Watch** (`versionCode = 100`, `versionName = "1.0.0"`) — a standalone, voice-first **Wear OS 4+ (API 33+)** companion for [Orca](https://github.com/stablyai/orca) with a real-time 3D OpenGL ES 3.0 shell-fur mascot, end-to-end encrypted LAN/relay sync, and zero Jetpack Compose bloat (**3.02 MiB** / `3.17 MB` R8-shrunk APK).

## Assets

- `orca-watch-v1.0.0.apk` — 3.02 MiB R8-minified release APK (install after pairing)
- `orca-watch-v1.0.0-debug.apk` — debuggable APK (required once for `run-as` pairing)
- `pair-watch.sh` — interactive wireless ADB pairing helper (hidden prompt or stdin)
- `SHA256SUMS.txt` — SHA-256 checksums for all three files above

> **Signing note:** Both `v1.0.0` APKs share certificate SHA-256 `0a8efdb4f132ed114c1625624505a733674531b438de662de0e482a3d0fa43d6` (shared debug keystore for `v1.0.0`). For your own signing key, build both APKs from source via Option B in the [README](https://github.com/yadavnarun/orca-watch#option-b--build-from-source-your-own-signing-key). Never mix prebuilt and locally built APKs.

## Quick Install & Pair

```bash
# Verify checksums (Linux: sha256sum -c | macOS: shasum -a 256 -c)
sha256sum -c SHA256SUMS.txt

# Pair over Wireless debugging
adb pair <watch-ip>:<pairing-port>
adb connect <watch-ip>:<debug-port>
chmod +x pair-watch.sh
./pair-watch.sh --apk orca-watch-v1.0.0-debug.apk

# Verify it connects on your watch, then upgrade in place & disable Wireless debugging
adb install -r orca-watch-v1.0.0.apk
```

## Highlights

- **3D OpenGL ES 3.0 mascot:** Instanced shell-fur rendering, adaptive `6–30 FPS` pacing (`10 FPS` power-save cap), off-screen culling, and 7 OLED-tuned palettes.
- **Voice-first & Default Digital Assistant:** Exclusive listening focus, TTS retry cooldown, `onRangeStart` speaking timeout extension (`30s`), and `ASSIST`/`VOICE_COMMAND` support.
- **E2EE v2 security:** X25519 key agreement, pinned host identity, transcript-bound HKDF-SHA256, AES-256-GCM ordered framing, pre-seal UTF-8 & `4 MiB` queue checks, `followRedirects(false)`, `allowBackup="false"`, and `data_extraction_rules.xml`.
- **Safe watch frontier:** **498 / 650 (76.62%)** of Orca's mobile RPC allowlist (**33 / 57** complete namespaces), with **152** destructive/desktop-admin RPCs intentionally excluded — see [docs/RPC_PARITY.md](https://github.com/yadavnarun/orca-watch/blob/v1.0.0/docs/RPC_PARITY.md).
- **Glanceable surfaces & accessibility:** Wear OS Tile (`15m` freshness), watch-face complication, `CheckJob` for unvalidated LAN Wi-Fi, optional `WorkService` instant alerts, `7.41:1` disabled WCAG AA contrast across all 7 palettes, and `48dp` TalkBack touch targets.
- **Verified quality:** **840 / 840** passing tests (`764` pure-JVM unit tests + `76` live E2EE/schema interop tests), **0** Kotlin warnings, **0** lint errors / code warnings.

Full history in [CHANGELOG.md](https://github.com/yadavnarun/orca-watch/blob/v1.0.0/CHANGELOG.md).
