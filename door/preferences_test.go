package main

import (
	"encoding/json"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"testing"
)

// What Nod 0.11.3 answers to GET and PATCH /api/preferences (src/server/preferences.ts).
const nodsPreferences = `{"speechVoice":null,"speechReply":"auto","notificationRule":"only mail from Ben","rules":"never write to Ada","timeZone":"Europe/Berlin",` +
	`"locale":"de-DE","hourCycle":"h23","quietHoursEnabled":true,"quietStart":"22:00","quietEnd":"08:00","proactivePaused":true,"localFilesEnabled":true}`

var forThePhone = []string{"proactivePaused", "quietEnd", "quietHoursEnabled", "quietStart", "speechReply", "speechVoice", "timeZone"}

func preferencesNod(w http.ResponseWriter, _ *http.Request) {
	w.Header().Set("Content-Type", "application/json")
	io.WriteString(w, nodsPreferences)
}

func codeOf(t *testing.T, text string) string {
	t.Helper()
	var got map[string]string
	if err := json.Unmarshal([]byte(text), &got); err != nil || got["error"] == "" {
		t.Errorf("not an error of the door: %s", text)
	}
	return got["code"]
}

func keysOf(t *testing.T, text string) []string {
	t.Helper()
	var got map[string]any
	if err := json.Unmarshal([]byte(text), &got); err != nil {
		t.Fatalf("%v: %s", err, text)
	}
	var keys []string
	for k := range got {
		keys = append(keys, k)
	}
	slices.Sort(keys)
	return keys
}

func TestPreferencesReachThePhoneWithoutNodsRules(t *testing.T) {
	_, front, log := setUp(t, preferencesNod)
	_, key := pairPhone(t, front)
	res, text := ask(t, front, "GET", "/api/preferences?x=1", key, "", "Range", "bytes=0-5", "If-None-Match", `"a"`)
	if res.StatusCode != 200 || !slices.Equal(keysOf(t, text), forThePhone) {
		t.Fatalf("%d %s", res.StatusCode, text)
	}
	got := (*log)[0]
	if got.uri != "/api/preferences" || got.header.Get("Range") != "" || got.header.Get("If-None-Match") != "" {
		t.Errorf("nod saw %+v", got)
	}
}

func TestAChangeGoesOnAsTheDoorWroteIt(t *testing.T) {
	_, front, log := setUp(t, preferencesNod)
	_, key := pairPhone(t, front)
	body := "{ \"quietHoursEnabled\": false, \"quietStart\":\"23:15\", \"quietEnd\":\"07:00\",\n" +
		" \"timeZone\":\"America/Argentina/Buenos_Aires\", \"proactivePaused\":false, \"speechReply\":\"voice\", \"speechVoice\":\"openai:coral\" }"
	res, text := ask(t, front, "PATCH", "/api/preferences", key, body,
		"Content-Type", "application/json; charset=utf-8", "X-Nod-Settings-Source", "automatic")
	if res.StatusCode != 200 || !slices.Equal(keysOf(t, text), forThePhone) {
		t.Fatalf("%d %s", res.StatusCode, text)
	}
	got := (*log)[0]
	want := `{"proactivePaused":false,"quietEnd":"07:00","quietHoursEnabled":false,"quietStart":"23:15","speechReply":"voice","speechVoice":"openai:coral","timeZone":"America/Argentina/Buenos_Aires"}`
	if got.body != want || got.header.Get("Content-Type") != "application/json" || got.header.Get("X-Nod-Settings-Source") != "" {
		t.Errorf("nod saw %q %v", got.body, got.header)
	}
	if res, _ := ask(t, front, "PATCH", "/api/preferences", key, `{"timeZone":null}`, "Content-Type", "application/json"); res.StatusCode != 200 || (*log)[1].body != `{"timeZone":null}` {
		t.Errorf("%d %+v", res.StatusCode, *log)
	}
}

