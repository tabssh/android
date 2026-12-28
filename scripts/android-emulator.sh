#!/usr/bin/env bash
##@Version 202612280847-git
# scripts/android-emulator.sh — manage TabSSH test emulators.
#
# Usage:
#   scripts/android-emulator.sh                       # start phone (default)
#   scripts/android-emulator.sh phone                 # start phone (pixel_6)
#   scripts/android-emulator.sh phone small           # start small phone (pixel_5)
#   scripts/android-emulator.sh tablet                # start tablet (pixel_tablet)
#   scripts/android-emulator.sh tablet small          # 7" tablet (pixel_c)
#   scripts/android-emulator.sh fold                  # start foldable (pixel_fold)
#   scripts/android-emulator.sh tv                    # start Android TV
#   scripts/android-emulator.sh start <type> [size]   # explicit "start"
#   scripts/android-emulator.sh stop  [type]          # stop running (or one named)
#   scripts/android-emulator.sh delete <type>         # stop + delete AVD
#   scripts/android-emulator.sh clean                 # stop all + delete every TabSSH_* AVD
#   scripts/android-emulator.sh list                  # list TabSSH AVDs
#
# Idempotent: one AVD per (type, size). If `TabSSH_<type>[_<size>]` already
# exists it is reused — we never spam the user's AVD list.
#
# Env overrides:
#   ANDROID_HOME / ANDROID_SDK_ROOT — SDK root (else picks /opt/android, etc.)
#   ANDROID_AVD_HOME                — AVD home (default $PROJECT_TMP_DIR/android/avd)
#   API_LEVEL                       — Android API to install (default 37)
#   FORCE_RECREATE=1                — wipe & recreate the AVD on next start
#
# Permissions: the script chmods itself + the AVD directory to be user-owned
# (700 for AVD, 755 for the script). KVM (/dev/kvm) is NOT chowned — that's
# a host-level decision; the script just warns if it isn't usable.

set -euo pipefail

# Required script version metadata is intentionally unused at runtime.
# shellcheck disable=SC2034
VERSION="202612280847-git"
API_LEVEL="${API_LEVEL:-37}"
SDK=""
SDKMGR=""
AVDMGR=""
SCRIPT_PATH="$(realpath -- "${BASH_SOURCE[0]}")"
SCRIPT_DIR="${SCRIPT_PATH%/*}"
PROJECT_TMP_DIR="${PROJECT_TMP_DIR:-$(bash "$SCRIPT_DIR/project-temp-root.sh")}"
RUNS_DIR="$PROJECT_TMP_DIR/runs"

# ── locate SDK ────────────────────────────────────────────────────────────
for candidate in "${ANDROID_HOME:-}" "${ANDROID_SDK_ROOT:-}" /opt/android /opt/android-sdk "$HOME/Android/Sdk"; do
  if [[ -n "$candidate" && -d "$candidate" ]]; then
    SDK="$candidate"; break
  fi
done

if [[ -z "${SDK:-}" ]]; then
  echo "❌ No Android SDK found. Set ANDROID_HOME or install to /opt/android." >&2
  exit 69
fi
export ANDROID_HOME="$SDK"
export ANDROID_SDK_ROOT="$SDK"
export ANDROID_AVD_HOME="${ANDROID_AVD_HOME:-$PROJECT_TMP_DIR/android/avd}"
mkdir -p "$ANDROID_AVD_HOME"
chmod 700 "$ANDROID_AVD_HOME" 2>/dev/null || true

PATH="$SDK/platform-tools:$SDK/emulator:$PATH"
for c in "$SDK/cmdline-tools/latest/bin/sdkmanager" "$SDK/tools/bin/sdkmanager" "$SDK/cmdline-tools/bin/sdkmanager"; do
  [[ -x "$c" ]] && SDKMGR="$c" && break
