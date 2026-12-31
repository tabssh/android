#!/usr/bin/env bash
set -euo pipefail

PROJECT_TMP_DIR="${PROJECT_TMP_DIR:?PROJECT_TMP_DIR must point to the project temp root}"
test_root="$(mktemp -d -- "$PROJECT_TMP_DIR/runs/tabssh-XXXXXX")"
trap 'bash scripts/cleanup-project-temp-run.sh "$PROJECT_TMP_DIR" "$test_root"' EXIT

project_org="$(awk -F: '$1 == "project_org" { sub(/^[[:space:]]+/, "", $2); print $2; exit }' IDEA.md)"
internal_name="$(awk -F: '$1 == "internal_name" { sub(/^[[:space:]]+/, "", $2); print $2; exit }' IDEA.md)"
expected_root_from_idea="$test_root/base/$project_org/$internal_name"
resolved_root="$(TMPDIR="$test_root/base" bash scripts/project-temp-root.sh)"
if [ "$resolved_root" != "$expected_root_from_idea" ]; then
  echo "Project temp root did not use IDEA.md variables" >&2
  exit 1
fi
root_symlink_base="$test_root/root-symlink-base"
root_symlink_project_base="$test_root/root-symlink-project-base"
root_symlink_outside="$test_root/root-symlink-outside"
mkdir -p "$root_symlink_base" "$root_symlink_project_base/$project_org" "$root_symlink_outside"
ln -s "$root_symlink_outside" "$root_symlink_base/$project_org"
if TMPDIR="$root_symlink_base" bash scripts/project-temp-root.sh >/dev/null 2>&1; then
  echo "Project temp root accepted a symlinked organization directory" >&2
  exit 1
fi
ln -s "$root_symlink_outside" "$root_symlink_project_base/$project_org/$internal_name"
if TMPDIR="$root_symlink_project_base" bash scripts/project-temp-root.sh >/dev/null 2>&1; then
  echo "Project temp root accepted a symlinked project directory" >&2
  exit 1
fi

output_file="$test_root/environment"
: >"$output_file"
matrix_run_suffix='test-run-arm64-v8a'
TMPDIR="$test_root/base" scripts/resolve-project-temp.sh test-org "$matrix_run_suffix" "$output_file"
expected_host_owner="$(stat -c '%u:%g' -- "$PWD")"
expected_root="$test_root/base/test-org/$internal_name"
idea_root="$test_root/base/$project_org/$internal_name"
resolved_root_from_run_tmp="$(TMPDIR="$idea_root/runs/$matrix_run_suffix" bash scripts/project-temp-root.sh)"
if [ "$resolved_root_from_run_tmp" != "$idea_root" ]; then
  echo "Project temp root changed when TMPDIR was set to the current run directory" >&2
  exit 1
fi
if ! grep -Fxq -- "PROJECT_TMP_DIR=$expected_root" "$output_file"; then
  echo "Resolver did not use IDEA.md internal_name and the supplied organization" >&2
  exit 1
fi
if ! grep -Fxq -- "GRADLE_USER_HOME=$expected_root/android/gradle" "$output_file"; then
  echo "Resolver did not select the canonical Gradle cache directory" >&2
  exit 1
fi
if ! grep -Fxq -- "RUN_DIR=$expected_root/runs/$matrix_run_suffix" "$output_file"; then
  echo "Resolver did not create the run-scoped directory" >&2
  exit 1
fi
if ! grep -Fxq -- "NOTES_FILE=$expected_root/runs/$matrix_run_suffix/release-notes.md" "$output_file"; then
  echo "Resolver did not select the run-scoped release notes file" >&2
  exit 1
fi
if ! grep -Fxq -- "RELEASE_DIR=$expected_root/runs/$matrix_run_suffix/release" "$output_file"; then
  echo "Resolver did not select the run-scoped release directory" >&2
  exit 1
fi
if ! grep -Fxq -- "TMPDIR=$expected_root/runs/$matrix_run_suffix" "$output_file"; then
  echo "Resolver did not direct runtime temporary files to the run-scoped directory" >&2
  exit 1
fi
if ! grep -Fxq -- "PROJECT_HOST_OWNER=$expected_host_owner" "$output_file"; then
  echo "Resolver did not preserve the mounted project directory owner for cleanup" >&2
  exit 1
fi
if [ ! -d "$expected_root/runs/$matrix_run_suffix/release" ]; then
  echo "Resolver did not create the run-scoped directory" >&2
  exit 1
