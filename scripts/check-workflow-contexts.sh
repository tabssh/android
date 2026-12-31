#!/usr/bin/env bash
set -euo pipefail

fail=0
for directory in .github/workflows .gitea/workflows .forgejo/workflows; do
  [ -d "$directory" ] || continue
  while IFS= read -r -d '' workflow; do
    if ! awk -v file="$workflow" '
      function indentation(line, spaces) {
        spaces = line
        sub(/[^ ].*$/, "", spaces)
        return length(spaces)
      }
      {
        if (run_indent >= 0 && $0 !~ /^[[:space:]]*$/) {
          current_indent = indentation($0)
          if (current_indent <= run_indent) {
            run_indent = -1
          } else if ($0 ~ /\$\{\{[[:space:]]*github\./) {
            printf "%s:%d: pass github.* context through step env, then use a shell variable\n", file, FNR
            failed = 1
          }
        }

        if ($0 ~ /^[ ]*run:[[:space:]]*/) {
          run_indent = index($0, "run:") - 1
          run_value = substr($0, index($0, "run:") + 4)
          if (run_value ~ /\$\{\{[[:space:]]*github\./) {
            printf "%s:%d: pass github.* context through step env, then use a shell variable\n", file, FNR
            failed = 1
          }
        }
      }
      END { exit failed }
    ' "$workflow"; then
      fail=1
    fi
  done < <(find "$directory" -type f \( -name '*.yml' -o -name '*.yaml' \) -print0)
done

for directory in .github/workflows .gitea/workflows .forgejo/workflows; do
  [ -d "$directory" ] || continue
  while IFS= read -r -d '' workflow; do
    if ! awk -v file="$workflow" '
      /(^|[[:space:]])\.\/gradlew([[:space:]]|$)/ && !/--project-cache-dir[[:space:]]/ {
        printf "%s:%d: pass --project-cache-dir under project temp to Gradle\n", file, FNR
        failed = 1
      }
      END { exit failed }
    ' "$workflow"; then
      fail=1
    fi
  done < <(find "$directory" -type f \( -name '*.yml' -o -name '*.yaml' \) -print0)
done

if ! awk '
  /(^|[[:space:]])\.\/gradlew([[:space:]]|$)/ && !/--project-cache-dir[[:space:]]/ {
    printf "Jenkinsfile:%d: pass --project-cache-dir under project temp to Gradle\n", FNR
    failed = 1
  }
  END { exit failed }
' Jenkinsfile; then
  fail=1
fi

if [ "$fail" -ne 0 ]; then
  exit 1
fi

printf 'Workflow run contexts use step environment variables.\n'
