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

## Done (drafts on this branch, never compiled)
- SaveHistory.kt (versions, who is ahead, restore), SaveBackup.kt (places, two files, other devices), SavePages.kt (pages, job, question before a game), SavesTest.kt.

## Next
1. Put it on top of 0.29.0 (main).
2. Wire it up: App.backups (after cards, cardBackup, net), RetroFiles.states(), Psp.saveTitle(folder) from PARAM.SFO, ListPage ids "backup", "saves", "save:<key>", MainActivity.makeBackup(x, n, both) and openBackups() (several files; if none is a new backup, try CardBackup.bring), newerSaves() before started(g), BackupJob in the manifest and planned at a game's start and after a failure, Backups.run() in resumed(), cardBackup.run() only while the new one is off.
3. Hide the old Drive page; the backup item of the memory card page leads to the new page.
4. Mend a folder left as ".simu-old-x" after a crash in the middle of restoring.
5. Compile, tests, screens, docs/TESTING.md, README, HANDOFF.md. Release only when all of it is done.