fi
if ! grep -Eq '^GRADLE_ARGS[[:space:]]*=.*--project-cache-dir[[:space:]]+/project-tmp/android/project-cache' Makefile; then
  echo "Gradle project cache is not directed into project temp" >&2
  exit 1
fi
if [ -e .gradle ]; then
  echo "Gradle created project cache data in the checkout" >&2
  exit 1
fi
second_matrix_run="$expected_root/runs/test-run-x86_64"
matrix_output="$test_root/matrix-environment"
: >"$matrix_output"
TMPDIR="$test_root/base" scripts/resolve-project-temp.sh test-org test-run-x86_64 "$matrix_output"
if [ "$expected_root/runs/$matrix_run_suffix" = "$second_matrix_run" ] ||
  ! grep -Fxq -- "RUN_DIR=$second_matrix_run" "$matrix_output"; then
  echo "Resolver did not isolate matrix ABI run directories" >&2
  exit 1
fi

if TMPDIR="$test_root/base" scripts/resolve-project-temp.sh '../bad' test-run >/dev/null 2>&1; then
  echo "Resolver accepted a path traversal organization" >&2
  exit 1
fi

for invalid_component in . ..; do
  if TMPDIR="$test_root/base" scripts/resolve-project-temp.sh "$invalid_component" test-run >/dev/null 2>&1; then
    echo "Resolver accepted an unsafe organization component: $invalid_component" >&2
    exit 1
  fi
  if TMPDIR="$test_root/base" scripts/resolve-project-temp.sh test-org "$invalid_component" >/dev/null 2>&1; then
    echo "Resolver accepted an unsafe run suffix: $invalid_component" >&2
    exit 1
  fi
  invalid_idea="$test_root/invalid-idea.md"
  printf 'internal_name: %s\n' "$invalid_component" >"$invalid_idea"
  if IDEA_FILE="$invalid_idea" TMPDIR="$test_root/base" \
    scripts/resolve-project-temp.sh test-org test-run-arm64-v8a >/dev/null 2>&1; then
    echo "Resolver accepted an unsafe internal_name: $invalid_component" >&2
    exit 1
  fi
done

unsafe_base="$test_root/symlink-base"
outside_run_root="$test_root/outside-run-root"
mkdir -p "$unsafe_base/test-org/tabssh" "$outside_run_root"
ln -s "$outside_run_root" "$unsafe_base/test-org/tabssh/runs"
if TMPDIR="$unsafe_base" scripts/resolve-project-temp.sh test-org symlink-run >/dev/null 2>&1; then
  echo "Resolver accepted a symlinked runs directory" >&2
  exit 1
fi
if [ -e "$outside_run_root/symlink-run" ]; then
  echo "Resolver wrote a run directory through a symlinked runs directory" >&2
  exit 1
fi

cleanup_root="$test_root/cleanup-project"
cleanup_outside="$test_root/cleanup-outside"
mkdir -p "$cleanup_root" "$cleanup_outside/target-run"
printf 'keep\n' >"$cleanup_outside/target-run/sentinel"
ln -s "$cleanup_outside" "$cleanup_root/runs"
if bash scripts/cleanup-project-temp-run.sh "$cleanup_root" "$cleanup_root/runs/target-run" >/dev/null 2>&1; then
  echo "Cleanup accepted a symlinked runs directory" >&2
  exit 1
fi
if [ ! -f "$cleanup_outside/target-run/sentinel" ]; then
  echo "Cleanup followed a symlinked runs directory" >&2
  exit 1
fi
rm -- "$cleanup_root/runs"
mkdir "$cleanup_root/runs"
ln -s "$cleanup_outside/target-run" "$cleanup_root/runs/linked-run"
if bash scripts/cleanup-project-temp-run.sh "$cleanup_root" "$cleanup_root/runs/linked-run" >/dev/null 2>&1; then
  echo "Cleanup accepted a symlinked run directory" >&2
  exit 1
fi
if bash scripts/cleanup-project-temp-run.sh "$cleanup_root" "$cleanup_root/runs/.." >/dev/null 2>&1; then
  echo "Cleanup accepted a traversal run path" >&2
  exit 1
fi
if [ ! -f "$cleanup_outside/target-run/sentinel" ]; then
  echo "Cleanup removed data through a symlinked run directory" >&2
  exit 1
fi

echo "Project temp resolver passed"
