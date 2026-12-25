//go:build tools

package tsbridge

// Keeps gobind and what its output imports in go.mod and vendor/.
import (
	_ "golang.org/x/mobile/bind"
	_ "golang.org/x/mobile/bind/java"
	_ "golang.org/x/mobile/bind/seq"
	_ "golang.org/x/mobile/cmd/gobind"
)
