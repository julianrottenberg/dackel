package main

import (
	"bufio"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"net/url"
	"os"
	"regexp"
	"slices"
	"strings"
	"testing"
	"time"
)

const nodToken = "test-token-of-nod-0123456789012345678901234567"

type seen struct {
	method, uri, host, body string
	header                  http.Header
}

func setUp(t *testing.T, nod http.HandlerFunc) (*store, *httptest.Server, *[]seen) {
	t.Helper()
	var log []seen
	behind := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		body, _ := io.ReadAll(r.Body)
		log = append(log, seen{r.Method, r.RequestURI, r.Host, string(body), r.Header.Clone()})
		if nod != nil {
			nod(w, r)
		}
	}))
	t.Cleanup(behind.Close)
	at, _ := url.Parse(behind.URL)
	s := newStore(t.TempDir())
	front := httptest.NewServer(newDoor(s, at, "nod.example.ts.net", nodToken))
	t.Cleanup(front.Close)
	return s, front, &log
}

func ask(t *testing.T, front *httptest.Server, method, path, key, body string, more ...string) (*http.Response, string) {
	t.Helper()
	r, err := http.NewRequest(method, front.URL+path, strings.NewReader(body))
	if err != nil {
		t.Fatal(err)
	}
	if key != "" {
		r.Header.Set("Authorization", "Bearer "+key)
	}
	for i := 0; i < len(more); i += 2 {
		r.Header.Set(more[i], more[i+1])
	}
	client := &http.Client{CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
	res, err := client.Do(r)
	if err != nil {
		t.Fatal(err)
	}
	defer res.Body.Close()
	text, _ := io.ReadAll(res.Body)
	return res, string(text)
}

func pairPhone(t *testing.T, front *httptest.Server) (id, key string) {
	t.Helper()
	res, text := ask(t, front, "POST", "/pair", nodToken, `{"name":"Ada's phone"}`)
	var got map[string]string
	if err := json.Unmarshal([]byte(text), &got); err != nil || res.StatusCode != 200 || !keyForm.MatchString(got["key"]) {
		t.Fatalf("pair: %d %s", res.StatusCode, text)
	}
	return got["id"], got["key"]
}

func TestPairedPhoneReachesNodWithNodsToken(t *testing.T) {
	_, front, log := setUp(t, func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Set-Cookie", "nod-access-4310="+nodToken)
		w.Header().Set("X-Other", "x")
		w.Header().Set("Content-Type", "application/json")
		io.WriteString(w, `{"ok":true}`)
	})
	_, key := pairPhone(t, front)
	res, text := ask(t, front, "POST", "/api/messages?a=b%20c", key, `{"text":"hi"}`,
		"Content-Type", "application/json", "Cookie", "nod-access-4310=x", "Origin", "https://evil.example.org",
		"X-Forwarded-For", "192.0.2.1", "X-Nod-Desktop-Token", "x")
	if res.StatusCode != 200 || text != `{"ok":true}` {
		t.Fatalf("%d %s", res.StatusCode, text)
	}
	if len(res.Header["Set-Cookie"]) != 0 || res.Header.Get("X-Other") != "" {
		t.Errorf("headers came back: %v", res.Header)
	}
	got := (*log)[0]
	if got.uri != "/api/messages?a=b%20c" || got.host != "nod.example.ts.net" || got.body != `{"text":"hi"}` {
		t.Errorf("nod saw %+v", got)
	}
	if got.header.Get("Authorization") != "Bearer "+nodToken {
		t.Error("nod did not get its token")
	}
	for _, name := range []string{"Cookie", "Origin", "X-Forwarded-For", "X-Nod-Desktop-Token"} {
		if got.header.Get(name) != "" {
			t.Errorf("%s went on to nod", name)
		}
	}
}

func TestWithoutAPhoneKeyNothingReachesNod(t *testing.T) {
	_, front, log := setUp(t, nil)
	pairPhone(t, front)
	for _, key := range []string{"", nodToken, "phone_", keyPrefix + strings.Repeat("A", 43)} {
		if res, _ := ask(t, front, "GET", "/api/state", key, ""); res.StatusCode != 401 {
			t.Errorf("key %q: %d", key, res.StatusCode)
		}
	}
	if len(*log) != 0 {
		t.Errorf("nod saw %+v", *log)
	}
}

func TestPairingNeedsNodsToken(t *testing.T) {
	s, front, _ := setUp(t, nil)
	_, key := pairPhone(t, front)
	for _, token := range []string{"", key, nodToken + "x", nodToken[1:]} {
		if res, _ := ask(t, front, "POST", "/pair", token, `{"name":"x"}`); res.StatusCode != 401 {
			t.Errorf("token %q: %d", token, res.StatusCode)
		}
	}
	if d, _ := s.devices(); len(d) != 1 {
		t.Errorf("%d devices", len(d))
	}
}

