#!/usr/bin/env bash
##@Version 202608142059-git
# Idempotent launcher for the TabSSH beta-test sshd container.
#
# Builds (or rebuilds, if the Dockerfile changed) the test-sshd image and
# (re)starts a single container bound to 127.0.0.1:2222. Drops a fresh
# credentials.txt + ed25519 keypair into ${TMPDIR:-$HOME/.local/tmp}/tabssh/tabssh/sshd/ so the
# AVD test runner can authenticate via password OR pubkey.
#
# Replaces the older `tabssh-mosh-test` container if it's still around —
# port 2222 conflict is resolved by stopping it.
#
# Usage: start-test-sshd.sh [stop]
#   (no args)  build + (re)start the test sshd
#   stop       tear down the container and network the last start made

set -euo pipefail

VERSION="202608142059-git"
HERE="$(cd "${BASH_SOURCE[0]%/*}" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
SHARED="${TMPDIR:-$HOME/.local/tmp}/tabssh/tabssh/sshd"
STATE="$SHARED/run.env"
IMAGE="tabssh/test-sshd:latest"
# Isolated test-service network per AI.md PART 4 — torn down by `stop`
# Names are random per run (AI.md PART 4) and recorded so that `stop` removes exactly what `start` made
suffix() { head -c6 /dev/urandom | od -An -tx1 | tr -d ' \n' | cut -c1-8; }

remove_previous() {
    [ -f "$STATE" ] || return 0
    read -r old_name old_net < "$STATE"
    docker rm -f "$old_name" >/dev/null 2>&1 || true
    docker network rm "$old_net" >/dev/null 2>&1 || true
    rm -f "$STATE"
}

if [ "${1:-}" = "stop" ]; then
    echo "==> Stopping the test sshd"
    remove_previous
    exit 0
fi

mkdir -p "$SHARED"

echo "==> Building $IMAGE"
docker build -t "$IMAGE" "$ROOT/deps/tests/sshd"

remove_previous
NAME="tabssh-$(suffix)"
NET="tabssh-$(suffix)"
docker network create "$NET" >/dev/null
printf '%s %s\n' "$NAME" "$NET" > "$STATE"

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
    echo "ERROR: credentials.txt was not written. Container logs:" >&2
    docker logs "$NAME" >&2
    exit 1
fi

echo "==> Test sshd ready on 127.0.0.1:2222"
echo
cat "$SHARED/credentials.txt"
