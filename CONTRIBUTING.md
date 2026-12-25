# Contributing

Issues with steps to reproduce are the most useful thing. Leave out your tailnet's name, your
server's address, tokens and the text of your chats.

This repository is a copy of a private one, with one commit per release. A pull request is not
merged here. If a change is taken, it arrives with the next release and names you as co-author.
Open an issue first for anything bigger than a small fix.

- Tests come with the change: `./gradlew --offline testDebugUnitTest lintDebug`, and
  `go test ./...` in `door/`.
- What people read in the app exists in English and German.
- Test data uses made-up people, `example.org` and `example.ts.net`.
- A new dependency needs a good reason. Checksums and lock files are strict on purpose.
