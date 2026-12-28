#!/usr/bin/env bash
set -euo pipefail

if [ "$#" -gt 1 ]; then
    echo "usage: gradle-bootstrap.sh [build-cache-cap-mb]" >&2
    exit 64
fi

PROJECT_TMP_DIR="${PROJECT_TMP_DIR:?PROJECT_TMP_DIR must point to the project temp root}"
GRADLE_USER_HOME="${GRADLE_USER_HOME:?GRADLE_USER_HOME must point to the project Gradle cache}"
EXPECTED_GRADLE_HOME="${CI_PROJECT_DIR:+$CI_PROJECT_DIR/.gradle-cache}"
if [ -z "$EXPECTED_GRADLE_HOME" ]; then
    EXPECTED_GRADLE_HOME="$PROJECT_TMP_DIR/android/gradle"
fi
BUILD_MAX_MB="${1:-20480}"

if [ "$GRADLE_USER_HOME" != "$EXPECTED_GRADLE_HOME" ]; then
    echo "GRADLE_USER_HOME must be $EXPECTED_GRADLE_HOME" >&2
    exit 78
fi

mkdir -p "$GRADLE_USER_HOME" "$PROJECT_TMP_DIR/android/build"
if [ ! -d "$GRADLE_USER_HOME/wrapper" ]; then
    if [ ! -d /root/.gradle/wrapper ]; then
        echo "The toolchain image's pre-warmed Gradle wrapper is missing" >&2
        exit 69
    fi
    cp -a /root/.gradle/wrapper "$GRADLE_USER_HOME/"
fi

bash scripts/trim-build.sh "$BUILD_MAX_MB"
