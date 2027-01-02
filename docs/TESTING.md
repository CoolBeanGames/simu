# Testing 0.11.0 to 0.38.0

Simu updates itself: Settings, About and updates, Check for updates. It should say 0.38.0.

The database rules are published already. Don't publish `accounts.rules` from an older Simu: it would switch off posting for every Sink app.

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
- Settings, Emulation: every group of RetroArch's settings is there and opens where it says.

## 2. PSP
- Games tab, Start on PSP, Emulator, "Bring saves from the PPSSPP app". Start The 3rd Birthday: your save is in the game's own load screen, and your save state is in RetroArch's menu, slot 0.
- Keep the PPSSPP app until you have seen both.

## 3. GameCube
- The folder `gcn` on the card is empty: put a game in it (iso, rvz, gcm, ciso, gcz). RVZ is the smallest.
- The first start downloads the core and its files (about 12 MB).
- Your phone is on the low side for GameCube. If a game is slow: RetroArch's menu, Core options, Graphics, Internal Resolution 1x, and Shader Compilation "Async (Skip Rendering)".
- A Wii disc gives a message instead of starting.

## The level counts games only (0.38.0)
Tested with a local copy of the database. Never tried on a phone or with the real one.
- Profile, Level: XP from playing, awards, RetroAchievements and, if you have any, Game Tracker. Your level may be lower than before, because listening no longer counts. Nothing you played or earned is gone.
- Game Tracker 1.8.0 or newer should show the same level once both apps have synced.
- Friends and people's pages: no level beside the names any more.

## Signing up and the waitlist (0.37.0)
Tested with a local copy of the database and its published rules, with made-up people. Never tried on a phone or with the real database.
- You stay signed in, and nothing about your account changes. Don't sign out just to try this.
- With a Google account that never used Sink: Settings, Connections, Sink account, Sign in with Google. While it's full it says "New accounts are full right now", and "Join the waitlist" opens sinkme.app in the browser. Until you have set the limit on the website, it is full for everybody new.
- "Sign out" there brings you back. Games, saves and achievements work as before without an account.
- When there is room: "Look again", then choose a user name. This makes a real account.
- On the website, switch new pictures off, and post a screenshot from Simu: it says that pictures can't be added right now, and your words are kept. Switch them on and try the post again.

## Only what was made in Simu (0.36.0)
Tested against the Firebase emulator. Never tried on a phone or with the real posts.
- Friends, Latest, and the pages of a few people: only games played, achievements, trophies, screenshots and reviews from Simu. Nothing about music or podcasts, and nothing written on sinkme.app or in another app.
- The line under a friend says what they play in Simu, never what they listen to.
- Someone who never used Simu: "Nothing posted in Simu yet". They are still in your list.
- In Latest, go down a few posts, open one and press Back: you are still at the same one.

## The buttons, while Select is held (0.35.0)
The bar itself was tested, and the native code compiles. Nothing of it ever ran in a game.
- In a game, hold Select: after a moment a bar at the bottom shows the buttons for screenshot, recording, quick menu and save states. It goes away when you let go.
- The game goes on behind it, as fast as before. Try a fast one, such as a PS2 game.
- Try each while the bar is there. During a recording it says "Stop recording".
- Look at a screenshot and a video made that way: the bar must not be in them.
- Start and Select still open the menu, and only once: it must not close again by itself.
- A short press of Select goes to the game, and so does a long one. A game that needs Select held gets it all the same.
- Settings, Display and controls: change the quick menu button, start a game anew and try it. The names in the bar are those of your gamepad.

## Writing a review (0.34.0)
Tested with the height that is left above a keyboard of 180 to 210 dp, and with letters twice as large. Never tried with a real keyboard app.
- A game's options, Reviews, Write a review: stars, then you can type at once. The field fills everything above the keyboard, and the line you are writing stays in sight in a long text.
- Press Back in the middle of it, or open another app and close Simu: the text is still there when you write again.
- Send it empty: only the stars are posted. Only the first time it asks whether everyone may read it.
- With a gamepad: Start sends, B goes back to the stars, A opens the keyboard. With a real keyboard: Ctrl and Enter send.
- Screenshots, post one, Change the text: the same field. Search and sign-in: the field has its full height above the keyboard.

## Hints for the other apps (0.32.0)
Tested with a pretend server. Never tried on a phone or with the real one.
- Keep sinkme.app open on the PC while signed in. Write a review or start a game in Simu: it should appear there within a few seconds instead of up to two minutes.
- Alerts about people aren't there yet: they wait for the key, and there is nothing about them in the settings.

