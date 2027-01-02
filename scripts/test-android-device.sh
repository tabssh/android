#!/usr/bin/env bash
##@Version 202612311150-git
set -euo pipefail

SERIAL="${ANDROID_SERIAL:-$(adb devices 2>/dev/null | awk -F '\t' '$2 == "device" { print $1; exit }')}"
if [[ -z "$SERIAL" ]]; then
  echo "No device/emulator reachable — instrumented and UI tests skipped"
  exit 0
fi

PROJECT_TMP_DIR="${PROJECT_TMP_DIR:?PROJECT_TMP_DIR must be set}"
PROJECT_HOST_OWNER="${PROJECT_HOST_OWNER:?PROJECT_HOST_OWNER must be set}"
BUILD_MAX_MB="${BUILD_MAX_MB:-20480}"
trap 'status=$?; if [[ -e "$PROJECT_TMP_DIR/android" ]]; then chown -R "$PROJECT_HOST_OWNER" "$PROJECT_TMP_DIR/android" || status=$?; fi; exit "$status"' EXIT

export ANDROID_SERIAL="$SERIAL"
echo "Instrumented tests on $SERIAL..."
bash scripts/gradle-bootstrap.sh "$BUILD_MAX_MB"
./gradlew connectedDebugAndroidTest \
  --project-cache-dir /project-tmp/android/project-cache \
  --no-daemon \
  --no-problems-report \
  --build-cache \
  -Pkotlin.project.persistent.dir=/project-tmp/android/kotlin

echo "Instrumented tests passed"
read -r -a ui_tests <<<"${UI_TESTS:-all}"
bash scripts/ui-test.sh \
  --serial "$SERIAL" \
  --apk /project-tmp/android/build/app/outputs/apk/debug/tabssh-android-universal.apk \
  "${ui_tests[@]}"
