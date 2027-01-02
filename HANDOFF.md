# Handoff

Start here. This section says where things stand; the rest says what was decided and how it works. Everything is committed and pushed; nothing is half done.

## Where things stand (2027-01-01)
Released: 0.35.0 (versionCode 39): holding Select in a game shows what the buttons do. Before it 0.34.0: reviews go straight to writing, with the whole height above the keyboard. Before it 0.33.0: an hour of listening is one post with its covers. Before it 0.32.0: hints, so other Sink apps see changes sooner, and push alerts about people, built in but switched off. Before it 0.31.0: reviews of games with 1 to 5 stars. Before it 0.30.0: backup of the saves of all games, by itself while playing, also between two devices. Before it 0.29.0: Simu signs out when the account was deleted, and posts refused for good aren't tried again at every start. Before it 0.28.0: banned and blocked people, and posts deleted by staff, stay hidden in Simu. Before it 0.27.0: videos of games that run inside Simu, and a quick way to YouTube. Before it 0.26.0: screenshots can go to Google Photos (a setting, off at first). Before it 0.25.0: memory cards for PS1 and PS2 (Memory cards in the options of a PS1 or PS2 game or console, and under Emulation), with a backup file. Before it 0.24.0: PS2 games inside Simu with the ARMSX2 core, where NetherSX2 isn't installed or the core is picked. Before it 0.23.0: a screenshot button, the Screenshots panel, posts with pictures.

The owner asked for four things on 2027-01-01, released one by one: A. PS2 inside Simu (0.24.0), B. memory cards for PS1 and PS2 with a backup in Google Drive (0.25.0), C. screenshots to Google Photos (0.26.0), D. recording videos of games (0.27.0). All four are released, and none was tried on a phone.

