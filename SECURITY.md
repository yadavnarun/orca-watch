# Security Policy

## Supported Versions

| Version | Supported |
| --- | --- |
| `1.0.x` | Yes |
| `< 1.0.0` | No |

## Reporting a Vulnerability

Please do **not** open a public GitHub issue for security vulnerabilities.

Report vulnerabilities privately through GitHub Security Advisories:

- **https://github.com/yadavnarun/orca-watch/security/advisories/new**

Include as much detail as possible to reproduce the issue (affected version, transport mode — LAN vs. relay, Wear OS version, and minimal reproduction steps). Please omit any real pairing links or relay tokens from reports.

---

## Threat Model & Security Architecture

### 1. End-to-End Encryption (E2EE v2)

All RPC traffic between Orca Watch and your Orca desktop host — including plain `ws://` connections on a local home network and `wss://` connections through the Orca relay — is encrypted inside **E2EE v2** (`wear/src/main/java/dev/orcawatch/orca/E2eeSession.kt`):

- **Pinned host identity:** Every handshake verifies the host's X25519 public key against the 32-byte key pinned at pairing using constant-time `MessageDigest.isEqual()`.
- **Ephemeral forward secrecy:** Each WebSocket generates a fresh X25519 keypair and 32-byte client nonce.
- **Transcript-bound key derivation:** HKDF-SHA256 binds the full handshake transcript, transport mode (`direct` vs. `relay`), `relayHostId`, negotiated framing/cipher (`aes-256-gcm`), and both nonces into directional `toHost`/`fromHost` keys and a 32-byte `sessionId`.
- **Ordered AEAD framing:** Each frame uses a unique counter-derived 12-byte IV and 42-byte AAD; out-of-order, replayed, truncated, or tampered frames fail authentication and close the session.
- **Pre-seal size & backpressure checks:** Plaintext size (`786,304` bytes), estimated sealed base64 length (`1,048,576` bytes), and outbound queue depth (`4 MiB`, `4L * 1024 * 1024`) are validated before encrypting so the send counter cannot desynchronize.
- **No blind HTTP redirects:** Relay director calls disable redirects (`followRedirects(false)`) and `RelayRoute.isOrigin()` enforces normalized `https://` origins (with `http://` restricted exclusively to local test stand-ins).

> [!NOTE]
> `android:usesCleartextTraffic="true"` is enabled in `AndroidManifest.xml` solely so the watch can open direct home-LAN `ws://` sockets to Orca. It cannot be replaced with a `network_security_config.xml` allowlist because Android's `<domain-config>` cannot scope rules to arbitrary RFC 1918 LAN IP ranges. Application messages are never sent in the clear — the pinned E2EE v2 handshake completes before any RPC or secret leaves the watch.

### 2. Pairing-Link & Credential Secrecy

- **Why pairing links are sensitive:** An `orca://pair?code=...` link carries a `deviceToken` and the host's public key. Treat it like a password.
- **Strict validation (`PairingOffer.kt`):** Rejects non-v2 links, `scope == "runtime"` links, links over `128 KB`, blank/oversized tokens (`> 512` chars), non-canonical base64url encodings, malformed/zero 32-byte keys, non-`ws`/`wss` schemes, userinfo/fragments/zone IDs, and unspecified hosts (`0.0.0.0`, `::`, `::ffff:0.0.0.0`).
- **Safe delivery (`tools/pair-watch.sh`):** Reads the link via hidden interactive prompt (`read -r -s`) or stdin (never CLI flags), writes it to app-private `files/pairing-link` with `chmod 600` via `run-as`, and unsets the shell variable on exit. First-time pairing requires a debuggable build because Android restricts `run-as` to debuggable apps; upgrade in place to the release APK afterward using the matching signing key to keep pairing data intact.
- **Prebuilt vs. locally built signing:** Official `v1.0.0` release assets ship **both** `orca-watch-v1.0.0-debug.apk` and `orca-watch-v1.0.0.apk` signed with the same certificate SHA-256 (`0a8efdb4f132ed114c1625624505a733674531b438de662de0e482a3d0fa43d6`; verify `SHA256SUMS.txt` before installing). Note that `v1.0.0` prebuilt APKs use a shared debug keystore — `v1.0.1+` will adopt a persistent release keystore before CI-automated releases. If you prefer your own signing key today, build both APKs from source (Option B in `README.md`). Do not mix prebuilt and locally built APKs, or in-place upgrades will fail with `INSTALL_FAILED_UPDATE_INCOMPATIBLE`.
- **No backups or device transfers:** `AndroidManifest.xml` sets `android:allowBackup="false"`, and `wear/src/main/res/xml/data_extraction_rules.xml` excludes `domain="root"` from both `<cloud-backup>` and `<device-transfer>` so pairing keys and relay tokens stay strictly on the paired watch.
- **Relay pass hashing:** When provisioning away access, the watch keeps the raw relay resume token local and sends only `SHA-256(token)` (`RelayPass.hashOf`) to Orca.

### 3. LAN Discovery Key Verification

On home Wi-Fi, `Finder.kt` probes only the watch's own subnet (bounded to at most a `/22` window around the last-known IP, excluding disallowed/broadcast addresses) to detect DHCP address changes. It **only finds an open TCP port** — no device token, RPC payload, or secret is transmitted until `E2eeSession` completes and proves the listener holds the pinned X25519 host key.

### 4. Intentional 152-RPC Safety Boundary

Orca Watch implements **498 / 650 (76.62%)** of Orca's mobile RPC allowlist (**33 / 57** complete namespaces). The remaining **152 RPCs** — destructive host mutations and desktop-administration commands — are intentionally excluded so a lost, unlocked, or voice-misheard watch cannot execute arbitrary shell/filesystem destruction on your computer.

### 5. Local Threat Assumptions

- **Unlocked/lost watch:** Treat an unlocked watch like any authenticated companion device; use a Wear OS screen lock and revoke the paired watch in Orca desktop if lost or stolen.
- **ADB access & debug-only components:** Wireless debugging grants shell access to debuggable apps on the watch. `wear/src/debug/java/dev/orcawatch/MoodActivity.kt` is a read-only visual mascot previewer (no notification or bot-sending hooks) that exists **only** in debug builds and is excluded from release APKs. Pair once with the debug APK, upgrade in place to the non-debuggable release APK (`orca-watch-v1.0.0.apk` or locally built `wear-release.apk`), and turn off Wireless debugging when you are done.
