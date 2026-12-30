# Architecture

Orca Watch is a standalone Wear OS 4+ (API 33+) Kotlin client targeting SDK 36 (`compileSdk = 36`, `targetSdk = 36`, Java 17, Gradle 9.8.2 / AGP 9.5.1). It is built directly on Android Views and OpenGL ES 3.0 — with no Jetpack Compose runtime — producing a **3.0 MB** R8-minified, resource-shrunk release APK (`wear-release.apk`).

```
wear/src/main/java/dev/orcawatch/
├── critter/       OpenGL ES 3.0 shell-fur mascot renderer, palettes & animation
├── orca/          E2EE v2 session, pairing parser, LAN finder, relay & RPC models
│                  (including Round93Models.kt–Round101Models.kt)
├── OrcaLink.kt    Direct LAN vs. relay transport orchestration and failover
├── Hub.kt         Bounded concurrent background resumes & shared app state
├── Deed.kt        Serialized notification-action replies queued until Orca connects
├── Background.kt  CheckJob periodic sync, WorkService alerts & notification ledger
├── Glance.kt      Wear OS Tile (15m freshness) & watch-face complication
├── LaunchSource.kt Assistant, voice-command & app-icon launch routing
├── Voice.kt       Speech recognition, exclusive audio focus & TTS playback
├── Photo.kt       Touch-zoomable image viewer for visual attachments
├── Screen.kt      UI primitives & theme tokens
├── Pages.kt       Screen state models & view data structures
├── PageView.kt    Pure Android View screens, contrast & TalkBack touch delegates
└── MainActivity.kt Navigation, lifecycle & assistant entry point

wear/src/debug/java/dev/orcawatch/
└── MoodActivity.kt Read-only debug-only visual mascot previewer (excluded from release)
```

---

## 1. 3D Mascot Renderer (`critter/`)

The home screen and bot cards feature a procedural 3D mascot rendered with **OpenGL ES 3.0** instanced shell texturing:

- **Files:** `Critter.kt`, `Stage.kt`, `Shaders.kt`, `Mesh.kt`, `Look.kt`, `Turns.kt`.
- **Single-draw-call shell fur:** `FUR_VERTEX` / `FUR_FRAGMENT` stack thin shells along vertex normals using `gl_InstanceID`, discarding pixels below a strand-noise threshold texture and shading Orca's white belly/eye patches with key light, rim light, and gloss in one instanced draw call per body part.
- **Adaptive frame pacing (`6–30 FPS`):** `Critter.pace` drops idle and dozy states to `6 FPS`, calms active thinking/working states from `24 FPS` to `12 FPS`, slows asleep/settled moods to `8 FPS`, and ramps back to `30 FPS` during mood transitions, touches, listening, or talking. Small thumbnails (`radius < 70f`) are further capped at `10–15 FPS`.
- **Off-screen culling & battery limits:** `isSpotVisible()` skips spots outside horizontal bounds (with a `1.6 * radius` margin). `Stage` listens to `PowerManager.ACTION_POWER_SAVE_MODE_CHANGED` and caps rendering at `POWER_SAVE_FPS = 10` in power-save mode, immediately rescheduling when exiting power-save while ticking.
- **Frame-rate-independent animation & palettes:** Motion and hop transitions advance from elapsed delta seconds (`step(seconds)`), keeping behavior consistent across variable frame rates. `Look.kt` defines **7 fur/accent palettes** (plus deterministic outfit assignment) and tunes accent colors against dark (`#0E0F16`) and card (`#202129`) OLED surfaces to meet at least `4.5:1` WCAG contrast.

---

## 2. E2EE v2 Handshake & Framing (`orca/E2eeSession.kt`, `orca/OrcaClient.kt`)

Every WebSocket — whether direct over home Wi-Fi (`ws://`) or tunneled through Orca's relay (`wss://`) — runs Orca's **E2EE v2** protocol inside the socket. Only `aes-256-gcm` is offered, and the desktop host's X25519 public key is pinned from the pairing link before any session begins.

