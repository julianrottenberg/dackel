# The optional Nod tag

`Tag this phone for Nod (tag:nod-app)` is off by default. When it is on, the in-app Tailscale node advertises `tag:nod-app` at sign-in. The node then carries that tag in the tailnet instead of staying an untagged device owned by the user.

The setting takes effect at the next node start. Changing it does not restart a running node. The Settings screen says `Applies after you sign in again` while the node runs.

The tag works only when the tailnet policy of the owner allows it. The owner adds the tag to `tagOwners`, for example:

```json
"tagOwners": {
  "tag:nod-app": ["ada@example.org"],
}
```

Until the policy allows the tag for this user, sign-in fails with the Tailscale message that the requested tags are invalid or not permitted. Settings shows that message and a button to turn the tag off. Turning it off returns the next start to the untagged node.

A tagged node is owned by the tag, not by a user. ACL rules written for the tag then apply to the phone.
