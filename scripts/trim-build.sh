#!/usr/bin/env bash
##@Version 202612240001-git
# scripts/trim-build.sh — empty the build outputs and the Gradle build cache once together they reach the cap
# (AI.md PART 4). Runs inside the toolchain container; downloaded dependencies and the wrapper stay.

set -euo pipefail

# Required script version metadata is intentionally unused at runtime.
# shellcheck disable=SC2034
VERSION="202612240001-git"

MAX_MB="${1:?usage: trim-build.sh <cap in MB>}"
BUILD="${PROJECT_TMP_DIR:?}/android/build"
CACHES="$PROJECT_TMP_DIR/android/gradle/caches"
PROJECT_TMP_ROOT="$(realpath -m -- "$PROJECT_TMP_DIR")"
EXPECTED_PROJECT_TMP_DIR="$(bash scripts/project-temp-root.sh)"
EXPECTED_PROJECT_TMP_ROOT="$(realpath -m -- "$EXPECTED_PROJECT_TMP_DIR")"

if [[ ( "$PROJECT_TMP_ROOT" != /project-tmp && "$PROJECT_TMP_ROOT" != "$EXPECTED_PROJECT_TMP_ROOT" ) || -L "$PROJECT_TMP_DIR" ]]; then
    echo "Refusing unexpected project temp root: $PROJECT_TMP_DIR" >&2
    exit 65
fi

used="$(du -smc "$BUILD" "$CACHES"/build-cache-* 2>/dev/null | tail -n 1 | cut -f1 || true)"

if [ "${used:-0}" -ge "$MAX_MB" ]; then
    echo "Build outputs and cache use ${used} MB (cap ${MAX_MB} MB); emptying them"
    if [[ -d "$BUILD" ]]; then
        find "$BUILD" -mindepth 1 -maxdepth 1 -exec rm -r -- {} +
    fi
    if [[ -d "$CACHES" ]]; then
        find "$CACHES" -mindepth 1 -maxdepth 1 -type d -name 'build-cache-*' -exec rm -r -- {} +
    fi
fi
