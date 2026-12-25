#!/usr/bin/env bash
# Removes the containers, the network and the secrets of one test Nod. Only images stay. Fails if
# something of it is left.
#
#   tools/test-nod/down.sh [<name>]     (default name: main)
set -euo pipefail

. "$(dirname "$0")/common.sh"

podman rm --force --ignore --volumes --time 0 "$nod" "$model" "$db" > /dev/null
# A container of somebody's test that is still on the network makes this fail, and says so.
if podman network exists "$set"; then podman network rm "$set" > /dev/null; fi
for secret in token db-password db-url; do
  if podman secret exists "$set-$secret"; then podman secret rm "$set-$secret" > /dev/null; fi
done
echo "$set is down"
