package main

import (
	"crypto/subtle"
	"encoding/json"
	"errors"
	"io"
	"log"
	"net/http"
	"net/http/httputil"
	"net/url"
	"strings"
	"time"
)

// door is what a phone reaches instead of Nod. It knows each phone by a key of its own, lets through
// the routes in routes.go and puts Nod's token on them.
type door struct {
	store *store
	token string
	proxy *httputil.ReverseProxy
}

// The headers that go on to Nod and back. Everything else stays here: a phone cannot send a cookie,
// an origin or a second sign-in along.
var (
	toNod   = []string{"Accept", "Content-Type", "Range", "If-None-Match", "If-Modified-Since", "Accept-Encoding"}
	toPhone = []string{
		"Content-Type", "Content-Encoding", "Content-Length", "Content-Disposition", "Content-Range", "Accept-Ranges",
		"Etag", "Last-Modified", "Cache-Control", "Location", "Retry-After", "X-Content-Type-Options",
	}
)

func newDoor(s *store, nod *url.URL, nodHost, token string) *door {
	transport := &http.Transport{
		Proxy:                 nil,
		DisableCompression:    true,
		MaxIdleConnsPerHost:   8,
		IdleConnTimeout:       30 * time.Second,
		ResponseHeaderTimeout: 5 * time.Minute,
	}
	return &door{store: s, token: token, proxy: &httputil.ReverseProxy{
		Transport:     transport,
		FlushInterval: -1,
		ErrorLog:      log.New(io.Discard, "", 0),
		Rewrite: func(r *httputil.ProxyRequest) {
			r.Out.URL.Scheme, r.Out.URL.Host, r.Out.Host = nod.Scheme, nod.Host, nodHost
			r.Out.URL.RawQuery = r.In.URL.RawQuery
			r.Out.Header = pick(r.In.Header, toNod)
			r.Out.Header.Set("Authorization", "Bearer "+token)
			r.Out.Header.Set("User-Agent", "nod-door")
			r.Out.Trailer = nil
			if r.In.URL.Path == preferencesPath {
				// The answer is read and cut down here, so it has to come whole.
				r.Out.URL.RawQuery = ""
				for _, name := range []string{"Range", "If-None-Match", "If-Modified-Since", "Accept-Encoding"} {
					r.Out.Header.Del(name)
				}
			}
		},
		ModifyResponse: func(r *http.Response) error {
			// Nod refusing the door's own token is not the phone's fault. A 401 would sign it out.
			if r.StatusCode == http.StatusUnauthorized {
				return errors.New("nod refused the door's token")
			}
			r.Header = pick(r.Header, toPhone)
			r.Trailer = nil
			if r.Request.URL.Path == preferencesPath {
				return onlyThePhonesFields(r)
			}
			return nil
		},
		ErrorHandler: func(w http.ResponseWriter, r *http.Request, err error) {
			if r.Context().Err() == nil {
				log.Printf("nod does not answer: %v", err)
			}
			say(w, http.StatusBadGateway, "nod_unreachable", "Nod is not answering.")
		},
	}}
}

func pick(from http.Header, names []string) http.Header {
	out := http.Header{}
	for _, name := range names {
		if v := from.Values(name); len(v) > 0 {
			out[name] = v
		}
	}
	return out
}

func (d *door) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Cache-Control", "no-store")
	path := r.URL.EscapedPath()
	key, _ := strings.CutPrefix(r.Header.Get("Authorization"), "Bearer ")
	if r.Method == http.MethodPost && path == "/pair" {
		d.pair(w, r, key)
		return
	}
	who, ok, err := d.store.byKey(key)
	if err != nil {
		log.Printf("the device file: %v", err)
		say(w, http.StatusServiceUnavailable, "phones_unreadable", "The door cannot read its list of phones.")
		return
	}
	if !ok {
		say(w, http.StatusUnauthorized, "unpaired", "This phone is not paired.")
		return
	}
	ctx, done, ok := d.store.watch(r.Context(), who.ID)
	if !ok {
		say(w, http.StatusTooManyRequests, "busy", "Too many requests at once.")
		return
	}
	defer done()
	if r.Method == http.MethodPost && path == "/unpair" {
		if _, err := d.store.remove(who.ID); err != nil {
			log.Printf("the device file: %v", err)
			say(w, http.StatusServiceUnavailable, "phones_unchangeable", "The door cannot change its list of phones.")
			return
		}
		log.Printf("%s: unpaired by the phone", who.ID)
		w.WriteHeader(http.StatusNoContent)
		return
	}
	if r.Method == http.MethodGet && path == "/app-version" {
		d.appVersion(w)
		return
	}
	template := find(r.Method, path)
	if template == "" || r.Header.Get("Upgrade") != "" {
		// The path itself may hold words of the owner's, so the log does not get it.
		log.Printf("%s: refused a %q request that is not on the list", who.ID, r.Method)
		say(w, http.StatusForbidden, "not_allowed", "The phone may not do this.")
		return
	}
	if r.Method == http.MethodPatch && template == preferencesPath {
		if err := takeChange(w, r); err != nil {
			say(w, http.StatusBadRequest, "bad_change", "The phone may not change that.")
			return
		}
	}
	if r.Method != http.MethodGet {
		log.Printf("%s: %s %s", who.ID, r.Method, template)
	}
	w.Header().Del("Cache-Control")
	d.proxy.ServeHTTP(w, r.WithContext(ctx))
}

// pair swaps Nod's token, which the phone holds this once, for a key of the phone's own.
func (d *door) pair(w http.ResponseWriter, r *http.Request, token string) {
	if subtle.ConstantTimeCompare([]byte(token), []byte(d.token)) != 1 {
		say(w, http.StatusUnauthorized, "not_nod_token", "This is not Nod's token.")
		return
	}
	var body struct {
		Name string `json:"name"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1024)).Decode(&body); err != nil {
		say(w, http.StatusBadRequest, "name_missing", "The name of the phone is missing.")
		return
	}
	who, key, err := d.store.add(cleanName(body.Name), time.Now())
	if errors.Is(err, errTooMany) {
		say(w, http.StatusConflict, "too_many_phones", "Too many phones are paired.")
		return
	}
	if err != nil {
		log.Printf("the device file: %v", err)
		say(w, http.StatusServiceUnavailable, "phones_unchangeable", "The door cannot change its list of phones.")
		return
	}
	log.Printf("%s: paired as %q", who.ID, who.Name)
	answer(w, http.StatusOK, map[string]string{"id": who.ID, "key": key})
}

func cleanName(raw string) string {
	name := strings.Map(func(r rune) rune {
		if r < ' ' || r == 0x7f || r == '\u2028' || r == '\u2029' {
			return -1
		}
		return r
	}, strings.TrimSpace(raw))
	if runes := []rune(name); len(runes) > 60 {
		name = string(runes[:60])
	}
	if name == "" {
		return "phone"
	}
	return name
}

// say answers with an error of the door's own. The code stays when the words change.
func say(w http.ResponseWriter, status int, code, text string) {
	answer(w, status, map[string]string{"error": text, "code": code})
}

func answer(w http.ResponseWriter, status int, body map[string]string) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	json.NewEncoder(w).Encode(body)
}
