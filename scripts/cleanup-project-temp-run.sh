#!/usr/bin/env bash
set -euo pipefail

if [ "$#" -ne 2 ]; then
  echo "usage: cleanup-project-temp-run.sh PROJECT_TMP_DIR RUN_DIR" >&2
  exit 64
fi

project_tmp_dir="$1"
run_dir="$2"
if [ ! -d "$project_tmp_dir" ] || [ -L "$project_tmp_dir" ]; then
  echo "Project temp root is missing or symlinked: $project_tmp_dir" >&2
  exit 66
fi
project_tmp_dir="$(realpath -e -- "$project_tmp_dir")"
run_root="$project_tmp_dir/runs"
case "$run_dir" in
"$run_root"/*) ;;
*)
  echo "Run directory is outside the project temp root: $run_dir" >&2
  exit 65
  ;;
esac
run_suffix="${run_dir#"$run_root"/}"
if [[ "$run_suffix" == "." || "$run_suffix" == ".." || "$run_suffix" == */* ]]; then
  echo "Run directory must be one child of the project run root: $run_dir" >&2
  exit 65
fi
if [ -L "$run_root" ]; then
  echo "Refusing symlinked run root: $run_root" >&2
  exit 65
fi
if [ ! -d "$run_root" ]; then
  echo "Project run root is missing: $run_root" >&2
  exit 66
fi
if [ -L "$run_dir" ]; then
  echo "Refusing symlinked run directory: $run_dir" >&2
  exit 65
fi
if [ ! -d "$run_dir" ]; then
  echo "Run directory is missing: $run_dir" >&2
  exit 66
fi

resolved_run_root="$(realpath -e -- "$run_root")"
resolved_run_dir="$(realpath -e -- "$run_dir")"
if [ "$resolved_run_root" != "$project_tmp_dir/runs" ] ||
  [ "$resolved_run_dir" != "$resolved_run_root/$run_suffix" ]; then
  echo "Resolved run directory escaped the project temp root: $resolved_run_dir" >&2
  exit 65
fi
rm -r -- "$resolved_run_dir"

if [ -n "${PROJECT_HOST_OWNER:-}" ]; then
  if [[ ! "$PROJECT_HOST_OWNER" =~ ^[0-9]+:[0-9]+$ ]]; then
    echo "Mounted project owner must use numeric uid:gid form" >&2
    exit 65
  fi
  chown -R -- "$PROJECT_HOST_OWNER" "$project_tmp_dir"
  if [ -n "${CI_PROJECT_DIR:-}" ]; then
    gradle_cache="$CI_PROJECT_DIR/.gradle-cache"
    if [ -L "$gradle_cache" ]; then
      echo "Refusing symlinked GitLab Gradle cache: $gradle_cache" >&2
      exit 65
    fi
    if [ -d "$gradle_cache" ]; then
      chown -R -- "$PROJECT_HOST_OWNER" "$gradle_cache"
    fi
  fi
fi
