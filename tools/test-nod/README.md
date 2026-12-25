# Test Nod

A throwaway Nod for the tests of the gate and the app, in rootless podman containers: an empty
Postgres, a model stub that gives the fixed replies of `security/release-vectors/model-stub.json`,
and Nod's server from the pinned source. They share a network with no way out and publish no port.
Each runs as an ordinary user with a read-only root and no capability.

    tools/fetch-nod.sh --used <nod>
    NOD_SOURCE=<nod> tools/test-nod/up.sh [<name>]    # the name is "main" if none is given
    tools/test-nod/check.sh [<name>]                  # loads the fixtures; PASS or FAIL per line
    tools/test-nod/down.sh [<name>]                   # only images stay

`up.sh` builds the image when there is none for the pinned commit and this `Containerfile`. That
takes a few minutes and is the one step with network: it downloads what Nod's lockfile names, and
no package's install script runs. Started again, it leaves a healthy set alone and replaces one
that is incomplete or was started from other files. Sets with different names run side by side.

## A test container

    podman run --network nod-test-<name> --secret nod-test-<name>-token,type=env,target=NOD_TOKEN ...

The token is in `NOD_TOKEN`. Nod is at `http://nod-test-<name>-nod:4310`
and answers only with `Authorization: Bearer <token>` and `Host: localhost:4310`.

A test container that joins a second network, as the test gate's forwarder will, is a way out of
this one. Give it nothing that Nod could use as a proxy.

## The token and the database password

Both are random at each start. They are podman secrets, so `podman inspect` and the process list
do not show them, but podman keeps its secrets unencrypted on this account's disk until `down.sh`,
and anyone with this account can read them. They are worth nothing outside of the test. Nothing
here is a pattern for the real token.

## What it is not

- It has no web UI, no browser and no workspace container. Only the `/api` routes are tested.
- `security/release-vectors/fixtures.sql` holds one small chat, not a full set of cases.
