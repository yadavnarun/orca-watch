#!/usr/bin/env bash
set -euo pipefail

APP_ID="dev.orcawatch"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
DEFAULT_DEBUG_APK="$REPO_ROOT/wear/build/outputs/apk/debug/wear-debug.apk"
DEFAULT_RELEASE_APK="$REPO_ROOT/wear/build/outputs/apk/release/wear-release.apk"

APK_PATH=""
SERIAL=""
SKIP_INSTALL=0
LINK=""

cleanup() {
  unset LINK
}
trap cleanup EXIT

usage() {
  cat <<'EOF'
Usage: tools/pair-watch.sh [options]

Install Orca Watch (optional) and securely push an `orca://pair?code=...` link
into app-private storage (`files/pairing-link`) over ADB without exposing the
link in shell history or process arguments.

Options:
  --apk <path>        APK to install instead of the default debug APK
  --serial <serial>   ADB device serial (required when multiple devices are connected)
  --skip-install      Do not install an APK; only push the pairing link
  -h, --help          Show this help message and exit

Notes:
  - Pipe the link via stdin for non-interactive use:
      printf '%s' "$PAIRING_LINK" | tools/pair-watch.sh --skip-install
  - Writing `files/pairing-link` uses `run-as`, which only works on a debuggable
    build. For first-time pairing, install a debug build first, pair, then
    upgrade in place to the release APK (matching signatures required).
EOF
}

die() {
  echo "Error: $*" >&2
  exit 1
}

print_wireless_hints() {
  cat >&2 <<'EOF'
To connect a Wear OS watch over Wireless debugging:
  1. On the watch, enable Developer options -> Wireless debugging.
  2. Tap "Pair new device" and run:
       adb pair <ip>:<port>
  3. Run:
       adb connect <ip>:<port>
EOF
  local mdns_out=""
  if mdns_out="$(adb mdns services 2>/dev/null || true)" && [[ -n "$mdns_out" ]]; then
    local mdns_entries=""
    mdns_entries="$(printf '%s\n' "$mdns_out" | tail -n +2 | sed '/^[[:space:]]*$/d' || true)"
    if [[ -n "$mdns_entries" ]]; then
      echo >&2
      echo "Discovered ADB mDNS services:" >&2
      printf '%s\n' "$mdns_entries" >&2
    fi
  fi
}

