package main

import (
	"bytes"
	"encoding/json"
	"errors"
	"io"
	"io/fs"
	"log"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
)

// The newest app there is, so that a phone can say so. It is a number and a name and nothing else: no
// address, so the door cannot send a phone anywhere for it.
type appVersion struct {
	Code int    `json:"code"`
	Name string `json:"name"`
}

var versionName = regexp.MustCompile(`^[0-9A-Za-z][0-9A-Za-z.+-]{0,31}$`)

// Android refuses a version code above this.
const maxVersionCode = 2_100_000_000

func (v appVersion) valid() bool {
	return v.Code > 0 && v.Code <= maxVersionCode && versionName.MatchString(v.Name)
}

func (s *store) versionFile() string { return filepath.Join(s.dir, "app-version.json") }

func (s *store) appVersion() (appVersion, error) {
	var v appVersion
	raw, err := os.ReadFile(s.versionFile())
	if err != nil {
		return v, err
	}
	d := json.NewDecoder(bytes.NewReader(raw))
	d.DisallowUnknownFields()
	if err := d.Decode(&v); err != nil {
		return v, err
	}
	if _, err := d.Token(); err != io.EOF || !v.valid() {
		return v, errors.New("not a version")
	}
	return v, nil
}

func setAppVersion(s *store, code, name string) error {
	number, err := strconv.Atoi(code)
	v := appVersion{number, name}
	if err != nil || !v.valid() {
		return errors.New("use: nod-door app-version <code> <name>, such as 15 0.14.0")
	}
	raw, err := json.Marshal(v)
	if err != nil {
		return err
	}
	return s.replace(s.versionFile(), raw)
}

func (d *door) appVersion(w http.ResponseWriter) {
	v, err := d.store.appVersion()
	if err != nil {
		if !errors.Is(err, fs.ErrNotExist) {
			log.Printf("the app version file: %v", err)
		}
		say(w, http.StatusNotFound, "no_app_version", "No app version is known.")
		return
	}
	w.Header().Set("Content-Type", "application/json")
	json.NewEncoder(w).Encode(v)
}
