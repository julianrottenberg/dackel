//go:build !tstest

package tsbridge

import (
	"go/ast"
	"go/build"
	"go/parser"
	"go/token"
	"os/exec"
	"path/filepath"
	"regexp"
	"slices"
	"strings"
	"testing"

	"tailscale.com/ipn"
)

// These run without the tag tstest, as a release is built.

func TestReleaseServer(t *testing.T) {
	// tsnet takes each of these from the environment when its field is empty.
	for _, name := range []string{"TS_CONTROL_URL", "TS_AUTHKEY", "TS_AUTH_KEY", "TS_CLIENT_SECRET", "TS_CLIENT_ID", "TS_ID_TOKEN", "TS_AUDIENCE"} {
		t.Setenv(name, "http://127.0.0.1:1")
	}
	s := newServer(goodSettings(), nil)
	if s.ControlURL != ipn.DefaultControlURL || s.ControlURL == "" {
		t.Errorf("control URL %q", s.ControlURL)
	}
	if s.AuthKey != "" || s.ClientSecret != "" || s.ClientID != "" || s.IDToken != "" {
		t.Error("a key without one in the config")
	}
	if s.UserLogf == nil || s.Logf != nil || s.RunWebClient || s.Ephemeral || s.Port != 0 || s.SystemDial != nil {
		t.Errorf("server fields: %+v", s)
	}
	if len(s.AdvertiseTags) != 0 || s.Hostname != goodSettings().Hostname || s.Dir != goodSettings().StateDir {
		t.Errorf("tags %v, name %q, folder %q", s.AdvertiseTags, s.Hostname, s.Dir)
	}
}

// The node starts with no tags.
func TestNewServerRequestsNoTags(t *testing.T) {
	if s := newServer(goodSettings(), nil); len(s.AdvertiseTags) != 0 {
		t.Errorf("tags %v, want none", s.AdvertiseTags)
	}
}

// Kotlin can call this and nothing else.
func TestExportedNames(t *testing.T) {
	ctx := build.Default
	ctx.GOOS, ctx.GOARCH, ctx.CgoEnabled = "android", "arm64", false
	pkg, err := ctx.ImportDir(".", 0)
	if err != nil {
		t.Fatal(err)
	}
	if !slices.Contains(pkg.GoFiles, "network_android.go") || slices.Contains(pkg.GoFiles, "seams_tstest.go") {
		t.Fatalf("not the files of a release: %v", pkg.GoFiles)
	}
	var got []string
	for _, name := range pkg.GoFiles {
		tree, err := parser.ParseFile(token.NewFileSet(), name, nil, 0)
		if err != nil {
			t.Fatal(err)
		}
		for _, decl := range tree.Decls {
			switch d := decl.(type) {
			case *ast.FuncDecl:
				if d.Recv == nil {
					got = append(got, d.Name.Name)
				} else if on := receiver(d); ast.IsExported(on) && d.Name.IsExported() {
					got = append(got, on+"."+d.Name.Name) // gobind binds these too
				}
			case *ast.GenDecl:
				for _, spec := range d.Specs {
					switch s := spec.(type) {
					case *ast.TypeSpec:
						got = append(got, s.Name.Name)
					case *ast.ValueSpec:
						for _, n := range s.Names {
							got = append(got, n.Name)
						}
					}
				}
			}
		}
	}
	got = slices.DeleteFunc(got, func(name string) bool { return !ast.IsExported(name) })
	slices.Sort(got)
	want := []string{
		"Config", "Counters", "LockStatus", "LoginURL", "Logout", "NetworkChanged", "NewConfig", "PinGate",
		"ProxyCredential", "ProxyEndpoint", "Start", "Status", "Stop",
	}
	if !slices.Equal(got, want) {
		t.Errorf("exported: %v, want %v", got, want)
	}
}

// receiver is the name of the type that a method belongs to.
func receiver(d *ast.FuncDecl) string {
	on := d.Recv.List[0].Type
	if star, ok := on.(*ast.StarExpr); ok {
		on = star.X
	}
	name, _ := on.(*ast.Ident)
	if name == nil {
		return ""
	}
	return name.Name
}

// No function or variable of a release build carries the name of a test switch.
func TestReleaseHasNoTestSwitch(t *testing.T) {
	omit, err := exec.Command("cat", "omit-tags.txt").Output()
	if err != nil {
		t.Fatal(err)
	}
	symbols := func(tags string) string {
		bin := filepath.Join(t.TempDir(), "probe")
		if out, err := exec.Command("go", "build", "-tags", tags, "-o", bin, "./testdata/probe").CombinedOutput(); err != nil {
			t.Fatalf("go build: %v\n%s", err, out)
		}
		out, err := exec.Command("go", "tool", "nm", bin).Output()
		if err != nil {
			t.Fatal(err)
		}
		return string(out)
	}
	tags := strings.TrimSpace(string(omit))
	testSwitch := regexp.MustCompile(`nodandroid/tsbridge\.\S*[tT]est\S*`)
	if found := testSwitch.FindAllString(symbols(tags), -1); found != nil {
		t.Errorf("in a release build: %v", found)
	}
	if testSwitch.FindString(symbols("tstest,"+tags)) == "" {
		t.Error("the check finds nothing in a test build either")
	}
}