## Reviews with stars (0.31.0)
Tested with a local copy of the database and the published rules. Never tried on a phone.
- A game's options, Reviews, Write a review: choose stars with left and right, then Post it. It should be on the page with the average, in your feed, and on sinkme.app.
- Change it, then delete it. It should be gone everywhere.
- In flight mode: write one. Simu says that it's sent when you're online. Turn the internet on again: it should arrive within about 10 minutes.
- The same game from another region or console should show the same reviews, each with its console.
- Play a game for over an hour in all, and at least 20 minutes at once, then close it: Simu asks once whether you want to review it. Is that pleasant, or too much?

## Backup of all saves (0.30.0)
Tested with a pretend place for files only. Never tried on a phone, and never with Google Drive.
- Settings, Connections, Backup of your saves, Saves, Choose the places. Android's picker opens twice: choose Google Drive and press Save both times. The page should then say “Written and checked”. If it says it couldn't be read back or written, tell me the exact words: that is what I can't know from here.
- Play a Super Nintendo game, save in the game, close it. A minute later the time on the page is new, and one of the two files in the Drive app too.
- Flight mode: play, save, close. Simu may say that it couldn't write. Turn the internet on again: within about 15 minutes, or when you open Simu, it is written.
- Saves and their versions: open a game, choose an older version, start the game. Then go back to the newest one the same way.
- Save states have their own switch. The page says how big they are on this phone; they are only written on Wi-Fi.
- With a second device: Use a backup that is there already, choose both files of the first device (A and B). Play on one, then start the same game on the other: it should offer the newer save. Play on both without internet, and it should ask which one counts.
- Your memory card backup from before stays as it is and stops being written once this one is on.
- Does a long game stutter about every 15 minutes? That is when it looks for new saves.

## Deleted accounts (0.29.0)
- Never tried on a phone, and **don't try it with your own account**: a deletion can't be taken back. It was tested on the PC with made-up people.
- What would happen: you delete your account on sinkme.app, open Simu, and it says "Your account is deleted." and is signed out. Games, saves, memory cards, screenshots and play time are all still there.
- What you can check: open Simu without internet, and with it again. You are still signed in both times.

## Hidden people and posts (0.28.0)
Tested against the local Firebase emulator, never on a phone.
- Block someone you follow on sinkme.app, then in Simu: Friends, Options, Refresh. They are gone from the friends, from Latest and from the search. Their page says “You blocked @name”.
- Turn on flight mode and open Simu again: they stay hidden.
- Unblock them on the website and refresh: everything of theirs is back. Blocking also unfollows, so follow them again if you want them among your friends.
- A post that staff deleted doesn't show in Simu, also when it was made in an older app.

## Videos of games (0.27.0)
Never tried on a phone at all: neither the encoders nor the speed. Only games that run inside Simu can be recorded, not NetherSX2, PPSSPP or Android games.
- In a Super Nintendo game press Select and L: a small red sign with the time shows up at the top right. Press them again: “Video saved”.
- Home, Screenshots: the video is there. Play it. Are picture and sound right and together, also after 10 minutes? Are the colors and the shape of the picture right?
- The same with a PS1, a PSP, a GameCube and a PS2 game. Does the game get slower while it records? Does the phone get hot?
- Open the menu while it records, wait, go on: the pause isn't in the video.
- Close the game while it records: the video shows up in Simu a moment later. Also swipe Simu away in the middle and open it again.
- Press X on a video: YouTube opens with it. Nothing is uploaded until you finish it there. Does YouTube take the file?
- Settings, Display and controls, Video button: choose others. Those of the screenshot button aren't taken.

## Screenshots in Google Photos (0.26.0)
Never tried with the Google Photos app.
- Settings, Display and controls, Google Photos, Turn on. Take a screenshot in a game and close the game.
- In Google Photos: your picture at the top, Photos settings, Backup, Back up device folders. Is “Simu” there? Turn it on. The names of these menus change from time to time: are they still right in Simu's text?
- Does the screenshot arrive at photos.google.com?
- Delete a screenshot in Simu: its copy in Pictures/Simu goes too, and the one in Google Photos stays.

## Memory cards (0.25.0)
Never tried on a phone: the cards themselves (only cards made in the tests), RetroArch with a card in a slot, and the backup in Google Drive.
- Press Start on PlayStation in the games tab, Memory cards. Are your PS1 games there, each with its card? Open one: are the names, icons and sizes of the saves right?
- Copy the card of a game you don't mind (Make a copy). Put the copy in slot 1, start the game: does it see the save? Save in the game, close it: is the new save on the copy, and is the game's own card as it was?
- Make a card, put it in slot 2, start a game with swanstation, and copy a save to it in the game. Close the game: is it on the card?
- Take both cards out. The game has its own card again.
- PS2: after the first game with ARMSX2 there are Mcd001 and Mcd002. Are the saves on them shown, with their dates? Make a card, put it in slot 2; the game should offer to format it.
- Backup: Memory cards, Backup, Choose the place, Google Drive, Save. It should say when it was written. Is “Simu memory cards.zip” in the Drive app, and newer after the next game? Also try it offline: Simu has to say that it didn't work, or the file has to arrive later.
- Bring cards back from a backup: choose that file. It should say that every card is here already.

