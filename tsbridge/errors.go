package tsbridge

import "errors"

// The errors Kotlin sees (NET-2). It tells them apart by their text, so every exported
// function returns one of these as it is, without detail.
var (
	// The node has no valid sign-in. It stays up, and LoginURL says where to sign in.
	errNeedsLogin = errors.New("needs-login")
	// The state file is there, but this key does not decrypt it (NET-4).
	errStateUnreadable = errors.New("state-unreadable")
	// The phone has no route to any network.
	errNoNetwork = errors.New("no-network")
	errTimeout   = errors.New("timeout")
	errInternal  = errors.New("internal")
	// The control server refused the requested tag. Status carries its message.
	errTagsRefused = errors.New("tags-refused")
)
