## Summary

<!-- Briefly describe what changed. -->

## Motivation

<!-- Explain why this change is needed and link any related issue. -->

## Screenshots

<!-- Attach watch/emulator screenshots or GIFs for UI changes, or write "N/A". -->

## Verification

- [ ] `./gradlew :wear:testDebugUnitTest` passes
- [ ] `./gradlew :wear:lintDebug` passes
- [ ] `./gradlew :wear:assembleRelease` passes
- [ ] Fake-host interop test passes (if touching `wear/src/main/java/dev/orcawatch/orca/`)

## Safety & privacy

- [ ] No secrets, tokens, pairing links, or signing keys committed
- [ ] No real IP addresses, hostnames, or personal filesystem paths added
- [ ] Changes stay within the safe watch RPC frontier (no destructive desktop RPCs)
