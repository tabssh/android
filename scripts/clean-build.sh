#!/usr/bin/env bash
##@Version 202612271159-git
# scripts/clean-build.sh — full clean of build artefacts then rebuild.

# Not `set -e`: the build's exit status is inspected explicitly below.
set -uo pipefail

# Required script version metadata is intentionally unused at runtime.
# shellcheck disable=SC2034
VERSION="202612271159-git"

# Every rm -rf below is a relative path, so anchor to the repo root instead
# of trusting the caller's working directory.
cd -- "${BASH_SOURCE[0]%/*}/.." || exit 1

# The build output and the Gradle cache live under the project temp root, never in the checkout
SCRIPT_PATH="$(realpath -- "${BASH_SOURCE[0]}")"
SCRIPT_DIR="${SCRIPT_PATH%/*}"
EXPECTED_PROJECT_TMP_DIR="$(bash "$SCRIPT_DIR/project-temp-root.sh")"
PROJECT_TMP_DIR="${PROJECT_TMP_DIR:-$EXPECTED_PROJECT_TMP_DIR}"
if [[ -L "$PROJECT_TMP_DIR" || "$(realpath -m -- "$PROJECT_TMP_DIR")" != "$(realpath -m -- "$EXPECTED_PROJECT_TMP_DIR")" ]]; then
    echo "Refusing unexpected project temp root: $PROJECT_TMP_DIR" >&2
    exit 65
fi

echo "🧹 TabSSH Clean Build"
echo "====================="
echo ""

# Colors
GREEN='\033[0;32m'
BLUE='\033[0;34m'
NC='\033[0m'

echo -e "${BLUE}[1/4]${NC} Cleaning Gradle cache..."
rm -rf "$PROJECT_TMP_DIR/android/gradle/caches" "$PROJECT_TMP_DIR/android/kotlin"
echo -e "${GREEN}✅ Gradle cache cleaned${NC}"
echo ""

echo -e "${BLUE}[2/4]${NC} Cleaning app build directory..."
rm -rf "$PROJECT_TMP_DIR/android/build"
echo -e "${GREEN}✅ App build cleaned${NC}"
echo ""

echo -e "${BLUE}[3/4]${NC} Build output already cleaned above"
echo -e "${GREEN}✅ Done${NC}"
echo ""

echo -e "${BLUE}[4/4]${NC} Running fresh Docker build..."
make build

BUILD_EXIT=$?

echo ""
if [ $BUILD_EXIT -eq 0 ]; then
    echo -e "${GREEN}✅ Clean build completed successfully!${NC}"
    echo ""
    echo "APKs available in: $PROJECT_TMP_DIR/android/build/app/outputs/apk/"
    find "$PROJECT_TMP_DIR/android/build/app/outputs/apk/debug" -maxdepth 1 -type f -name '*.apk' -printf '  %f (%k KB)\n' 2>/dev/null
else
    echo -e "\033[0;31m❌ Clean build failed${NC}" >&2
    exit 1
fi
