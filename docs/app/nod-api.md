# Nod HTTP/SSE API used by the app (v0.10.15 to v0.11.4)

Read from the upstream source at tag `nod-v0.10.15` (commit `e4e8714`), not guessed. The rows for
one task and for the preferences were read from 0.11.3; the line numbers in the other rows are those
of 0.10.15 and were not checked again. 0.11.4 has the same routes as 0.11.3.
Authentication on every route below is `Authorization: Bearer <token>`; the `Host` header
must equal the server's configured `NOD_PUBLIC_URL` host (`src/server/access.ts:38-57,101-103`).

| Call | Route | Notes |
|---|---|---|
| Health | `GET /api/health` | Returns `{"ok":true}`; verifies host, token and database (`src/server/app.ts:511-514`). |
| State | `GET /api/state` | Returns `threadId`, `messages` (newest main-chat window, oldest first), `bots` (helpers), `configuration.llmReady`, turns, tasks (`src/server/app.ts:563-660`). |
| Main history | `GET /api/messages` | Optional `before` (ISO time), `beforeId` (UUID), `threadId`; returns `{messages, hasMore}`, up to 60, oldest first (`src/server/app.ts:721-749`). |
| Helper history | `GET /api/bots/:id/messages` | Optional `before`, `beforeId`; same page shape (`src/server/app.ts:750-783`). |
| Send message | `POST /api/messages` | Strict JSON: `text`, optional `clientMessageId`, `threadId`, `seenMessageId`, `botId`, `replyToMessageId`, `approvalAnswer:{approvalId,approved}`, `questionAnswer`, `cardChoice`, `displayText`, `replyQuote`, `attachmentIds`. Returns `{threadId,turnId,messageId}` (`src/server/app.ts:1115-1209`, `src/server/app.ts:136-139`). |
| Approve / decline | `POST /api/messages` | `text` non-empty, `replyToMessageId` = assistant message id, `approvalAnswer:{approvalId,approved}`, plus `clientMessageId` and `threadId`. Web labels: first word of `approval.title` to approve; refusal is `approval.decline`, else `No` for `Cancel…` titles, else `Cancel` (`src/server/thread.ts:958-965,1092-1095`; `src/web/components/action-card.tsx:178-180,293-326`). |
| Events | `GET /api/events` | Unnamed SSE `data:` JSON frames of type `refresh`, `delta`, `activity`, `trace`; initial `refresh` on connect; comment keepalive every 15 s; no ids or replay (`src/server/app.ts:1222-1297`). Reload `/api/state` on `refresh` and after reconnecting. |
| Stop turn | `POST /api/thread/stop` | Optional `{botId}` or `{all:true}`; returns `{ok:true}` (`src/server/app.ts:1210-1221`). |
| Browser state | `GET /api/browser` | Returns `{currentBrowser:{browserId,title,status,lastActivityAt}\|null}`; `null` when Nod ran no browser in this thread (`src/server/app.ts:1400-1419`). |
| Browser screen | `GET /api/browser/screen` | PNG of the current screen; `X-Screen-State` header. 404 when there is no screen yet, 423 while Nod types a credential, 409 when the session changed (`src/server/app.ts:1457-1476`). |
| Browser view stream | `GET /api/browser-handoff/stream?turnId=` | Not SSE: `application/octet-stream` of a 4-byte big-endian length then that many JPEG bytes, a zero length as a keepalive. Optional `view` makes the server wait for `frame-ack`. 423 when the handoff is closed (`src/server/app.ts:1477-1603`). |
| Handoff input | `POST /api/browser-handoff` | Strict `{turnId,inputs}`; `inputs` is one or more pointer, wheel, key, text or copy records. Drives a browser that is already handed over; Nod opens a handoff itself (`src/server/app.ts:1617-1647`). |
| Handoff frame ack | `POST /api/browser-handoff/frame-ack` | Strict `{turnId,view}`; releases the frame that `view` waits on, returns `{ok,origin?}` (`src/server/app.ts:1604-1616`). |
| Handoff done | `POST /api/browser-handoff/done` | Strict `{turnId}`; returns `{ok}` and, when Nod typed a login it can store, `{savableLogin:{host}}` for ten minutes (`src/server/app.ts:1648-1665`). |
| Handoff save login | `POST /api/browser-handoff/save-login` | Strict `{turnId}`; saves the login `done` offered, into the vault (`src/server/app.ts:1666-1690`). |
| Handoff navigate | `POST /api/browser-handoff/navigate` | Strict `{turnId,action}` with `action` only `back` or `reload`; no URL (`src/server/app.ts:1691-1717`). |
| Find messages | `GET /api/messages/search`, `GET /api/messages/around/:id` | `q`, optional `botId`; the second returns the page around one message. |
| Files | `GET /api/artifacts`, `GET`/`DELETE /api/artifacts/:id`, `.../versions`, `.../metadata` | The list takes `q`, `type`, `sort`, `before`. Pictures in answers and avatars load from here only. |
| Upload | `POST /api/uploads`, `POST /api/uploads/renew` | Multipart; an upload that waits in a draft is renewed before it is sent. |
| Voice message | `GET /api/speech`, `POST /api/messages/audio` | The first says whether the server can write recordings down. The second takes a WAV file and the message fields. |
| React | `POST /api/messages/:id/reaction` | On answers only. It wakes Nod, and the new turn closes open questions. |
| Question card | `POST /api/interactions/:id/select`, `.../dismiss`, `POST /api/messages/:id/dismiss` | `{optionIds}` with one to six ids. A typed answer goes through `POST /api/messages` with `questionAnswer`. 409 means that the card closed. |
| Pass card | `POST /api/messages/:id/pass` | Hands a question to a helper. |
| Tasks | `GET /api/tasks`, `POST /api/tasks/:id/stop` | |
| One task | `GET /api/tasks/:id` | `{task,events[]}`; an event has `id`, `type` (`step`, `tool_complete`, `tool_failed`, `message`), `summary`, `site`, `runId`, `parentRunId`, `createdAt`, oldest first. It does not name the schedule that started a task (`src/server/tasks.ts:1258-1289`). |
| Prepared work | `GET /api/prepared/:id` | What Nod got ready by itself: `title`, `draft`, `unknowns[]`, `sources[{label,url}]`, `state`, `updatedAt` (`src/server/proactivity.ts:367`). |
| Preferences | `GET`/`PATCH /api/preferences` | The app reads and writes `quietHoursEnabled`, `quietStart`, `quietEnd`, `timeZone`, `proactivePaused`, `speechReply`, `speechVoice` (`src/server/triage.ts:81-89`). |
| Speech abilities | `GET /api/speech` | `transcription` false: the server cannot write a voice message down. |
| Schedules | `GET /api/schedules`, `PATCH`/`DELETE /api/schedules/:id`, `.../run`, `.../runs/:turnId/stop` | Changes carry `expectedRevision`. |
| New conversation | `POST /api/conversation/reset`, `.../restart-context` | Offered only when `configuration.conversationResetEnabled` is true. |
| Server page | `GET /api/configuration`, `GET /api/desktop/status` | The second exists only on a server in desktop mode. |
| Memory | `GET`/`PATCH /api/memory`, `POST /api/memory/notes`, `PATCH`/`DELETE /api/memory/notes/:area/:slug`, `.../archive`, `POST /api/memory/archive/restore`, `.../forget` | Every change answers with the whole memory. The archive keeps each earlier text of a note under the same path, so an entry is known by `path` and `archived` together. |
| Skills | `DELETE /api/memory/skills/:name`, `DELETE /api/memory/added-skills/:name`, `POST /api/memory/skill-archive/restore`, `.../forget` | The first is for skills Nod learned, the second for installed ones. |
| Vault | `GET`/`POST /api/vault`, `PATCH`/`DELETE /api/vault/:id`, `POST /api/vault/:id/details` | The list has no secrets. `details` says whether a password and a code key are saved. The app never calls `.../password` or `.../card-number`. |
| Apps | `GET /api/apps`, `GET /api/apps/catalog`, `GET /api/apps/catalog/:slug/icon`, `POST /api/apps/:slug/connect`, `POST /api/apps/:slug/accounts/:id/disconnect` | The catalog needs the internet on the server and fails without it; the rest of the page does not depend on it. `connect` returns `{url,attempt}`. |
| Sign-in to an app | `POST /api/apps/setup-status`, `.../setup-cancel`, `GET /api/apps/callback` | Nod knows a sign-in by the SHA-256 of its address. The callback always answers with a redirect whose `connection` is the outcome. |
| Form of an app | `GET /api/apps/discovery/:id`, `POST .../authorize`, `.../complete`, `.../instance` | Reached through `/apps?connect=<uuid>`. Progress is in `oauthStatus` of the first. |
| Channels | `GET /api/channel-settings`, `GET /api/channels`, `PUT`/`DELETE /api/channel-settings/:provider`, `.../reconnect`, `POST /api/channel-settings/telegram/pairing` | The first lists only channels that were set up once. WhatsApp's first link needs a computer. |
| Usage | `GET /api/trust`, `GET /api/trust/entries`, `PUT /api/trust/limit` | v0.10.15 names no time zone for the month. A limit of `null` takes it away. |

