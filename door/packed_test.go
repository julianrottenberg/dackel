package main

import (
	"compress/gzip"
	"io"
	"net/http"
	"testing"
)

// The door hands a packed answer on as it is, except for the one it has to read itself.
func TestPackedAnswersPassAndPreferencesComePlain(t *testing.T) {
	var asked []string
	_, front, _ := setUp(t, func(w http.ResponseWriter, r *http.Request) {
		asked = append(asked, r.Header.Get("Accept-Encoding"))
		w.Header().Set("Content-Type", "application/json")
		if r.Header.Get("Accept-Encoding") == "gzip" {
			w.Header().Set("Content-Encoding", "gzip")
			out := gzip.NewWriter(w)
			io.WriteString(out, `{"messages":[]}`)
			out.Close()
			return
		}
		io.WriteString(w, `{"quietStart":"22:00","rules":"secret"}`)
	})
	_, key := pairPhone(t, front)
	req, _ := http.NewRequest("GET", front.URL+"/api/state", nil)
	req.Header.Set("Authorization", "Bearer "+key)
	req.Header.Set("Accept-Encoding", "gzip")
	res, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer res.Body.Close()
	if res.Header.Get("Content-Encoding") != "gzip" {
		t.Fatal("the phone cannot tell that the answer is packed")
	}
	in, err := gzip.NewReader(res.Body)
	if err != nil {
		t.Fatal(err)
	}
	if text, _ := io.ReadAll(in); string(text) != `{"messages":[]}` {
		t.Fatalf("got %q", text)
	}
	if _, text := ask(t, front, "GET", "/api/preferences", key, "", "Accept-Encoding", "gzip"); text != `{"quietStart":"22:00"}` {
		t.Fatalf("preferences: %q", text)
	}
	if len(asked) != 2 || asked[1] == "gzip" {
		t.Fatalf("Nod was asked with %q", asked)
	}
}