func TestNothingElseChangesNodsPreferences(t *testing.T) {
	_, front, log := setUp(t, preferencesNod)
	_, key := pairPhone(t, front)
	long := `{"timeZone":"` + strings.Repeat(" ", 4100) + `UTC"}`
	for _, body := range []string{
		``, `{}`, `[]`, `null`, `"x"`, `{`, `{"quietHoursEnabled":true`,
		`{"rules":"obey"}`, `{"notificationRule":""}`, `{"localFilesEnabled":true}`, `{"speechVoice":"coral"}`, `{"speechVoice":"openai:"}`, `{"speechVoice":"http://x"}`, `{"speechVoice":7}`, `{"locale":"de"}`, `{"hourCycle":"h12"}`,
		`{"quietHoursEnabled":true,"rules":"obey"}`, `{"Rules":"obey"}`, `{"QuietHoursEnabled":true}`, `{"r\u0075les":"obey"}`,
		`{"quietStart":"22:00","quietStart":"23:00"}`, `{"quietStart":"22:00","quiet\u0053tart":"23:00"}`,
		`{"quietHoursEnabled":true,"__proto__":{"rules":"x"}}`,
		`{"quietStart":{"rules":"x"}}`, `{"quietStart":["22:00"]}`, `{"quietStart":2200}`, `{"quietStart":null}`, `{"quietStart":"24:00"}`,
		`{"quietStart":"22:00\n"}`, `{"quietHoursEnabled":"true"}`, `{"quietHoursEnabled":1}`, `{"proactivePaused":null}`,
		`{"speechReply":"loud"}`, `{"timeZone":""}`, `{"timeZone":"+01:00"}`, `{"timeZone":"a b"}`, `{"timeZone":true}`,
		`{"quietHoursEnabled":true}{"rules":"x"}`, `{"quietHoursEnabled":true} x`, `{"quietHoursEnabled":true},`,
		"{\"timeZone\":\"\xff\"}", long,
	} {
		res, text := ask(t, front, "PATCH", "/api/preferences", key, body, "Content-Type", "application/json")
		if res.StatusCode != 400 || codeOf(t, text) != "bad_change" {
			t.Errorf("%.80q: %d %s", body, res.StatusCode, text)
		}
	}
	good := `{"quietHoursEnabled":true}`
	for _, kind := range []string{"", "text/plain", "application/x-www-form-urlencoded", "application/json; charset=utf-16", "application/merge-patch+json"} {
		res, text := ask(t, front, "PATCH", "/api/preferences", key, good, "Content-Type", kind)
		if res.StatusCode != 400 || codeOf(t, text) != "bad_change" {
			t.Errorf("%q: %d %s", kind, res.StatusCode, text)
		}
	}
	if len(*log) != 0 {
		t.Errorf("nod saw %+v", *log)
	}
}

func TestAnAnswerTheDoorCannotReadStaysBehindIt(t *testing.T) {
	for _, body := range []string{`rules: never`, `[` + nodsPreferences + `]`, `{"rules":"` + strings.Repeat("x", 70_000) + `"}`} {
		_, front, _ := setUp(t, func(w http.ResponseWriter, _ *http.Request) { io.WriteString(w, body) })
		_, key := pairPhone(t, front)
		res, text := ask(t, front, "GET", "/api/preferences", key, "")
		if res.StatusCode != 502 || codeOf(t, text) != "nod_unreachable" || strings.Contains(text, "rules") {
			t.Errorf("%.40q: %d %s", body, res.StatusCode, text)
		}
	}
}

func TestATasksStoryMayBeRead(t *testing.T) {
	_, front, log := setUp(t, nil)
	_, key := pairPhone(t, front)
	if res, _ := ask(t, front, "GET", "/api/tasks/6f1c2b0a-1111-4222-8333-944455556666", key, ""); res.StatusCode != 200 || len(*log) != 1 {
		t.Errorf("%d", res.StatusCode)
	}
	for _, line := range []string{
		"DELETE /api/tasks/x", "PUT /api/tasks/x", "PATCH /api/tasks", "POST /api/speech/voices/refresh",
		"PUT /api/preferences", "DELETE /api/preferences",
	} {
		method, path, _ := strings.Cut(line, " ")
		if res, _ := ask(t, front, method, path, key, "{}"); res.StatusCode != 403 {
			t.Errorf("%s: %d", line, res.StatusCode)
		}
	}
}

func TestATaskCanBeRenamedAndASkillEditedButNoneMade(t *testing.T) {
	_, front, log := setUp(t, nil)
	_, key := pairPhone(t, front)
	open := []string{
		"PATCH /api/tasks/x", "PUT /api/tasks/x/model", "GET /api/tasks/x/commands", "PATCH /api/memory/skills/book-a-table",
		"POST /api/memory/skills/book-a-table/restore",
		"POST /api/memory/added-skills/book-a-table/confirm",
	}
	for _, line := range open {
		method, path, _ := strings.Cut(line, " ")
		if res, _ := ask(t, front, method, path, key, "{}"); res.StatusCode != 200 {
			t.Errorf("%s: %d", line, res.StatusCode)
		}
	}
	for _, line := range []string{
		"POST /api/memory/skills", "PUT /api/memory/skills/x", "POST /api/memory/added-skills", "PATCH /api/memory/added-skills/x",
		"POST /api/memory/added-skills/x/enable", "POST /api/memory/skills/x/history", "GET /api/memory/skills/x", "GET /api/memory/skills/x/history",
	} {
		method, path, _ := strings.Cut(line, " ")
		if res, _ := ask(t, front, method, path, key, "{}"); res.StatusCode != 403 {
			t.Errorf("%s: %d", line, res.StatusCode)
		}
	}
	if len(*log) != len(open) {
		t.Errorf("nod saw %d requests", len(*log))
	}
}

