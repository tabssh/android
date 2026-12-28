#!/usr/bin/env bash
set -euo pipefail

if [ "$#" -ne 5 ]; then
    echo "usage: append-release-changelog.sh NOTES_FILE SECTION VERSION TAG CHANGELOG_URL" >&2
    exit 64
fi

notes_file="$1"
section_mode="$2"
version="$3"
tag="$4"
changelog_url="$5"
changelog_file="${CHANGELOG_FILE:-CHANGELOG.md}"

if [ ! -f "$notes_file" ]; then
    echo "Release-notes file does not exist: $notes_file" >&2
    exit 66
fi
if [ ! -f "$changelog_file" ]; then
    echo "Changelog file does not exist: $changelog_file" >&2
    exit 66
fi
if [ "$section_mode" != stable ] && [ "$section_mode" != unreleased ]; then
    echo "SECTION must be stable or unreleased" >&2
    exit 64
fi
if [ -z "$tag" ] || [ -z "$changelog_url" ]; then
    echo "A release tag and its CHANGELOG.md URL are required" >&2
    exit 64
fi

__extract_section() {
    local heading="$1"
    LC_ALL=C awk -v target="$heading" -v changelog_url="$changelog_url" '
    function append_block(value, candidate) {
        if (value == "") return 1
        if (content == "") candidate = value
        else candidate = content "\n\n" value
        if (length(candidate) > budget) {
            truncated = 1
            return 0
        }
        content = candidate
        return 1
    }

    function flush_block(value) {
        if (block == "") return 1
        value = block
        block = ""
        return append_block(value)
    }

    BEGIN {
        link = "[Full changelog](" changelog_url ")"
        budget = 100000 - length("## Changelog\n\n") - 1 - length(link) - 2
        in_section = 0
        found = 0
        truncated = 0
        pending_heading = ""
        block = ""
        content = ""
    }

    {
        if (!in_section && $0 == target) {
            in_section = 1
            found = 1
            next
        }

        if (in_section && /^## /) {
            flush_block()
            in_section = 0
            exit
        }
        if (!in_section || truncated) next

        if (/^### /) {
            if (!flush_block()) next
            pending_heading = $0
            next
        }

        if ($0 == "") {
            if (block ~ /^### / && index(block, "\n") == 0) {
                pending_heading = block
                block = ""
            } else {
                flush_block()
            }
            next
        }

        if (block == "") {
            if (pending_heading != "") {
                block = pending_heading "\n\n" $0
                pending_heading = ""
            } else {
                block = $0
            }
        } else {
            block = block "\n" $0
        }
    }

    END {
        if (in_section && !truncated) flush_block()
        if (!found) exit 2
        printf "%s", content
        if (truncated) {
            if (content != "") printf "\n\n"
            printf "%s", link
        }
    }
    ' "$changelog_file"
}

section_heading="## [Unreleased]"
if [ "$section_mode" = stable ]; then
    section_heading="## [$version]"
fi

if section_text="$(__extract_section "$section_heading")"; then
    :
elif [ "$section_mode" = stable ]; then
    section_text="$(__extract_section '## [Unreleased]')"
else
    echo "No [Unreleased] changelog section was found" >&2
    exit 65
fi

if [ -z "$section_text" ]; then
    echo "Selected changelog section is empty" >&2
    exit 65
fi

printf '\n## Changelog\n\n%s\n' "$section_text" >> "$notes_file"
