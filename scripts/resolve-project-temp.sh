#!/usr/bin/env bash
set -euo pipefail

if [ "$#" -lt 2 ] || [ "$#" -gt 3 ]; then
  echo "usage: resolve-project-temp.sh PROJECT_ORG RUN_SUFFIX [ENV_FILE]" >&2
  exit 64
fi

project_org="$1"
run_suffix="$2"
env_file="${3:-}"
idea_file="${IDEA_FILE:-IDEA.md}"

if [[ ! "$project_org" =~ ^[A-Za-z0-9._-]+$ || "$project_org" == "." || "$project_org" == ".." ]]; then
  echo "PROJECT_ORG must be one path component" >&2
  exit 64
fi
if [[ ! "$run_suffix" =~ ^[A-Za-z0-9._-]+$ || "$run_suffix" == "." || "$run_suffix" == ".." ]]; then
  echo "RUN_SUFFIX must be one path component" >&2
  exit 64
fi
if [ ! -f "$idea_file" ]; then
  echo "IDEA.md was not found: $idea_file" >&2
  exit 66
fi

if [ ! -d "$PWD" ]; then
  echo "Current project directory is not a directory: $PWD" >&2
  exit 66
fi
project_host_owner="$(stat -c '%u:%g' -- "$PWD")"
if [[ ! "$project_host_owner" =~ ^[0-9]+:[0-9]+$ ]]; then
  echo "Could not determine the mounted project directory owner" >&2
  exit 65
fi

internal_name="$(awk -F: '/^internal_name:[[:space:]]*/ { sub(/^[[:space:]]+/, "", $2); sub(/[[:space:]]+#.*/, "", $2); print $2; exit }' "$idea_file")"
if [[ ! "$internal_name" =~ ^[A-Za-z0-9._-]+$ || "$internal_name" == "." || "$internal_name" == ".." ]]; then
  echo "IDEA.md internal_name must be one path component" >&2
  exit 65
fi

base_dir="$(realpath -m -- "${TMPDIR:-$HOME/.local/tmp}")"
mkdir -p -- "$base_dir"
base_dir="$(realpath -e -- "$base_dir")"
org_dir="$base_dir/$project_org"
project_tmp_dir="$org_dir/$internal_name"
for path_component in "$org_dir" "$project_tmp_dir"; do
  if [ -L "$path_component" ]; then
    echo "Refusing symlinked project temp path: $path_component" >&2
    exit 65
  fi
  if [ ! -d "$path_component" ]; then
    mkdir -- "$path_component" 2>/dev/null || {
      if [ -L "$path_component" ] || [ ! -d "$path_component" ]; then
        echo "Could not create project temp path: $path_component" >&2
        exit 73
      fi
    }
  fi
  if [ -L "$path_component" ] || [ ! -d "$path_component" ]; then
    echo "Refusing unsafe project temp path: $path_component" >&2
    exit 65
  fi
done
project_tmp_dir="$(realpath -e -- "$project_tmp_dir")"
gradle_user_home="$project_tmp_dir/android/gradle"
run_root="$project_tmp_dir/runs"
if [ -L "$run_root" ]; then
  echo "Refusing symlinked run root: $run_root" >&2
  exit 65
fi
if [ ! -d "$run_root" ]; then
  mkdir -- "$run_root" 2>/dev/null || {
    if [ -L "$run_root" ] || [ ! -d "$run_root" ]; then
      echo "Could not create run root: $run_root" >&2
      exit 73
    fi
  }
fi
run_dir="$run_root/$run_suffix"
if [ -L "$run_dir" ]; then
  echo "Refusing symlinked run directory: $run_dir" >&2
  exit 65
fi
if [ ! -d "$run_dir" ]; then
  mkdir -- "$run_dir" 2>/dev/null || {
    if [ -L "$run_dir" ] || [ ! -d "$run_dir" ]; then
      echo "Could not create run directory: $run_dir" >&2
      exit 73
    fi
  }
fi
resolved_run_root="$(realpath -e -- "$run_root")"
run_dir="$(realpath -e -- "$run_dir")"
if [ "$resolved_run_root" != "$project_tmp_dir/runs" ] || [[ "$run_dir" != "$resolved_run_root/"* ]]; then
  echo "Refusing run path outside the project temp root: $run_dir" >&2
  exit 65
fi
release_dir="$run_dir/release"
notes_file="$run_dir/release-notes.md"
mkdir -p "$gradle_user_home" "$project_tmp_dir/android/build" "$release_dir"

if [ -n "$env_file" ]; then
  if [ ! -f "$env_file" ]; then
    echo "Environment file does not exist: $env_file" >&2
    exit 66
  fi
  printf 'PROJECT_TMP_DIR=%s\nGRADLE_USER_HOME=%s\nRUN_DIR=%s\nRELEASE_DIR=%s\nNOTES_FILE=%s\nTMPDIR=%s\nPROJECT_HOST_OWNER=%s\n' \
    "$project_tmp_dir" "$gradle_user_home" "$run_dir" "$release_dir" "$notes_file" "$run_dir" "$project_host_owner" >>"$env_file"
else
  printf 'export PROJECT_TMP_DIR=%q\nexport GRADLE_USER_HOME=%q\nexport RUN_DIR=%q\nexport RELEASE_DIR=%q\nexport NOTES_FILE=%q\nexport TMPDIR=%q\nexport PROJECT_HOST_OWNER=%q\n' \
    "$project_tmp_dir" "$gradle_user_home" "$run_dir" "$release_dir" "$notes_file" "$run_dir" "$project_host_owner"
fi
