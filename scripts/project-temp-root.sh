#!/usr/bin/env bash
set -euo pipefail

script_path="$(realpath -- "${BASH_SOURCE[0]}")"
script_dir="${script_path%/*}"
project_dir="$(cd -- "$script_dir/.." && pwd -P)"
idea_file="$project_dir/IDEA.md"

__read_variable() {
    awk -F: -v key="$1" '$1 == key { sub(/^[[:space:]]+/, "", $2); sub(/[[:space:]]+#.*/, "", $2); print $2; exit }' "$idea_file"
}

project_org="$(__read_variable project_org)"
internal_name="$(__read_variable internal_name)"
if [[ ! "$project_org" =~ ^[A-Za-z0-9._-]+$ || "$project_org" == "." || "$project_org" == ".." ]]; then
    echo "IDEA.md project_org must be one path component" >&2
    exit 65
fi
if [[ ! "$internal_name" =~ ^[A-Za-z0-9._-]+$ || "$internal_name" == "." || "$internal_name" == ".." ]]; then
    echo "IDEA.md internal_name must be one path component" >&2
    exit 65
fi

temp_dir="${TMPDIR:-$HOME/.local/tmp}"
if [[ "$temp_dir" =~ ^(.+)/$project_org/$internal_name/runs/[^/]+/?$ ]]; then
    temp_dir="${BASH_REMATCH[1]}"
fi
temp_root="$(realpath -m -- "$temp_dir")"
org_dir="$temp_root/$project_org"
project_tmp_dir="$org_dir/$internal_name"
if [[ -L "$org_dir" || -L "$project_tmp_dir" ]]; then
    echo "Refusing symlinked project temp path" >&2
    exit 65
fi

printf '%s\n' "$project_tmp_dir"
