package main

import (
	"bytes"
	"encoding/json"
	"errors"
	"io"
	"mime"
	"net/http"
	"regexp"
	"strconv"
	"unicode/utf8"
)

// Nod keeps its standing rules in the same record as the hours in which it stays quiet. The rules steer
// what Nod does, so a phone may neither read nor write them: both directions pass an allowlist here.

const (
	preferencesPath = "/api/preferences"
	maxChange       = 4 << 10
	maxAnswer       = 64 << 10
)

var (
	dayTime = regexp.MustCompile(`^([01][0-9]|2[0-3]):[0-5][0-9]$`)
	voice   = regexp.MustCompile(`^(local|kokoro|openai|elevenlabs|elevenlabs-direct):[A-Za-z0-9_-]{1,64}$`)
	zone    = regexp.MustCompile(`^[A-Za-z][A-Za-z0-9_+/-]{0,63}$`)
)

func isBool(v any) bool      { _, ok := v.(bool); return ok }
func isDayTime(v any) bool   { s, ok := v.(string); return ok && dayTime.MatchString(s) }
func isZone(v any) bool      { s, ok := v.(string); return v == nil || ok && zone.MatchString(s) }
func isVoice(v any) bool     { s, ok := v.(string); return v == nil || ok && voice.MatchString(s) }
func isSpeechWay(v any) bool { return v == "auto" || v == "voice" || v == "always" || v == "never" }

// preferenceFields is all a phone sees and changes of Nod's preferences, with the values each may take.
var preferenceFields = map[string]func(any) bool{
	"quietHoursEnabled": isBool,
	"quietStart":        isDayTime,
	"quietEnd":          isDayTime,
	"timeZone":          isZone,
	"proactivePaused":   isBool,
	"speechReply":       isSpeechWay,
	"speechVoice":       isVoice,
}

var errBadChange = errors.New("not a change the phone may make")

// checkedChange reads the phone's body word by word and writes a body of the door's own from what it
// found. Nod never gets the phone's bytes, so no difference between two JSON readers can matter.
func checkedChange(raw []byte) ([]byte, error) {
	if !utf8.Valid(raw) {
		return nil, errBadChange
	}
	words := json.NewDecoder(bytes.NewReader(raw))
	if open, err := words.Token(); err != nil || open != json.Delim('{') {
		return nil, errBadChange
	}
	change := map[string]any{}
	for words.More() {
		word, err := words.Token()
		name, _ := word.(string)
		fits := preferenceFields[name]
		if _, twice := change[name]; err != nil || fits == nil || twice {
			return nil, errBadChange
		}
		value, err := words.Token()
		if err != nil || !fits(value) {
			return nil, errBadChange
		}
		change[name] = value
	}
	if end, err := words.Token(); err != nil || end != json.Delim('}') || len(change) == 0 {
		return nil, errBadChange
	}
	if _, err := words.Token(); err != io.EOF {
		return nil, errBadChange
	}
	return json.Marshal(change)
}

// takeChange puts the door's own body in place of the phone's.
func takeChange(w http.ResponseWriter, r *http.Request) error {
	kind, params, err := mime.ParseMediaType(r.Header.Get("Content-Type"))
	if err != nil || kind != "application/json" || len(params) > 1 || len(params) == 1 && params["charset"] != "utf-8" {
		return errBadChange
	}
	raw, err := io.ReadAll(http.MaxBytesReader(w, r.Body, maxChange))
	if err != nil {
		return errBadChange
	}
	body, err := checkedChange(raw)
	if err != nil {
		return err
	}
	r.Body, r.ContentLength = io.NopCloser(bytes.NewReader(body)), int64(len(body))
	r.Header.Set("Content-Type", "application/json")
	return nil
}

// onlyThePhonesFields rewrites Nod's answer. What cannot be read is not passed on at all.
func onlyThePhonesFields(r *http.Response) error {
	if r.StatusCode < 200 || r.StatusCode > 299 {
		return nil
	}
	raw, err := io.ReadAll(io.LimitReader(r.Body, maxAnswer+1))
	r.Body.Close()
	var all map[string]json.RawMessage
	if err != nil || len(raw) > maxAnswer || json.Unmarshal(raw, &all) != nil || all == nil {
		return errors.New("nod's preferences could not be read")
	}
	kept := map[string]json.RawMessage{}
	for name := range preferenceFields {
		if v, ok := all[name]; ok {
			kept[name] = v
		}
	}
	body, err := json.Marshal(kept)
	if err != nil {
		return err
	}
	r.Body, r.ContentLength = io.NopCloser(bytes.NewReader(body)), int64(len(body))
	r.Header.Set("Content-Type", "application/json")
	r.Header.Set("Content-Length", strconv.Itoa(len(body)))
	r.Header.Del("Etag")
	r.Header.Del("Last-Modified")
	return nil
}
