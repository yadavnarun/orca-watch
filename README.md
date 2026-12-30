<p align="center">
  <img src="docs/media/mascot.png" width="96" alt="Orca Watch mascot" />
</p>

<h1 align="center">Orca Watch</h1>

<p align="center">
  A standalone, voice-first Wear OS companion for Orca — with a 3D furry mascot, end-to-end encrypted LAN/relay sync, and zero Compose bloat.
</p>

<p align="center">
  <a href="docs/ARCHITECTURE.md#7-protocol-parity--safety-frontier"><img src="https://img.shields.io/badge/RPC%20parity-76.6%25%20(498%2F650)-4f7fd6" alt="RPC parity 76.6% (498/650)" /></a>
  <a href="https://github.com/yadavnarun/orca-watch/releases/tag/v1.0.0"><img src="https://img.shields.io/badge/release-v1.0.0-4f7fd6" alt="Release v1.0.0" /></a>
  <img src="https://img.shields.io/badge/Wear%20OS-4%2B%20(API%2033%2B)-0f9d58" alt="Wear OS 4+ (API 33+)" />
  <img src="https://img.shields.io/badge/Kotlin-JVM%2017-7f52ff" alt="Kotlin (JVM 17)" />
  <img src="https://img.shields.io/badge/renderer-OpenGL%20ES%203.0-e0a03c" alt="OpenGL ES 3.0" />
  <a href="https://github.com/yadavnarun/orca-watch/releases/tag/v1.0.0"><img src="https://img.shields.io/badge/APK-3.02%20MiB-3fa3bf" alt="3.02 MiB APK" /></a>
  <a href="docs/ARCHITECTURE.md#8-testing-strategy"><img src="https://img.shields.io/badge/tests-840%20passing-2ea44f" alt="840 passing tests" /></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-blue" alt="MIT License" /></a>
</p>

<p align="center">
  <sub><code>./gradlew :wear:testDebugUnitTest</code> runs <strong>764</strong> pure-JVM tests; <strong>76</strong> live interop tests skip unless <code>ORCA_FAKE_HOST_LINK</code> is set.</sub>
</p>

<p align="center">
  <img src="docs/media/hero-banner.png" width="100%" alt="Orca Watch dark OLED showcase across four real Wear OS screens" /><br />
  <sub>Real <code>450x450</code> Wear OS 4 captures against <code>tools/fake-orca-host.ts</code>. <code>Fix login: Run git push</code> is an approval prompt waiting on your tap — nothing runs without confirmation.</sub>
</p>

## What is Orca?