done
for c in "$SDK/cmdline-tools/latest/bin/avdmanager" "$SDK/tools/bin/avdmanager" "$SDK/cmdline-tools/bin/avdmanager"; do
  [[ -x "$c" ]] && AVDMGR="$c" && break
done

ADB="$SDK/platform-tools/adb"
EMU="$SDK/emulator/emulator"

# ── type → device mapping ─────────────────────────────────────────────────
# Hardware profile names are what `avdmanager list device -c` outputs. We
# pick stable, ships-with-SDK options.
__device_for() {
  local type="$1" size="${2:-}"
  case "$type" in
    phone)
      case "$size" in
        small)  echo "pixel_5" ;;
        large|"") echo "pixel_6" ;;
        *) echo "pixel_6" ;;
      esac
      ;;
    tablet)
      case "$size" in
        # 10.2" — closest "small" tablet in stock SDK
        small)  echo "pixel_c" ;;
        # 11"
        large|"") echo "pixel_tablet" ;;
        *) echo "pixel_tablet" ;;
      esac
      ;;
    fold|foldable) echo "pixel_fold" ;;
    tv)            echo "tv_1080p" ;;
    # raw passthrough — let avdmanager validate
    *) echo "$type" ;;
  esac
}

# AVD name encodes the type + size so we can keep multiple coexisting.
__avd_name_for() {
  local type="$1" size="${2:-}"
  if [[ -n "$size" ]]; then
    echo "TabSSH_${type}_${size}"
  else
    echo "TabSSH_${type}"
  fi
}

# ── helpers ───────────────────────────────────────────────────────────────
__list_tabssh_avds() {
  "$AVDMGR" list avd 2>/dev/null | awk '/^    Name:/{print $2}' | grep -E -- "^TabSSH_" || true
}

__ensure_sdk() {
  local missing=0
  [[ -x "$ADB" ]] || missing=1
  [[ -x "$EMU" ]] || missing=1
  [[ -d "$SDK/platforms/android-${API_LEVEL}" ]] || missing=1
  [[ -d "$SDK/system-images/android-${API_LEVEL}/google_apis/x86_64" ]] || missing=1
  if [[ $missing -eq 0 ]]; then return; fi
  if [[ -z "$SDKMGR" ]]; then
    echo "❌ sdkmanager not found in $SDK; install cmdline-tools first." >&2
    exit 69
  fi
  echo "📦 Installing missing SDK components (this can take a while)…"
  yes | "$SDKMGR" --licenses >/dev/null 2>&1 || true
  "$SDKMGR" \
    "platform-tools" \
    "emulator" \
    "platforms;android-${API_LEVEL}" \
    "system-images;android-${API_LEVEL};google_apis;x86_64"
}

__avd_exists() {
  local name="$1"
  "$AVDMGR" list avd 2>/dev/null | grep -qE -- "^    Name: ${name}\$"
}

__create_avd() {
  local name="$1" device_id="$2"
  echo "🛠  Creating AVD $name (device=$device_id, api=$API_LEVEL)"
  echo no | "$AVDMGR" create avd \
    -n "$name" \
    -k "system-images;android-${API_LEVEL};google_apis;x86_64" \
    -d "$device_id" \
    --force >/dev/null
}

# Returns the ADB serial of a running emulator booted from `name`, or empty.
__running_serial_for() {
  local target_name="$1"
  for serial in $("$ADB" devices 2>/dev/null | awk '/^emulator-/ {print $1}'); do
    local avd
    avd=$("$ADB" -s "$serial" emu avd name 2>/dev/null | head -1 | tr -d '\r')
    if [[ "$avd" == "$target_name" ]]; then
      echo "$serial"
      return 0
    fi
  done
}

