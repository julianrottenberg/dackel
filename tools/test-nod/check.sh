#!/usr/bin/env bash
# Checks a running test Nod: which Nod it is, that it is cut off from outside, its token, the
# model stub, and that the rows of fixtures.sql come back through the API. Prints PASS or FAIL for
# each and ends with 1 after a FAIL. It changes nothing but loading the fixtures.
#
#   tools/test-nod/check.sh [<name>]     (default name: main)
set -euo pipefail

. "$(dirname "$0")/common.sh"

failed=0
check() { # <what> <command>...
  if "${@:2}"; then echo "PASS $1"; else echo "FAIL $1"; failed=1; fi
}

is_pinned() { [ "$(label org.opencontainers.image.revision)" = "$COMMIT" ]; }
# A set from before a change also has the old rows, which a second load of the fixtures keeps.
is_current() { [ "$(label nod-test.inputs)" = "$(inputs)" ]; }
no_port() {
  local ports
  ports=$(podman port "$nod" && podman port "$db" && podman port "$model") && [ -z "$ports" ]
}
# No default route, and names outside of the network do not resolve.
no_outside() {
  [ "$(podman network inspect -f '{{.Internal}}' "$set")" = true ] &&
    podman exec "$nod" node -e '
      const routes = require("fs").readFileSync("/proc/net/route", "utf8").trim().split("\n").slice(1);
      const defaults = routes.filter((line) => line.split("\t")[1] === "00000000");
      require("dns").lookup("example.org", (error) => process.exit(defaults.length || !error ? 1 : 0));'
}
fixtures() {
  podman exec -i "$db" psql -q -U nod -d nod -v ON_ERROR_STOP=1 < "$vectors/fixtures.sql"
}
# From a container on the network, with the token from the podman secret, as any test does it. As a
# variable, since crun 1.31 cannot put a secret's file into a read-only container.
api() {
  podman run --rm -i --network "$set" --secret "$set-token,type=env,target=NOD_TOKEN" --user 65534:65534 --memory 256m --cpus 2 \
    --read-only --cap-drop all --security-opt no-new-privileges \
    "$(podman inspect -f '{{.Image}}' "$model")" python3 -I - "$set" < "$here/check_api.py"
}

check "Nod is $TAG" is_pinned
check "it was started from the files as they are now" is_current
check "no port is published" no_port
check "Nod has no way out of its network" no_outside
check "Nod reaches its model, the stub" uses_stub
check "fixtures.sql loads" fixtures
check "the API checks ran, and all passed" api
exit $failed