**[Orca](https://github.com/stablyai/orca)** is a desktop workspace for running AI coding agents and autonomous bots (unrelated to the GNOME Orca screen reader and OrcaSlicer). **Orca Watch** connects your Wear OS watch straight to your Orca desktop host so you can talk to bots, approve requests, and monitor host health from your wrist.

---

## See it in action

<p align="center">
  <img src="docs/media/demo.gif" width="320" alt="Animated walkthrough of Orca Watch running on a round Wear OS display" /><br />
  <sub>Real Wear OS walkthrough: Home 3D mascot &rarr; Items &amp; chats &rarr; Connection &rarr; Host health.</sub>
</p>

## Why it stands out

| Feature | What you get on your wrist |
| --- | --- |
| **3D furry companion** | Real-time **OpenGL ES 3.0** shell-fur mascot (`Critter` + `Stage`) with adaptive `6–30 FPS` pacing, power-save `10 FPS` cap, off-screen culling, and 7 bot accent palettes. |
| **Voice-first replies** | Talk to bots and coding agents hands-free with exclusive audio focus, spoken readouts with TTS retry cooldown and `onRangeStart` timeout extension, or quick keyboard input. |
| **Default Digital Assistant** | Declares `ASSIST` and `VOICE_COMMAND` in `AndroidManifest.xml`, letting you set Orca Watch as your Wear OS default digital assistant and launch straight into listening from the watch side button / assistant shortcut. |
| **Agent approvals & live status** | Answer pending requests, review chat state and context usage, monitor MCP servers and dictation health, and trigger remote browser controls straight from the watch. |
| **E2EE LAN + away relay** | Standalone **X25519 + AES-256-GCM (v2)** transport over direct home Wi-Fi (`Finder` verifies the pinned host key before sending secrets) or automatic Orca relay failover away from home. |
| **Tile, complication & alerts** | Glanceable Wear OS **Tile** (`15m` freshness), watch-face **Complication** for waiting asks, periodic `CheckJob` sync, and optional `WorkService` foreground alerts for instant updates. |
| **Tiny, fast footprint** | **3.02 MiB** (`3.17 MB`) R8-minified and resource-shrunk release APK (`wear-release.apk`). Pure Android Views + OpenGL ES 3.0 — **zero Jetpack Compose**, fast cold starts on wrist hardware. |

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
  <sub>Real <code>450x450</code> Wear OS 4 emulator captures against <code>tools/fake-orca-host.ts</code> (where <code>sleepy-mac</code> is a simulated second offline paired computer alongside the active host); also tested on real Samsung Galaxy Watch 4 hardware (<code>450x450</code>, <code>320dpi</code>, round OLED, API 33+).</sub>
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

Every frame — direct over home Wi-Fi or routed through Orca's relay — is encrypted end-to-end inside an **E2EE v2** session pinned to your desktop host's X25519 public key at pairing time. Your pairing secret stays off backups and device transfers (`allowBackup="false"` and `data_extraction_rules.xml`), and is only sent inside the encrypted E2EE v2 session.

## Quick Start

### 1. Requirements

- **Watch:** Wear OS 4+ (API 33+) with a round OLED display; tested on Samsung Galaxy Watch 4 (`450x450`, `320dpi`).
- **Host:** Orca desktop running with mobile pairing enabled.
- **Workstation:** `adb` (Android platform-tools); JDK 17 and Android SDK 36 are only needed for Option B.

First-time pairing writes your `orca://pair?code=...` link into `files/pairing-link` (`chmod 600`) via Android's `run-as`, without putting the link in shell history or process arguments. Because `run-as` requires a debuggable build, **install the debug APK first, pair once, then upgrade in place to the release APK**. Choose **one** path below — **never mix prebuilt APKs and locally built APKs**, or Android will reject the upgrade with `INSTALL_FAILED_UPDATE_INCOMPATIBLE`.

Enable **Developer options &rarr; Wireless debugging** on your watch, then connect over ADB:

```bash
adb pair <watch-ip>:<pairing-port>
adb connect <watch-ip>:<debug-port>
```

### Option A — Prebuilt `v1.0.0` APKs (no JDK/SDK needed)

Download **all four** files from the [v1.0.0 release](https://github.com/yadavnarun/orca-watch/releases/tag/v1.0.0):

- `orca-watch-v1.0.0-debug.apk` (used once for pairing via `run-as`)
- `orca-watch-v1.0.0.apk` (3.02 MiB / 3.17 MB R8 release)
- `pair-watch.sh` (pairing helper script)
- `SHA256SUMS.txt`

Both APKs share the same signing certificate SHA-256 (`0a8efdb4f132ed114c1625624505a733674531b438de662de0e482a3d0fa43d6`), so upgrading preserves your pairing data. Note that `v1.0.0` prebuilt APKs are signed with a shared debug keystore — if you prefer your own signing key, use Option B below.

```bash
# Verify checksums — Linux:
sha256sum -c SHA256SUMS.txt
# Verify checksums — macOS:
shasum -a 256 -c SHA256SUMS.txt

# 1. Pair once using the debug APK
chmod +x pair-watch.sh
./pair-watch.sh --apk orca-watch-v1.0.0-debug.apk

# 2. Open Orca Watch on your watch and confirm it connects, then upgrade in place
adb install -r orca-watch-v1.0.0.apk
```

### Option B — Build from source (your own signing key)

Both local builds share your local debug signing key:

```bash
# 1. Build debug and release APKs
./gradlew :wear:assembleDebug :wear:assembleRelease

# 2. Pair once using the debug APK (bare ./tools/pair-watch.sh also defaults to debug first)
./tools/pair-watch.sh --apk wear/build/outputs/apk/debug/wear-debug.apk

# 3. Open Orca Watch on your watch and confirm it connects, then upgrade in place
adb install -r wear/build/outputs/apk/release/wear-release.apk
```

For non-interactive pairing in either path, pipe the link over stdin:

```bash
printf '%s' "$PAIRING_LINK" | ./tools/pair-watch.sh --skip-install
```

See `./tools/pair-watch.sh --help` for `--serial` and other options. Once paired and upgraded to release, turn **Wireless debugging** back off on your watch.

### Running tests

```bash
# Pure-JVM unit tests (764 run; 76 live interop tests skip unless ORCA_FAKE_HOST_LINK is set),
# Android lint, and R8 release APK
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

See the full, auto-generated method-by-method breakdown in [docs/RPC_PARITY.md](docs/RPC_PARITY.md).

## Engineering Highlights

- **Instanced OpenGL ES 3.0 shell fur:** Single draw call per part using `gl_InstanceID`, adaptive `6–30 FPS` cadence (`10 FPS` cap in power-save mode, off-screen culling, frame-rate-independent hop crossing), and 7 distinct bot accent palettes.
- **Counter-safe E2EE v2 framing:** X25519 + HKDF-SHA256 + AES-256-GCM with strict directional/kind IVs, transcript binding, pre-seal UTF-8 size and `4 MiB` outbound queue checks so frame counters never desynchronize on backpressure, and `followRedirects(false)` on relay HTTP calls.
- **Resilient home/away transport:** Parallel subnet discovery (`Finder`) validates the pinned host public key before sending any secret; relay connections handle bounded `4409` cell re-resolution and transient error retries without leaking tokens.
- **WCAG AA OLED design:** Pure Android Views with `7.41:1` disabled-state contrast across all 7 palettes and `48dp` TalkBack touch delegates on round displays.
- **Verified quality bar:** **840 passing tests** (`764` pure-JVM unit tests + `76` live interop tests against real Orca encryption and Zod schemas), **0 Kotlin warnings**, and **0 lint errors / 0 code warnings**.

## FAQ & Troubleshooting

- **How do I exit the app?** Swipe-to-dismiss is intentionally disabled (`android:windowSwipeToDismiss="false"`) so horizontal swipes navigate between bots without closing the app. Press your watch's hardware **Back** or **Home** button to exit.
- **Why did `adb connect` stop working?** Wireless debugging ports rotate on Wear OS across reconnects and screen locks. Re-open **Developer options &rarr; Wireless debugging** or run `adb mdns services` to find the current port.
- **How do I unpair or re-pair?** Run `adb shell pm clear dev.orcawatch` to wipe the stored pairing link and local state. To pair again, install the matching debug APK (from the same signing path you used originally — prebuilt or locally built), re-run `./tools/pair-watch.sh --apk <debug-apk>`, and upgrade back to release with `adb install -r <release-apk>`.
- **Which watches are supported?** Wear OS 4+ (API 33+, required for platform X25519 key support) with round OLED displays. Tested on Samsung Galaxy Watch 4 (`450x450`, `320dpi`).
- **Why does the app request each manifest permission?**
  - `INTERNET` — open encrypted LAN (`ws://`) and relay (`wss://`) connections to Orca.
  - `ACCESS_NETWORK_STATE` / `CHANGE_NETWORK_STATE` — bind directly to the watch's own Wi-Fi rather than routing over the phone's Bluetooth link.
  - `WAKE_LOCK` — keep active work/alert handling alive briefly when the screen sleeps.
  - `RECEIVE_BOOT_COMPLETED` — reschedule background `CheckJob` / ongoing alerts after a watch reboot or app update.
  - `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_REMOTE_MESSAGING` — run the optional `WorkService` for live bot status and instant alerts.
  - `RECORD_AUDIO` — voice dictation to bots and coding agents.
  - `POST_NOTIFICATIONS` — show approval prompts, replies, and ongoing work notifications on the watch.

## Docs & Community

- [Architecture](docs/ARCHITECTURE.md) — Deep dive into the 3D renderer, E2EE v2 handshake, LAN/relay failover, background sync, state safety, and test strategy.
- [Changelog](CHANGELOG.md) — Release notes for `v1.0.0`.
- [Contributing](CONTRIBUTING.md) — Development setup, code conventions, safety frontier rules, and PR checklist.
- [Security](SECURITY.md) — Threat model, pairing-link secrecy, RPC exclusion boundary, and private vulnerability reporting.
- [MIT License](LICENSE) — Copyright (c) 2026 Narun Yadav.
