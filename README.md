<p align="center">
  <img src="docs/media/mascot.png" width="96" alt="Orca Watch mascot" />
</p>

<h1 align="center">Orca Watch</h1>

<p align="center">
  A standalone, voice-first Wear OS companion for Orca — with a 3D furry mascot, end-to-end encrypted LAN/relay sync, and zero Compose bloat.
</p>

<p align="center">
  <a href="docs/ARCHITECTURE.md"><img src="https://img.shields.io/badge/RPC%20parity-76.6%25%20(498%2F650)-4f7fd6" alt="RPC parity 76.6% (498/650)" /></a>
  <a href="https://github.com/yadavnarun/orca-watch/releases/tag/v1.0.0"><img src="https://img.shields.io/badge/release-v1.0.0-4f7fd6" alt="Release v1.0.0" /></a>
  <a href="https://github.com/yadavnarun/orca-watch"><img src="https://img.shields.io/badge/Wear%20OS-4%2B%20(API%2033%2B)-0f9d58" alt="Wear OS 4+ (API 33+)" /></a>
  <a href="https://github.com/yadavnarun/orca-watch"><img src="https://img.shields.io/badge/Kotlin-Java%2017-7f52ff" alt="Kotlin" /></a>
  <a href="https://github.com/yadavnarun/orca-watch"><img src="https://img.shields.io/badge/renderer-OpenGL%20ES%203.0-e0a03c" alt="OpenGL ES 3.0" /></a>
  <a href="https://github.com/yadavnarun/orca-watch/releases/tag/v1.0.0"><img src="https://img.shields.io/badge/APK-3.0%20MB-3fa3bf" alt="3.0 MB APK" /></a>
  <a href="docs/ARCHITECTURE.md#testing-strategy"><img src="https://img.shields.io/badge/tests-840%20passing-2ea44f" alt="840 passing tests" /></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-blue" alt="MIT License" /></a>
</p>

<p align="center">
  <img src="docs/media/hero-banner.png" width="100%" alt="Orca Watch dark OLED showcase across four real Wear OS screens" />
</p>

---

## See it in action

<p align="center">
  <img src="docs/media/demo.gif" width="320" alt="Animated walkthrough of Orca Watch running on a round Wear OS display" />
</p>

## Why it stands out

| Feature | What you get on your wrist |
| --- | --- |
| **3D furry companion** | Real-time **OpenGL ES 3.0** shell-fur mascot (`Critter` + `Stage`) with adaptive `6–30 FPS` pacing, power-save `10 FPS` cap, off-screen culling, and 7 bot accent palettes. |
| **Voice-first replies** | Talk to bots and coding agents hands-free with exclusive audio focus, spoken readouts with TTS retry cooldown and `onRangeStart` timeout extension, or quick keyboard input. |
| **Agent approvals & live status** | Answer pending requests, review chat state and context usage, monitor MCP servers and dictation health, and trigger remote browser controls straight from the watch. |
| **E2EE LAN + away relay** | Standalone **X25519 + AES-256-GCM (v2)** transport over direct home Wi-Fi (`Finder` verifies the pinned host key before sending secrets) or automatic Orca relay failover away from home. |
| **Tile, complication & alerts** | Glanceable Wear OS **Tile** (`15m` freshness), watch-face **Complication** for waiting asks, periodic `CheckJob` sync, and optional `WorkService` foreground alerts for instant updates. |
| **Tiny, fast footprint** | **3.0 MB** R8-minified and resource-shrunk release APK (`wear-release.apk`). Pure Android Views + OpenGL ES 3.0 — **zero Jetpack Compose**, fast cold starts on wrist hardware. |

## Screenshots

<table>
  <tr>
    <td align="center" width="20%">
      <img src="docs/media/screen-home.png" width="152" alt="Home screen with 3D mascot and voice/keyboard controls" /><br />
      <sub><strong>Home</strong><br />3D mascot &amp; voice/keys</sub>
    </td>
    <td align="center" width="20%">
      <img src="docs/media/screen-items.png" width="152" alt="Items and chats hub" /><br />
      <sub><strong>Items &amp; Chats</strong><br />Bots, tasks &amp; asks</sub>
    </td>
    <td align="center" width="20%">
      <img src="docs/media/screen-connection.png" width="152" alt="Connection status and LAN/relay reconnect controls" /><br />
      <sub><strong>Connection</strong><br />LAN &amp; relay failover</sub>
    </td>
    <td align="center" width="20%">
      <img src="docs/media/screen-health.png" width="152" alt="Host health screen showing MCP servers and dictation" /><br />
      <sub><strong>Host Health</strong><br />MCP servers &amp; dictation</sub>
    </td>
    <td align="center" width="20%">
      <img src="docs/media/screen-browser.png" width="152" alt="Remote browser controls on the watch" /><br />
      <sub><strong>Browser</strong><br />Remote page controls</sub>
    </td>
  </tr>
</table>

<p align="center">
  <sub>Tested on Samsung Galaxy Watch 4 (<code>450x450</code>, <code>320dpi</code>, round OLED) running Wear OS 4+ (API 33+).</sub>
</p>

## How it works

```mermaid
flowchart LR
    W["Galaxy Watch 4 (Wear OS 4+)"]
    E["E2EE v2 Channel (X25519 + AES-256-GCM)"]
    L["Home LAN Finder (Direct Wi-Fi ws://)"]
    R["Orca Relay (Away wss:// Failover)"]
    D["Orca Desktop Host"]
    A["Bots & Coding Agents"]

    W --> E
    E -->|"At home"| L
    E -->|"Away"| R
    L --> D
    R --> D
    D --> A
```