```mermaid
sequenceDiagram
    participant W as Orca Watch (E2eeSession)
    participant T as Home LAN or Orca Relay
    participant H as Orca Desktop Host

    Note over W: Generate ephemeral X25519 keypair + 32-byte clientNonce
    W->>T: e2ee_hello (v=2, clientPublicKeyB64, clientNonceB64, aes-256-gcm, context)
    T->>H: Forward hello unchanged
    H->>T: e2ee_ready (v=2, desktopPublicKeyB64, clientNonceB64, desktopNonceB64, selection, context)
    T->>W: Forward ready unchanged
    Note over W: Verify v=2, echoed nonce, framing=2, cipher=aes-256-gcm, exact context
    Note over W: Constant-time MessageDigest.isEqual(desktopPublicKey, pinnedHostKey)
    Note over W: Compute transcript hash over domain + both messages
    Note over W: X25519 shared secret + HKDF-SHA256 -> toHost, fromHost, sessionId
    W->>H: Sealed text frame (12B IV + 16B tag + ciphertext, counter=0)
    H->>W: Sealed text/binary frame (12B IV + 16B tag + ciphertext, counter=0)
```

### Cryptographic & Framing Guarantees

- **Strict key pinning:** `acceptReady()` rejects any handshake where the host public key fails constant-time `MessageDigest.isEqual()` against the 32-byte pinned key, or where `context` (`direct` vs. `relay` and `relayHostId`), version, framing, payload kinds, or nonce differ.
- **Transcript-bound HKDF-SHA256:** Derives 96 bytes (`toHost`, `fromHost`, `sessionId`) using `salt = SHA-256("orca-mobile-e2ee/v2/salt\0" || clientNonce || hostNonce)` and `info = "orca-mobile-e2ee/v2/session\0" || SHA-256(transcript)`.
- **Ordered, directional nonces & AAD:** Each 12-byte IV packs `sessionId[0..1]`, version byte `2`, `(direction << 1) | kind`, and an 8-byte monotonic counter. The 42-byte AAD binds the full 32-byte `sessionId`, direction, kind, and counter. Wire format places the 16-byte GCM tag **before** the ciphertext (matching Orca's desktop implementation).
- **Pre-seal counter-safe checks:** `OrcaClient` checks exact UTF-8 plaintext size (`MAX_PLAINTEXT_FRAME_BYTES = 786,304`), estimates the exact sealed base64 length via `E2eeSession.estimateSealedTextLength()` (`MAX_SEALED_FRAME_BYTES = 1,048,576`), and verifies outbound queue backpressure (`MAX_OUTBOUND_QUEUE_BYTES = 4 MiB`, `4L * 1024 * 1024`) *before* calling `sealText()`, so the monotonic `sent` counter never advances on a frame that won't be sent.
- **Inbound caps & explicit UTF-8:** Inbound frames are capped at `MAX_INBOUND_FRAME_BYTES = 12 MiB` (`12 * 1024 * 1024`). Wire/framing text paths in `E2eeSession` (and UTF-8 byte-length checks in `OrcaClient`, `PairingOffer`, and text-edit paths) explicitly use `Charsets.UTF_8`, while internal string conversions elsewhere rely on Kotlin's default UTF-8.
- **Pairing link hardening (`orca/PairingOffer.kt`):** Enforces a 128 KB link limit, 512-char device token cap, `v == 2`, rejection of `scope == "runtime"`, strict canonical base64url decoding, exact 32-byte non-zero canonical base64 public key validation, allowed `ws`/`wss` schemes with no userinfo/fragment/zone ID, and rejection of unspecified hosts (`0.0.0.0`, `::`, `::ffff:0.0.0.0`).

---

## 3. LAN Discovery & Relay Failover (`orca/Finder.kt`, `orca/Relay.kt`, `OrcaLink.kt`)

### Home LAN Discovery (`Finder.kt`)

When a router reassigns the desktop host's DHCP address on the local subnet, `Finder` scans around the last-known IP within the watch's own subnet (capped at a `/22` window, never crossing into other networks, skipping disallowed/broadcast addresses, and sorting nearest-first). It probes up to `20` sockets concurrently with cancellation support. `Finder` only locates a listening port — the watch **never sends secrets** until `E2eeSession` proves the host holds the pinned X25519 key.

### Away Relay & Failover (`Relay.kt`, `OrcaLink.kt`, `OrcaClient.kt`)

- **Pass provisioning & renewal:** Over a trusted direct session, `RelaySetup` persists a pending token and request ID *before* calling `pairing.provisionRelay` so a dropped reply never strands a pass. Orca stores only `SHA-256(token)` (`RelayPass.hashOf`). Renewals happen automatically within `7 days` of expiry (`RENEW_MS`), and away-side confirmation validates `reqId`, `hostId`, `acceptedAs == "current"`, and exact safe-integer timestamps.
- **No secret leaks on redirects:** Relay HTTP calls use `OkHttpClient` with `followRedirects(false)` so the director `/v1/resolve` call cannot leak the resume token to a redirected origin. `RelayRoute.isOrigin()` enforces normalized `https://` origins (allowing `http://` only for explicit local test harnesses) with strict 16-char `relayHostId` format validation.
- **Bounded `4409` cell re-resolve:** On relay close code `4409` (`RELAY_MOVED`), `awayFailureAction()` retries director resolution up to `MAX_AWAY_CELL_RETRIES = 2` times with backoff (`500 ms`, then `1,500 ms`) before stopping cleanly. Transient relay errors during provisioning keep the pending state intact rather than wiping it prematurely.

---

## 4. Background Sync, Alerts, Glance & Voice

### Hub Coordination (`Hub.kt`)

On reconnect, `Hub` bounds concurrent background chat resumes to `MAX_CONCURRENT_RESUMES = 6`. Each resume arms a `RESUME_SLOT_TIMEOUT_MS = 30,000 ms` watchdog that releases its slot if a subscribe reply stalls, preventing permanent queue starvation. Opening a chat directly supersedes its pending background resume, and `cancelCheck()` cleanly tears down background check work when superseded.

### Background Work & Notification Ledger (`Background.kt`)

- **`CheckJob`:** Periodic background check (`EVERY_MS = 15 min`) scheduled with `NET_CAPABILITY_INTERNET` so it can also run on unvalidated home LAN Wi-Fi rather than stalling waiting for internet validation.
- **`WorkService`:** Optional `remoteMessaging` foreground service (started when instant alerts are enabled) that follows active bot work and posts ongoing status updates to the watch face.
- **Not-sent reconciliation:** Failed/unsent notification deeds are tracked up to `MAX_NOT_SENT = 10` using `EXTRA_SAID` and `EXTRA_NOT_SENT` extras, allowing `rebuildNotSentTags()` to accurately reconcile live system notifications after process restarts.

### Wear OS Tile & Complication (`Glance.kt`)

- **`AsksTile`:** Serves a Wear OS Tile with `FRESHNESS_MS = 15 min` and throttles identical-content refreshes with `QUIET_REFRESH_MS = 10 min` — explicitly handling backward wall-clock jumps (`effectiveUpdatedAt >= prevUpdatedAt`) so refreshes never stall after NTP or timezone corrections.
- **`AsksCount`:** Watch-face complication supporting `SHORT_TEXT` and `LONG_TEXT`, pushed directly by Orca Watch (`UPDATE_PERIOD_SECONDS = 0`) whenever waiting ask counts change.

### Voice Pipeline (`Voice.kt`)

- Acquires exclusive audio focus while listening and abandons focus cleanly on completion or cancellation.
- Implements TTS retry cooldown to avoid tight retry loops when speech synthesis fails.
- Extends `SPEAK_TIMEOUT_MS = 30,000 ms` on `onRangeStart()` word callbacks so long bot responses aren't cut off mid-sentence.

---

## 5. UI, Accessibility & Pure Views (`Screen.kt`, `PageView.kt`, `MainActivity.kt`)

All screens are hand-built Android Views with zero Compose dependencies, keeping cold-start overhead low and the APK at **3.0 MB**:

- **Contrast & OLED readability:** Pure dark OLED surfaces paired with `7.41:1` disabled-state contrast across all 7 palettes (above WCAG AA `4.5:1`).
- **Round-screen ergonomics & TalkBack:** `48dp` minimum touch targets via touch delegates where visual controls are compact, clear semantic content descriptions, and `enableOnBackInvokedCallback="true"` predictive back support.

---

## 6. Protocol State, Mutation Safety & Precision (`orca/`)

- **Bot chat & directory (`BotChat.kt`, `BotDirectory.kt`):** Parses `contextUsage.current.used` metrics and tracks send, queue, and queued-message edit-hold lifecycle (`30s` hold renewal).
- **Chat state & rewind filtering (`ChatState.kt`):** Filters out rejected and queued agent-journal submissions (`isQueuedAgentJournalSubmission()` checking `handoverRecorded == true`, `dispatchState == "pending"`, and null/missing `handedOverAt`) when selecting rewind targets, normalizing `"orca:<id>"` submission keys.
- **Exact numeric parsing:** Parses JavaScript safe integers and timestamps using exact `BigInteger` / `BigDecimal` checks (enforcing `0..9_007_199_254_740_991` without silent float rounding).
- **Fingerprinted mutations (`Mutations.kt`):** Mutation envelopes carry deterministic payload fingerprints matching Orca's desktop checks and pass an explicit nullable `expectedRuntimeFence` (`JSONObject.NULL` when absent) to prevent stale concurrent writes.
- **Supporting models:** `News.kt`, `SessionStatus.kt`, `AgentAvailability.kt`, `CurrentRequests.kt`, `HostDiagnostics.kt`, `LinearProjects.kt`, `OpsModels.kt`.

---

## 7. Protocol Parity & Safety Frontier

| Metric | Value |
| --- | --- |
| Mobile RPC allowlist coverage | **498 / 650 (76.62%)** |
| Complete namespaces | **33 / 57** |
| Intentionally excluded RPCs | **152** (destructive & desktop-admin operations) |

See the full method-by-method manifest in [RPC_PARITY.md](RPC_PARITY.md).

---

## 8. Testing Strategy

- **764 pure-JVM unit tests** (`./gradlew :wear:testDebugUnitTest`): Cover `E2eeSession`, `PairingOffer`, `Finder`, `Relay`, `OrcaClient` timeouts/errors, `ChatState`, `Mutations`, `BotDirectory`, `Glance`, `Hub`, `Critter`/`Look`/`Turns`, `PhotoMath`, `Round64`–`Round101` model tests, `Round102HardeningTest`, `BotDirectoryRound104Test`, and `Round108`–`Round115` hardening suites. Workflow files (`.github/workflows/ci.yml` and `release.yml`) are prepared locally and pending push with GitHub `workflow` scope.
- **76 live interop tests** (`OrcaInteropTest.kt`): Run against `tools/fake-orca-host.ts` (powered by Bun and an Orca source checkout), validating **real** `DesktopMobileE2EEV2Session` encryption, Zod request/response schemas, `MOBILE_RPC_METHOD_ALLOWLIST` membership, and payload fingerprint checks end-to-end. Skipped cleanly via `assumeTrue` when `ORCA_FAKE_HOST_LINK` is unset.
- **Static checks:** `0` Kotlin compiler warnings and `0` Android lint errors / code warnings (`:wear:lintDebug`).