func TestTheFileHoldsNoKeyAndIsPrivate(t *testing.T) {
	s, front, _ := setUp(t, nil)
	_, key := pairPhone(t, front)
	raw, err := os.ReadFile(s.file())
	if err != nil || strings.Contains(string(raw), key) || strings.Contains(string(raw), nodToken) {
		t.Errorf("%v %s", err, raw)
	}
	if info, _ := os.Stat(s.file()); info.Mode().Perm() != 0o600 {
		t.Errorf("mode %v", info.Mode())
	}
}

func TestRoutesThatAPhoneMayNotCall(t *testing.T) {
	_, front, log := setUp(t, nil)
	_, key := pairPhone(t, front)
	for _, line := range []string{
		"POST /api/vault/v1/password", "POST /api/vault/v1/card-number", "POST /api/vault/import",
		"GET /api/memory/export", "GET /api/trust/export", "GET /api/traces", "POST /api/access",
		"GET /", "GET /phone/api/state", "GET /api/state/", "GET //api/state", "GET /api/messages/../vault",
		"POST /api/vault/v1%2Fpassword", "POST /api/vault/v1%2fpassword/details", "POST /api/vault/%2e%2e/details",
		"POST /api/vault/v1%252Fpassword/details", "POST /api/vault/v1%3Bx/details", "POST /api/vault/v1%5Cpassword/details",
		"POST /api/vault/v1/%70assword", "POST /API/messages", "DELETE /api/state", "PUT /api/channel-settings/whatsapp",
		"GET /api/apps/connect/icon", "POST /api/apps/connect/connect", "HEAD /api/state", "OPTIONS /api/state",
	} {
		method, path, _ := strings.Cut(line, " ")
		if res, _ := ask(t, front, method, path, key, ""); res.StatusCode != 403 {
			t.Errorf("%s: %d", line, res.StatusCode)
		}
	}
	if res, _ := ask(t, front, "GET", "/api/events", key, "", "Connection", "Upgrade", "Upgrade", "websocket"); res.StatusCode != 403 {
		t.Errorf("upgrade: %d", res.StatusCode)
	}
	if len(*log) != 0 {
		t.Errorf("nod saw %+v", *log)
	}
}

func TestEscapedNamesArriveAsTheyWereSent(t *testing.T) {
	_, front, log := setUp(t, nil)
	_, key := pairPhone(t, front)
	path := "/api/memory/notes/people/z%C3%BCge%20und*mehr"
	if res, _ := ask(t, front, "PATCH", path, key, "{}"); res.StatusCode != 200 || (*log)[0].uri != path {
		t.Errorf("%d %+v", res.StatusCode, *log)
	}
}

func TestARevokedPhoneIsOutAtOnceAndItsStreamEnds(t *testing.T) {
	s, front, _ := setUp(t, func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/api/events" {
			return
		}
		io.WriteString(w, "event: hello\n")
		w.(http.Flusher).Flush()
		<-r.Context().Done()
	})
	id, key := pairPhone(t, front)
	_, other := pairPhone(t, front)
	r, _ := http.NewRequest("GET", front.URL+"/api/events", nil)
	r.Header.Set("Authorization", "Bearer "+key)
	res, err := http.DefaultClient.Do(r)
	if err != nil {
		t.Fatal(err)
	}
	defer res.Body.Close()
	lines := bufio.NewReader(res.Body)
	if line, err := lines.ReadString('\n'); err != nil || line != "event: hello\n" {
		t.Fatalf("the first line did not come at once: %q %v", line, err)
	}
	s.closeRevoked()
	if err := revoke(s, id); err != nil {
		t.Fatal(err)
	}
	if res, _ := ask(t, front, "GET", "/api/state", key, ""); res.StatusCode != 401 {
		t.Errorf("revoked: %d", res.StatusCode)
	}
	ended := make(chan struct{})
	go func() { io.Copy(io.Discard, lines); close(ended) }()
	s.closeRevoked()
	select {
	case <-ended:
	case <-time.After(5 * time.Second):
		t.Error("the stream stayed open")
	}
	if res, _ := ask(t, front, "GET", "/api/state", other, ""); res.StatusCode != 200 {
		t.Errorf("the other phone: %d", res.StatusCode)
	}
	if revoke(s, id) == nil {
		t.Error("an unknown id was revoked")
	}
}

func TestAPhoneCanUnpairItself(t *testing.T) {
	s, front, _ := setUp(t, nil)
	_, key := pairPhone(t, front)
	if res, _ := ask(t, front, "POST", "/unpair", key, ""); res.StatusCode != 204 {
		t.Errorf("%d", res.StatusCode)
	}
	if d, _ := s.devices(); len(d) != 0 {
		t.Errorf("%d devices", len(d))
	}
}

