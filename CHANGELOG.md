# Changes

What each release of the app brings for the person who uses it. The door is named where it changed.

## 0.21.0 (code 22)

- Choosing a model has a search and a button for each provider, everywhere a model can be chosen: for Nod, scheduled work, backups, agents, schedules and tasks. The search takes names, IDs and providers, and "gpt5" finds "GPT-5".
- The provider's name stays in view while its models scroll by.
- The list of providers for a new key can be searched.
- Notifications that come without the text although it is chosen: the notification settings now name the app that may read notifications on the phone, which is why the text is left out, and let you show it anyway. An app that gets this access later brings the protection back. They also say when Android hides the text on the lock screen.

## 0.20.0 (code 21)

- The app is now called Watchtide. The watch is the part of a crew that stays awake while the others sleep. It installs over the old version, and nothing has to be set up again.
- A new icon, an open eye above a wave, also for themed icons and on the welcome, lock and About pages.
- The public source is named Watchtide too. Links to the old address still lead there.

## 0.19.0 (code 20)

New
- Works with Nod 0.11.4.
- About tells what is new and links to the source. The hint about a newer version has a button that opens the page with the download.
- An Anthropic key that belongs to several workspaces can be added. The app shows them, or takes the id of one when Nod cannot list them.
- An app with an address of its own, such as n8n, and any other app Nod signs in to, also takes a client ID made by hand. The redirect address for it is shown.

Fixed
- A message, voice message, quick reply or answer from before the chat was cleared on another device no longer ends up in the fresh chat. The app says so and asks before it sends it again. This also holds for words written while the app still shows the chats stored on the phone.
- A question you answered while notifications were off no longer shows up later as a new message.
- A half-written answer no longer stays in a chat that was cleared.
- Approvals and questions that arrived while Android did not allow notifications are shown as soon as it does and the app is opened.
- A second voice message pauses the first. Recording pauses both, and playing or reading aloud pauses a recording, so it does not end up in your voice message.
- Models that speak themselves are no longer offered for helpers, schedules, tasks and backups, where Nod refuses them. A new helper no longer starts on one either.
- A file you sent no longer has a delete button, because Nod cannot delete it. It always ended in an error.

Door: no change to the program. Its README now begins with giving Nod an address in the tailnet and covers servers with an ARM processor.

## 0.18.0 (code 19)

New
- The app has a name of its own: Dackel, after the Wackeldackel, the nodding dachshund in the back window of German cars. "Nod" now always means the agent on your server. It installs over the old version, and nothing has to be set up again.
- A new icon, also for themed icons, and the dachshund on the welcome, lock and About pages.
- The source is public. About says more exactly whom the app talks to.

Safer, after an audit of the whole app
- The confirming button of a dialog, reactions, "Run now", the pause switch of a schedule and "Try again" count a tap only after they have stood still for a moment, as approvals already did.
- Pictures from Nod and previews of text files are never written to the phone's storage, not even for a moment.
- What you copied in the app leaves the clipboard when the app locks or signs out, or when you next open it. A key or password you pasted through the menu of a field leaves it when you leave the page.
- "Send anyway" sends an older message as a plain message, no longer as the answer to a question. While only stored chats are shown, nothing is sent again.
- Hidden characters are now visible in cards, previews, notifications and text files too.
- The link sheet says that a link opens in your browser, where you may be signed in. It no longer calls public IPv6 addresses your own network.
- `/clear` behind an invisible character no longer slips past the question in quick reply.
- A broken or hostile answer from the server is far less able to freeze or crash the app.

Fixed
- The setting for the text in notifications said it also shows on the lock screen. It does so only if you allow it in Android.

Door: the script that hands Nod's token to the door no longer writes through a link that the door's own account could plant. Copy `deploy/nod-door-token` over the old one. The program did not change.

## 0.17.0 (code 18)

New
- A timeline while an answer is read aloud: it shows how far the reading is and about how long it still takes. Drag it to go to another place.
- Tap a sentence of the answer being read to go on from there. The passage you hear is marked in the text.
- With a speech service on the internet, going back in an answer does not cost anything again.

Door: no change.

## 0.16.0 (code 17)

New
- Answers can be read aloud by a speech service on the internet: OpenRouter, ElevenLabs, MiniMax, Mistral or a server of your own, with your own key. Settings, "Read aloud". The phone's own voice stays the default. The text of an answer you have read goes to the service you chose.
- The reading speed has eight steps from 0.6 to 2. You can change it while an answer or a voice message plays.
- A chat with unread answers opens at the beginning of the first one, under a line "New from here", also when you come back to the app. Settings, "Home screen", "Start at the first unread answer" turns it off.
- The arrow to the end of a chat also shows inside a long answer.

Changed
- An answer counts as read once it was on the screen, not when the chat opens.

Door: no change.

## 0.15.0 (code 16)

New
- Talk hands-free: you speak, a pause sends it, the phone reads Nod's answer aloud and listens again. It ends when Nod needs a decision on the screen, and when you leave the chat or the app.
- The phone's assistant button can open a voice message to Nod, once Nod is chosen as the digital assistant.
- Follow a task in a silent notification with its current step and a stop button.
- Share an answer or a file with another app, and attach files that already are in Nod.
- Mail addresses, phone numbers, places and dates open the mail, phone, maps and calendar app. You save, send or call there yourself.
- Skills can be confirmed, changed and set back to an earlier version. Tasks can be renamed and get a model of their own, and show the commands Nod ran and why they stopped.
- The player of a voice message can be moved to any place.

Door: new routes for a task's name, model and commands, and for changing, restoring and confirming a skill.

## 0.14.0 (code 15)

New
- Pages for a task with its steps, for work Nod prepared by itself, and for Nod's own behaviour: quiet hours, time zone, spoken replies.
- Cards, reactions, search, links to Nod's own pages and model failures as in Nod 0.11.3.
- Text files open inside the app. The app says when a newer version is out.
- Notifications also for helpers and tasks, grouped by chat, quiet during Nod's quiet hours, and gone once answered elsewhere.
- One line without content on the lock screen when something came, and a warning before the Tailscale sign-in runs out.
- Reading aloud: a speaker under the newest answer, and a settings page for the speech service, a German and an English voice, and the speed. Nod's own voice for its voice messages is chosen under "Nod's behaviour".
- Answers show which message they reply to.

Safer and steadier
- A message whose answer got lost is looked up before you send it again. Nothing is sent a second time by itself.
- A new address or token counts only once Nod has answered to it. Signing out removes what the phone kept.
- Every 15 minutes the phone checks that instant notifications still run, and starts them again.
- Card numbers and security codes are never stored as a draft or as a waiting message.
- Unsent files are named after Android ended the app.
- Less data and fewer checks while the screen is off.
- `/clear` and deleting an unsent recording ask first. A quick reply to a chat that was reset meanwhile shows the new one before you send again.
- Hidden characters in answers show up as markers. A recording can be paused, and a longer one is deleted only after a yes. Helper questions can be dismissed from Nod's chat.
- While Nod works, the chat reloads at most every two seconds. What you tap still goes at once.
- The app says when too much waits to be sent, instead of piling up more, and `/clear` works only in Nod's own chat.
- The browser view says when typed text did not arrive, and keeps its last picture through a short interruption.

Door: new routes for task pages, prepared work and the app version, preferences without fields the phone does not need, the choice of Nod's voice, packed answers.

## 0.13.0 (code 14)

- Steps behind an answer, helpers, schedules from tasks, a voice tile, an app lock guard on answers.

## 0.12.0 (code 13)

- The phone has a key of its own. Nod's token stays on the server, with `nod-door`.
