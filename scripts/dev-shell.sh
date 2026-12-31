#!/usr/bin/env bash
##@Version 202612271211-git
# scripts/dev-shell.sh — enter an interactive development container shell.
# Mounts the project source at /workspace with the build image.
# Use this for one-off Gradle commands outside of `make`.

set -euo pipefail

# Required script version metadata is intentionally unused at runtime.
# shellcheck disable=SC2034
VERSION="202612271211-git"

ROOT="$(cd "${0%/*}/.." && pwd)"
SCRIPT_DIR="$ROOT/scripts"

PROJECT_TMP="${PROJECT_TMP_DIR:-$(bash "$SCRIPT_DIR/project-temp-root.sh")}"
mkdir -p "$PROJECT_TMP/android/gradle"
NAME="tabssh-$(head -c6 /dev/urandom | od -An -tx1 | tr -d ' \n' | cut -c1-8)"

exec docker run --rm -it \
  --name "$NAME" \
  --memory=16g --cpus=2 --cpu-shares=256 \
  -v "$ROOT:/workspace" \
  -v "$PROJECT_TMP:/project-tmp" \
  -w /workspace \
  -e PROJECT_TMP_DIR=/project-tmp \
  -e PROJECT_HOST_OWNER="$(id -u):$(id -g)" \
  -e GRADLE_USER_HOME=/project-tmp/android/gradle \
  casjaysdev/android:latest \
  bash -c 'trap '\''status=$?; chown -R "$PROJECT_HOST_OWNER" /project-tmp/android || status=$?; exit "$status"'\'' EXIT; bash -i'