func TestNodRefusingTheDoorDoesNotSignThePhoneOut(t *testing.T) {
	_, front, _ := setUp(t, func(w http.ResponseWriter, _ *http.Request) { w.WriteHeader(401) })
	_, key := pairPhone(t, front)
	if res, _ := ask(t, front, "GET", "/api/state", key, ""); res.StatusCode != 502 {
		t.Errorf("%d", res.StatusCode)
	}
}

func TestABrokenDeviceFileLetsNobodyIn(t *testing.T) {
	s, front, log := setUp(t, nil)
	_, key := pairPhone(t, front)
	if err := os.WriteFile(s.file(), []byte("["), 0o600); err != nil {
		t.Fatal(err)
	}
	if res, _ := ask(t, front, "GET", "/api/state", key, ""); res.StatusCode != 503 || len(*log) != 0 {
		t.Errorf("%d %+v", res.StatusCode, *log)
	}
}

func TestTheNumberOfPhonesIsLimited(t *testing.T) {
	_, front, _ := setUp(t, nil)
	for range maxDevices {
		pairPhone(t, front)
	}
	if res, _ := ask(t, front, "POST", "/pair", nodToken, `{"name":"x"}`); res.StatusCode != 409 {
		t.Errorf("%d", res.StatusCode)
	}
}

var variable = regexp.MustCompile(`:[A-Za-z]+`)

// nodRoute gives the route that Nod picks: of all that match, the one with a fixed part earliest.
func nodRoute(all []route, method, path string) string {
	parts, best := strings.Split(path, "/"), []string(nil)
	for _, r := range all {
		if r.method != method || len(r.parts) != len(parts) {
			continue
		}
		fits := true
		for i, want := range r.parts {
			fits = fits && (want == parts[i] || strings.HasPrefix(want, ":"))
		}
		if !fits {
			continue
		}
		if best != nil {
			for i := range parts {
				if a, b := r.parts[i][:min(1, len(r.parts[i]))] == ":", best[i][:min(1, len(best[i]))] == ":"; a != b {
					if b {
						best = r.parts
					}
					break
				}
			}
			continue
		}
		best = r.parts
	}
	return strings.Join(best, "/")
}

// Every path that the door lets through has to reach the route in Nod that the door means, whatever
// word stands in a variable part.
func TestNodReadsEveryAllowedPathAsTheDoorDoes(t *testing.T) {
	raw, err := os.ReadFile("testdata/nod-routes.txt")
	if err != nil {
		t.Fatal(err)
	}
	all := parseRoutes(regexp.MustCompile(`(?m)^#.*$`).ReplaceAllString(string(raw), ""))
	words := []string{"x"}
	for _, r := range all {
		for _, p := range r.parts {
			if p != "" && p[0] != ':' && !slices.Contains(words, p) {
				words = append(words, p)
			}
		}
	}
	tried := 0
	for _, r := range routes {
		plain := variable.ReplaceAllString(r.template, "x")
		meant := nodRoute(all, r.method, plain)
		if meant == "" {
			t.Errorf("nod has no %s %s", r.method, r.template)
		}
		paths := []string{""}
		for i, p := range r.parts {
			var longer []string
			for _, start := range paths {
				if i > 0 {
					start += "/"
				}
				if !strings.HasPrefix(p, ":") {
					longer = append(longer, start+p)
					continue
				}
				for _, w := range words {
					longer = append(longer, start+w)
				}
			}
			paths = longer
		}
		for _, path := range paths {
			template := find(r.method, path)
			if template == "" {
				continue
			}
			tried++
			// A fixed route of the list may win here too. Then that is the one to compare with.
			own := nodRoute(all, r.method, variable.ReplaceAllString(template, "x"))
			if got := nodRoute(all, r.method, path); got != own {
				t.Errorf("%s %s: the door means %s, nod takes %s", r.method, path, own, got)
			}
		}
	}
	if tried < 1000 {
		t.Errorf("only %d paths tried", tried)
	}
}

func TestOnePhoneCannotUseUpTheDoor(t *testing.T) {
	s, front, _ := setUp(t, nil)
	id, key := pairPhone(t, front)
	_, other := pairPhone(t, front)
	var ends []func()
	for range maxOpenEach {
		_, done, ok := s.watch(t.Context(), id)
		if !ok {
			t.Fatal("refused too early")
		}
		ends = append(ends, done)
	}
	if res, _ := ask(t, front, "GET", "/api/state", key, ""); res.StatusCode != 429 {
		t.Errorf("one too many: %d", res.StatusCode)
	}
	if res, _ := ask(t, front, "GET", "/api/state", other, ""); res.StatusCode != 200 {
		t.Errorf("the other phone: %d", res.StatusCode)
	}
	ends[0]()
	if res, _ := ask(t, front, "GET", "/api/state", key, ""); res.StatusCode != 200 {
		t.Errorf("after one ended: %d", res.StatusCode)
	}
}
