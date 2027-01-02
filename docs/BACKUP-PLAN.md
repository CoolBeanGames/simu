# Backup of the saves of all games: in progress, NOT released

Task from the boss (owner's wish: "backup / restore as your play"): every save Simu can reach is backed up by itself while one plays, and can be brought back: all, one console or one game, with versions, also on a new phone. Newer on another device: offered when a game starts, never replaced silently. No Cloud Console, no Drive API: only files chosen in Android's picker.

## Design
- Files, no folder. Google Drive's provider most likely doesn't allow choosing a folder (ACTION_OPEN_DOCUMENT_TREE). Known since 2019, no newer official word found: uncertain.
- One device writes only its OWN files and only reads those of others. So two devices can never overwrite each other.
- Each device has two files, A and B, written in turns. A write that breaks off hits the older one. Read back and compared before it counts. So the picker asks twice. Drive's upload itself can't be seen: say "written and checked", never "uploaded".
- File: zip with simu-saves.json first (device, time, for each save its versions and every checksum this device ever had), then files/<md5>.gz. Versions are kept the same way on the phone in Simu/save-history.
- A save is a file, or a folder that belongs together (PSP SAVEDATA/x, PCSX2 folder card).
- Who is newer follows from checksums, not clocks: theirs is in my list: nothing. Mine is in their list: theirs is ahead, offer it. Neither: changed on both sides, the person chooses. What is replaced is kept first.
- Versions: the 8 newest, one of each of 4 weeks before, and always the newest one that isn't empty.
- What other devices wrote is fetched at the start and after games, so the question before a game is instant and works offline.
- Save states: own switch, own two files, only on Wi-Fi (they are big; the page shows their size on this phone).
- While a game runs: a job every 15 minutes or later, only files that rested for 10 seconds. On mobile data only the version on the phone is kept.
- The memory card backup of 0.25.0 goes on until the new one is turned on; its file is never touched after that and can still be brought back. Older copies of cards come into the new history.
- Drive.kt: show its page only where it worked before (drive.at > 0). Delete nothing of it.

## Where it stands (2027-01-01, stopped because the usage limit was reached)
- Written and connected to the app; it compiles. On top of 0.29.0.
- Tests: `SavesTest` 3 of 6 pass (finding every save and bringing all back, damaged saves, card backups from before). `CardsTest` passes. The full test run was NOT done on this branch.
- Still failing, causes not looked into yet, can be the test or the app:
  - `onTwoDevices` (SavesTest.kt:82): no offer where one is expected.
  - `twoFilesInTurns...` (line 63): a check after the first write is false.
  - `thePagesAndTheQuestionBeforeAGame` (line 136): a text doesn't show up within 10 seconds (the first page).

## Next
1. Fix these three. Then all tests (`python tools/test.py`), and look at the screens b1 to b6 in app/build/screens.
2. Check that the pages, the two pickers in a row and the question before a game read well. Nothing of this was ever seen.
3. docs/TESTING.md (what to try on the phone: Drive offline, two phones, a new install), README, HANDOFF.md, version 0.30.0. Delete this file's "where it stands" part then.
4. Release only when all of it is done. Never tried on a phone: whether Google Drive lets Simu write the same file again and read it back right away.
5. Apart from this: new rules for `progress` and `playing` are online (refused once `removed/{user}` exists); renew the test copy `tools/firebase/accounts.rules` from the SinkMe repo.
