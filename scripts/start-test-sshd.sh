#!/usr/bin/env bash
##@Version 202612271214-git
# Idempotent launcher for the TabSSH beta-test sshd container.
#
# Builds (or rebuilds, if the Dockerfile changed) the test-sshd image and
# (re)starts a single container bound to 127.0.0.1:2222. Drops a fresh
# credentials.txt + ed25519 keypair into one owner-only project run directory
# so the AVD test runner can authenticate via password OR pubkey.
#
# Replaces the older `tabssh-mosh-test` container if it's still around —
# port 2222 conflict is resolved by stopping it.
#
# Usage: start-test-sshd.sh [stop]
#   (no args)  build + (re)start the test sshd
#   stop       tear down the container and network the last start made

set -euo pipefail

# Required script version metadata is intentionally unused at runtime.
# shellcheck disable=SC2034
VERSION="202612271214-git"
HERE="$(cd "${BASH_SOURCE[0]%/*}" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
PROJECT_TMP_DIR="${PROJECT_TMP_DIR:-$(bash "$HERE/project-temp-root.sh")}"
RUNS_DIR="$PROJECT_TMP_DIR/runs"
LEGACY_SHARED="$PROJECT_TMP_DIR/sshd"
LEGACY_STATE="$LEGACY_SHARED/run.env"
IMAGE="tabssh/test-sshd:latest"
# Isolated test-service network per AI.md PART 4 — torn down by `stop`
# Names are random per run (AI.md PART 4) and recorded so that `stop` removes exactly what `start` made
__suffix() { head -c6 /dev/urandom | od -An -tx1 | tr -d ' \n' | cut -c1-8; }

__remove_previous() {
    local state legacy_file
    if [ -L "$LEGACY_SHARED" ]; then
        echo "Refusing symlinked legacy test-sshd directory: $LEGACY_SHARED" >&2
        return 65
    fi
    if [ -d "$RUNS_DIR" ] && [ ! -L "$RUNS_DIR" ]; then
        while IFS= read -r -d '' state; do
            local run_dir old_name old_net
            run_dir="${state%/test-sshd.env}"
            case "$run_dir" in
                "$RUNS_DIR"/tabssh-*) ;;
                *) echo "Refusing unexpected test-sshd run path: $run_dir" >&2; continue ;;
            esac
            [ -f "$state" ] && [ ! -L "$state" ] || continue
            read -r old_name old_net < "$state"
            docker rm -f "$old_name" >/dev/null 2>&1 || true
            docker network rm "$old_net" >/dev/null 2>&1 || true
            bash "$HERE/cleanup-project-temp-run.sh" "$PROJECT_TMP_DIR" "$run_dir"
        done < <(find "$RUNS_DIR" -mindepth 2 -maxdepth 2 -type f -name test-sshd.env -print0)
    fi

    if [ -f "$LEGACY_STATE" ] && [ ! -L "$LEGACY_STATE" ]; then
        local old_name old_net
        read -r old_name old_net < "$LEGACY_STATE"
        docker rm -f "$old_name" >/dev/null 2>&1 || true
        docker network rm "$old_net" >/dev/null 2>&1 || true
        rm -- "$LEGACY_STATE"
        for legacy_file in credentials.txt test_id_ed25519 test_id_ed25519.pub; do
            if [ -f "$LEGACY_SHARED/$legacy_file" ] && [ ! -L "$LEGACY_SHARED/$legacy_file" ]; then
                rm -- "$LEGACY_SHARED/$legacy_file"
            fi
        done
        rmdir -- "$LEGACY_SHARED" 2>/dev/null || true
    fi
}

if [ "${1:-}" = "stop" ]; then
    echo "==> Stopping the test sshd"
    __remove_previous
    exit 0
fi

if [ -L "$RUNS_DIR" ]; then
    echo "Refusing symlinked project runs directory: $RUNS_DIR" >&2
    exit 65
fi
mkdir -p "$RUNS_DIR"

echo "==> Building $IMAGE"
docker build -t "$IMAGE" "$ROOT/deps/tests/sshd"

__remove_previous
NAME="tabssh-$(__suffix)"
NET="tabssh-$(__suffix)"
RUN_DIR="$(mktemp -d "$RUNS_DIR/tabssh-XXXXXX")"
SHARED="$RUN_DIR/shared"
mkdir -m 700 "$SHARED"
umask 077
printf '%s %s\n' "$NAME" "$NET" > "$RUN_DIR/test-sshd.env"
__cleanup_failed_start() {
    local status=$?
    trap - EXIT
    if [ "$status" -ne 0 ]; then
        docker rm -f "$NAME" >/dev/null 2>&1 || true
        docker network rm "$NET" >/dev/null 2>&1 || true
        bash "$HERE/cleanup-project-temp-run.sh" "$PROJECT_TMP_DIR" "$RUN_DIR" || \
            echo "Could not clean failed test-sshd run directory: $RUN_DIR" >&2
    fi
    return "$status"
}
trap __cleanup_failed_start EXIT
docker network create "$NET" >/dev/null

echo "==> Starting $NAME"
# Ports stay published on 127.0.0.1 — the AVD reaches the host via 10.0.2.2;
# the isolated network only keeps the container off the default bridge
docker run -d --rm --name "$NAME" \
    --network "$NET" \
    -p 127.0.0.1:2222:2222 \
    -p 127.0.0.1:60000-60010:60000-60010/udp \
    -v "$SHARED:/shared" \
    "$IMAGE" >/dev/null

for _ in $(seq 1 20); do
    [ -f "$SHARED/credentials.txt" ] && break
    sleep 0.2
done

if [ ! -f "$SHARED/credentials.txt" ]; then
    echo "ERROR: credentials.txt was not written. Check container $NAME with docker logs after reviewing for sensitive output." >&2
    exit 1
fi

echo "==> Test sshd ready on 127.0.0.1:2222"
printf 'Credentials are stored with owner-only permissions at %s/credentials.txt\n' "$SHARED"
