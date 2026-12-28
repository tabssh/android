#!/usr/bin/env bash
##@Version 202612271200-git
# scripts/prepare-fdroid-submission.sh — bundle F-Droid submission artefacts.
# Writes output under a project-scoped run directory (never the repo tree).
#
# Usage:  scripts/prepare-fdroid-submission.sh

set -euo pipefail

# Required script version metadata is intentionally unused at runtime.
# shellcheck disable=SC2034
VERSION="202612271200-git"

ROOT="$(cd "${0%/*}/.." && pwd)"

SCRIPT_PATH="$(realpath -- "${BASH_SOURCE[0]}")"
SCRIPT_DIR="${SCRIPT_PATH%/*}"
PROJECT_TMP="${PROJECT_TMP_DIR:-$(bash "$SCRIPT_DIR/project-temp-root.sh")}"
mkdir -p "$PROJECT_TMP/runs"
OUT="$(mktemp -d "$PROJECT_TMP/runs/tabssh-XXXXXX")"

echo "📦 Preparing F-Droid submission artefacts → $OUT"

# Required metadata file
cp "$ROOT/metadata/io.github.tabssh.yml" "$OUT/"

# Docs
for f in README.md CHANGELOG.md LICENSE.md; do
    [[ -f "$ROOT/$f" ]] && cp "$ROOT/$f" "$OUT/" || echo "⚠  $f not found — skipping" >&2
done

# Generate RFP stub
APP_VERSION="${APP_VERSION:-$(git -C "$ROOT" describe --tags --abbrev=0 2>/dev/null | sed 's/^[vV]//')}"
APP_VERSION="${APP_VERSION:-devel}"

cat > "$OUT/RFP_SUBMISSION.md" << EOF
# F-Droid Request for Packaging (RFP)

**App Name**: TabSSH
**Package Name**: io.github.tabssh
**Version**: $APP_VERSION
**Source Code**: https://github.com/tabssh/android
**License**: MIT
**Categories**: System, Internet, Security

## Description

Tabbed SSH client for Android. Features: multi-session tabs, JSch-based SSH,
SFTP, port forwarding, SSH key management (RSA/ECDSA/Ed25519), 23 built-in
themes, biometric unlock, zero telemetry.

## F-Droid Compliance

- No proprietary dependencies (JSch BSD, AndroidX/Material Apache-2.0)
- No analytics, tracking, or ads
- Reproducible Gradle build
- GPL-3.0-or-later app, MIT source
- All data stored locally on device

## Submission

1. Open https://gitlab.com/fdroid/rfp/-/issues/new
2. Paste the content of this file
3. Attach metadata/io.github.tabssh.yml
EOF

echo ""
echo "✅ Submission artefacts ready in $OUT"
ls -1 "$OUT/"
echo ""
echo "Next: open https://gitlab.com/fdroid/rfp/-/issues/new and paste RFP_SUBMISSION.md"
