package com.simu.app

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.net.Socket
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class CoreTest {
    @Test fun retroArchsSettingsStayThePersons() {
        val old = listOf("# mine", "menu_driver = \"ozone\"", "video_vsync = \"false\"", "strange line")
        assertEquals(listOf("# mine", "menu_driver = \"simu\"", "video_vsync = \"false\"", "strange line", "new = \"1\""), RetroFiles.merge(old, mapOf("menu_driver" to "simu", "new" to "1")))
        assertEquals(old, RetroFiles.merge(old, emptyMap()))
    }

    @get:Rule val tmp = TemporaryFolder()
    private fun file(path: String, text: String = "x") = File(tmp.root, path).apply { parentFile!!.mkdirs(); writeText(text) }
    private fun scan(assigned: Map<String, String> = emptyMap()) = Scanner.scan(tmp.root, assigned).map { it.id }

    @Test fun playlistsHideTheirDiscs() {
        file("psx/FF7.m3u", "\uFEFF#EXTM3U\r\nFF7 (disc 1).cue\r\ndiscs\\FF7 (Disc 2).chd\r\n")
        file("psx/FF7 (Disc 1).cue", "FILE \"FF7 (Disc 1).bin\" BINARY\n  TRACK 01 MODE2/2352"); file("psx/FF7 (Disc 1).bin"); file("psx/discs/FF7 (Disc 2).chd")
        file("psx/Crash.cue", "FILE Crash.bin BINARY"); file("psx/Crash.bin"); file("psx/Crash.sav"); file("psx/Tekken 3.chd"); file("psx/Loose.bin")
        file("dc/Sonic.gdi", "3\n1 0 4 2352 track01.bin 0\n2 756 0 2352 \"track 02.raw\" 0"); file("dc/track01.bin"); file("dc/track 02.raw")
        assertEquals(setOf("psx/FF7.m3u", "psx/Crash.cue", "psx/Tekken 3.chd", "psx/Loose.bin", "dreamcast/Sonic.gdi"), scan().toSet())
    }

    @Test fun discsFindEachOther() {
        assertEquals("Final Fantasy VII (USA)", Discs.base("Final Fantasy VII (USA) (Disc 2)")); assertEquals("X (USA) (Rev 1)", Discs.base("X (USA) (Disc 1 of 3) (Rev 1)"))
        assertEquals(listOf("2", "1", "B", null), listOf("a (Disc 2)", "a [CD01]", "a (Disk B)", "a (USA)").map(Discs::number))
        for (n in listOf("G (USA) (Disc 10).chd", "G (USA) (Disc 2).chd", "G (USA) (disc 1).chd", "G (Europe) (Disc 1).chd", "H (Disc 1)/H (Disc 1).cue", "H (Disc 2)/H (Disc 2).cue", "Alone (Disc 1).chd")) file("psx/$n")
        fun games() = Scanner.scan(tmp.root)
        fun set(start: String) = games().first { it.stem.startsWith(start) }.let { Discs.of(it, games()) }
        assertEquals(listOf("G (USA) (disc 1)", "G (USA) (Disc 2)", "G (USA) (Disc 10)"), set("G (USA)").map { it.stem })
        assertEquals(1, set("Alone").size)
        assertEquals("psx/G (USA).m3u", Discs.write(set("G (USA)")).id); assertEquals("G (USA) (disc 1).chd\nG (USA) (Disc 2).chd\nG (USA) (Disc 10).chd\n", File(tmp.root, "psx/G (USA).m3u").readText())
        assertEquals("psx/H.m3u", Discs.write(set("H")).id); assertEquals("H (Disc 1)/H (Disc 1).cue\nH (Disc 2)/H (Disc 2).cue\n", File(tmp.root, "psx/H.m3u").readText())
        // Hidden, not deleted.
        assertEquals(setOf("psx/G (USA).m3u", "psx/G (Europe) (Disc 1).chd", "psx/H.m3u", "psx/Alone (Disc 1).chd"), scan().toSet()); assertTrue(File(tmp.root, "psx/G (USA) (Disc 2).chd").exists())
    }

    @Test fun aConvertedGameHidesItsOriginal() {
        file("psx/A.cue", "FILE A.bin BINARY"); file("psx/A.bin"); file("psx/A.chd"); file("psp/B.iso"); file("psp/B.chd"); file("psp/C.iso"); file("genesis/D.bin")
        assertEquals(setOf("psx/A.chd", "psp/B.chd", "psp/C.iso", "genesis/D.bin"), scan().toSet())
    }

    @Test fun foldersFindTheirSystem() {
        for ((name, id) in mapOf("PS1" to "psx", "Sega - Mega Drive - Genesis" to "genesis", "Super Nintendo" to "snes", "PSP" to "psp", "Mega_Drive" to "genesis", "Game Boy Advance" to "gba", "mame" to "arcade", "TurboGrafx-16" to "pce")) assertEquals(name, id, Systems.forFolder(name)?.id)
        file("my roms/a.sfc"); file("snes/b.sfc"); file("snes/.hidden/c.sfc"); file("snes/readme.txt"); file("loose.sfc")
        assertEquals(listOf("snes/b.sfc"), scan())
        assertEquals(setOf("snes/a.sfc", "snes/b.sfc"), scan(mapOf("my roms" to "snes")).toSet())
        assertEquals(emptyList<String>(), scan(mapOf("snes" to "")))
        // No folder name may belong to two systems.
        val names = Systems.all.flatMap { s -> (s.thumbs + s.id + s.name).map { it to s.id } }.filter { it.first != "FBNeo - Arcade Games" }
        for ((n, id) in names) assertEquals(n, id, Systems.forFolder(n)?.id)
        assertEquals(Systems.all.size, Systems.all.map { it.id }.toSet().size)
    }

    @Test fun missingFoldersAreMade() {
        file("PS1/Crash.chd"); file("snes/a.sfc", "keep"); file("my roms/b.gb")
        fun names() = tmp.root.list()!!.toSet()
        Scanner.addFolders(tmp.root, mapOf("my roms" to "gb"))
        assertEquals(setOf("PS1", "snes", "my roms", "nes", "ps2", "psp", "gbc", "gba", "n64", "gcn", "dreamcast", "genesis", "saturn", "jaguar"), names())
        assertEquals("keep", File(tmp.root, "snes/a.sfc").readText())
        file("gcn/Metroid Prime.rvz"); assertTrue("gc/Metroid Prime.rvz" in scan())
        val before = names(); Scanner.addFolders(tmp.root, mapOf("my roms" to "gb")); assertEquals(before, names())
        val empty = tmp.newFolder("empty"); Scanner.addFolders(empty); assertEquals(Scanner.STARTERS.toSet(), empty.list()!!.toSet())
    }

    @Test fun titlesReadWell() {
        assertEquals("The Legend of Zelda - A Link to the Past", titleOf("Legend of Zelda, The - A Link to the Past (USA) (Rev 1)"))
        assertEquals("Final Fantasy VII (Disc 2)", titleOf("Final Fantasy VII (USA) (Disc 2) [!]"))
        assertEquals("(Demo)", titleOf("(Demo)"))
        fun tags(s: String) = Tags.of(s).map { it.name }
        for ((s, t) in listOf("X (USA)" to "USA", "X [US]" to "USA", "X (U) [!]" to "USA", "X [EUROPE]" to "Europe", "X (USA, Europe) (Rev 1)" to "USA Europe", "X (JUE)" to "USA Europe Japan", "X (JP)" to "Japan", "X [TAIWAN]" to "Taiwan",
            "X (Europe) (En,Fr,De,Es,It)" to "Europe", "X (Proto 2)" to "Prototype", "X (USA) (Beta)" to "USA Beta", "X (Demo) (Kiosk)" to "Demo", "X [b1]" to "Bad dump", "X (E) [h2C]" to "Europe Hack", "X [T+Eng1.0_Foo]" to "Translation", "X (Unl)" to "Unlicensed",
            "X (Disc 1)" to "", "X (Disk B)" to "", "X (B)" to "", "X (T)" to "", "X (a)" to "", "X (1995)(Sega)" to "", "Europe Demo World" to "", "X (Fr)" to "", "X (Us)" to "", "X [U]" to "", "X" to "", "X (Track 1)" to "", "World Cup USA 94 (Japan)" to "Japan"))
            assertEquals(s, t.split(' ').filter { it.isNotEmpty() }.toSet(), tags(s).flatMap { it.split(' ') }.toSet())
        assertEquals("no spelling twice", Tags.ALL.sumOf { it.also.size + 1 }, Tags.ALL.flatMap { it.also.toList() + it.name.lowercase() }.toSet().size)
        fun goes(s: String, vararg p: String, any: Boolean = false, without: Boolean = false, untagged: Boolean = false) = TagRule(p.toSet(), without, any, untagged).matches(Tags.of(s))
        assertTrue(goes("X (Europe)", "Europe")); assertFalse(goes("X (USA, Europe)", "Europe")); assertTrue(goes("X (USA, Europe)", "Europe", "USA")); assertTrue(goes("X (USA, Europe)", "Europe", any = true))
        assertTrue(goes("X (USA) (Demo)", "Demo")); assertFalse(goes("X", "Demo", any = true)); assertFalse(goes("X (USA)"))
        assertTrue(goes("X (Japan)", "USA", without = true)); assertFalse(goes("X (USA, Europe)", "USA", without = true)); assertTrue(goes("X (Demo)", "USA", without = true)); assertFalse(goes("X", "USA", without = true))
        assertTrue(goes("X", "USA", without = true, untagged = true)); assertFalse("nothing ticked, nothing goes", goes("X", without = true, untagged = true)); assertFalse(goes("X (Japan)", without = true, untagged = true))
        assertEquals(matchKey("Pokémon - Red & Blue"), matchKey("Pokemon: Red and Blue (USA, Europe)"))
        assertEquals(matchKey("The Lion King"), matchKey("Lion King, The (USA)"))
        assertEquals(listOf(0, 2, 3), listOf(jump(listOf("a1", "a2", "b", "c"), 2, -1), jump(listOf("a1", "a2", "b", "c"), 0, 1), jump(listOf("a1", "a2", "b", "c"), 2, 1)))
    }

    /** The table that every Sink app tests its game keys with. */
    @Test fun gameKeysOfReviews() {
        val o = JSONObject(javaClass.getResourceAsStream("/game-keys.json")!!.bufferedReader().use { it.readText() })
        val wrong = o.keys().asSequence().filter { (if (o.isNull(it)) null else o.getString(it)) != reviewKey(it) }.map { "$it: ${reviewKey(it)}, not ${o.opt(it)}" }.toList()
        assertTrue(o.length() > 80); assertEquals(emptyList<String>(), wrong)
    }

    @Test fun historyMergesWithoutCountingTwice() {
        val a = Stats().played("one", "snes/x", 600, 10, true).toggleFav("snes/x", 5)
        val b = Stats().played("two", "snes/x", 300, 20, true)
        val m = a.merge(b)
        assertEquals(m, b.merge(a)); assertEquals(m, m.merge(a).merge(b))
        assertEquals(Play(2, 900, 20), m.games["snes/x"])
        assertEquals(m, Stats.fromJson(m.toJson()))
        assertFalse(m.merge(a.toggleFav("snes/x", 1)).fav("snes/x"))
        assertThrows(IllegalArgumentException::class.java) { Stats.fromJson("""{"app":"game-tracker","items":{}}""") }
    }

    @Test fun retroAchievementsAreWorthLittle() {
        assertEquals(0, buildProfile(Stats()).xp)
        val p = buildProfile(Stats(ra = RaTotals("me", 40, 2, 1)))
        assertEquals("60 for the achievements, 5 for the first and 50 for a diamond", 115, p.xp)
        val played = buildProfile(Stats().played("d", "snes/x", 3600, 1, true).played("d", "android/com.y", 99999, 1, true), 1000)
        assertEquals(1, played.games); assertEquals(20 + 25 + 25, played.xp); assertEquals(1070, played.total); assertEquals(5, played.level)
        assertEquals(played.awards.size, played.awards.map { it.id }.toSet().size)
    }

    @Test fun genresEarnTrophies() {
        Genres.source = { java.io.File("src/main/assets/genres.txt.gz").inputStream() }
        try {
            val g = Genres.of(listOf("psp/3rd Birthday, The (USA).iso", "psx/Tekken 3 (USA).chd", "psx/No Such Game Anywhere (USA).chd"))
            assertTrue('r' in g.getValue("psp/3rd Birthday, The (USA).iso")); assertTrue('f' in g.getValue("psx/Tekken 3 (USA).chd")); assertEquals("", g.getValue("psx/No Such Game Anywhere (USA).chd"))
            val s = listOf("Tekken", "Tekken 2", "Tekken 3").fold(Stats()) { s, t -> s.played("d", "psx/$t (USA).chd", 60, 1, true) }
            val a = buildProfile(s).awards.associateBy { it.id }
            assertTrue(a.getValue("genre-fighting-3").earned); assertFalse(a.getValue("genre-fighting-10").earned); assertEquals(0L, a.getValue("genre-puzzle-3").have); assertEquals("Genres", a.getValue("genre-fighting-3").group)
            assertTrue("the old ones are still there", a.keys.containsAll(listOf("games-1", "systems-3", "hours-1", "one-5", "favs-10")))
        } finally { Genres.source = null }
    }

    @Test fun hashesFollowRetroAchievements() {
        fun g(sys: String, name: String, b: ByteArray) = Game(sys, File(tmp.root, name).apply { writeBytes(b) }.path, name)
        val rom = ByteArray(0x2000) { (it * 7).toByte() }
        val plain = md5(rom)
        assertEquals(plain, raHash(g("gb", "a.gb", rom)))
        assertEquals(plain, raHash(g("nes", "a.nes", byteArrayOf(0x4E, 0x45, 0x53, 0x1A) + ByteArray(12) + rom)))
        assertEquals(plain, raHash(g("snes", "a.smc", ByteArray(512) + rom)))
        val z64 = rom.copyOf().also { it[0] = 0x80.toByte(); it[1] = 0x37; it[2] = 0x12; it[3] = 0x40 }
        val v64 = ByteArray(z64.size) { z64[it xor 1] }; val n64 = ByteArray(z64.size) { z64[it xor 3] }
        for ((n, b) in listOf("a.z64" to z64, "a.v64" to v64, "a.n64" to n64)) assertEquals(n, md5(z64), raHash(g("n64", n, b)))
        val zip = java.io.ByteArrayOutputStream().also { o -> ZipOutputStream(o).use { z -> z.putNextEntry(ZipEntry("info.txt")); z.write(1); z.putNextEntry(ZipEntry("a.gb")); z.write(rom) } }.toByteArray()
        assertEquals(plain, raHash(g("gb", "a.zip", zip)))
        assertEquals(md5("mslug".encodeToByteArray()), raHash(g("arcade", "mslug.zip", rom)))
        assertNull(raHash(g("psx", "a.chd", rom)))
    }

    @Test fun achievementsAreRead() {
        val g = RetroAchievements.parseGame(JSONObject("""{"ID":1,"Title":"Sonic","ImageIcon":"/i.png","ImageBoxArt":"/b.png","Achievements":{"9":{"ID":9,"Title":"B","Description":"d","Points":5,"BadgeName":"1","DisplayOrder":2},"8":{"ID":8,"Title":"A","Description":"d","Points":10,"BadgeName":"2","DisplayOrder":1,"DateEarned":"2026-01-01","DateEarnedHardcore":"2026-01-01"}}}"""))
        assertEquals(1, g.have); assertEquals(2, g.total); assertEquals(listOf("A", "B"), g.achievements.map { it.title }); assertTrue(g.achievements[0].hardcore)
        assertTrue(RetroAchievements.badge(g.achievements[1]).endsWith("1_lock.png"))
        assertEquals(0, RetroAchievements.parseGame(JSONObject("""{"ID":1,"Title":"x","Achievements":[]}""")).total)
    }

    @Test fun coversMatchTheRightRegion() {
        val names = listOf("Super Metroid (Europe) (En,Fr,De)", "Super Metroid (Japan, USA) (En,Ja)", "Super Metroid (USA) (Beta)", "Sonic _ Knuckles (World)", "Super Mario World (USA)")
        assertEquals("Super Metroid (Japan, USA) (En,Ja)", ArtStore.bestNames(names, "Super Metroid (USA)", 1).single())
        assertEquals("Super Metroid (Europe) (En,Fr,De)", ArtStore.bestNames(names, "Super Metroid (Europe) (En,Fr,De)", 1).single())
        assertEquals("Sonic _ Knuckles (World)", ArtStore.bestNames(names, "Sonic & Knuckles (World)", 1).single())
        assertEquals(emptyList<String>(), ArtStore.bestNames(names, "Super Mario Kart (USA)", 1))
    }

    @Test fun updatesCompareVersions() { assertTrue(isNewer("0.10.0", "0.9.9")); assertFalse(isNewer("1.0", "1.0.0")); assertFalse(isNewer("0.1.0", "0.2.0")) }

    // ---- Saves ----

    private class Cloud : SaveCloud {
        val files = LinkedHashMap<String, Pair<RemoteFile, ByteArray>>()
        override fun list() = files.values.map { it.first }
        override fun download(f: RemoteFile) = files.values.first { it.first.id == f.id }.second
        override fun upload(path: String, data: ByteArray, modified: Long, replaces: RemoteFile?) = RemoteFile(replaces?.id ?: path, path, md5(data), modified).also { files[path] = it to data }
    }
    private inner class Phone(name: String, val cloud: Cloud) {
        val saves = File(tmp.root, "$name/saves").apply { mkdirs() }
        val backups = File(tmp.root, "$name/backups")
        val last = HashMap<String, String>()
        fun save(text: String, at: Long, name: String = "Zelda.srm") = File(saves, name).run { parentFile!!.mkdirs(); writeText(text); setLastModified(at) }
        fun read(name: String = "Zelda.srm") = File(saves, name).takeIf { it.exists() }?.readText()
        fun sync() = SaveSync(mapOf("s" to saves), backups, cloud, last, "now").run()
        fun kept() = backups.walkTopDown().filter { it.isFile }.map { it.readText() }.toList()
    }

    @Test fun savesTravelBothWays() {
        val c = Cloud(); val a = Phone("a", c); val b = Phone("b", c)
        a.save("one", 1_000_000)
        assertEquals(SyncResult(up = 1), a.sync()); assertEquals(SyncResult(down = 1), b.sync()); assertEquals("one", b.read())
        assertEquals(SyncResult(), a.sync()); assertEquals(SyncResult(), b.sync())
        // Newer content wins even when that device's clock is behind.
        b.save("two", 500_000)
        assertEquals(SyncResult(up = 1), b.sync()); assertEquals(SyncResult(down = 1), a.sync()); assertEquals("two", a.read()); assertEquals(listOf("one"), a.kept())
        // A deleted save comes back instead of being deleted everywhere.
        File(a.saves, "Zelda.srm").delete(); a.sync(); assertEquals("two", a.read())
    }

    @Test fun nothingIsLostInAConflict() {
        val c = Cloud(); val a = Phone("a", c); val b = Phone("b", c)
        a.save("start", 1_000_000); a.sync(); b.sync()
        a.save("from a", 3_000_000); b.save("from b", 2_000_000)
        a.sync()
        assertEquals(SyncResult(down = 1, conflicts = 1), b.sync()); assertEquals("from a", b.read()); assertTrue("from b" in b.kept())
        a.save("older", 4_000_000); b.save("newer", 5_000_000)
        a.sync(); assertEquals(1, b.sync().conflicts); assertEquals("newer", b.read()); assertTrue("older" in b.kept()); a.sync(); assertEquals("newer", a.read())
        // First sync of a device that already has another save.
        val d = Phone("d", c); d.save("mine", 9_000_000); assertEquals(1, d.sync().conflicts); assertEquals("mine", d.read()); assertTrue("newer" in d.kept())
    }

    @Test fun cloudPathsCantLeaveTheFolder() {
        val c = Cloud(); val a = Phone("a", c)
        c.upload("s/../../evil", "x".encodeToByteArray(), 1, null); c.upload("other/x", "x".encodeToByteArray(), 1, null)
        assertEquals(SyncResult(), a.sync()); assertFalse(File(tmp.root, "evil").exists()); assertFalse(File(tmp.root, "a/evil").exists())
    }

    // ---- FTP ----

    private inner class Client(port: Int) {
        val s = Socket(InetAddress.getLoopbackAddress(), port).apply { soTimeout = 10_000 }
        val r = s.getInputStream().bufferedReader()
        init { r.readLine() }
        fun ask(line: String): String { s.getOutputStream().write("$line\r\n".encodeToByteArray()); return answer() }
        fun answer(): String { var l = r.readLine(); if (l[3] == '-') { val end = l.take(3) + " "; while (!l.startsWith(end)) l = r.readLine() }; return l }
        private fun data() = ask("EPSV").let { Socket(InetAddress.getLoopbackAddress(), Regex("\\|(\\d+)\\|").find(it)!!.groupValues[1].toInt()) }
        fun get(cmd: String): String { val d = data(); assertTrue(ask(cmd).startsWith("150")); val t = d.getInputStream().readBytes().decodeToString(); assertTrue(answer().startsWith("226")); return t }
        fun put(cmd: String, text: String) { val d = data(); assertTrue(ask(cmd).startsWith("150")); d.getOutputStream().write(text.encodeToByteArray()); d.close(); assertTrue(answer().startsWith("226")) }
    }

    @Test fun ftpMovesFilesInsideTheFolderOnly() {
        val root = File(tmp.root, "roms").apply { mkdirs() }; file("secret.txt", "secret"); file("roms/snes/a b.sfc", "hello world")
        val server = FtpServer(root, "simu", "pw", InetAddress.getLoopbackAddress(), 0).also { it.start() }
        try {
            val c = Client(server.port)
            assertTrue(c.ask("LIST").startsWith("530")); c.ask("USER simu"); assertTrue(c.ask("PASS no").startsWith("530"))
            assertTrue(c.ask("SIZE /snes/a b.sfc").startsWith("530"))
            c.ask("USER simu"); assertTrue(c.ask("PASS pw").startsWith("230"))
            assertTrue(c.ask("CWD snes").startsWith("250")); assertTrue("a b.sfc" in c.get("LIST -a")); assertTrue("size=11" in c.get("MLSD"))
            assertEquals("hello world", c.get("RETR a b.sfc")); c.ask("REST 6"); assertEquals("world", c.get("RETR a b.sfc"))
            c.put("STOR Pokémon.gb", "one"); c.put("APPE Pokémon.gb", "two"); assertEquals("onetwo", File(root, "snes/Pokémon.gb").readText())
            c.ask("REST 3"); c.put("STOR Pokémon.gb", "!"); assertEquals("one!", File(root, "snes/Pokémon.gb").readText())
            assertTrue(c.ask("RETR ../../secret.txt").startsWith("550")); assertTrue(c.ask("SIZE /../secret.txt").startsWith("550")); assertTrue(c.ask("PORT 1,2,3,4,5,6").startsWith("502"))
            assertTrue(c.ask("MKD /gba").startsWith("257")); c.ask("RNFR Pokémon.gb"); assertTrue(c.ask("RNTO /gba/P.gb").startsWith("250")); assertTrue(File(root, "gba/P.gb").exists())
            assertTrue(c.ask("RMD /gba").startsWith("550")); assertTrue(c.ask("DELE /gba/P.gb").startsWith("250")); assertTrue(c.ask("RMD /gba").startsWith("250")); assertTrue(c.ask("RMD /").startsWith("550"))
        } finally { server.stop() }
    }
}