## PS2 inside Simu (0.24.0)
Never tried on a phone. NetherSX2 stays as it is and stays the default while it is installed.
- Pick one PS2 game, Start, Details, Play with, ARMSX2. Start it: the core is downloaded once (14 MB).
- Simu asks for a PS2 BIOS. Choose the file of your own console. NetherSX2's copy can't be read, so you need the original file.
- Does the game start? How fast is it, and does the phone get hot? Too slow: menu in the game, Core Options, Internal Resolution 1x, EE Cycle Rate 75%.
- Try the buttons and both sticks, save in the game, save a state and load it, take a screenshot, and close the game.
- Achievements don't work with ARMSX2 yet: Simu says so on the page of the game. LRPS2 may earn them, but is less finished.
- To go back: Play with, Same as the other games.

## Screenshots and pictures (0.23.0)
- In a game, hold Select and press RB: "Screenshot saved" shows for a moment at the bottom right. Another button: Settings, Display and controls, Screenshot button.
- Home tab, Screenshots: A shows it large, X posts it. Change the text or leave it. Look at your feed in Simu and on sinkme.app.
- Earn two or three achievements in one sitting and leave the game. Simu asks once about pictures. Then your feed has one post with all of them in one picture.
- The same in airplane mode. Go online, also without opening Simu: the post comes by itself within some minutes, with the time you played.
- Delete a post with a picture in your feed: its picture is gone too.
- Friends, Latest: pictures that others post in any Sink app show while you scroll. A opens one; Start, "Report this picture" hides it.

## New menus (0.21.0)
- Start on a game: Achievements is the large button at the top. Y marks a favorite right there.
- Open it: a wall of pictures, and the box above tells about the selected one.
- Scrape: this game, one picture, its console, or everything.
- Select searches from anywhere.
- Covers have a trophy where your file can earn something, with a cloud until its list is here. Favorites show how many of how many, and a diamond when you have all.
- The green ribbons flow. If it makes the phone warm or slow: Settings, Display and controls, Moving background.
- The corner shows the connection next to the battery. Turn on airplane mode: it turns red.

## Select, trophies and achievements (0.20.0)
- On the dashboard and in settings, Y opens the favorites at the left; A plays, X removes, Y or B closes.
- Save states: hold Select and press the top button (Y on most gamepads). Since 0.35.0 holding Select alone no longer opens them.
- Open the quick menu, go somewhere deep, close it and open it again: it starts at the top.
- A game's page says "This version can't earn achievements" when RetroAchievements doesn't know that file, and which files it does know.
- Profile, Achievements, "Diamond trophies": choose a game to see its animation again. Without one: earn every achievement of a small game.

## 4. Achievements offline
- Nothing to do: lists come by themselves while you are on Wi-Fi, one per second. The corner of the dashboard says how far it is, and the cloud beside a trophy goes away.
- Turn on airplane mode, play and earn one: it says so, and the list shows "Waiting to be sent". Go online and open Simu: it is sent.

## 5. Friends
- The new tab shows who you follow in Sink. Open someone: what they posted in Simu, newest first.
- Select finds people. Follow someone and look in Sink: they are in your list there too. Unfollow is under Options.

## 6. Now playing
- The friends tab asks once whether to show what you play. Say yes and start a game.
- Look at your page with a second account, or in the Firebase console: Sink Accounts, `playing`, your name. `on` is true, and false after you leave the game.
- Settings, Connections, Sink account: turn "Show what I play" off, and the entry is gone.

## 8. Posts
- Say yes to the second question. Play a game for 5 minutes or more and leave it. Your feed has "Played … for … min". Play it again: the same post grows.
- Earn an achievement: it comes within moments of leaving the game.
- Delete a post in your feed. It stays away.
- Since 0.22.0 they are in Sink Accounts, with everyone's. Open Simu once while online: after a minute the posts from before are there too, and sinkme.app shows each of them once.
- Delete one on the website: it is gone in Simu, also after you play that game again the same day.

## PlayStation on the card
- Open PlayStation. Each game is there once: the CHD hides the old files. Try a few, also one with several discs.
- For new games on several discs: the panel's options, "Make all playlists".
- Delete the old `.bin` and `.cue` files only after that.

If something crashes, connect the phone by USB and tell Claude which game and when.
