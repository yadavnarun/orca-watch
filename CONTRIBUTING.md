# Contributing to Orca Watch

Thanks for helping improve Orca Watch! This guide covers local setup, code conventions, our watch-safety boundary, and what to verify before opening a pull request.

## Development Setup

### Required

- **JDK 17** (planned CI uses Temurin 17).
- **Android SDK 36** (`compileSdk = 36`, `targetSdk = 36`, build-tools matching AGP `9.5.1`).
- **Gradle Wrapper** included in the repo (`./gradlew`, Gradle `9.8.2`).
- **Wear OS 4+ device or emulator** (API 33+; tested on Samsung Galaxy Watch 4, `450x450`, `320dpi`).

### Optional (for live E2EE/schema interop tests)

- **[Bun](https://bun.sh)** runtime.
- A local **Orca source checkout** so `tools/fake-orca-host.ts` can load Orca's real E2EE v2 implementation, Zod parameter schemas, allowlist, and mutation fingerprint functions.

### Common Commands

```bash
# Run the 764 pure-JVM unit tests
./gradlew :wear:testDebugUnitTest

# Run Android lint
./gradlew :wear:lintDebug

# Build the debug APK (required for first-time pairing via run-as)
./gradlew :wear:assembleDebug

# Build the 3.0 MB R8-minified release APK
./gradlew :wear:assembleRelease

# Pair a connected watch over Wireless debugging (never puts links in shell history)
./tools/pair-watch.sh --apk wear/build/outputs/apk/debug/wear-debug.apk

# Run the 76 live E2EE/schema interop tests
ORCA_SRC=<path-to-orca-checkout> bun tools/fake-orca-host.ts
ORCA_FAKE_HOST_LINK="<printed-link>" ./gradlew :wear:testDebugUnitTest --tests "dev.orcawatch.orca.OrcaInteropTest"
```

### Repository Tools & Debug Helpers

- **`wear/src/debug/java/dev/orcawatch/MoodActivity.kt`:** Read-only debug-only visual mascot previewer for inspecting moods, outfits, and fur palettes on a watch or emulator (no notification or bot-sending hooks). Automatically excluded from release builds.
- **`tools/fur-texture.py`:** Regenerates `wear/src/main/res/drawable-nodpi/strands.png` (`python3 tools/fur-texture.py`).
- **`tools/fake-orca-host.ts`:** Stand-in Orca server backed by real Orca E2EE v2 and Zod schemas. Key environment variables:
  - `ORCA_SRC` (required) — path to a local Orca source checkout.
  - `BIND` (default `127.0.0.1`) — interface address to listen on.
  - `SAY` (default `$BIND`) — advertised host address in the printed pairing link.
  - `WAS` (default `$SAY`) — override host address placed into the `ws://` offer endpoint (useful for emulator loopback / port-forwarding setups).
- **CI & release workflows:** `.github/workflows/ci.yml` and `.github/workflows/release.yml` are prepared for CI builds and tag-triggered releases (pending push with GitHub `workflow` scope).

## Code Conventions

- **Pure Android Views + OpenGL ES 3.0:** Keep UI in Views (`Screen.kt`, `PageView.kt`) and 3D rendering in `critter/`. Do not introduce Jetpack Compose or heavy UI frameworks — staying around **3.0 MB** keeps installs and cold starts fast on watches.
- **Zero warnings policy:** New changes must compile with **0 Kotlin warnings** and pass `:wear:lintDebug` with **0 errors / 0 code warnings** (the baseline report carries 4 dependency-update notices only).
- **Explicit UTF-8 & exact numbers:** Always pass `Charsets.UTF_8` when converting protocol payloads between `String` and `ByteArray`. Use exact `BigInteger` / `BigDecimal` safe-integer checks when parsing JSON numbers and timestamps.
- **Counter-safe E2EE sends:** Never bypass `OrcaClient`'s pre-seal size or queue-backpressure checks before calling `E2eeSession.sealText()`.
- **Accessibility & round displays:** Maintain at least `48dp` touch targets (via touch delegates where visual controls are compact), TalkBack content descriptions, and WCAG AA contrast across all 7 palettes on dark OLED surfaces.
- **No secrets or personal paths:** Never commit pairing links, relay tokens, hardcoded IP addresses, or machine-specific paths. Always mask/omit tokens in `toString()`, logs, and error messages.

## The Watch Safety Frontier

Orca Watch intentionally covers **498 / 650 (76.62%)** of Orca's mobile RPC allowlist (**33 / 57** complete namespaces) and excludes **152** destructive or desktop-admin RPCs.

Before adding support for a new RPC method:

1. Confirm it is present in Orca's `MOBILE_RPC_METHOD_ALLOWLIST` (or explicitly documented as a known exception if upstream tracks it separately).
2. Check whether it belongs on a wrist device — arbitrary shell/admin destruction, irreversible bulk host mutations, and credential-export operations stay out of scope.
3. Add matching schema, fingerprint, and error handling coverage in `tools/fake-orca-host.ts` and `OrcaInteropTest.kt` alongside pure-JVM unit tests.
4. Keep mutation envelopes fingerprinted with explicit nullable `expectedRuntimeFence` semantics where Orca expects it.

## Pull Request Checklist

- [ ] Changes stay focused and scoped to the task.
- [ ] `./gradlew :wear:testDebugUnitTest :wear:lintDebug :wear:assembleRelease` passes with **0 Kotlin warnings** and **0 lint errors / 0 code warnings** (4 dependency-update notices only).
- [ ] New protocol or state-machine behavior has pure-JVM unit tests (and `OrcaInteropTest` coverage if it touches RPC schemas or E2EE).
- [ ] No pairing codes, tokens, hardcoded IPs, or personal filesystem paths appear in code, tests, scripts, or docs.
- [ ] UI changes remain legible and touch-friendly on a `450x450` round OLED display across all 7 accent palettes.
- [ ] Relevant docs (`README.md`, `docs/ARCHITECTURE.md`, `CHANGELOG.md`) are updated if behavior or public metrics changed.

## License

By contributing, you agree that your contributions will be licensed under the [MIT License](LICENSE).
