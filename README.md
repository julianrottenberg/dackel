<p align="center"><img src="docs/images/watchtide.svg" width="140" alt="An open eye above a wave"></p>

# Watchtide

An unofficial Android app for [Nod](https://github.com/n8n-io/nod), n8n's open-source personal
agent. It is a native app (Kotlin and Jetpack Compose) for a Nod you host yourself, and it reaches
that Nod through Tailscale.

**Watchtide is not made, endorsed or supported by n8n or Tailscale.** "Nod" and "n8n" are named here
only to say what the app works with. Please don't take problems with this app to the Nod project.

The watch is the part of a crew that stays awake while the others sleep, which is what an agent does
for you. Until version 0.19.0 the app was called Dackel.

<p align="center">
<img src="docs/images/chats.png" width="24%" alt="The list of chats, with two things that wait for an answer">
<img src="docs/images/reading.png" width="24%" alt="An answer being read aloud, with a timeline">
<img src="docs/images/tasks.png" width="24%" alt="Tasks that are waiting, running and finished">
<img src="docs/images/helpers.png" width="24%" alt="Making a new helper">
</p>

## What it does

- Chat with Nod and its helpers. Answers appear while they are written, with cards, tables,
  pictures, files and voice messages.
- Answer questions and approvals, also from a notification.
- Notifications without Google services, at once or every 15 minutes.
- Follow, stop and rename tasks, and manage schedules.
- Files with search and a preview, memory, skills, models, connected apps, channels and usage.
- Watch Nod's browser and take over when it needs you.
- Read answers aloud, with the phone's voice or a speech service of your own, and talk hands-free.
- Widget, quick settings tile, share sheet, app lock, colours. English and German.

## State

This is a hobby project written for one person's phone and server, mostly by AI coding agents. It
is used every day there. It has been tested on one phone and an emulator, against Nod 0.11.4.
Nod changes fast, so a newer Nod can break things. There is no promise of support.

## What you need

- Android 15 or newer, on arm64 or x86_64.
- A self-hosted Nod whose address is `https://<name>.<tailnet>.ts.net`, that is, served inside
  your tailnet with `tailscale serve`. [`door/README.md`](door/README.md) begins with how to get
  there from a fresh install.
- A Tailscale account. The app carries a Tailscale node of its own, so the Tailscale app is not
  needed.

## Install

Take the APK from the [releases](../../releases). Each release names the SHA-256 of its file. The
certificate that signs them has this SHA-256:

    0ea23f2b84193b5cb72da592a4ceb10ba820c04f5d6c162ccffbac47e109fb66

`apksigner verify --print-certs <apk>` prints it. Android refuses an update signed by anyone else.

1. Recommended: install the door on Nod's server, see [`door/README.md`](door/README.md).
2. In the app, enter Nod's address and its access token, `NOD_AUTH_TOKEN` in Nod's `.env`.
3. Join your tailnet when the app asks.

### Why a door

Nod has one access token, and it opens everything. `nod-door` is a small Go program that stands
next to Nod. The app shows it the token once and gets a key of its own, which works for the
app's routes only and which you can revoke by itself. The token then is no longer on the phone.
Without the door the app works too, but the phone keeps Nod's token, encrypted with Android
Keystore.

## Privacy

The app talks to your Nod through your tailnet and to Tailscale's servers for the connection
itself. If you set up a speech service on the internet, the text of the answers you have read
aloud goes there. There is no analytics, no crash reporting and no update check on the internet.

## Build

You need the tools and versions of `release/toolchain.lock` (JDK, Android SDK and NDK, Go), or the
container of `release/Containerfile`, which has them.

    release/build-tsbridge.sh bridge/build/tsbridge   # the Tailscale library, needs ANDROID_NDK_HOME
    ./gradlew fetch                                   # dependencies, needs the network
    ./gradlew fetch                                   # on an empty cache a second time
    ./gradlew --offline assembleDebug                 # app/build/outputs/apk/debug/

A release build is signed with your own key. Put `storeFile`, `storePassword`, `keyAlias` and
`keyPassword` into `~/.config/nod-android/signing.properties` (mode 600) and run
`./gradlew --offline assembleRelease`. To give your build an application id of its own, add
`-Pnod.applicationId=<id>`.

    ./gradlew --offline testDebugUnitTest lintDebug   # tests and lint
    python3 -I tools/check_notices.py                 # after a build: every shipped library is named

`tools/test-nod/` starts a throwaway Nod in containers to test against. `docs/app/nod-api.md` lists
the routes the app uses, and `docs/app/rules.md` explains the ids in comments.

## This repository

It is a copy. The app is developed in a private repository, and each release brings one commit
here. Issues are welcome. See [`CONTRIBUTING.md`](CONTRIBUTING.md) for changes and
[`SECURITY.md`](SECURITY.md) for vulnerabilities.

## Licence

MIT, see [`LICENSE`](LICENSE). The app contains other people's work under their own licences: the
fonts Gabarito and Atkinson Hyperlegible Next (SIL Open Font License), Tailscale and its
dependencies in `tsbridge/vendor/`, AndroidX and Kotlin, and a few rules adapted from Nod (Apache
License 2.0). The full list is in
`app/src/main/res/raw/third_party_notices.txt` and in the app under Settings, About.
Tailscale is a trademark of Tailscale Inc.
