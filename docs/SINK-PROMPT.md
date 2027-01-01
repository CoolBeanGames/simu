# Prompt for the Claude that works on Sink (sink_m)

**Out of date since 2027-01-01 where it is about posts and rules:** posts, comments and likes of every app are in Sink Accounts now. The owner's
`PROMPT-SINK-MOVE-POSTS.md` and `accounts.rules.txt` are right. Until Sink has released its move, Simu writes each post to both places.

Paste everything below the line.

---

**Simu** (`com.simu.app`, the owner's emulation frontend, public code at https://github.com/CoolBeanGames/simu) now shares three things
with the Sink family. Its side is finished and released. Your job is Sink's side: show what Simu publishes, and keep what Simu reads
from Sink stable. Follow `docs/agents/SINK-ACCOUNTS-PROMPT.md` as always, and keep Sink, Pod-Sink and Sink for PC in parity where it applies.

There is no direct connection between the apps. Each app writes only to its own project (or to its own part of Sink Accounts), and
the others read it there. Everything below is readable by everyone, so **no app signs in to another app's project or writes there**.

| What | Written by | Where | Read by |
|---|---|---|---|
| Who follows whom | every app | `sink-accounts`: `profiles/{handle}.friends`, `friendsAt` | every app (exists already) |
| Now playing (a game) | Simu | `sink-accounts`: `playing/{handle}` (**new**) | Sink, Sink for PC, Simu |
| Games played, achievements, trophies | Simu | `simu-sink`: `posts/{handle-id}`, `users/{handle}` (**new**) | Sink, Sink for PC, Simu |
| Listening to | Sink, Pod-Sink | `sink-40cb8` and `pod-sink`: `users/{handle}.listening` | Simu (exists already) |

## 1. Rules (first; the owner publishes them)

- Simu's repo has the new `tools/firebase/accounts.rules`. It is your file plus one new block, `match /playing/{handle}`; nothing else changed.
  Copy that block and its line in the header into Sink's `tools/firebase/accounts.rules`, so your next change doesn't take it away again.
  Compare the two files before you copy: if yours has changed since, keep your changes and add only the block.
- Add checks for it to `rules-test-shared.mjs` (Simu's are in its `tools/firebase/rules-test.mjs`, from "Sink Accounts:" on).
- Don't publish anything yourself. Until the owner has, reading `playing/...` answers 403. Treat that as "nobody is playing", without an error on screen.

## 2. Show "now playing" in Sink

`playing/{handle}` in **Sink Accounts**:

```
{ user:   "haptic",
  app:    "simu",              // who wrote it
  title:  "Chrono Trigger",    // up to 200 characters
  detail: "Super Nintendo",    // the system, or "Android"
  at:     1798713000000,       // when the game began, milliseconds since 1970
  on:     true,                // false once it ended; title then is the last game
  ts:     <server time> }
```

- It counts as playing **only while `on` is true and `at` is less than 4 hours ago**. A device that is switched off can't say that a game ended.
- The document doesn't exist for people who don't share it. Show nothing then.
- Show "Playing Chrono Trigger · Super Nintendo" on a person's profile and in the friends list, next to what they listen to. Someone can do both.
  With both, the game comes first. Same places in Sink for PC.
- Load it together with the profiles (`FirebaseBackend.loadProject`, where `accountsSeparate && own`): all of it once, then only `ts` newer than
  the last one, or a snapshot listener like the ones for `users`. Don't ask for it more often than that: the free plan has 50,000 reads a day.
- Never write to `playing/...` from Sink. It is Simu's. Music stays in `users/{handle}.listening`.
- Pod-Sink: not there, unless the owner asks for it (it shows podcasts only).

## 3. Show Simu's posts in Sink's feed

Project **`simu-sink`**, in the shape of your own posts:

```
posts/{handle}-{id}  { user, text, at, ts, kind, title, detail }
users/{handle}       { user, name, level, deletedPosts, ts }
```

- `text` is complete and ready to show, such as "Played Chrono Trigger (Super Nintendo) for 1 h 20 min", "Earned 2 achievements in Super Metroid:
  Morph, Bombs" or "Unlocked the trophy “Press start” in Simu". `kind` is `play`, `achievements` or `trophy`, in case you want an icon.
  `title` is the game (or the trophy), `detail` the system.
- Since 0.23.0 a post can have a picture: its address on sinkme.app stands on a line of its own in `text`, as your image guide says. Screenshots have ids that
  begin with `shot-` and no `kind` in Sink Accounts; in `simu-sink`, whose rules demand one, it is `play`.
- **A post can change**: a game played again on the same day keeps its id and gets a new `text`, `at` and `ts`. Replace it, don't add a second one.
- Deleted posts are listed in `users/{handle}.deletedPosts`, by id without the user name, exactly like yours.
- `loadProject(context, FirebaseFirestore.getInstance(simu), "social_simu.json", fullReload, own = false)` reads this as it is. `tags` and `removed`
  don't exist there; those two reads are already in `runCatching`. Someone in Sink's own `removed` must stay hidden here too.
- `CrossApp.merge` takes one other app today. Let it take a list, and give Simu's posts `from = "simu"`. `fromApp` then says "from Simu".
  Simu's `users` have no `listening`, `friends`, topics or level that counts for Sink: take only the posts from it, never the profile.
- They are read-only in Sink, also your own: `Social.adoptRemote` must keep taking only posts with `from == ""` as yours, or Sink would copy
  them into its own project. Comments and likes on them stay in Sink's project under the usual `post:{handle}-{id}` key.
- Show the text as plain text. Game names contain `!`, `#`, `*`, `_` and `[`, which must not become artist tags or markdown.
- Not in Pod-Sink (`podOnly`): it shows podcasts only.
- Access: ask the owner for `google-services-simu.json` (it is in Simu's folder on this PC, `app/google-services-simu.json`) and add it like the sister
  config. Firestore over REST needs no key at all for these reads, as Simu does it with your projects:
  `GET https://firestore.googleapis.com/v1/projects/simu-sink/databases/(default)/documents/posts/...`. If the key turns out to be restricted to Simu's
  package, use that.

## 4. Keep "listening" as it is

Simu's friends tab shows what people listen to and their last plays. It reads `users/{handle}.listening` in `sink-40cb8` and `pod-sink`:

```
{ playing: true, now: { title, artist, podcast, at, album?, device? }, recent: [ the same, newest first ] }
```

- Simu counts it as live while `playing` is true and `now.at` is less than 45 minutes ago, like `Listening.live`.
- It is a public format now: add fields if you need them, but don't rename or remove any, and keep writing `at` in milliseconds.
- "Show what I'm listening to" switched off must keep removing the field. Simu shows nothing then.
- Add a test in `core` that pins these names, with a comment that Simu reads them.

## 5. Following

Simu changes `profiles/{handle}.friends` and `friendsAt` too: always on top of the newest version, with a newer `friendsAt`. Sink's
`adoptAccountFollows` already takes that over. Check one thing: with `unsent` set, Sink keeps its own older list and later sends it with its
own `friendsAt`. Someone who follows a person in Simu while Sink has unsent changes would lose that follow. If you can reproduce it on the
emulator, send Sink's change as "add/remove these names on top of the newest list" instead of a whole list.

## 6. Between the apps on one phone

- RB on a gamepad in Sink opens Simu (`Simu.kt`), and that stays.
- Tapping "Playing …" or a post from Simu can open Simu the same way, if it is installed: `getLaunchIntentForPackage("com.simu.app")`.
  Otherwise do nothing. Simu has no links to single pages yet.

## 7. Before you call it done

- Emulator tests: someone with Simu posts and no Sink posts, someone with both, a post that grows, a deleted one, a removed account, a `playing` that is
  older than 4 hours, one with `on: false`, and both projects refusing (403).
- Never write to production from tools. Tell the owner clearly what they have to publish and what you couldn't test on a device.
- Update `docs/HANDOFF.md` and `docs/agents/SINK-ACCOUNTS-PROMPT.md` (the new `playing` collection, and Simu's project in the table).
