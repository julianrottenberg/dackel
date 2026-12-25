#!/usr/bin/env bash
# Starts a throwaway Nod for tests: an internal network, an empty Postgres, a model stub and Nod
# itself, none with a published port. If anything fails, it takes down what it started.
#
#   [NOD_SOURCE=<nod>] tools/test-nod/up.sh [<name>]     (default name: main)
#
# The image is built once for each version of Nod and of the Containerfile, from <nod>, a checkout
# made by tools/fetch-nod.sh --used.
set -euo pipefail

. "$(dirname "$0")/common.sh"

image=localhost/nod-test-nod:${COMMIT:0:12}-$(sha256sum < "$here/Containerfile" | head -c 12)
# The Postgres of Nod's deployment/self-host/compose.yaml, and Python 3.12.16.
postgres=docker.io/library/postgres:17-alpine@sha256:eee6c6e1b0894fa4fe0075eb054af9fd1cf39a35321c2d4110626cfe506411fb
python=docker.io/library/python@sha256:191083cdf6c7bda8c76158983163ead5d5cf7b77cf3033e805bb0f5296f51b4b
runs() { [ "$(podman inspect -f '{{.State.Running}}' "$1" 2> /dev/null)" = true ]; }

if runs "$nod" && runs "$db" && runs "$model" && [ "$(label nod-test.inputs)" = "$(inputs)" ] && uses_stub; then
  echo "$set is already up"
  exit 0
fi
"$here/down.sh" "$name"

work=$(mktemp -d)
finish() {
  status=$?
  command rm -rf "$work"
  [ $status -eq 0 ] && return
  for container in "$db" "$model" "$nod"; do
    echo "--- the last lines of $container" >&2
    podman logs --tail 50 "$container" >&2 || true
  done
  "$here/down.sh" "$name" >&2 || echo "something of $set is left" >&2
  exit $status
}
trap finish EXIT

if ! podman image exists "$image"; then
  [ "${NOD_SOURCE:-}" ] || { echo "set NOD_SOURCE to the pinned source; the first build needs it" >&2; exit 1; }
  # The commit's files, not the folder's: those may have changed.
  mkdir "$work/source"
  git -C "$NOD_SOURCE" archive "$COMMIT" | tar -x -C "$work/source"
  podman build --memory 4g --cpu-period 100000 --cpu-quota 400000 \
    --label "org.opencontainers.image.revision=$COMMIT" \
    -t "$image" -f "$here/Containerfile" "$work/source"
fi

# Secrets, so that no value is in a command line or in `podman inspect`.
random() { head -c 32 /dev/urandom | od -An -vtx1 | tr -d ' \n'; }
password=$(random)
random | podman secret create "$set-token" - > /dev/null
printf %s "$password" | podman secret create "$set-db-password" - > /dev/null
printf %s "postgresql://nod:$password@$db:5432/nod" | podman secret create "$set-db-url" - > /dev/null
unset password

podman network create --internal "$set" > /dev/null
start() { # <container> <memory> <podman run's other arguments>
  podman run -d --name "$1" --network "$set" --pull missing --memory "$2" --cpus 2 \
    --read-only --cap-drop all --security-opt no-new-privileges "${@:3}" > /dev/null
}

# The password comes as a variable: crun 1.31 cannot put a secret's file into a read-only container.
# Postgres runs as its own user. U hands each tmpfs to it, since it may not chown.
start "$db" 512m --user 70:70 \
  --tmpfs /var/lib/postgresql/data:rw,size=512m,mode=700,U \
  --tmpfs /tmp:rw,size=64m,U --tmpfs /var/run/postgresql:rw,size=8m,U \
  --secret "$set-db-password,type=env,target=POSTGRES_PASSWORD" \
  -e POSTGRES_USER=nod -e POSTGRES_DB=nod \
  "$postgres"

# Copies, because SELinux keeps a container out of the checkout.
install -m 755 -d "$work/stub"
install -m 644 "$here/model_stub.py" "$vectors/model-stub.json" "$work/stub/"
start "$model" 256m --user 65534:65534 --tmpfs /tmp -v "$work/stub:/stub:ro,Z" \
  "$python" python3 -I /stub/model_stub.py /stub/model-stub.json

start "$nod" 2g --pull never --label "nod-test.inputs=$(inputs)" --tmpfs /tmp:size=512m \
  --secret "$set-token,type=env,target=NOD_AUTH_TOKEN" \
  --secret "$set-db-url,type=env,target=DATABASE_URL" \
  -e NOD_HOST=0.0.0.0 -e PORT=4310 -e NOD_DATA_ROOT=/tmp/nod-data -e NOD_ANALYTICS_ENABLED=false \
  "$image"

echo "waiting for Nod"
for _ in $(seq 1 150); do
  nod_api GET /api/state > /dev/null 2>&1 && break
  runs "$nod" || { echo "Nod stopped" >&2; exit 1; }
  sleep 2
done

# The same two calls as the release check's (GATE-8.3).
selection=$(nod_api POST /api/models/endpoints "{\"url\":\"http://$model:8000/v1\"}" |
  jq -ce '[.connections[] | select(.status == "connected")][0]
    | {connectionId: .id, modelId: .models[0].id, effort: .models[0].efforts[0]}')
nod_api PUT /api/models/selection "$selection" > /dev/null
uses_stub || { echo "Nod does not use the stub" >&2; exit 1; }
echo "$set is up"
