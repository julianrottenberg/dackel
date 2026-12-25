# The rules that comments in the code name

Comments cite short ids such as `ACT-10`. They come from the threat model this app was built
against, a long private document. This page says what each id stands for. The code and its tests
are what counts.

| Id | What it is about |
|---|---|
| ACT-1 | The app lock: when it closes, and that every way into the app goes through it |
| ACT-2 | What each kind of action needs before it goes to Nod |
| ACT-5 | What notifications show, above all on a locked screen |
| ACT-6 | Replying and deciding from a notification happens in a small window behind the app lock |
| ACT-8 | Other taps that make the server act: passing a question on, reactions, schedules |
| ACT-9 | Card numbers and security codes are never kept as a draft or a waiting message |
| ACT-10 | Messages that wait: nothing is sent a second time by itself |
| ACT-11 | A plain message that Nod could take as the answer to an open question |
| ACT-12 | Buttons that decide something ignore taps for a moment after they appear |
| ACT-13 | A draft's "Send it" |
| APP-1 | Which components other apps can start, and that nothing they send is trusted |
| APP-2 | Pending intents are explicit, immutable and point at components of this app |
| APP-3 | What the share sheet takes, and where shared files wait |
| APP-4 | Nothing may lie over the app while you tap |
| APP-5 | Copied text is marked as sensitive and loses invisible characters |
| APP-7 | The keyboard does not learn from what you type here |
| CON-2 | Links: which ones open, and what you see before they do |
| CON-4 | Pictures load from Nod only |
| CON-5 | Cards in answers: how much of them is drawn |
| CON-6 | Files: names from the server are never paths, and shared files are lent for a short time |
| CON-6a | Photos: the camera app may write one picture and nothing else |
| DAT-1 | Where the app keeps data on the phone |
| DAT-2 | Stored data is encrypted with a key from Android Keystore |
| DAT-3 | No backups and no transfer to another phone |
| DAT-4 | Screenshots and the list of recent apps |
| DAT-8 | Logs hold no content |
| DAT-9 | "Keep chats on this phone" and what happens when it is turned off |
| GATE-13 | The door, `door/`: a key per phone in place of Nod's token |
| GATE-8 | Checks of a new Nod release against a throwaway copy, see `tools/test-nod/` |
| KEY-6 | Keys and passwords you type or paste into the app |
| NET-2 to NET-11 | The Tailscale node inside the app and the local proxy in front of it |
| NET-15 | HTTP clients: no redirects, no repeats by themselves, and which of them may leave the tailnet |
| NET-16 | Which server addresses the app takes |
| PRV-1 | Who learns what |
| RES-1, RES-2, RES-7, RES-10 | The event stream, reloads, the background connection and its watchdog |
| SUP-1 | Dependencies: few sources, pinned, checked and vendored |
| SUP-2 | Release builds: pinned tools, and what must be in the APK |
| SUP-6 | CI holds no secrets, and builds without network after its downloads |
