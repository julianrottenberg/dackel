//go:build !android

package tsbridge

// findNetwork has nothing to do where Go can list the interfaces itself. Tests replace it.
var findNetwork = func() error { return nil }
