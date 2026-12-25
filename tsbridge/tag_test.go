package tsbridge

import (
	"encoding/json"
	"slices"
	"testing"
)

// The tag is off unless the owner turns it on.
func TestTagsForNod(t *testing.T) {
	if got := tagsForNod(false); len(got) != 0 {
		t.Errorf("tagsForNod(false) = %v, want none", got)
	}
	if got := tagsForNod(true); !slices.Equal(got, []string{"tag:nod-app"}) {
		t.Errorf("tagsForNod(true) = %v, want [tag:nod-app]", got)
	}
}

func TestNewServerTagsForNod(t *testing.T) {
	c := goodSettings()
	if s := newServer(c, nil); len(s.AdvertiseTags) != 0 {
		t.Errorf("default tags %v, want none", s.AdvertiseTags)
	}
	c.TagForNod = true
	if s := newServer(c, nil); !slices.Equal(s.AdvertiseTags, []string{"tag:nod-app"}) {
		t.Errorf("tags %v, want [tag:nod-app]", s.AdvertiseTags)
	}
}

func TestTagRefused(t *testing.T) {
	if !tagRefused("requested tags [tag:nod-app] are invalid or not permitted") {
		t.Error("a refused tag is not recognised")
	}
	if !tagRefused("requested tags [tag:nod-app, tag:other] are invalid or not permitted") {
		t.Error("several refused tags are not recognised")
	}
	for _, message := range []string{
		"invalid authkey",
		"node registration rate limited",
		"",
	} {
		if tagRefused(message) {
			t.Errorf("%q counts as a refused tag", message)
		}
	}
}

func TestStatusCarriesTagError(t *testing.T) {
	n := new(node)
	var plain map[string]any
	if err := json.Unmarshal([]byte(n.status()), &plain); err != nil {
		t.Fatal(err)
	}
	if _, ok := plain["errorMessage"]; ok {
		t.Errorf("errorMessage without a refusal: %v", plain["errorMessage"])
	}
	n.lastTagError = "requested tags [tag:nod-app] are invalid or not permitted"
	if err := json.Unmarshal([]byte(n.status()), &plain); err != nil {
		t.Fatal(err)
	}
	if got := plain["errorMessage"]; got != n.lastTagError {
		t.Errorf("errorMessage %v, want %q", got, n.lastTagError)
	}
}
