#!/usr/bin/env bash
##@Version 202612240001-git
# scripts/trim-build.sh — empty the build outputs and the Gradle build cache once together they reach the cap
# (AI.md PART 4). Runs inside the toolchain container; downloaded dependencies and the wrapper stay.

set -euo pipefail

VERSION="202612240001-git"

MAX_MB="${1:?usage: trim-build.sh <cap in MB>}"
BUILD="${PROJECT_TMP_DIR:?}/android/build"
CACHES="$PROJECT_TMP_DIR/android/gradle/caches"

used="$(du -smc "$BUILD" "$CACHES"/build-cache-* 2>/dev/null | tail -n 1 | cut -f1 || true)"

if [ "${used:-0}" -ge "$MAX_MB" ]; then
    echo "Build outputs and cache use ${used} MB (cap ${MAX_MB} MB); emptying them"
    rm -rf "$BUILD"/* "$CACHES"/build-cache-*
fi
