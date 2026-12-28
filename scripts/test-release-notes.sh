#!/usr/bin/env bash
set -euo pipefail

PROJECT_TMP_DIR="${PROJECT_TMP_DIR:?PROJECT_TMP_DIR must point to the project temp root}"
run_root="$PROJECT_TMP_DIR/runs"
mkdir -p "$run_root"
run_dir="$(mktemp -d "$run_root/tabssh-XXXXXX")"
trap 'rm -r -- "$run_dir"' EXIT

notes_file="$run_dir/notes.md"
changelog_file="$run_dir/CHANGELOG.md"
section_file="$run_dir/section.md"
changelog_url='https://example.test/tabssh/blob/v1.2.3/CHANGELOG.md'

cat > "$notes_file" <<'EOF'
# TabSSH 1.2.3

## Downloads

- tabssh-android-universal.apk (recommended)
EOF

{
    printf '# Changelog test\n\n## [Unreleased]\n\n### Added\n\n- First entry: '
    awk 'BEGIN { for (i = 0; i < 60000; i++) printf "x" }'
    printf '\n  First entry continuation.\n\n- Second entry: '
    awk 'BEGIN { for (i = 0; i < 50000; i++) printf "y" }'
    printf '\n'
} > "$changelog_file"

CHANGELOG_FILE="$changelog_file" scripts/append-release-changelog.sh \
    "$notes_file" unreleased '' v1.2.3 "$changelog_url"
awk '/^## Changelog$/{found=1; next} found{print}' "$notes_file" > "$section_file"

if ! grep -Fq -- '- First entry: ' "$section_file"; then
    echo "The first changelog entry was not preserved" >&2
    exit 1
fi
if ! grep -Fq -- 'First entry continuation.' "$section_file"; then
    echo "The first changelog entry was cut before its continuation" >&2
    exit 1
fi
if grep -Fq -- '- Second entry:' "$section_file"; then
    echo "The second changelog entry crossed the whole-entry truncation boundary" >&2
    exit 1
fi
if ! grep -Fxq -- "[Full changelog]($changelog_url)" "$section_file"; then
    echo "The truncated changelog has no tag-specific full changelog link" >&2
    exit 1
fi

section_bytes="$(LC_ALL=C wc -c < "$section_file")"
if [ "$section_bytes" -gt 100000 ]; then
    echo "The release changelog section exceeded 100000 bytes" >&2
    exit 1
fi

echo "Release changelog whole-entry truncation passed"
