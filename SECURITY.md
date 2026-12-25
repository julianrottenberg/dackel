# Security

Please report a vulnerability privately, through "Report a vulnerability" on the Security tab of
this repository. Don't open an issue for it. This is a hobby project, so an answer can take a
while. Only the newest release gets fixes.

A problem in Nod itself belongs to [Nod](https://github.com/n8n-io/nod/security).

## What the app protects

- The phone's key, or Nod's token where there is no door, is encrypted with a key in Android
  Keystore. The app is left out of backups.
- With `door/` on the server, a phone holds a key that works for a fixed list of routes and can be
  revoked by itself. The server keeps only hashes of these keys.
- The connection goes through your tailnet with TLS on top. The app takes `*.ts.net` addresses
  over https only and follows no redirects.
- An approval or an answer to a question leaves the phone only after a tap. So does a message,
  except while you talk hands-free, where a pause in your speech sends it. Nothing is sent twice
  by itself.

## What it does not protect

- Who controls Nod's server controls everything Nod does.
- An unlocked phone in someone else's hands, if the app lock is off.
- Nod reads mail and web pages, and their text can try to steer it. Read what an approval says.

The code was reviewed for security by several AI models. No person has audited it.
