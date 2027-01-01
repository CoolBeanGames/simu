# Testing 0.11.0 to 0.20.0

Simu updates itself: Settings, About and updates, Check for updates. It should say 0.18.0.

## Before you start: publish two rules files

Friends, search, feeds and "listening to" work without this. "Now playing" and Simu's own posts don't.

1. Open https://console.firebase.google.com and the project **Sink Accounts**, then Firestore Database, Rules.
2. First compare: the new file is yours plus one block, `match /playing/{handle}`. If what is online has anything the new file doesn't have, stop and tell Claude.
3. Replace everything with `tools/firebase/accounts.rules` from Simu, and publish.
4. The same in the project **simu-sink** with `tools/firebase/simu.rules` (new: `posts` and `users`).

## 1. RetroArch inside Simu
- Start a SNES or GBA game. It opens inside Simu. Open the menu with the button you set (or Back): it has Simu's look.
- Save a state, load it, change the core's options, close the game: you are back in Simu, and the time played went up.
- Save State in that menu, then stay on Load State or open State Slot: a picture of the scene, with its date. States made before 0.19.0 have none.
- Hold the phone upright: Simu and the game stay in landscape.

## Controls
- Options (Start) on a system, "Controls": change one button by pressing another. Start a game of it and try. "Set all buttons" goes through all of them.
- The same in the options of one game: only that game changes. "Use the controls of ..." undoes it.
- Try the triggers and a stick as an answer, and "Stick as D-pad" in a SNES game.
- Change something under Controls in RetroArch's menu during that game, close the game: Simu's page shows it too.

## RetroArch's settings
- Settings, RetroArch: every setting of RetroArch is there.

## 2. PSP
- Settings, Emulators, "Bring saves from the PPSSPP app". Start The 3rd Birthday: your save is in the game's own load screen, and your save state is in RetroArch's menu, slot 0.
- Keep the PPSSPP app until you have seen both.

## 3. GameCube
- The folder `gcn` on the card is empty: put a game in it (iso, rvz, gcm, ciso, gcz). RVZ is the smallest.
- The first start downloads the core and its files (about 12 MB).
- Your phone is on the low side for GameCube. If a game is slow: RetroArch's menu, Core options, Graphics, Internal Resolution 1x, and Shader Compilation "Async (Skip Rendering)".
- A Wii disc gives a message instead of starting.

## Select, trophies and achievements (0.20.0)
- Anywhere in Simu, Select opens the favorites at the left; A plays, Select or B closes.
- In a game, hold Select for about a second: the save states open. A short press still goes to the game.
- Open the quick menu, go somewhere deep, close it and open it again: it starts at the top.
- A game's page says "This version can't earn achievements" when RetroAchievements doesn't know that file, and which files it does know.
- Profile, "Diamond trophies": choose a game to see its animation again. Without one: earn every achievement of a small game.

## 4. Achievements offline
- In a game's options: "Download achievements". Settings, RetroAchievements has it for all games.
- Turn on airplane mode, play and earn one: it says so, and the list shows "Waiting to be sent". Go online and open Simu: it is sent.

## 5. Friends
- The new tab shows who you follow in Sink. Open someone: their posts from Sink and Pod-Sink, newest first.
- Y finds people. Follow someone and look in Sink: they are in your list there too. Unfollow is under Options.

## 6. Now playing (after the rules)
- The friends tab asks once whether to show what you play. Say yes and start a game.
- Look at your page with a second account, or in the Firebase console: Sink Accounts, `playing`, your name. `on` is true, and false after you leave the game.
- Settings, Sink account: turn "Show what I play" off, and the entry is gone.

## 7. Listening to
- Play a song in Sink, wait half a minute, and open your page (Settings, Sink account, Your feed): "Listening to …". The same with an episode in Pod-Sink.

## 8. Posts (after the rules)
- Say yes to the second question. Play a game for 5 minutes or more and leave it. Your feed has "Played … for … min". Play it again: the same post grows.
- Earn an achievement: it comes within moments of leaving the game, if RetroAchievements is connected with its web key.
- Delete a post in your feed. It stays away.
- Sink shows these posts once its own update is done (`docs/SINK-PROMPT.md`).

## PlayStation on the card
- Open PlayStation. Each game is there once: the CHD hides the old files. Try a few, also one with several discs.
- For new games on several discs: the panel's options, "Make all playlists".
- Delete the old `.bin` and `.cue` files only after that.

If something crashes, connect the phone by USB and tell Claude which game and when.
