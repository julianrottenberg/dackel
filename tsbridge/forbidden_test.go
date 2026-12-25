package tsbridge

import (
	"go/ast"
	"go/parser"
	"go/token"
	"os"
	"slices"
	"strconv"
	"strings"
	"testing"
)

// What the package may import. Everything it does to the network goes through these, so
// that the test below sees it. HTTP clients and servers, other processes, system calls and
// packages of our own that the test does not read are all missing here.
var allowedImports = strings.Fields(`
	bufio bytes cmp context crypto/aes crypto/cipher crypto/rand crypto/subtle encoding/base64
	encoding/json errors fmt io io/fs log net net/netip net/textproto os path/filepath regexp
	slices strings sync sync/atomic time

	tailscale.com/client/local tailscale.com/envknob tailscale.com/feature/androidbin
	tailscale.com/hostinfo tailscale.com/ipn tailscale.com/ipn/ipnstate tailscale.com/net/netmon
	tailscale.com/tailcfg tailscale.com/tsnet tailscale.com/types/logger
`)

// What NET-2 and NET-11 rule out, found by name in the package's own files: any way to wait
// for connections, and any way to open one outside the tailnet. The one listener is the
// proxy's, on the loopback address (NET-9). The one dial is NetstackDialTCP.
func TestForbiddenCalls(t *testing.T) {
	allowed := []string{"Listener", "Dialer", "NetstackDialTCP"}
	forbidden := []string{"Loopback", "RegisterFallbackTCPHandler", "RunWebClient", "HTTPClient", "CapturePcap"}
	files, err := os.ReadDir(".")
	if err != nil {
		t.Fatal(err)
	}
	fset, seen := token.NewFileSet(), 0
	for _, file := range files {
		name := file.Name()
		if !strings.HasSuffix(name, ".go") || strings.HasSuffix(name, "_test.go") || name == "tools.go" {
			continue
		}
		seen++
		tree, err := parser.ParseFile(fset, name, nil, 0)
		if err != nil {
			t.Fatal(err)
		}
		for _, i := range tree.Imports {
			if path, _ := strconv.Unquote(i.Path.Value); !slices.Contains(allowedImports, path) {
				t.Errorf("%s imports %s", name, path)
			}
		}
		check := func(id *ast.Ident) {
			opens := strings.Contains(id.Name, "Listen") || strings.Contains(id.Name, "Dial")
			if slices.Contains(forbidden, id.Name) || opens && !slices.Contains(allowed, id.Name) {
				t.Errorf("%s: %s", fset.Position(id.Pos()), id.Name)
			}
		}
		proxyListen := map[ast.Node]bool{}
		ast.Inspect(tree, func(n ast.Node) bool {
			switch n := n.(type) {
			case *ast.CallExpr:
				if f, ok := n.Fun.(*ast.SelectorExpr); ok && name == "proxy.go" && isLoopbackListen(f, n.Args) {
					proxyListen[f] = true
				}
			case *ast.SelectorExpr:
				if !proxyListen[n] {
					check(n.Sel)
				}
				x, ok := n.X.(*ast.Ident)
				environment := ok && (x.Name == "envknob" || x.Name == "os" && strings.Contains(n.Sel.Name, "nv"))
				if environment && name != "quiet.go" {
					t.Errorf("%s: %s.%s outside quiet.go", fset.Position(n.Pos()), x.Name, n.Sel.Name)
				}
			case *ast.KeyValueExpr:
				if k, ok := n.Key.(*ast.Ident); ok {
					check(k)
				}
			}
			return true
		})
	}
	if seen < 6 {
		t.Errorf("only %d files read", seen)
	}
}

func isLoopbackListen(f *ast.SelectorExpr, args []ast.Expr) bool {
	x, ok := f.X.(*ast.Ident)
	if !ok || x.Name != "net" || f.Sel.Name != "Listen" || len(args) != 2 {
		return false
	}
	for i, want := range []string{`"tcp4"`, `"127.0.0.1:0"`} {
		if lit, ok := args[i].(*ast.BasicLit); !ok || lit.Value != want {
			return false
		}
	}
	return true
}
