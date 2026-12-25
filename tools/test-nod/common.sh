# What up.sh, check.sh and down.sh share: the name of the set, what it is made of and how to ask it.
name=${1:-main}
[[ $name =~ ^[a-z0-9-]{1,30}$ ]] || { echo "usage: ${0##*/} [<name>]" >&2; exit 2; }
here=$(cd "$(dirname "$0")" && pwd)
vectors=$here/../../security/release-vectors
. "$here/../nod-version"
TAG=$USED_TAG COMMIT=$USED_COMMIT
set=nod-test-$name
nod=$set-nod db=$set-db model=$set-model

# Changes with every file that decides how the set behaves or what its database holds.
inputs() { cat "$here"/*.sh "$here"/*.py "$here/Containerfile" "$vectors/model-stub.json" "$vectors/fixtures.sql" "$here/../nod-version" | sha256sum | head -c 64; }
label() { podman inspect -f "{{index .Config.Labels \"$1\"}}" "$nod"; }

# nod_api <method> <path> [<json>] prints the answer's body, and fails unless it is a 2xx.
nod_api() {
  podman exec "$nod" node -e '
    const [method, path, body] = process.argv.slice(1);
    const answer = await fetch("http://localhost:4310" + path, {
      method, body,
      headers: { authorization: "Bearer " + process.env.NOD_AUTH_TOKEN, "content-type": "application/json" },
    });
    process.stdout.write(await answer.text());
    process.exitCode = answer.ok ? 0 : 1;' "$@"
}

# Nod asks the model that it uses for its list again, and that model is the stub.
uses_stub() {
  local selected
  selected=$(nod_api GET /api/models | jq -er .selection.connectionId) &&
    nod_api POST "/api/models/connections/$selected/refresh" '{}' |
    jq -e --arg id "$selected" --arg stub "$model:8000" \
      'any(.connections[]; .id == $id and .label == $stub and .status == "connected")' > /dev/null
}