**Never tried on a real device** (an Android emulator doesn't run on this PC): all of 0.21.0 to 0.35.0. What to watch, in this order:
0. A PS2 game inside Simu: whether ARMSX2 starts at all, how fast it is, its buttons, a save state.
1. The screenshot button in a game, and "Screenshot saved" at the bottom right.
2. The pictures taken at the moment of an achievement, and the one post with the grid after leaving the game.
3. A real upload to sinkme.app. Tests only ever used the fake server.
4. `Later`, the job that sends when Simu is closed.
5. From before: the diamond animation over a running game, and GameCube games at all.

`docs/TESTING.md` is the owner's list for trying all of it. If something crashes, ask the owner to connect the phone by USB and read `adb logcat` and `RetroArch/logs` on the phone.

**Waiting for the owner's word. Don't do these by yourself:**
- Stop writing posts to `simu-sink` (only after Sink has released its own move), and stop reading posts from the old places.
- Delete the old PlayStation `.bin` and `.cue` files on the phone's card (about 96 GB), once some of the CHD games were tried.
- Replace the outdated copy of `accounts.rules` in the Game Tracker project. `PROMPT-GAME-TRACKER.md` in the Drive folder is meant for that.

**Open questions and reminders for the owner:**
- The request for the new menus (0.21.0) also spoke of "a few other new features". Which ones was never answered.
- Back up the signing key and `keystore.properties`: without them no update can ever be installed again. Both are only on this PC.
- Saves in Google Drive: the old sync (`Drive.kt`) most likely never worked, because it needs the Drive API and with it the Cloud Console, which the owner doesn't want. Since 0.30.0 `SaveBackup.kt` takes its place, for all games; the old page only shows where that sync has worked before (`drive.at`). Nothing of it was deleted.
- Sink has to show Simu's posts and "now playing": `docs/SINK-PROMPT.md` is the prompt for the Claude that works on Sink.

The move of the posts (0.22.0) is done for the owner's account: both posts of `simu-sink` are in Sink Accounts with the same text and time, and both are still in the old place. To look again, reading only: `https://firestore.googleapis.com/v1/projects/<simu-sink or sink-accounts>/databases/(default)/documents/posts?pageSize=300`.

**What the owner was told last (2027-01-01), and has to do:**
- Simu 0.35.0 is online, with everything new since 0.24.0, and comes to the phone by itself, or with Settings, About and updates, Check for updates. Everything is pushed, nothing was left running.
- New to try on the phone; Sink Boss passes this list on, and `docs/TESTING.md` has all of it. No answers yet:
  - PS2: start a game with the ARMSX2 core and pick the BIOS file when Simu asks. NetherSX2 stays the default where it is installed.
  - Settings, Connections, Backup of your saves: turn on "Saves" and choose Google Drive twice (two files, A and B). After a new install or on a second device: "Use a backup that is there already". NetherSX2's own cards can't be reached.
  - Google Photos: turn it on in Settings, Display and controls, then turn on the folder "Simu" in Google Photos. It shows up there after the first screenshot.
  - Videos: Select and L start and stop one. First a short Super Nintendo game, then PS1 and PS2. X on a video hands it to YouTube.
- From 0.23.0, also to try: hold Select and press RB in a game; home tab, Screenshots, X posts one; earn an achievement or two, leave the game and answer the question about pictures: one post with the grid. Not answered yet.
- The older posts have moved: both are in Sink Accounts, and the originals are still in the old place.
- Back up the signing key and `keystore.properties`. Not confirmed yet.
- Say which "few other new features" were meant. Not answered yet.
- The screenshot button, videos and the pictures of achievements only work in games that run inside Simu, not in NetherSX2, the PPSSPP app or Android games. Achievements from those still get one post, without pictures, if RetroAchievements is connected.

**To pick up:** open Claude in this folder. `CLAUDE.md` sends it here. Ask the owner how the phone test went, then go on with what they want next. Take a line out of these lists when it is done.

## Working on this PC
- Order of a change: code, tests, `HANDOFF.md` and `docs/TESTING.md`, `versionCode` and `versionName`, `python tools/test.py`, look at `app/build/screens`, commit, `python tools/release.py "What is new"`. A change of documents alone is committed and pushed without a release.
- All tests take 3 to 6 minutes, a release about 10. Only some: `python tools/test.py --tests "*PictureTest"`. `python tools/failures.py` shows the results, also those of earlier runs, so look at whether the run itself worked.
- Memory is short (often 1 to 2 GB free). One heavy thing at a time; for native builds `JOBS=1`; for Gradle the environment variable `ORG_GRADLE_PROJECT_kotlin.compiler.execution.strategy=in-process`.
- Other projects of the owner are built here at the same time. Don't use `gradlew --stop`: it ends their Gradle too. When ports 9099 or 8080 are taken, another project is running its Firebase emulator: wait, don't stop it.
- Before a commit look for private text in the change (`git diff --cached`): mail addresses, serial numbers of devices, keys. The repo is public.
- Never start a game through the owner's own Simu on the phone: it counts as played and may be posted. Use a copy with another application id and remove it afterwards.
- Tests draw screens without a real GPU, and pictures load a moment later, so an empty panel in `app/build/screens` isn't always a fault.

## Decisions by the owner
- RetroArch is built into Simu since 0.11.0 and works as it does by itself, but in Simu's look; nobody leaves Simu for it. PSP games use RetroArch's PPSSPP core, also where the PPSSPP app is installed (the owner's choice; the app can still be picked under "Play with"). An installed NetherSX2 is the default for PS2; without it ARMSX2 runs in Simu (since 0.24.0). That stays so until the owner has tried both. GameCube games use its Dolphin core; Simu has no Wii, on the owner's wish, and refuses Wii discs (`Emulators.isWii`).
- The plan, one build per step: 1. RetroArch (done), 2. achievements that work fully offline, one layer for all emulators (done), 3. PSP with RetroArch's core (done), 4. Dolphin (done), 5. a "Friends" tab with the people one follows in Sink, their feeds and a search (done), 6. "now playing" in Sink Accounts (done), 7. "listening to" from Sink's music and podcast apps (done), 8. games played and achievements in the feeds of Sink and Simu (done in Simu; Sink has to read them, see `docs/SINK-PROMPT.md`).
- Posts, comments and likes of all Sink apps live in Sink Accounts since 2027-01 (the owner's decision; prompt `PROMPT-SIMU-MOVE-POSTS.md` in the same Drive folder as the guides). Simu moved its posts in 0.22.0. Two things wait for the owner's word: no longer writing posts to `simu-sink` (after Sink has released its move), and no longer reading the old places (people who don't open an app for months have theirs there).
- Screenshots (0.23.0): a button in games that the person can change, a Screenshots panel on the home tab, and X there posts one with "Shared a screen shot from Simu in <game>", which can be changed first. What is earned while playing is one post when the game is over, with the moments in one grid. Everything waits for the internet and keeps its real time. The feed shows the pictures of every Sink app, large, while scrolling.
- Simu is GPLv3, and its code repo public, because the emulators in it are GPL. Never put a secret or anything personal in the repo.
- Y opens the favorites, a side bar, and Select searches (on the friends tab: finds people). In a list of games and in a game's options Y marks a favorite. No box on the games tab.
- A game's options begin with a large Achievements button and have no Play, Search, favorite, select or download lines: those are A, Select, Y, X, and automatic. "Scrape" holds everything about artwork: this game, one kind, its console, every console.
- The emulator of a console is chosen in the console's own options (page `core:<system>`, with what belongs to its apps), not in Settings. Settings have "Emulation" (all of RetroArch's pages) and "Connections" (Sink account, save sync, RetroAchievements, artwork). The profile has one Achievements panel.
- After the stars of a review comes the text field at once, and sending it empty means stars only: no question whether there should be words (the owner, January 2, 2027). Only the very first review asks whether everyone may read them (`review.yes`).
- While typing a longer text, everything above the keyboard is the field. What else there is stands at its side and costs no height (`Words`, drawn by `WriteView`). Start sends, B goes back, A opens the keyboard. What was typed is kept in `Drafts` until it's sent. Short questions (`Type`) lose the band of their popup when the height is small.
- During a game Select is always the game's. Held for 0.35 s, a bar at the bottom also shows what the buttons do: screenshot, recording, quick menu, save states (the owner, January 2, 2027). Until 0.34.0 holding it opened the save states; they have their own buttons now, Select and the top one. RetroArch's menu always opens at the top of the quick menu.
- Diamond trophies: one for each game with every RetroAchievements achievement, with a big animation.
- Five tabs: home, games, friends, profile, settings. Xbox 360 NXE look. Always landscape: the owner wants it forced.
- Sink account for who someone is; Simu's own data in its own Firebase project, `simu-sink`.
- RetroAchievements count toward the level, but for far less XP than anything else (1 each).
- Google Drive sync and being the home screen are optional.
- The games folder gets the folders in `Scanner.STARTERS` at every scan, unless the system already has one under another name.
- Quiet looping background music while Simu is open: an original theme (`tools/theme.py`), approved by the owner. Simu's menu sounds (`tools/sounds.py`) are original and approved too. The owner's own song and menu sounds are Microsoft's, so they are never published: they come in a personal build (below).
- A start video (`res/raw/boot.mp4`, the owner's own, kept as it came) plays at every fresh start of Simu, not when it comes back. The dashboard then fades in from black; the black end of the video stays.
- The screenshot of the game in front is the background; a recent game's panel on the home tab is its square picture (without one, the screenshot) with the logo in the top left corner; the latest achievement fills its panel, 10% larger than it so that the frame of a badge is cut off. Scraping one game ends with picking a screenshot. A game can have a song, a system a picture. All of it also for Android games.
- Commit and release every change; the app updates itself from GitHub.

## Limits to respect
From `FIREBASE-FOR-A-NEW-APP.md` and `SINK-ACCOUNTS-PROMPT.md` (owner's Drive, Sink Mobile Builds/Sink Test):
- Never write to a production database from tools. Test on the emulator. Never change the rules of Sink Accounts, and never publish or hand out an older copy: the owner's is `accounts.rules.txt` in that folder, `tools/firebase/accounts.rules` is a copy of it.
- Never delete or change posts in an old place, except what the person deletes themselves.
- Never change `APP_ID` ("simu"), an award id, or how `Game.id` is made: saved history hangs on them.
- Don't change the signing key.

From `PROMPT-IMAGES-ANY-SINK-APP.md` (same folder), for pictures in posts:
- Only through `https://sinkme.app/api/images`, never straight to the storage or anywhere else, and no Cloudflare key in the app or repo. The 10 GB limit is the server's business: don't write it into the app.
- The guide says no picture is ever sent without the person choosing it. The owner asked for one exception: the screenshots of achievements. So each person is asked once (`share.shots`), and without a yes the post has no picture.
- Always decode and save again before sending, so that no place or device is in the file. Show a picture only when its address is exactly one of sinkme.app's (`PICTURE` in `Pictures.kt`); everything else stays text.
- Test only against a fake server (`FakeImages`): real pictures use up the owner's storage.

## How it fits together (`app/src/main/java/com/simu/app/`)
| File | Holds |
|---|---|
| `Systems.kt`, `Library.kt` | The consoles with their cores and numbers at each service; scanning folders |
| `Store.kt`, `Stats.kt`, `Profile.kt` | App class, settings, library; history that merges between devices; XP and awards |
| `Discs.kt`, `Chd.kt` | Playlists for games on several discs, conversion jobs; writing CHD files |
| `Options.kt` | The menus behind Start, long press and right click |
| `Retro.kt`, `RetroActivity.kt`, `native/retroarch/simu.c` | RetroArch inside Simu: its cores and settings; its window and menu; the native side of that menu |
| `Emulators.kt`, `GameProvider.kt` | Starting games and apps (`Standalone` = an emulator besides RetroArch); handing a file to PPSSPP |
| `Buttons.kt` | Controls per console and per game: the setup files, what the gamepad's buttons are to RetroArch, the page |
| `Ps2.kt` | PS2 inside Simu: the BIOS, cue sheets for ARMSX2, what to know about each core |
| `CardFormats.kt` | Reads PS1 and PS2 memory cards, and makes an empty PS1 one |
| `Cards.kt` | The cards on the device: list, slots, older copies, what happens around a game |
| `CardBackup.kt` | The backup of 0.25.0: all cards in one zip. Goes on until the backup of all saves is turned on; its file can still be brought back |
| `HotKeys.kt` | Buttons held together in a game: which do what, and the bar that shows it while Select is held |
| `Writing.kt` | The large field for longer texts, and what was typed but not sent yet |
| `Listens.kt` | An hour of listening as one post: groups, texts, covers and the full list |
| `Alerts.kt` | Push alerts about people (off until `Push` has its values) and hints to sinkme.app |
| `Reviews.kt` | Reviews with stars: the key of a game, writing, sending, the page, the question after a game |
| `SaveHistory.kt`, `SaveBackup.kt`, `SavePages.kt` | Backup of the saves of all games: versions on the device and who is ahead; the files, where saves are, other devices; pages, job, question before a game |
| `CardPages.kt` | The pages for it |
| `GooglePhotos.kt` | Copies of screenshots in Pictures/Simu, for Google Photos |
| `native/retroarch/simu_rec.c` | RetroArch hands the picture and sound of a game over to `Recorder.kt` |
| `Recorder.kt` | Encodes them, keeps them in a file that survives a crash, makes the MP4 |
| `Videos.kt` | The video button, leftovers of crashed games, play, share, YouTube |
| `Hidden.kt` | Who and what isn't shown: bans, staff deletions, the person's block list |
| `PspSaves.kt` | Saves and save states from the PPSSPP app to RetroArch's PPSSPP core; which game a PSP disc is |
| `RaOffline.kt` | RetroAchievements for emulators, online and offline: the lists, the unlocks that wait, and the local server they ask |
| `Checksums.kt`, `Genres.kt`, `Diamond.kt`, `Side.kt` | Checksums of games by RetroArch's code; genres by title; the diamond trophy and its animation; the favorites at the side |
| `Trophies.kt` | The trophy, cloud and diamond on pictures; the wall of achievements; the achievements page of the profile |
| `RetroAchievements.kt`, `Art.kt` | Achievements and matching games to them; pictures and their sources |
| `Account.kt`, `SinkAccount.kt`, `Firebase.kt` | Sign-in and sync over REST, from Game Tracker |
| `Social.kt`, `Friends.kt` | The people one follows, search and feeds; the friends tab and its pages |
| `NowPlaying.kt` | Tells Sink Accounts what is played |
| `Posts.kt` | Games played, achievements and trophies for the feed |
| `Screenshots.kt`, `Pictures.kt`, `Earned.kt` | The button, panel and page for screenshots; pictures in posts, their queue and the job that sends later; the post about what was earned in one sitting, with its grid |
| `docs/SINK-PROMPT.md`, `docs/TESTING.md` | What Sink has to do to show Simu's things; how the owner tests |
| `Drive.kt`, `Ftp.kt`, `Updater.kt`, `Music.kt`, `Sounds.kt` | Save sync, FTP server, updates, background music and the songs of games, menu sounds |
| `Boot.kt` | The start video |
| `Tags.kt` | Regions and versions in file names, for deleting by tag. When unsure what a tag means it isn't one: the result gets deleted |
| `Battery.kt` | The levels in the corner: device, gamepad, headphones |
| `Nxe.kt` | Panels, lists, questions, gamepad |
| `MainActivity.kt`, `Dashboard.kt`, `Pages.kt` | Navigation, the tabs, everything opened from them |

## Good to know
- Popups: always `nav.ask` with a `Choose`, `Type` or `Progress`, all drawn by `Popup` in `Nxe.kt`. Short messages: `store.say(...)`. Never another kind of dialog.
- CHD: written in Kotlin with zlib only (no LZMA or FLAC, so CDs with much music shrink less than with chdman). Every file is read back and compared before it gets its name. After changing `Chd.kt`, run the tests and `python tools/chd.py path/to/chdman.exe` (chdman comes with MAME for Windows). Not supported: `.gdi`, `.ccd`, `.cso`, and cue sheets with WAVE or MP3 files.
- Deleting (`delete` in `Options.kt`) lists the files first and takes them from `Discs.files`: only inside the system's folder, and nothing another listed game needs.
- The level of Bluetooth headphones comes from a hidden method of Android (`getBatteryLevel`) and needs BLUETOOTH_CONNECT, asked once when headphones are connected.
- A cue sheet's files are found by `Scanner.tracks`, also when they were renamed; converting, deleting and hiding tracks all use it. It only ever takes files named after the sheet or in it, because deleting uses it too.
- Converting never deletes. A `.chd` hides a `.cue`, `.iso`, `.bin` or `.img` of the same name next to it; deleting the originals is the person's choice in the popup at the end.
- `Deletion` in `Options.kt` is the running deletion and its progress; Stop only takes effect between two games.
- `Store.rescan` queues: a scan asked for during another one follows it, so files that change meanwhile aren't missed.
- Bulk select is `Nav.picking`: ids of one page. `picking()` in `Options.kt` takes the buttons first, `pickedMenu` has the actions; ids whose game is gone just don't count.
- RetroAchievements counts a game only if the site knows the checksum of that very file. `RetroAchievements.match` says so (`RaMatch.fits`): checksums come from RetroArch's own code (`Checksums_of` in `simu.c`), in the process `:checks`, so a broken file can't end Simu. A title alone only finds the game to look at. Many PSP discs are in versions the site doesn't support (The 3rd Birthday, USA, is one): converting or renaming them changes nothing, and Simu must not load a game by its number to get around it.
- Genres (`Genres.kt`) come from `assets/genres.txt.gz`, made by `tools/genres.py` from Wikidata (CC0) and libretro-database (CC BY-SA 4.0). They must be set before the first profile is built, or every trophy for them pops up at once.
- Diamonds: `Diamonds` in `Diamond.kt` only remembers what was celebrated; which games are complete comes from the site. RetroArch's process shows its own and writes the game's number to `diamonds.shown`.
- `RetroAchievements.marks` says for every game, without asking anyone, whether there is something to earn, how much is earned and whether the list is here. It comes from `ra/matches-<console>.json`, kept in memory (`memos`); whoever changes something calls `remark()`. Pictures show a trophy only where this very file can earn something.
- Achievement lists come by themselves: `App.lists()` after every scan and sign-in (`RetroAchievements.auto`, setting `ra.auto`), at a game's start (`prepare`) and when its achievements are opened (`keep`). One per second, never while a game runs, and more than 20 at once only without a metered connection. Without the password sign-in games are only matched, and the cloud stays.
- The ribbons of `Backdrop` are an endless animation: 30 pictures a second, not behind a screenshot, not when Android's animations are off (setting `flow`). Compose's test rule switches it off, so `FlowTest` goes without the rule and steps the clock frame by frame.
- Favorites hold games and Android apps (`favorites` in `Options.kt`), so what gets its list is an `Entry`, not always a `Game`.
- A playlist or CHD is a new `Game.id`. `App.inherit` brings the favorite mark, cover and emulator along, but not play time.
- Gamepad: `MainActivity.dispatchKeyEvent` turns keys into `Pad`, and the newest `OnPad` on screen hears them first. There is no Compose focus, and questions are drawn in the window instead of as dialogs, so this holds everywhere.
- `python tools/native.py` fetches RetroArch's source (a fixed version), makes the changes listed in its `EDITS`, and builds it into `app/src/main/jniLibs`. Git ignores source and results; a release runs it too. With `--abi x86_64` and Gradle's `-Ppc` also for an Android emulator on a PC. Not at the same time as the tests: the PC runs out of memory. Built without debug information (`-g0`), because `griffin.c` alone needed more memory than was free; with little of it also set `JOBS=1`.
- RetroArch's menu: `simu.c` is a menu driver that draws nothing but publishes each page as JSON; `RetroActivity` draws it in a second window that takes touches but not the focus, so RetroArch keeps reading the gamepad (key repeat, binding, swapped buttons are all its own). Only while typing does that window take the focus (`Retro.hold`). So everything RetroArch can do is there, and a new version of it brings its new settings along.
- RetroArch has the process `:retroarch`; `App.onCreate` does nothing there. It starts once per process, so the process ends with every game. `RetroLink.running` is a file that exists while it is open: with the process gone, it crashed. Touching the class `RetroActivity` in Simu's own process loads all of RetroArch: use `RetroLink`.
- RetroArch looks up Java methods by name (`GET_METHOD_ID` in `platform_unix.c`). A missing one crashes at the start; the shrinker keeps them (`proguard-rules.pro`). The files in `com/retroarch` and `com/libretro` are RetroArch's own, unchanged.
- Cores come from RetroArch's server at first use and lie in Simu's private `cores` folder. Saves, states, BIOS files and logs are in `RetroArch/` on the shared storage, the same place as for the separate app, so old saves go on. `retroarch.cfg` is in `Android/data/com.simu.app/files`; the settings of a separately installed RetroArch can't be read.
- Save states: RetroArch writes `<state>.png` itself (`savestate_thumbnail_enable`, turned on once, setting `states.pictures`). `simu.c` tells which slot a row is about, `StateView` looks for the files. A picture older than its state is another state's and isn't shown.
- Controls: a setup is a remap file of RetroArch in Simu's own `files/buttons`, one per game or console (`ButtonSetups`), for all players. RetroArch takes the first of: the game's, RetroArch's own for the game, the console's, RetroArch's own for the folder or core (`simu_remap`, `EDITS`). What is changed in RetroArch's menu is saved to the file in use when the game closes, so Simu doesn't edit while a game is open. A game's setup begins as a copy of the console's and doesn't follow it later. NetherSX2 and PPSSPP have their own.
- `PadMap` reads buttons as RetroArch does (own binds in `retroarch.cfg`, then its autoconfig file for the gamepad, then the standard). `nav.ask = Press(...)` waits for one: `MainActivity` hands it every key and stick first, B too. Android's Back (from the screen) cancels, unless the gamepad's file has a button that sends it.
- 64-bit devices only since RetroArch is inside.
- Achievements in games: `RetroActivity` starts a `RaServer` on 127.0.0.1 in its own process and writes its address (new each time, with a secret in it) to `cheevos_custom_host`. `RaOffline` passes requests on and saves the answers, or answers itself. Unlocks are saved before they are sent. Simu's own process sends what is left when it comes back or when there is internet. Another emulator only has to be pointed at a `RaServer`.
- What RetroAchievements asks of emulators (docs.retroachievements.org, "Hardcore compliance requirements", and the head of `dorequest.php` in RAWeb): a name of one's own, so RetroArch calls itself `Simu/<version>` there; each person's own sign-in; lists stay on the device and are never passed on; go easy on the server (`PAUSE`). Hardcore only counts for approved emulators, so it is off and not in the menu. It can be applied for once Simu has been public for six months.
- An unlock keeps its real time up to 14 days; RetroAchievements takes no older one. `FakeRa` in `RaOfflineTest.kt` checks requests the way the real server does.
- Two sign-ins at RetroAchievements: the web API key for looking (profile, progress, matching games), and the password, never saved, for the key emulators use (`ra.token`). `RetroFiles.adopt` and `configure` keep that one the same as in `retroarch.cfg`; `ra.given` is what was written there last.
- The PPSSPP and Dolphin cores come with files of their own (`RetroFiles.FILES`, unpacked to RetroArch's system folder; one of them is written last and tells that all are there).
- Games converted to CHD outside of Simu: the first scan that sees the `.chd` gives it the favorite mark, artwork, song and core of the old file (`App.converted`).
- Before the first PSP game `PspSaves` brings the saves of the PPSSPP app (setting `psp.saves`; by hand in PSP's options, Emulator). The app's files are only read, the newer save wins, and what is replaced goes to `RetroArch/simu-backup`. A `.ppst` holds the same data as a RetroArch state of the core (`SaveStart...`): a header of 176 bytes and zstd there, RZIP here. Checked with real states of 2.0.2: the core loaded them on a PC and showed the right scene. `SIMU_PPST=<folder>` makes `PspSavesTest` convert real ones.
- PPSSPP reads five columns by position from the provider; `FileProvider` returns two and fails.
- The sound of the start video fades over its last 1.5 seconds; a skip fades picture and sound before `booted()`.
- Music never cuts: every start, stop and change goes through `Music.Voice`, which fades. In tests, let the time pass with `faded()`.
- NetherSX2 (`xyz.aethersx2.*`) takes only `bootPath` with a document address under the tree of the folder it was given, which has to be the ps2 folder itself. Same as ES-DE does it. Simu can't check whether it was given, so it explains that once (`nether.told`). It gets the first disc of a playlist. Its saves are in its own Android/data folder: no Drive sync.
- PS2 cores on RetroArch's server, looked at on 2027-01-01 (source, build files and the `.so`; nothing ran on a device). **ARMSX2** (`armsx2`, GPL-3.0, source `ARMSX2/ARMSX2`, folder `pcsx2-libretro`): PCSX2 for ARM64, built daily, Vulkan or OpenGL ES 3.2, 16 KB pages, built for Android 9. Its core info file says it needs a `resources` folder; on Android shaders, game database and patches are inside the `.so` (`ARMSX2_EMBED_RESOURCES`), so it only needs a BIOS. `retro_get_memory_data` gives nothing, so no RetroAchievements. Looks at no `.cue` (`Ps2.disc` gives it the `.bin`). **LRPS2** (`pcsx2`, GPL-3.0, source `libretro/parallel-ps2`): has ARM code of its own since 2026, by its README not finished, but it gives its memory, so achievements can work. **Play!**: needs no BIOS, plays far fewer games.
- ARMSX2 keeps everything in `RetroArch/system/pcsx2`: `bios`, `memcards` (Mcd001.ps2 and Mcd002.ps2 by default), `inis/armsx2-libretro.ini`, `memcard-backups` (its own snapshots at each start). A PS2 BIOS is never shipped or linked to: `Ps2.read` checks a file the way the core does.
- Memory cards (`Cards.kt`), how the cores keep them, read in their source on 2027-01-01. **PS1**: slot 1 is RetroArch's own save, `saves/<core>/<game>.srm`, a raw 128 KB card, for swanstation, both Beetle cores and pcsx_rearmed alike. Slot 2 is a file the core writes itself, with a fixed name in the save folder. swanstation writes a card beside it and renames it, so a link to another file would be lost. **PS2**: ARMSX2's settings name a file in `memcards` for each slot; it writes them at its first start, before that the slots can't be changed.
- So: a card in slot 1 of a PS1 is RetroArch's save file for that game (`simu_savefile`). One in slot 2 is copied to `Simu/slot2` before the game and copied back after it (`Cards.put`, `settle`); `card.json` there says what is on the way, also after a crash. When card and copy both changed, both stay. The core's setting for slot 2 is only answered differently while the game runs (`simu_option`), never written. Beetle cores get no slot 2 from Simu. With nothing in the slots nothing is different from before.
- A card is copied to `Simu/card-backups` before a game and after it when it changed: the newest 10, and the newest one that has saves. Nothing touches a card while RetroArch's process lives.
- The save sync (`Drive.kt`) needs the Drive API in the Google project behind Simu's sign-in. Nobody has switched that on, and it takes the Cloud Console, which the owner doesn't want: so that sync most likely doesn't work (never seen working). The cards are in it all the same (`ps2-cards`). What does work without it is `CardBackup`: Android's file picker once, and the lasting permission to write to that file. Sink used the same way for its own file in Drive. It was never tried here with Google Drive, nor offline. It counts as written only when reading it back gives the same bytes, and the page says that the Drive app does the uploading.
- **Hints and alerts** (0.32.0), agreed with the other Sink apps (the Website agent leads; `agreement-live-updates.md`):
  - **To switch push on:** wait until `https://sinkme.app/api/alerts` says `"fcm":true` and `SinkMe/live/alerts-public.json` is there. Fill in the four values in `Push` (public names, no secrets) and turn on the `app.sinkme.push` mark in the manifest, both in the same version. The owner makes the key; no agent opens it.
  - Until then no device is registered, nothing is asked of Google, and the page "Alerts" isn't shown.
  - A hint is the name of a table and nothing else, after a write to Sink Accounts that worked. Said once, never repeated, and not when old posts are only moved.
  - Who stops sharing what they play: `on: false` is written first and the document goes at the next sync. Others look for changes, and a deleted document is none.
  - Only one Sink app on a phone alerts: SinkMe, Sink, Pod-Sink, then Simu. Signing out is written down first and finished later if there was no internet. `alerts.json` is in `noBackupFilesDir`, or a new phone would take back the old one's address.
- **Reviews** (0.31.0), agreed with the other Sink apps (the Website agent leads the agreement):
  - A review is a post of the kind `review` in Sink Accounts, id `{user}-review-{key}`; after deleting it `-2` and so on, because a deleted id stays hidden for good. Never copied to `simu-sink`.
  - `reviewKey` makes the key from the title alone. **It must never change**, or stored reviews lose their game. `game-keys.json` in the tests is the same table the website tests with. `matchKey` is for artwork and achievements and is something else.
  - An arcade file that isn't in Simu's list gets no review: its key would change once its name is known.
  - Written only by the person; the field says that everyone can read it, and the very first time Simu asks for a yes to that. Kept in `reviews-{user}.json` first and sent when possible; a banned person's stays there.
  - Everyone's come from `https://sinkme.app/api/reviews?game={key}`, which costs a few reads however many people look; if that fails, from the posts themselves. Only asked for when a game's page or its reviews are opened.
  - After a game: once for each, at most one a day, after an hour of play in all and a sitting of 20 minutes.
- **Backup of all saves** (0.30.0). Files the person chose once in Android's picker, no Drive API. Rules that must stay true:
  - A device writes only its own files and only reads those of others, so two devices can't overwrite each other. A folder would be simpler, but Google Drive most likely doesn't offer its folders to other apps (an answer from 2019, nothing official found since).
  - Two files for each kind, A and B, written in turns: a write that breaks off hits the older one. It counts only after reading it back. Drive's upload can't be seen, so the page says "written and checked", never "uploaded".
  - A file is a zip: `simu-saves.json` first (device, time, each save with its versions and every checksum the device ever had), then `files/<md5>.gz`. The same lies in `Simu/save-history` on the device.
  - A save is a file, or a folder that belongs together (a PSP save, a PCSX2 folder card).
  - Who is newer follows from checksums, never from clocks: theirs is in my list: nothing new. Mine is in theirs: they are ahead, and it is offered before the game starts. Neither: both went on, and the person chooses. What is replaced is kept first. A decision is written down for the other device too.
  - Versions: the 8 newest, one of each of 5 days and 4 weeks before, and always the newest that isn't empty. Save states: 2.
  - When: after every game and when Simu opens; while a game runs Android wakes `BackupJob` about every 15 minutes, which only takes files that rested for 10 seconds; on mobile data it then only keeps the version on the device. States wait for Wi-Fi.
  - `backup.id` is in `noBackupFilesDir`: Android copies settings to a new phone, and two devices with one id would ignore each other.
- Google Photos (`GooglePhotos.kt`): its API needs the Cloud Console and a review, so Simu doesn't use it. Google Photos backs up folders of the device that the person switches on in it ("Back up device folders"). With the setting on, each screenshot is copied once to `Pictures/Simu` and shown to Android's media list. Copies, because Google Photos can delete what it has uploaded to free up space. Simu can't see whether a picture was uploaded, and says so.
- Recording (`simu_rec.c`, `Recorder.kt`): RetroArch has a place for a recorder, but its own needs FFmpeg, which isn't in the Android build. Simu's takes the core's pictures before they are scaled (cheap), or reads them back from the graphics chip for cores that draw with it and for turned screens (30 in a second; costs the most). Sound comes from the core. So nothing else of the phone is in the video and Android asks no question, which a recording of the screen would do every time. The time in the video is the game's: a pause isn't in it.
- Android's encoders (H.264, AAC) write to `Simu/videos/.parts/<console>~<game>.rec` piece by piece; `RecFile.finish` makes the MP4 from it without encoding again. After a crash `Videos.finish` does that when Simu is back. The MP4 needs as much space again, so a recording stops when the free space gets close to its size, at 3.5 GB, and when Android reports critical heat.
- Videos go to other apps only when the person chooses that, and never to sinkme.app (owner's decision: no videos there).
- Hidden people (`Hidden.kt`, used by `Social.kt`), as in `src/lib/model.ts` of the website: who is in `moderated/{user}` with `banned`, post ids in its `posts` (also from the old places), and who is in the person's `blocks/{user}`. Simu only reads them; it can't ban, block or unblock. A hidden person is left out of friends, search, feeds, playing and listening, but stays in the list of whom one follows. Staff see who is banned and why, and the banned themselves do; nobody else is told. The block list is private: `noBackupFilesDir/blocks.json`, gone at signing out, never logged.
- What that costs in Firestore reads: only while the friends tab or a page with people is open. `moderated`: 1 for a look without news, at most every 2 minutes, and only changes after the first time. `blocks`: 2 (the rules read `keys/{user}` as well), at most every 10 minutes. So at most 42 in an hour on those pages, about 32 when only the friends tab stays open, plus one for each change. Refresh looks at once (3).
- Deleted accounts (`AccountStore.gone`, `SinkAccount.removed`): Simu reads `removed/{user}` in Sink Accounts at the start of every account sync, in `App.share` (every start, the way back from RetroArch, the `Later` job, when the internet comes back) and in `fresh()`, which everything that uploads asks first; one look counts for 30 seconds. While posts are sent it looks before each write. Found: signed out at once, with "Your account is deleted." (by the person) or "Your account was deleted.", as Sink says it. Only a document that was really read counts; no internet, an error or a refusal never does. Everything on the device stays. Simu writes nothing for it and never finishes a deletion: **no agent or tool may delete a user account** (the owner's words). A sign-in whose name is deleted isn't joined again. Costs about 2 or 3 reads at a start and 1 to 3 around a game.
- After a deletion the play history stays in `stats-<user>.json` and is shown while signed out. Someone who then signs in with a new name starts with an empty history, as with any second account; the old file stays.
- Posts refused for good (`no` in `posts-<user>.json`): on a 403 `Posts` reads `moderated/{user}`. If staff removed that post or the person is banned, the id is remembered, the old post stays where it is, and it isn't tried again or counted as late. At the next start (or hourly look) that document is read once; ids it no longer speaks for are sent again, so a lifted ban brings everything along. Any other 403 is tried again as before.
- `Entry` is a game file or an Android app; art and songs only need that. Pictures: `Kind`, one file each, named by the hash of the id and `Kind.key` (a cover only by the id). An empty file means asked and not found, or removed by the person. System pictures have ids that start with "panel:".
- No image search inside Simu: Google forbids apps on its search page and ends its API on 2027-01-01, Wikimedia refuses anonymous apps. The browser does it, and the picture comes back through `ACTION_SEND` (`ArtStore.expect` and `shared`).
- Pages say which game is in front with `Over(nav, entry)`; `Behind` in `MainActivity.kt` does the background and the song.
- Google Play art is read from the public app page (`ArtStore.playPictures`), so it breaks when Google changes the page. Only games are looked up by themselves.
- Play time is the time until Simu is opened again, at most 4 hours per sitting.
- Google sign-in needs the app's fingerprint in `sink-accounts` and a `google-services-accounts.json` downloaded after that. Drive sync needs the Drive API switched on in the same project.
- ScreenScraper only works with a developer ID, which the owner has to request there.
- Friends: the list is `profiles/{handle}.friends` in Sink Accounts, the same for every Sink app. It is only ever changed on top of the newest version (`Social.follow`), with a newer `friendsAt`. Posts are read from Sink Accounts and from the old places (Sink's, Pod-Sink's and Simu's own projects), which are open to everyone for reading: no key and no sign-in, and Simu never writes to the other apps'. The same id is one post, and Sink Accounts wins unless the other was played longer (`outgrew`). What is in `deleted/{handle}` or in any old `deletedPosts` is hidden everywhere, and so is someone in `removed` of Sink or Sink Accounts. `app: "web"` counts as Sink's.
- Now playing: `playing/{handle}` in Sink Accounts, written by `NowPlaying` only after the person said yes (setting `share.play`). It remembers what it sent (`playing.sent`) and puts it right whenever a game begins or ends or the internet comes back. Counts as live for 4 hours.
- Listening to: `users/{handle}.listening` in Sink's and Pod-Sink's projects, as those apps already publish it (`listensNow`, `plays`). Live for 45 minutes, as in Sink.
- An hour of listening is one post (`Listens.kt`, 0.33.0; `agreement-listens.md`, the website's `lib/listens.ts`). Nothing of it is stored: every Sink app makes the same posts with the same keys (`listen:{user}-{hour}`), so the rules only change together with the others. `ListensTest` has the website's cases.
  - Covers: `art` from Sink, only from `*.mzstatic.com`, otherwise Apple's search (one question every 1.5 seconds, answers kept for a week).
  - "Latest" shows what was read anyway for the line "Listening to …" under a friend, so it costs no reads. That's why the person's own listening is on their own page only.
- Feed posts: `Posts` writes them to `posts-<user>.json` first and then to `posts/{handle-id}` in Sink Accounts (with `app: "simu"`) and in `simu-sink`, only after the person said yes (setting `share.posts`) and only for what happens from then on. One post for each game and day, which grows; one for what was earned in a sitting (`Wins`). What the person deletes never comes back, and `deleted/{handle}` in Sink Accounts and `users/{handle}.deletedPosts` in `simu-sink` tell the other apps.
- The move (`Posts.send`) runs as the person signed in, at every sync: deletions first, then every post of this device or of `simu-sink` that isn't in Sink Accounts, then a read back; only what came back the same is marked (`there`, `moved`). A post that is there already is left alone, unless ours is a later state of Simu's own sentence (`outgrew`): one changed on the website is never written over. `expect` in every write keeps a change made at the same moment. `simu-sink` is looked through at the first sync of a run and then at most once an hour, because that reads all of the person's posts and everyone shares 50,000 reads a day; what is new on the device goes at once. The log line "own project: …, moved now: …" has the counts. On 2027-01-01 there were 2 posts, both haptic's.
- Buttons in games (`HotKey`): each can be changed, and none may be part of another one's. Where nothing was chosen, the first usual pair that is free counts; changing one writes down the others, so they don't move. Start and Select for the menu were RetroArch's own (`input_menu_toggle_gamepad_combo`); Simu sets that to 0, or the menu would open and close at once. `simu.c` sets `RARCH_MENU_TOGGLE` instead, so RetroArch waits until the buttons are let go before its menu listens.
- The bar (`KeyBar` in `KeyWindow`) is a window of its own, as small as the bar, without focus or touch. Screenshots and videos come from RetroArch's own picture, so it can't be in them.
- Screenshots: `simu.c` looks at the buttons of every frame (`look_for_shot`, the mask from `ShotButtons`) and has RetroArch take one, which goes to `Simu/screenshots/<console>/` on the shared storage (`screenshot_directory`, written at every start). RetroArch's own message is switched off in `EDITS`; `simu_shot` tells the page, and `ShotNote` shows it. Only for games inside Simu, not NetherSX2, the PPSSPP app or Android games. The name of the game comes from the file name.
- Earned while playing: `simu_won` is called by rcheevos at the moment of the unlock and takes a picture (at most 16 a sitting) to the private folder `won`, only when posts are on and pictures weren't refused. `RetroActivity` writes a line for each to `won/log`, so a crash loses nothing. `Wins.collect` makes the post when RetroArch is gone. For other emulators `Wins.outside` keeps from when to when they were open, and the next answer of RetroAchievements tells what was earned then.
- Posts with a picture: `Pictures` keeps the finished JPEG and the post in `pictures-<user>.json`; the picture's id never changes, so trying again can't make a second one. Only when its address is known does the post go to `Posts` (`put`). `App.share` does it all in order: collect, pictures, posts, deletions. `Later` is a job that Android starts when there is internet, also when Simu is closed. No answer and busy: again after 1, 2, 4 … 60 minutes; the day's limit: the next day; refused: what the person wrote waits for them, what was earned goes out without the picture.
- A screenshot's post has no `kind` in Sink Accounts (it is optional there); `simu-sink` demands one, so there it is `play`.
- A deleted post's pictures are deleted only after both places know that the post is gone (`Posts.forgotten`).
- "Latest" reads the newest 150 posts of everyone in each app and keeps the friends': a query by person and date would need an index. Old posts from before the oldest one read in Sink Accounts are looked up there by id, since they may have been changed.
- Profile pictures from Sink are bare base64, not the data URL the accounts guide describes. Accept both.
- Personal build with a song: `gradlew assembleRelease "-Psong=C:/path/song.mp3"`. The first start copies the song to private storage, so it survives public updates. Menu sounds work the same with `"-Psounds=C:/folder"`: change, select, back, trophy and update, each a `.wav`. `release.py` refuses an APK with either.
- Start video: a fresh start is an `onCreate` with nothing saved, so also after Simu was swiped away while FTP kept the process alive. A tap or any button but a direction skips it, leaving Simu ends it. Music and popups wait for it (`MainActivity.boot`, `Music.waits`). Silent with the sounds off or while other music plays. Its first color is also the window color in both `themes.xml`.
- Menu sounds: `Pads.send` reports A and B that did something, `HearMoves` a moved selection. Awards are reported by `Store.change`, but not when they come from a sync.
- Updates: the first one needs a confirmation by Android. From Android 12 on, later ones install when Simu goes off screen (`App.left`).