Every frame — direct over home Wi-Fi or routed through Orca's relay — is encrypted end-to-end inside an **E2EE v2** session pinned to your desktop host's X25519 public key at pairing time. Your pairing secret never leaves app-private storage (`allowBackup="false"` and backup/device-transfer exclusions enabled).

## Quick Start

### 1. Requirements

- **Watch:** Wear OS 4+ (API 33+), tested on Samsung Galaxy Watch 4 (`450x450`, `320dpi`).
- **Host:** Orca desktop running with mobile pairing enabled.
- **Workstation (for pairing or building):** `adb` (Android platform-tools); JDK 17 and Android SDK 36 if building from source.

### 2. Download `v1.0.0`

Grab `orca-watch-v1.0.0.apk` and `SHA256SUMS.txt` from the [v1.0.0 release](https://github.com/yadavnarun/orca-watch/releases/tag/v1.0.0).

```bash
sha256sum -c SHA256SUMS.txt
```

### 3. Pair in 60 seconds with `./tools/pair-watch.sh`

First-time pairing writes your `orca://pair?code=...` link into `files/pairing-link` (`chmod 600`) using Android's `run-as`, without putting the link in shell history or process arguments. Because `run-as` requires a debuggable build, **install the debug APK first, pair once, then upgrade in place to the release APK** — both builds share the same default signing key, so your pairing data is preserved:

```bash
# Enable Developer options -> Wireless debugging on your watch, then:
adb pair <watch-ip>:<pairing-port>
adb connect <watch-ip>:<debug-port>

# Build & install the debug APK for first-time pairing
./gradlew :wear:assembleDebug
./tools/pair-watch.sh --apk wear/build/outputs/apk/debug/wear-debug.apk

# Open Orca Watch once on your watch to verify it connects, then upgrade to release (3.0 MB R8)
./gradlew :wear:assembleRelease
adb install -r wear/build/outputs/apk/release/wear-release.apk
```

For non-interactive pairing, pipe the link over stdin:

```bash
printf '%s' "$PAIRING_LINK" | ./tools/pair-watch.sh --skip-install
```

See `./tools/pair-watch.sh --help` for `--serial` and other options.

### 4. Build from source & run tests

```bash
# Pure-JVM unit tests (764 tests), Android lint, and R8 release APK
./gradlew :wear:testDebugUnitTest :wear:lintDebug :wear:assembleRelease
```

To also run the **76 live E2EE and schema interop tests** against `tools/fake-orca-host.ts` (backed by Orca's real encryption, Zod schemas, and fingerprint checks), install [Bun](https://bun.sh) and point `ORCA_SRC` at a local Orca source checkout:

```bash
ORCA_SRC=<path-to-orca-checkout> bun tools/fake-orca-host.ts
# Copy the printed orca://pair?code=... link into ORCA_FAKE_HOST_LINK, then:
ORCA_FAKE_HOST_LINK="$LINK" ./gradlew :wear:testDebugUnitTest --tests "dev.orcawatch.orca.OrcaInteropTest"
```

## Protocol Parity & Safety Frontier

Orca Watch covers the watch-safe subset of Orca's mobile RPC surface — intentionally keeping destructive host-administration commands off your wrist:

| Metric | Value | Notes |
| --- | --- | --- |
| **Mobile RPC allowlist parity** | **498 / 650 (76.62%)** | Covers bot chats, requests, status, health, browser, Linear, worktrees & more |
| **Complete namespaces** | **33 / 57** | Full coverage across core watch-friendly namespaces |
| **Intentionally excluded RPCs** | **152** | Destructive & desktop-admin operations (no arbitrary shell or filesystem nuke on your wrist) |

## Engineering Highlights

- **Instanced OpenGL ES 3.0 shell fur:** Single draw call per part using `gl_InstanceID`, adaptive `6–30 FPS` cadence (`10 FPS` cap in power-save mode, off-screen culling, frame-rate-independent hop crossing), and 7 distinct bot accent palettes.
- **Counter-safe E2EE v2 framing:** X25519 + HKDF-SHA256 + AES-256-GCM with strict directional/kind IVs, transcript binding, pre-seal UTF-8 size checks so frame counters never desynchronize on backpressure, and `followRedirects(false)` on relay HTTP calls.
- **Resilient home/away transport:** Parallel subnet discovery (`Finder`) validates the pinned host public key before sending any secret; relay connections handle bounded `4409` cell re-resolution and transient error retries without leaking tokens.
- **WCAG AA OLED design:** Pure Android Views with `7.41:1` disabled-state contrast across all 7 palettes and `48dp` TalkBack touch delegates on round displays.
- **Verified quality bar:** **840 passing tests** (`764` CI unit tests + `76` live interop tests against real Orca encryption and Zod schemas), **0 Kotlin warnings**, and **0 lint errors / 0 code warnings**.

## Docs & Community

- [Architecture](docs/ARCHITECTURE.md) — Deep dive into the 3D renderer, E2EE v2 handshake, LAN/relay failover, background sync, state safety, and test strategy.
- [Changelog](CHANGELOG.md) — Release notes for `v1.0.0`.
- [Contributing](CONTRIBUTING.md) — Development setup, code conventions, safety frontier rules, and PR checklist.
- [Security](SECURITY.md) — Threat model, pairing-link secrecy, RPC exclusion boundary, and private vulnerability reporting.
- [MIT License](LICENSE) — Copyright (c) 2026 Narun Yadav.
