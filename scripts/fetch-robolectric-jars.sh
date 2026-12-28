#!/usr/bin/env bash
##@Version 202612271200-git
# scripts/fetch-robolectric-jars.sh - restore the offline Android jars Robolectric tests run on
# (read by app/build.gradle from $PROJECT_TMP_DIR/android/robolectric-cache).
#
# All of them are installed or none: a single jar in the directory switches Robolectric to
# offline mode, where every other SDK level then fails. Versions belong to robolectric
# 4.18.1 (app/build.gradle); change both together.

set -euo pipefail

# Required script version metadata is intentionally unused at runtime.
# shellcheck disable=SC2034
VERSION="202612271200-git"

if [[ -z "${PROJECT_TMP_DIR:-}" ]]; then
    echo "PROJECT_TMP_DIR is not set; run this through make" >&2
    exit 78
fi

CACHE="$PROJECT_TMP_DIR/android/robolectric-cache"
REPO="https://repo1.maven.org/maven2/org/robolectric/android-all-instrumented"

# <version>:<sha256 of the jar>
JARS=(
    "8.0.0_r4-robolectric-r1-i7:712196356bf61fbcb186f41135c33e6d3416be31543d7be120a33bc898cc1208"
    "9-robolectric-4913185-2-i7:dbb1c88987b54cef3132695a1b4d2f4851ba06286a6fa7d15772f98fd1f0cdf7"
    "10-robolectric-5803371-i7:700fb3bb88ff346969b955241b86d2f55d395488bf5df1e8eddfbd003980c78a"
    "13-robolectric-9030017-i7:1c3fd182c03d47626686ca3b39c4ec5bdb0898b1056f4eb8f96f32c6209a5c04"
    "14-robolectric-10818077-i7:3fdac2d463f431c6b8d83b9d0ca739e795de75fffedee648c6761bd4bd864701"
    "15-robolectric-14663667-2-i7:725bfeef52877008fda3ee2ab764577f50d4195ac8954ee54b937f1266bf48bb"
)

mkdir -p "$CACHE" "$PROJECT_TMP_DIR/runs"
STAGE="$(mktemp -d "$PROJECT_TMP_DIR/runs/tabssh-XXXXXX")"
trap 'rm -r -- "$STAGE"' EXIT

for entry in "${JARS[@]}"; do
    version="${entry%%:*}"
    want="${entry##*:}"
    jar="android-all-instrumented-$version.jar"
    if [[ -f "$CACHE/$jar" ]] && [[ "$(sha256sum "$CACHE/$jar" | cut -d' ' -f1)" == "$want" ]]; then
        continue
    fi
    echo "Fetching $jar"
    if ! curl -q -LSsf --retry 3 --retry-delay 20 --max-time 600 -o "$STAGE/$jar" "$REPO/$version/$jar"; then
        echo "Could not download $jar (Maven Central may be rate limiting; try again later)" >&2
        exit 75
    fi
    if [[ "$(sha256sum "$STAGE/$jar" | cut -d' ' -f1)" != "$want" ]]; then
        echo "Checksum mismatch for $jar" >&2
        exit 65
    fi
done

find "$STAGE" -maxdepth 1 -name '*.jar' -exec mv -f -- {} "$CACHE/" \;