__cleanup_emulator_runs() {
  local match_name="${1:-}" match_serial="${2:-}" state run_dir run_name run_serial
  [[ -d "$RUNS_DIR" && ! -L "$RUNS_DIR" ]] || return 0
  while IFS= read -r -d '' state; do
    run_dir="${state%/emulator-state}"
    [ -f "$state" ] && [ ! -L "$state" ] || continue
    read -r run_name run_serial < "$state"
    [[ -z "$match_name" || "$match_name" == "$run_name" ]] || continue
    [[ -z "$match_serial" || "$match_serial" == "$run_serial" ]] || continue
    bash "$SCRIPT_DIR/cleanup-project-temp-run.sh" "$PROJECT_TMP_DIR" "$run_dir"
  done < <(find "$RUNS_DIR" -mindepth 2 -maxdepth 2 -type f -name emulator-state -print0)
}

__start_avd() {
  local type="$1" size="${2:-}"
  __ensure_sdk

  local device_id
  device_id="$(__device_for "$type" "$size")"
  local name
  name="$(__avd_name_for "$type" "$size")"

  if [[ "${FORCE_RECREATE:-0}" = "1" ]] && __avd_exists "$name"; then
    "$AVDMGR" delete avd -n "$name" 2>/dev/null || true
  fi

  if ! __avd_exists "$name"; then
    __create_avd "$name" "$device_id"
  fi

  # Already running for this AVD? Done.
  local running
  running="$(__running_serial_for "$name")"
  if [[ -n "$running" ]]; then
    echo "✅ Emulator '$name' already running on $running"
    "$ADB" devices
    return 0
  fi
  __cleanup_emulator_runs "$name" ""

  # A DIFFERENT TabSSH emulator already running? Stop it first — only one
  # at a time, per the "we don't want a whole bunch" rule.
  for serial in $("$ADB" devices 2>/dev/null | awk '/^emulator-/ {print $1}'); do
    local other
    other=$("$ADB" -s "$serial" emu avd name 2>/dev/null | head -1 | tr -d '\r')
    if [[ -n "$other" && "$other" != "$name" ]]; then
      echo "🛑 Stopping currently-running '$other' ($serial) before starting '$name'…"
      "$ADB" -s "$serial" emu kill 2>/dev/null || true
      __cleanup_emulator_runs "$other" "$serial"
      sleep 2
    fi
  done

  # KVM hint — soft, the emulator will fall back to TCG if kvm is absent.
  if [[ ! -r /dev/kvm || ! -w /dev/kvm ]]; then
    echo "⚠  /dev/kvm not accessible — emulator will run in software mode (slower)." >&2
  fi

  # Pick a free port pair to bind a known serial we can wait on. Without
  # `-port`, the emulator picks 5554 and adb auto-detects it; if there's a
  # zombie 5554 we'd attach to the wrong one. Forcing the port + waiting
  # against that specific serial avoids that.
  local emu_port=5554
  while ss -tnl 2>/dev/null | awk '{print $4}' | grep -q -- ":$emu_port\$"; do
    emu_port=$((emu_port + 2))
  done
  local serial="emulator-$emu_port"

  echo "🚀 Booting $name on $serial …"
  if [[ -L "$RUNS_DIR" ]]; then
    echo "Refusing symlinked project runs directory: $RUNS_DIR" >&2
    return 65
  fi
  mkdir -p "$RUNS_DIR"
  local logdir
  logdir="$(mktemp -d "$RUNS_DIR/tabssh-XXXXXX")"
  nohup "$EMU" \
    -avd "$name" \
    -port "$emu_port" \
    -no-window -no-audio -no-boot-anim -no-snapshot \
    -gpu swiftshader_indirect \
    -accel auto \
    >"$logdir/${name}.log" 2>&1 &
  local emulator_pid=$!
  printf '%s %s\n' "$name" "$serial" > "$logdir/emulator-state"
  echo "  pid=$emulator_pid log=$logdir/${name}.log"

  echo -n "⏳ Waiting for $serial "
  for _ in $(seq 1 60); do
    if "$ADB" -s "$serial" get-state 2>/dev/null | grep -q -- device; then break; fi
    echo -n "."; sleep 5
  done
  echo

  echo -n "⏳ Waiting for boot complete "
  for _ in $(seq 1 90); do
    if [[ "$("$ADB" -s "$serial" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ]]; then break; fi
    echo -n "."; sleep 3
  done
  echo

  if [[ "$("$ADB" -s "$serial" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" != "1" ]]; then
    echo "⚠  Emulator did not finish booting. See $logdir/${name}.log" >&2
    return 1
  fi

  echo "✅ Emulator '$name' ready on $serial"
  "$ADB" devices
  echo
  echo "Install the latest debug APK with:"
  echo "  $ADB -s $serial install -r $PROJECT_TMP_DIR/android/build/app/outputs/apk/debug/tabssh-android-amd64.apk"
}

__stop_avd() {
  local type="${1:-}" size="${2:-}"
  if [[ -n "$type" ]]; then
    local name
    name="$(__avd_name_for "$type" "$size")"
    local serial
    serial="$(__running_serial_for "$name")"
    if [[ -z "$serial" ]]; then
      __cleanup_emulator_runs "$name" ""
      echo "ℹ  '$name' is not running."
      return 0
    fi
    "$ADB" -s "$serial" emu kill 2>/dev/null || true
    __cleanup_emulator_runs "$name" "$serial"
    echo "🛑 Stopped $name ($serial)"
  else
    # Stop all emulators we can see.
    local stopped=0
    for serial in $("$ADB" devices 2>/dev/null | awk '/^emulator-/ {print $1}'); do
      local name
      name=$("$ADB" -s "$serial" emu avd name 2>/dev/null | head -1 | tr -d '\r')
      "$ADB" -s "$serial" emu kill 2>/dev/null || true
      __cleanup_emulator_runs "$name" "$serial"
      stopped=$((stopped+1))
      echo "🛑 Stopped $serial"
    done
    __cleanup_emulator_runs "" ""
    [[ $stopped -eq 0 ]] && echo "ℹ  No emulators running."
  fi
}

__delete_avd() {
  local type="${1:?delete needs a type}" size="${2:-}"
  local name
  name="$(__avd_name_for "$type" "$size")"
  __stop_avd "$type" "$size"
  if __avd_exists "$name"; then
    "$AVDMGR" delete avd -n "$name" >/dev/null 2>&1
    echo "🗑  Deleted AVD $name"
  else
    echo "ℹ  AVD $name doesn't exist."
  fi
}

__clean_all() {
  __stop_avd
  for name in $(__list_tabssh_avds); do
    "$AVDMGR" delete avd -n "$name" >/dev/null 2>&1
    echo "🗑  Deleted $name"
  done
  echo "✅ Clean complete."
}

__list_avds() {
  echo "TabSSH AVDs:"
  __list_tabssh_avds | sed 's/^/  /'
  echo
  echo "Running emulators:"
  "$ADB" devices | awk '/^emulator-/' | sed 's/^/  /'
}

# ── arg dispatch ──────────────────────────────────────────────────────────
COMMAND="${1:-start}"

case "$COMMAND" in
  ""|start)
    # `start [type] [size]` or omitted (defaults to phone)
    shift || true
    __start_avd "${1:-phone}" "${2:-}"
    ;;
  stop)
    shift
    __stop_avd "${1:-}" "${2:-}"
    ;;
  delete|rm)
    shift
    __delete_avd "${1:?type required}" "${2:-}"
    ;;
  clean)
    __clean_all
    ;;
  list|ls)
    __list_avds
    ;;
  -h|--help|help)
    sed -n '2,30p' "$0" | sed 's/^# *//' | head -27
    ;;
  *)
    # Implicit start: first arg is a type (e.g. `tablet`, `phone`, `fold`)
    __start_avd "$COMMAND" "${2:-}"
    ;;
esac
