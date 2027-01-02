# Simu

Your games on Android, styled after the Xbox 360's NXE dashboard. It lists the games in your folders and plays them with RetroArch, which is built in. This includes PSP, GameCube and PlayStation 2. PS2 games need the BIOS of your own console. Simu shows what is on your PS1 and PS2 memory cards, lets you make cards and put them in, and can back them up to a file in your Google Drive. Select and the left shoulder button record a video of a game inside Simu, which you can hand to YouTube. Screenshots can go to Google Photos by themselves, once you switch that on in Simu and in Google Photos. PSP saves and save states from the PPSSPP app come along. PSP games can also start in PPSSPP and PS2 games in NetherSX2, when those are installed. It contains no games. Needs a 64-bit device with Android 8 or newer.

- **Games:** choose one folder with a folder per system inside (`snes`, `psx`, `psp`...). An `.m3u` playlist stands for its discs; `.cue` and `.gdi` hide their tracks. Android apps have a section of their own.
- **RetroArch inside:** its quick menu, settings, core options, controls, cheats and shaders, all in Simu's look. Hold Select during a game to see the buttons for screenshots, recording, the menu and save states. Cores are downloaded when a game first needs them. Saves lie in `RetroArch/`, where the separate app has them too.
- **Save states with pictures:** the game's menu shows what each slot holds and from when.
- **Controls** per console and per game: press the button you want for each one, on your own gamepad.
- **Achievements:** sign in to RetroAchievements and earn them while playing, also without internet: a game you started once online, or whose list you downloaded, works offline, and what you earn is sent later with its real time. Unlocks count as casual, not hardcore.
- **Account:** the shared Sink account. Play history, favorites and level follow you.
- **Artwork:** covers, screenshots, logos and square pictures, also for Android games, from pictures on the device, Libretro Thumbnails, RetroAchievements and Google Play; with your own keys also ScreenScraper, SteamGridDB, TheGamesDB and IGDB.
- **Bulk select:** press X in a list to mark several games, then delete, scrape, convert or make playlists for all of them.
- **Delete by tag:** all games marked Japan, Demo, Prototype and so on, or everything without a tag you like, in all or some systems.
- **File names** below the titles, so you see region and version. Can be turned off.
- **Batteries:** the device, a wireless gamepad and Bluetooth headphones, in the corner of every screen.
- **Your own touch:** a song per game that plays while it is in front, and a picture per system.
- **Reviews:** give a game 1 to 5 stars, with words if you like, and read what others think of it, whatever the region or console.
- **Listening:** see what your friends listened to in Sink and Pod-Sink, an hour at a time, with the covers.
- **Backup of your saves:** of all games, by itself while you play, in files you choose once, for example in your Google Drive. With older versions, for a new phone, and between two devices: a newer save is offered before the game starts and never replaces yours silently.
- **Optional:** an FTP server for copying games, use as home screen.
- A start video plays when Simu is opened fresh; any button or a tap skips it.
- Everything works with a gamepad or by touch. Always in landscape.

## Working on it

| Command | What it does |
|---|---|
| `python tools/test.py` | Every test, on the local Firebase emulator. Screenshots land in `app/build/screens` |
| `python tools/native.py` | Gets and builds RetroArch, needed before the app is built. `--abi x86_64` also for an Android emulator, then build the app with `-Ppc` |
| `python tools/failures.py` | What failed in the last run |
| `python tools/release.py "What is new"` | Tests, builds, tags and publishes. Raise `versionCode` and `versionName` and commit first |
| `python tools/arcade.py` | Updates the arcade titles |

Code is in this repo; APKs go to the public `CoolBeanGames/simu-releases`, where the app looks for updates.
Signing needs `keystore.properties` and its keystore, which exist only on the owner's PC. **Without that keystore no installed copy can be updated: keep a backup.**

## License
Genres of games (`app/src/main/assets/genres.txt.gz`) are from Wikidata (CC0) and [libretro-database](https://github.com/libretro/libretro-database) (CC BY-SA 4.0).


Simu's code is free software under the [GNU General Public License, version 3](LICENSE) or later, without any warranty. As an additional permission, it may be combined with Google's Play services and sign-in libraries.
The start video, music, sounds and pictures belong to their makers and aren't covered by it.

It contains [RetroArch](https://github.com/libretro/RetroArch) (GPLv3 or later), changed as listed in `tools/native.py` and `native/retroarch`. The cores it downloads have licenses of their own. Simu isn't made or endorsed by the RetroArch team, Microsoft, or any maker of consoles.