The handoff `turnId` is the turn whose `handoffMessageId` is set in `GET /api/state`
(`src/server/app.ts:548-555`), that is, a `waiting` turn with `waiting_reason='question'`
and a handed-over browser (`src/server/thread.ts:1614-1616`).

Message payload fields used by the app: `id`, `role` (`user`|`assistant`), `text`, `createdAt`,
`turnId`, `botId`, and optional `approval` (`id`, `state`, `title`, `decline`, `app`, `slug`,
`fields[{label,value}]`, `body`, `bodyCut`), `answerChoices`, `interaction` (`src/shared/contracts.ts:35-82`).

No `/api/access` call, no WebView and no token in an address, a log or an error. On the phone it lies only in the encrypted settings. The app validates a strict
`https://<node>.<tailnet>.ts.net` address and tunnels API traffic through the in-app Tailscale
proxy in `:bridge` (`tsbridge`); the loopback CONNECT proxy only accepts that host on port 443.

`delta` events carry `{threadId, turnId, botId, streamId, text, done}`. The app adds the text up
per `streamId` and drops it once a stored message names the same `streamId`.

`LiveNodTest` runs the app's own API code against a throwaway Nod (`tools/test-nod`).

## Through the door

With a key of its own (`phone_…`) the app sends every request to `/phone` in front of the path, and
`door/` lets through the routes of `door/routes.go`. The door's own routes:

| Route | Notes |
|---|---|
| `POST /phone/pair` | Nod's token and `{name}`; returns `{id,key}`. |
| `POST /phone/unpair` | Forgets the key that asks. |
| `GET /phone/app-version` | `{code,name}` of the newest app, 404 with `no_app_version` when none is set. |

`PATCH /phone/api/preferences` takes only the seven fields above, and `GET` returns only those. Every
error the door words itself is `{error,code}`: `nod_unreachable`, `phones_unreadable`, `unpaired`,
`phones_unchangeable`, `not_allowed`, `busy`, `not_nod_token`, `name_missing`, `too_many_phones`,
`bad_change`, `no_app_version`.
