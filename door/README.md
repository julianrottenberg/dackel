# nod-door

Stands between the phone and Nod on Nod's own server. Nod's token stays there. Each phone gets a key
of its own, which works for the routes in `routes.go` only and which can be revoked by itself. The
file of phones holds hashes, never keys.

## Nod's address in your tailnet

The app, with or without the door, opens Nod at `https://<name>.<tailnet>.ts.net`. If your browser
already does, go on with the next section. A Nod fresh from its installer answers to
`http://localhost:4310` only.

1. Turn on MagicDNS and HTTPS certificates in Tailscale's admin console, on the page "DNS".

2. In Nod's `.env`, name the address without a path or a slash at the end:

        NOD_PUBLIC_URL=https://<name>.<tailnet>.ts.net

   Start Nod again the way you installed it: `sh install.sh` for a bundle,
   `docker compose up -d --build --wait` for a source checkout. Leave out Nod's own HTTPS profile,
   Tailscale does that part. From now on Nod answers to this address only, no longer to
   `localhost` through a tunnel.

3. Let Tailscale pass the address on to Nod:

        sudo tailscale serve --bg --https=443 http://127.0.0.1:4310

4. Open the address in a browser inside the tailnet and sign in with `NOD_AUTH_TOKEN` from Nod's
   `.env`. The app asks for the same token.

"This host is not permitted" means that `NOD_PUBLIC_URL` is not yet the address you opened.

## First install

The server needs systemd and the address from above. Nod's settings are expected in
`/opt/nod/deployment/self-host/.env`. If yours are elsewhere, change `settings=` in
`deploy/nod-door-token` now, or the door will not start. The door expects Nod on port 4310.

1. Build, in this folder, with Go of the version in `go.mod`. For a server with an ARM processor
   write `arm64` instead of `amd64`; `uname -m` on the server says `aarch64` there:

        CGO_ENABLED=0 GOARCH=amd64 go build -trimpath -ldflags='-s -w' -o nod-door .

2. Copy the three files to the server and put them in place:

        sudo useradd --system --no-create-home --shell /usr/sbin/nologin nod-door
        sudo install -m 755 nod-door /usr/local/bin/nod-door
        sudo install -D -m 755 deploy/nod-door-token /usr/local/libexec/nod-door-token
        sudo install -m 644 deploy/nod-door.service /etc/systemd/system/nod-door.service

3. Tell it the host name Nod answers to, the one in Nod's `NOD_PUBLIC_URL`:

        echo 'NOD_HOST=<name>.<tailnet>.ts.net' | sudo tee /etc/nod-door.conf

4. Start it and look at its log, which should say `listening on 127.0.0.1:4320`:

        sudo systemctl daemon-reload
        sudo systemctl enable --now nod-door
        journalctl -u nod-door -n 20

5. Hand it the path `/phone` of Nod's address, next to Nod itself on `/`:

        sudo tailscale serve --bg --https=443 --set-path=/phone http://127.0.0.1:4320

   Undo that with the same command and `off` at its end; everything else keeps working as before.

6. Check from a device in the tailnet. The answer has to be `"code":"unpaired"`:

        curl -s https://<name>.<tailnet>.ts.net/phone/api/state

7. Open the app and connect with Nod's token. `sudo -u nod-door nod-door list` then shows the phone.

## Use

- `POST /phone/pair` with Nod's token gives a key. The app does this once and forgets the token.
- `sudo -u nod-door nod-door list` shows the phones, `sudo -u nod-door nod-door revoke <id>` ends one:
  new requests fail at once, an open stream ends within two seconds.
- After Nod's token changes: `sudo systemctl restart nod-door`. Phones stay paired.
- `sudo -u nod-door nod-door app-version <code> <name>`, for example `app-version 15 0.14.0`, tells
  the phones the newest app. The app then says that it is available, nothing else. `<code>` is the
  app's version code. Run it as `nod-door`: the service has to be able to read the file.
- To update the door: build, install over `/usr/local/bin/nod-door`,
  `sudo systemctl restart nod-door`.

## Preferences

`PATCH /phone/api/preferences` takes `quietHoursEnabled`, `quietStart`, `quietEnd`, `timeZone`,
`proactivePaused`, `speechReply` and `speechVoice`, and nothing else. The door checks the values and writes the
body that goes to Nod itself. Nod's rules, the notification rule and access to local files cannot
be changed or read through the door.

Errors the door words itself carry a `code` beside `error`.

## Tests

    podman run --rm --network none -e GOFLAGS= -v "$PWD":/src:Z -w /src nod-toolchain go test ./...
