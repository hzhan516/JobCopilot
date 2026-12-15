#!/usr/bin/env bash
# Verifies that data written by an older MinIO image is readable after switching to the image used in
# docker-compose.yml. Usage: OLD_IMAGE=<previous image> scripts/check-minio-volume-compat.sh
set -euo pipefail

ENGINE="${CONTAINER_ENGINE:-docker}"
NEW_IMAGE="${NEW_IMAGE:-$(grep -m1 -oE 'cgr\.dev/chainguard/minio@sha256:[0-9a-f]+' "$(dirname "$0")/../docker-compose.yml")}"
OLD_IMAGE="${OLD_IMAGE:-quay.io/minio/minio:RELEASE.2024-01-16T16-07-38Z}"
SUFFIX="$$"
VOLUME="minio-compat-data-$SUFFIX"
NAME="minio-compat-$SUFFIX"
# Throwaway credentials, generated per run and never written to disk.
USER_NAME="compat$(head -c4 /dev/urandom | od -An -tx1 | tr -d ' \n')"
PASSWORD="$(head -c16 /dev/urandom | od -An -tx1 | tr -d ' \n')"
PAYLOAD="compat-payload-$SUFFIX"

cleanup() { "$ENGINE" rm -f "$NAME" >/dev/null 2>&1 || true; "$ENGINE" volume rm -f "$VOLUME" >/dev/null 2>&1 || true; }
trap cleanup EXIT

start() { # image
  "$ENGINE" rm -f "$NAME" >/dev/null 2>&1 || true
  "$ENGINE" run -d --name "$NAME" -v "$VOLUME:/data" -e MINIO_ROOT_USER="$USER_NAME" -e MINIO_ROOT_PASSWORD="$PASSWORD" \
    "$1" server /data >/dev/null
  for _ in $(seq 1 40); do
    "$ENGINE" exec "$NAME" mc ready local >/dev/null 2>&1 && return 0
    sleep 1
  done
  echo "MinIO from $1 did not become ready" >&2; "$ENGINE" logs "$NAME" >&2; return 1
}

mc_in_container() { "$ENGINE" exec "$NAME" sh -c "$1"; }

# The old image has no mc; the new one does, so seed through a short-lived mc container on the same network namespace.
seed_and_read() { # action
  "$ENGINE" run --rm --network "container:$NAME" --entrypoint sh "$NEW_IMAGE" -c "
    mc alias set t http://127.0.0.1:9000 '$USER_NAME' '$PASSWORD' >/dev/null
    $1"
}

"$ENGINE" volume create "$VOLUME" >/dev/null
echo "== writing with $OLD_IMAGE"
start "$OLD_IMAGE"
seed_and_read "mc mb --ignore-existing t/compat >/dev/null; echo '$PAYLOAD' | mc pipe t/compat/object.txt >/dev/null"
echo "== reading with $NEW_IMAGE"
start "$NEW_IMAGE"
GOT="$(seed_and_read 'mc cat t/compat/object.txt')"
[ "$GOT" = "$PAYLOAD" ] || { echo "FAIL: object differs after the image switch" >&2; exit 1; }
echo "PASS: data written by the old image is readable by the new image"
