# Simu

An Android front end for emulators, styled after the Xbox 360's NXE dashboard. It lists the games in your folders and starts them in RetroArch, in PPSSPP for PSP or in NetherSX2 for PS2. It isn't an emulator and contains no games.

- **Games:** choose one folder with a folder per system inside (`snes`, `psx`, `psp`...). An `.m3u` playlist stands for its discs; `.cue` and `.gdi` hide their tracks. Android apps have a section of their own.
- **Achievements:** sign in to RetroAchievements with your user name and web API key.
- **Account:** the shared Sink account. Play history, favorites and level follow you.
- **Artwork:** covers, screenshots, logos and square pictures, also for Android games, from pictures on the device, Libretro Thumbnails, RetroAchievements and Google Play; with your own keys also ScreenScraper, SteamGridDB, TheGamesDB and IGDB.
- **Bulk select:** press X in a list to mark several games, then delete, scrape, convert or make playlists for all of them.
- **Delete by tag:** all games marked Japan, Demo, Prototype and so on, or everything without a tag you like, in all or some systems.
- **File names** below the titles, so you see region and version. Can be turned off.
- **Batteries:** the device, a wireless gamepad and Bluetooth headphones, in the corner of every screen.
- **Your own touch:** a song per game that plays while it is in front, and a picture per system.
- **Optional:** save sync with Google Drive, an FTP server for copying games, use as home screen.
- A start video plays when Simu is opened fresh; any button or a tap skips it.
- Everything works with a gamepad or by touch. Landscape by default.

## Working on it

| Command | What it does |
|---|---|
| `python tools/test.py` | Every test, on the local Firebase emulator. Screenshots land in `app/build/screens` |
| `python tools/failures.py` | What failed in the last run |
| `python tools/release.py "What is new"` | Tests, builds, tags and publishes. Raise `versionCode` and `versionName` and commit first |
| `python tools/arcade.py` | Updates the arcade titles |

Code is in this private repo; APKs go to the public `CoolBeanGames/simu-releases`, where the app looks for updates.
Signing needs `keystore.properties` and its keystore, which exist only on the owner's PC. **Without that keystore no installed copy can be updated: keep a backup.**