while [[ $# -gt 0 ]]; do
  case "$1" in
    --apk)
      [[ $# -ge 2 && -n "$2" ]] || die "--apk requires a path argument."
      APK_PATH="$2"
      shift 2
      ;;
    --serial)
      [[ $# -ge 2 && -n "$2" ]] || die "--serial requires a device serial argument."
      SERIAL="$2"
      shift 2
      ;;
    --skip-install)
      SKIP_INSTALL=1
      shift
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      die "Unknown option: $1 (run with --help for usage)"
      ;;
  esac
done

command -v adb >/dev/null 2>&1 || die "'adb' is not installed or not on PATH. Install Android platform-tools first."

devices_raw="$(adb devices)" || die "Failed to run 'adb devices'."
ready_devices=()
other_devices=()
while IFS=$'\t' read -r dev_serial dev_state _rest; do
  [[ -z "$dev_serial" || "$dev_serial" == "List of devices attached" ]] && continue
  if [[ "$dev_state" == "device" ]]; then
    ready_devices+=("$dev_serial")
  else
    other_devices+=("${dev_serial} (${dev_state})")
  fi
done <<< "$devices_raw"

if [[ -n "$SERIAL" ]]; then
  found=0
  for d in "${ready_devices[@]+"${ready_devices[@]}"}"; do
    if [[ "$d" == "$SERIAL" ]]; then
      found=1
      break
    fi
  done
  if [[ "$found" -eq 0 ]]; then
    echo "Error: Device '$SERIAL' is not connected in 'device' state." >&2
    if [[ ${#ready_devices[@]} -gt 0 ]]; then
      echo "Ready devices: ${ready_devices[*]}" >&2
    fi
    if [[ ${#other_devices[@]} -gt 0 ]]; then
      echo "Other detected devices: ${other_devices[*]}" >&2
    fi
    print_wireless_hints
    exit 1
  fi
else
  if [[ ${#ready_devices[@]} -eq 0 ]]; then
    echo "Error: No ready Wear OS device found via adb." >&2
    if [[ ${#other_devices[@]} -gt 0 ]]; then
      echo "Other detected devices: ${other_devices[*]}" >&2
    fi
    print_wireless_hints
    exit 1
  elif [[ ${#ready_devices[@]} -gt 1 ]]; then
    echo "Error: Multiple devices connected. Re-run with --serial <adb-serial>:" >&2
    printf '  %s\n' "${ready_devices[@]}" >&2
    exit 1
  fi
  SERIAL="${ready_devices[0]}"
fi

echo "Using device: $SERIAL"

if [[ "$SKIP_INSTALL" -eq 0 ]]; then
  install_apk=""
  if [[ -n "$APK_PATH" ]]; then
    [[ -f "$APK_PATH" ]] || die "APK not found: $APK_PATH"
    install_apk="$APK_PATH"
  elif [[ -f "$DEFAULT_DEBUG_APK" ]]; then
    install_apk="$DEFAULT_DEBUG_APK"
  elif [[ -f "$DEFAULT_RELEASE_APK" ]]; then
    cat >&2 <<EOF
Error: Debug APK not found ($DEFAULT_DEBUG_APK); only a release APK exists ($DEFAULT_RELEASE_APK).
First-time pairing requires a debuggable APK because 'run-as' cannot access a release build.

Install the debuggable APK to pair first:
  - From a release:
      ./tools/pair-watch.sh --apk orca-watch-v1.0.0-debug.apk
  - Or build it locally:
      ./gradlew :wear:assembleDebug
      ./tools/pair-watch.sh

Once paired, upgrade in place (keeping matching signatures):
  adb -s "$SERIAL" install -r "$DEFAULT_RELEASE_APK"
EOF
    exit 1
  else
    cat >&2 <<'EOF'
Error: No APK found to install.
First-time pairing requires a debuggable APK because 'run-as' cannot access a release build:
  - From a release:
      ./tools/pair-watch.sh --apk orca-watch-v1.0.0-debug.apk
  - Or build it locally:
      ./gradlew :wear:assembleDebug
      ./tools/pair-watch.sh
Once paired, upgrade in place with `adb install -r <release-apk>` (keeping matching signatures).
Or pass --apk <path> or --skip-install.
EOF
    exit 1
  fi

  echo "Installing: $install_apk"
  adb -s "$SERIAL" install -r "$install_apk"
fi

if ! adb -s "$SERIAL" shell "run-as $APP_ID true" >/dev/null 2>&1; then
  cat >&2 <<EOF
Error: Cannot access app-private storage for '$APP_ID' via 'run-as'.
This usually means either the app is not installed yet or the installed build
is non-debuggable (release, or debug built with -Pfast).

First-time pairing requires a debuggable build:
  1. ./tools/pair-watch.sh --serial "$SERIAL" --apk orca-watch-v1.0.0-debug.apk
     (or build locally: ./gradlew :wear:assembleDebug && ./tools/pair-watch.sh --serial "$SERIAL")
  2. Launch Orca Watch once on the watch to verify it connects.
  3. Optionally upgrade in place to the release build (keeping matching signatures
     so pairing data is preserved):
       adb -s "$SERIAL" install -r <release-apk>
EOF
  exit 1
fi

if [[ -t 0 ]]; then
  read -r -s -p "Paste orca://pair?code=... link (hidden): " LINK
  echo
else
  IFS= read -r LINK || [[ -n "$LINK" ]]
fi

LINK="${LINK%$'\n'}"
LINK="${LINK%$'\r'}"

if [[ "$LINK" != "orca://pair?code="* || -z "${LINK#orca://pair?code=}" ]]; then
  die "Invalid pairing link. Expected a non-empty value starting with 'orca://pair?code='."
fi

printf '%s' "$LINK" | adb -s "$SERIAL" shell "run-as $APP_ID sh -c 'umask 077 && mkdir -p files && cat > files/pairing-link.tmp && mv -f files/pairing-link.tmp files/pairing-link'"
unset LINK

echo "Pairing link saved to $APP_ID/files/pairing-link (mode 600) on $SERIAL."
echo "Open Orca Watch on the watch to connect."