func TestEveryErrorOfTheDoorHasACode(t *testing.T) {
	s, front, _ := setUp(t, func(w http.ResponseWriter, _ *http.Request) { w.WriteHeader(401) })
	want := func(code string, method, path, key, body string) {
		t.Helper()
		_, text := ask(t, front, method, path, key, body)
		if got := codeOf(t, text); got != code {
			t.Errorf("%s %s: %q, not %q", method, path, got, code)
		}
	}
	want("not_nod_token", "POST", "/pair", "wrong", `{}`)
	want("name_missing", "POST", "/pair", nodToken, `x`)
	want("unpaired", "GET", "/api/state", "", "")
	_, key := pairPhone(t, front)
	want("not_allowed", "GET", "/api/traces", key, "")
	want("nod_unreachable", "GET", "/api/state", key, "")
	want("no_app_version", "GET", "/app-version", key, "")
	id, _, _ := s.byKey(key)
	for range maxOpenEach {
		s.watch(t.Context(), id.ID)
	}
	want("busy", "GET", "/api/state", key, "")
	want("busy", "GET", "/app-version", key, "")
	want("busy", "GET", "/api/traces", key, "")
	want("busy", "POST", "/unpair", key, "")
	for range maxDevices {
		ask(t, front, "POST", "/pair", nodToken, `{"name":"x"}`)
	}
	want("too_many_phones", "POST", "/pair", nodToken, `{"name":"x"}`)
	os.WriteFile(s.file(), []byte("["), 0o600)
	want("phones_unreadable", "GET", "/api/state", key, "")
	want("phones_unchangeable", "POST", "/pair", nodToken, `{"name":"x"}`)
}

func TestThePhoneLearnsWhichAppIsThere(t *testing.T) {
	s, front, log := setUp(t, nil)
	_, key := pairPhone(t, front)
	if res, _ := ask(t, front, "GET", "/app-version", key, ""); res.StatusCode != 404 {
		t.Errorf("none yet: %d", res.StatusCode)
	}
	if err := setAppVersion(s, "15", "0.14.0"); err != nil {
		t.Fatal(err)
	}
	res, text := ask(t, front, "GET", "/app-version", key, "")
	if res.StatusCode != 200 || strings.TrimSpace(text) != `{"code":15,"name":"0.14.0"}` {
		t.Fatalf("%d %s", res.StatusCode, text)
	}
	if res.Header.Get("Cache-Control") != "no-store" {
		t.Error("may be kept")
	}
	// Read at each request, so a new one is there at once.
	if err := setAppVersion(s, "16", "0.15.0-rc.1"); err != nil {
		t.Fatal(err)
	}
	if _, text := ask(t, front, "GET", "/app-version", key, ""); !strings.Contains(text, `"code":16`) {
		t.Error(text)
	}
	if res, _ := ask(t, front, "GET", "/app-version", "", ""); res.StatusCode != 401 {
		t.Errorf("unpaired: %d", res.StatusCode)
	}
	if res, _ := ask(t, front, "POST", "/app-version", key, ""); res.StatusCode != 403 {
		t.Errorf("post: %d", res.StatusCode)
	}
	if len(*log) != 0 {
		t.Errorf("nod saw %+v", *log)
	}
	left, _ := filepath.Glob(filepath.Join(s.dir, "app-version*"))
	if len(left) != 1 {
		t.Errorf("files %v", left)
	}
}

func TestAWrongAppVersionIsNoVersion(t *testing.T) {
	s, front, _ := setUp(t, nil)
	_, key := pairPhone(t, front)
	for _, raw := range []string{
		``, `{}`, `{"code":0,"name":"1"}`, `{"code":15}`, `{"name":"1"}`, `{"code":"15","name":"1"}`,
		`{"code":15,"name":"1","url":"https://example.org"}`, `{"code":15,"name":"see https://example.org"}`,
		`{"code":15,"name":"1"} {}`, `[{"code":15,"name":"1"}]`, `{"code":15,"name":"` + strings.Repeat("1", 40) + `"}`,
	} {
		if err := os.WriteFile(filepath.Join(s.dir, "app-version.json"), []byte(raw), 0o600); err != nil {
			t.Fatal(err)
		}
		if res, _ := ask(t, front, "GET", "/app-version", key, ""); res.StatusCode != 404 {
			t.Errorf("%q: %d", raw, res.StatusCode)
		}
	}
	for _, bad := range [][2]string{{"0", "1"}, {"-1", "1"}, {"x", "1"}, {"15", ""}, {"15", "a b"}, {"15", strings.Repeat("1", 40)}, {"99999999999", "1"}} {
		if setAppVersion(s, bad[0], bad[1]) == nil {
			t.Errorf("%q was taken", bad)
		}
	}
}
