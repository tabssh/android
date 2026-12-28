#!/usr/bin/env bash
##@Version 202612271211-git
# scripts/install-to-device.sh — install TabSSH APK to a connected device via ADB.

# Not `set -e`: adb failures are handled explicitly with tailored messages.
set -uo pipefail

# Required script version metadata is intentionally unused at runtime.
# shellcheck disable=SC2034
VERSION="202612271211-git"

# The candidate APK paths below are relative, so anchor to the repo root
# instead of trusting the caller's working directory. Remember where the
# caller was so a relative APK argument still resolves against it.
ORIG_PWD="$PWD"
cd -- "${BASH_SOURCE[0]%/*}/.." || exit 1
SCRIPT_DIR="$PWD/scripts"
PROJECT_TMP_DIR="${PROJECT_TMP_DIR:-$(bash "$SCRIPT_DIR/project-temp-root.sh")}"

echo "📱 TabSSH APK Installer"
echo "========================"
echo ""

# Colors
RED='\033[0;31m'
GREEN='\033[0;32m'
BLUE='\033[0;34m'
NC='\033[0m'

# Check if ADB is available
if ! command -v adb &> /dev/null; then
    echo -e "${RED}❌ ADB not found. Install Android SDK Platform Tools.${NC}" >&2
    exit 69
fi

# Check for connected devices
DEVICE_COUNT=$(adb devices | grep -v -- "List of devices" | grep -c -- "device$")

if [ "$DEVICE_COUNT" -eq 0 ]; then
    echo -e "${RED}❌ No Android devices connected${NC}" >&2
    echo "" >&2
    echo "Connect a device and enable USB debugging:" >&2
    echo "  1. Connect device via USB" >&2
    echo "  2. Settings → About phone → Tap 'Build number' 7 times" >&2
    echo "  3. Settings → Developer options → Enable USB debugging" >&2
    echo "  4. Authorize computer on device" >&2
    exit 69
fi

echo -e "${GREEN}✅ Found $DEVICE_COUNT connected device(s)${NC}"
echo ""

# Determine which APK to install
APK_PATH=""
APK_TYPE=""

# Build output lives under the project temp root, never in the checkout
BUILD_OUT="$PROJECT_TMP_DIR/android/build/app/outputs"
USER_APK="${1:-}"
if [ -n "$USER_APK" ]; then
    # User-specified APK: absolute paths as given, relative ones resolved
    # against the directory the user actually ran the script from.
    if [ -f "$USER_APK" ]; then
        APK_PATH="$USER_APK"
        APK_TYPE="specified"
    elif [ -f "$ORIG_PWD/$USER_APK" ]; then
        APK_PATH="$ORIG_PWD/$USER_APK"
        APK_TYPE="specified"
    else
        echo -e "${RED}❌ APK not found: $USER_APK${NC}" >&2
        exit 66
    fi
elif [ -f "$BUILD_OUT/apk/debug/tabssh-android-universal.apk" ]; then
    APK_PATH="$BUILD_OUT/apk/debug/tabssh-android-universal.apk"
    APK_TYPE="debug (build output)"
elif [ -f "$BUILD_OUT/apk/release/tabssh-android-universal.apk" ]; then
    APK_PATH="$BUILD_OUT/apk/release/tabssh-android-universal.apk"
    APK_TYPE="release"
else
    echo -e "${RED}❌ No TabSSH APK found${NC}" >&2
    echo "" >&2
    echo "Build the app first:" >&2
    echo "  make build    # Debug build" >&2
    echo "  make release  # Release build" >&2
    echo "" >&2
    echo "Or specify APK path:" >&2
    echo "  $0 /path/to/tabssh.apk" >&2
    exit 66
fi

# Show what we're installing
echo -e "${BLUE}Installing:${NC} $APK_PATH"
echo -e "${BLUE}Type:${NC} $APK_TYPE"
APK_SIZE=$(du -h "$APK_PATH" | cut -f1)
echo -e "${BLUE}Size:${NC} $APK_SIZE"
echo ""

# Install APK
echo "📲 Installing to device..."
if adb install -r "$APK_PATH"; then
    echo ""
    echo -e "${GREEN}✅ TabSSH installed successfully!${NC}"
    echo ""
    echo "Launch the app:"
    echo "  adb shell am start -n io.github.tabssh/.ui.activities.MainActivity"
    echo ""
    echo "View logs:"
    echo "  adb logcat | grep TabSSH"
    echo "  make logs"
else
    echo "" >&2
    echo -e "${RED}❌ Installation failed${NC}" >&2
    echo "" >&2
    echo "Common issues:" >&2
    echo "  • Device not authorized - check device screen" >&2
    echo "  • USB debugging not enabled" >&2
    echo "  • Incompatible architecture - try device-specific APK" >&2
    exit 1
fi
