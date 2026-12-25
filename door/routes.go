package main

import (
	"net/url"
	"regexp"
	"strings"
)

// routes is everything the app asks of Nod. What is not here a phone cannot do, even with its key:
// read a saved password or card number, export the memory or the trust log, change Nod's sign-in.
var routes = parseRoutes(`
GET /api/health
GET /api/state
GET /api/events
GET /api/configuration
GET /api/desktop/status
GET /api/speech
GET /api/preferences
GET /api/prepared/:id
PATCH /api/preferences

GET /api/messages
GET /api/messages/search
GET /api/messages/around/:id
POST /api/messages
POST /api/messages/audio
POST /api/messages/:id/reaction
POST /api/messages/:id/dismiss
POST /api/messages/:id/pass
POST /api/interactions/:id/select
POST /api/interactions/:id/dismiss
POST /api/thread/stop
POST /api/conversation/reset
POST /api/conversation/restart-context

GET /api/artifacts
GET /api/artifacts/:id
GET /api/artifacts/:id/metadata
GET /api/artifacts/:id/versions
DELETE /api/artifacts/:id
POST /api/uploads
POST /api/uploads/renew

GET /api/tasks
GET /api/tasks/:id
GET /api/tasks/:id/schedule-draft
GET /api/tasks/:id/commands
PATCH /api/tasks/:id
PUT /api/tasks/:id/model
POST /api/tasks/:id/stop
GET /api/schedules
GET /api/schedules/ideas
GET /api/schedule-runs
POST /api/schedules
PATCH /api/schedules/:id
DELETE /api/schedules/:id
PUT /api/schedules/:id/model
POST /api/schedules/:id/run
POST /api/schedules/:id/preview
POST /api/schedules/:id/runs/:turnId/stop

GET /api/bots/:id/messages
POST /api/bots
PATCH /api/bots/:id
DELETE /api/bots/:id

GET /api/browser
GET /api/browser/screen
GET /api/browser-handoff/stream
POST /api/browser-handoff
POST /api/browser-handoff/frame-ack
POST /api/browser-handoff/navigate
POST /api/browser-handoff/save-login
POST /api/browser-handoff/done

GET /api/memory
PATCH /api/memory
POST /api/memory/notes
PATCH /api/memory/notes/:area/:slug
DELETE /api/memory/notes/:area/:slug
POST /api/memory/notes/:area/:slug/archive
POST /api/memory/archive/restore
POST /api/memory/archive/forget
DELETE /api/memory/skills/:name
DELETE /api/memory/added-skills/:name
PATCH /api/memory/skills/:name
POST /api/memory/skills/:name/restore
POST /api/memory/added-skills/:name/confirm
POST /api/memory/skill-archive/restore
POST /api/memory/skill-archive/forget

GET /api/vault
GET /api/vault/:id/icon
POST /api/vault
POST /api/vault/:id/details
PATCH /api/vault/:id
DELETE /api/vault/:id

GET /api/apps
GET /api/apps/catalog
GET /api/apps/catalog/:slug/icon
GET /api/apps/callback
GET /api/apps/discovery/:id
GET /api/apps/:id/icon
POST /api/apps/discovery/:id/authorize
POST /api/apps/discovery/:id/complete
POST /api/apps/discovery/:id/instance
POST /api/apps/:slug/connect
POST /api/apps/:slug/accounts/:connectionId/disconnect
POST /api/apps/setup-status
POST /api/apps/setup-cancel

GET /api/channels
GET /api/channel-settings
PUT /api/channel-settings/telegram
POST /api/channel-settings/telegram/pairing
POST /api/channel-settings/:provider/reconnect
DELETE /api/channel-settings/:provider

GET /api/trust
GET /api/trust/entries
GET /api/trust/entries/:id/steps
PUT /api/trust/limit

GET /api/models
PUT /api/models/selection
PUT /api/models/routes
PUT /api/models/backups
POST /api/models/keys
POST /api/models/connections/:id/refresh
DELETE /api/models/connections/:id
`)

type route struct {
	method   string
	template string
	parts    []string
}

func parseRoutes(text string) []route {
	var out []route
	for line := range strings.Lines(text) {
		method, path, ok := strings.Cut(strings.TrimSpace(line), " ")
		if ok {
			out = append(out, route{method, path, strings.Split(path, "/")})
		}
	}
	return out
}

// segment is one variable part of a path as it arrives, still escaped.
var segment = regexp.MustCompile(`^[A-Za-z0-9_.~:@*%-]{1,512}$`)

// Nod prefers a fixed part of a path over a variable one. Here that would lead from a route on the list
// to one that is not: `/api/apps/connect/icon` is no app's icon to Nod. The test over all of Nod's
// routes finds the next such case.
var taken = regexp.MustCompile(`^/api/apps/connect(/|$)`)

// find gives the template that a request matches, or "". Fixed parts are compared as they arrive,
// so an escaped letter in one of them matches nothing.
func find(method, escapedPath string) string {
	if taken.MatchString(escapedPath) {
		return ""
	}
	parts := strings.Split(escapedPath, "/")
next:
	for _, r := range routes {
		if r.method != method || len(r.parts) != len(parts) {
			continue
		}
		for i, want := range r.parts {
			if strings.HasPrefix(want, ":") {
				if !plainSegment(parts[i]) {
					continue next
				}
			} else if want != parts[i] {
				continue next
			}
		}
		return r.template
	}
	return ""
}

// plainSegment refuses what Nod could read as more than one part of a path.
func plainSegment(s string) bool {
	if !segment.MatchString(s) {
		return false
	}
	plain, err := url.PathUnescape(s)
	if err != nil || plain == "." || plain == ".." || strings.ContainsAny(plain, `/\?#;%`) {
		return false
	}
	for _, r := range plain {
		if r < ' ' || r == 0x7f {
			return false
		}
	}
	return true
}
