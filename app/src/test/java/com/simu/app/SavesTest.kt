package com.simu.app

import android.net.Uri
import android.os.Environment
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** A pretend provider such as Google Drive's app: files by their address, and what goes wrong with them. */
object Cloud {
    val files = ConcurrentHashMap<String, ByteArray>()
    /** full, offline, gone (the permission), cut, or dies: the write breaks off with an error. */
    val trouble = ConcurrentHashMap<String, String>()
    @Volatile var written = 0
    fun reset() { files.clear(); trouble.clear(); written = 0 }
    fun place(u: Uri): BackupPlace = object : BackupPlace {
        val k = u.toString()
        fun check() { when (trouble[k]) { "offline" -> throw IOException("offline"); "gone" -> throw SecurityException("gone") } }
        override fun read() = check().let { ByteArrayInputStream(files[k] ?: throw IOException("nothing there")) }
        override fun write() = check().let { files[k] = ByteArray(0); object : ByteArrayOutputStream() {
            override fun write(b: ByteArray, off: Int, len: Int) { if (trouble[k] == "full" && size() + len > 100) throw IOException("No space left"); super.write(b, off, len); if (trouble[k] == "dies") { files[k] = toByteArray().copyOf(size() / 2); throw IOException("connection lost") } }
            override fun close() { written++; files[k] = toByteArray().let { if (trouble[k] == "cut") it.copyOf(it.size / 2) else it } }
        } }
    }
}
class SavesApp : TestApp() { override fun backupPlace(u: Uri) = Cloud.place(u) }

@org.robolectric.annotation.Config(application = SavesApp::class)
class SavesTest : UiTest() {
    private val b get() = a.app.backups
    @Suppress("DEPRECATION") private val shared get() = Environment.getExternalStorageDirectory()
    private var clock = 1_700_000_000_000L
    private fun uri(n: String) = Uri.parse("content://cloud/$n")

    /** Another device, with folders and settings of its own. */
    private inner class Device(val name: String) {
        val dir = File(root.parentFile, "$name-${root.name}").apply { mkdirs() }
        val saves = File(dir, "saves").apply { mkdirs() }
        fun find(): List<Save> = saves.walkTopDown().filter { it.isFile && !it.name.startsWith(".") }.map { val k = it.relativeTo(saves).invariantSeparatorsPath; Save("saves/$k", it.nameWithoutExtension, "snes", it, listOf("" to it)) }.toList()
        val history = SaveHistory(File(dir, "history"), 8, ::find, { File(saves, it.removePrefix("saves/")) })
        val settings = Settings(File(dir, "settings.json"))
        val box = SaveBackup(a.app, settings, "saves", history, { false }, Cloud::place, dir)
        fun own() = apply { settings["backup.saves.1.file"] = uri("${name}A").toString(); settings["backup.saves.2.file"] = uri("${name}B").toString() }
        fun save(text: String, game: String = "Snes9x/Zelda.srm") = File(saves, game).apply { parentFile!!.mkdirs(); writeText(text); setLastModified(clock); clock += 60_000 }
        fun text(game: String = "Snes9x/Zelda.srm") = File(saves, game).takeIf { it.exists() }?.readText()
        fun sees(o: Device) { settings["backup.saves.links"] = listOf("A", "B").joinToString("\n") { uri(o.name + it).toString() }; box.look(true) }
        fun offer() = box.offers().singleOrNull()
        fun take() = offer()!!.let { assertNull(box.restore(it.from, it.line, it.line.now)) }
    }

    @Before fun begin() { Cloud.reset(); clear() }
    @After fun clear() { for (n in listOf("RetroArch", "Simu", "PSP")) File(shared, n).deleteRecursively(); root.parentFile!!.listFiles().orEmpty().filter { it.name.endsWith("-${root.name}") }.forEach { it.deleteRecursively() } }

    @Test fun twoFilesInTurnsAndNothingIsCalledDoneBeforeItIs() {
        val d = Device("one").own(); val s = d.save("first 1"); assertTrue(d.box.run()); assertTrue(d.box.at > 0); assertEquals(setOf("content://cloud/oneA"), Cloud.files.keys)
        d.box.run(); assertEquals("nothing changed", 1, Cloud.written)
        d.save("second 2"); assertTrue(d.box.run()); assertEquals("the other one", 2, Cloud.files.size); val good = Cloud.files["content://cloud/oneB"]!!; val at = d.box.at
        // Everything that can go wrong: the newest good file stays as it is, and the page says so.
        for (x in listOf("cut", "dies", "full", "offline", "gone")) {
            Cloud.trouble["content://cloud/oneA"] = x; d.save("after $x 3"); assertFalse(x, d.box.run()); assertNotNull(x, d.box.state.value.problem); assertEquals(x, at, d.box.at); assertSame(x, good, Cloud.files["content://cloud/oneB"])
            if (x == "gone") assertTrue("Choose its place again" in d.box.state.value.problem!!)
            d.box.run(); assertSame("$x: also when tried again", good, Cloud.files["content://cloud/oneB"])
        }
        // It works again: the broken one first.
        Cloud.trouble.clear(); assertTrue(d.box.run()); assertNull(d.box.state.value.problem); assertSame(good, Cloud.files["content://cloud/oneB"]); assertTrue(d.box.at > at)
        val o = Device("two"); o.sees(d); o.take(); assertEquals("after gone 3", o.text()); assertEquals(s.lastModified(), File(o.saves, "Snes9x/Zelda.srm").lastModified())
    }

    @Test fun onTwoDevices() {
        val p = Device("phone").own(); val t = Device("tablet").own()
        p.save("day 1"); p.box.run(); t.sees(p); assertEquals(Ahead.MISSING, t.offer()!!.how); t.take(); assertEquals("day 1", t.text()); assertNull(t.offer())
        // Played on the tablet, then the phone is offered it. The phone's clock is an hour late, which doesn't matter.
        t.save("day 2"); t.box.run(); clock -= 3600_000; p.sees(t); assertEquals(Ahead.THERE, p.offer()!!.how); assertEquals("never silently", "day 1", p.text()); t.sees(p); assertNull("the tablet is ahead", t.offer())
        p.take(); assertEquals("day 2", p.text()); assertEquals("what was replaced is kept", 2, p.history.lines().values.single().versions.size); p.box.run(); t.sees(p); assertNull(t.offer())
        // Both went on.
        p.save("phone 3"); p.box.run(); t.save("tablet 3"); t.box.run(); p.sees(t); t.sees(p); assertEquals(Ahead.BOTH, p.offer()!!.how); assertEquals(Ahead.BOTH, t.offer()!!.how)
        val o = p.offer()!!; p.box.decline(o.line); assertNull("asked once", p.offer()); assertEquals("phone 3", p.text()); p.box.run(); t.sees(p); assertEquals("the phone's was chosen", Ahead.THERE, t.offer()!!.how); t.take(); assertEquals("phone 3", t.text())
        // The other one is still there.
        val l = t.history.lines().values.single(); val old = l.versions.first { v -> java.util.zip.GZIPInputStream(t.history.packed(v.sum).inputStream()).use { it.readBytes().decodeToString() } == "tablet 3" }; assertNull(t.box.restore(null, l, old)); assertEquals("tablet 3", t.text())
        // Neither wrote a file of the other.
        assertEquals(setOf("phoneA", "phoneB", "tabletA", "tabletB"), Cloud.files.keys.map { it.substringAfterLast('/') }.toSet())
        // One that was deleted here on purpose isn't offered again.
        File(t.saves, "Snes9x/Zelda.srm").delete(); assertNull(t.offer())
    }

    @Test fun aDamagedSaveNeverReplacesTheLastGoodOne() {
        val d = Device("one").own(); d.save("the good one"); d.box.run()
        for (n in 1..30) { d.save("\u0000".repeat(n)); clock += 1000; d.box.run() }
        val l = d.history.lines().values.single(); assertFalse(l.now.full); val good = l.versions.first { it.full }; assertTrue(l.versions.size <= 18)
        val o = Device("new"); o.sees(d); val there = o.box.others.value.single(); assertNull(o.box.restore(there, there.lines.values.single(), good)); assertEquals("the good one", o.text())
        // A backup file that was damaged, or is something else, changes nothing.
        val x = Device("bad"); x.save("mine 1"); val whole = Cloud.files["content://cloud/oneA"]!!
        for (bad in listOf(whole.copyOf(whole.size / 2), byteArrayOf(1, 2, 3), ByteArray(0))) { Cloud.files["content://cloud/x"] = bad; x.settings["backup.saves.links"] = ""; x.box.link(listOf(uri("x"))); assertTrue(x.box.others.value.isEmpty()); assertEquals("mine 1", x.text()) }
        // Damaged on this device after it was read: refused, and the save stays.
        val p = Device("late"); p.save("mine 1"); p.sees(d); val f = File(p.dir, "backups-saves").walkTopDown().first { it.extension == "gz" && it.name.startsWith(good.sum) }; f.writeBytes(f.readBytes().also { it[it.size - 6] = (it[it.size - 6] + 1).toByte() })
        val from = p.box.others.value.single(); assertNotNull(p.box.restore(from, from.lines.values.single(), good)); assertEquals("mine 1", p.text()); assertTrue(p.saves.walkTopDown().none { it.name.startsWith(".simu") })
    }

    /** The list of versions, or the packed files, are damaged or cleared away on the device. */
    @Test fun aDamagedListLosesNoVersion() {
        val d = Device("one").own(); for (n in 1..3) d.save("day $n"); d.box.run(); d.save("day 4"); d.box.run()
        val h = File(d.dir, "history"); fun again() = SaveHistory(h, 8, d::find, { File(d.saves, it.removePrefix("saves/")) })
        val n = d.history.lines().values.single().versions.size; assertEquals(2, n)
        File(h, "index.json").writeText("{ not a list"); d.save("day 5"); var x = again(); x.keep()
        assertEquals("the copy counts", n + 1, x.lines().values.single().versions.size)
        // The packed file of the newest one is gone: it's packed again, and a backup can be written.
        x.packed(x.lines().values.single().now.sum).delete(); x = again(); x.keep()
        assertEquals("day 5", x.lines().values.single().now.let { v -> java.util.zip.GZIPInputStream(x.packed(v.sum).inputStream()).reader().use { it.readText() } }); assertEquals(n + 1, x.lines().values.single().versions.size)
        // Neither list can be read: the packed files stay beside the new ones.
        File(h, "index.json").writeText(""); File(h, "index.copy.json").writeText(""); x = again(); x.keep()
        assertEquals(1, x.lines().values.single().versions.size); assertEquals(n + 1, h.listFiles()!!.single { it.name.startsWith("files-") }.list()!!.size); assertEquals("day 5", d.text())
        // They couldn't be put aside: nothing is cleared away.
        File(h, "files/.keep").createNewFile(); val old = x.packed(x.lines().values.single().now.sum); for (i in 6..40) { d.save("day $i"); x.keep() }
        assertTrue(old.exists() && File(h, "files").list()!!.size > 30)
    }

    /** What Simu finds on a real layout of folders, and what it leaves alone. */
    @Test fun everySaveThatCanBeReached() {
        load(); val saves = a.app.emulators.retro.saves(); fun put(p: String, t: String = "some save") = File(saves, p).apply { parentFile!!.mkdirs(); writeText(t); setLastModified(clock) }
        put("Snes9x/Chrono Trigger (USA).srm"); put("mGBA/Metroid Fusion (USA).srm"); put("PPSSPP/PSP/SAVEDATA/ULUS10566DATA00/DATA.BIN"); put("PPSSPP/PSP/SAVEDATA/ULUS10566DATA00/ICON0.PNG"); put("PPSSPP/PSP/SYSTEM/ppsspp.ini"); put("PPSSPP/PSP/SYSTEM/CACHE/x.glshadercache")
        put("dolphin-emu/User/GC/MemoryCardA.USA.raw"); put("dolphin-emu/User/Config/Dolphin.ini"); put("dolphin-emu/User/Cache/big.bin"); put("SwanStation/Crash Bandicoot (USA).srm"); File(a.app.emulators.retro.states(), "Snes9x/Chrono Trigger (USA).state1").apply { parentFile!!.mkdirs(); writeText("a state") }
        a.app.cards.memcards.mkdirs(); File(a.app.cards.memcards, "Mcd001.ps2").writeBytes(FakeCards.ps2(listOf("Okami")))
        val all = b.places.saves().associateBy { it.key }
        assertEquals(mapOf("saves/Snes9x/Chrono Trigger (USA).srm" to "snes", "saves/mGBA/Metroid Fusion (USA).srm" to "gba", "saves/PPSSPP/PSP/SAVEDATA/ULUS10566DATA00" to "psp", "saves/dolphin-emu/User/GC/MemoryCardA.USA.raw" to "gc", "saves/SwanStation/Crash Bandicoot (USA).srm" to "psx", "cards/Mcd001.ps2" to "ps2"), all.mapValues { it.value.system })
        assertEquals(2, all.getValue("saves/PPSSPP/PSP/SAVEDATA/ULUS10566DATA00").files.size); assertEquals(listOf("states/Snes9x/Chrono Trigger (USA).state1"), b.places.states().map { it.key }); assertNull(b.places.place("saves/../../x")); assertNull(b.places.place("other/x"))
        // As on a new phone: everything from before comes back, each to its place, a PSP save as a whole.
        store.settings["backup.saves.1.file"] = uri("simA").toString(); store.settings["backup.saves.2.file"] = uri("simB").toString(); assertFalse(b.run()); assertNull(b.saves.state.value.problem); val was = all.keys
        File(shared, "RetroArch").deleteRecursively(); File(shared, "Simu").deleteRecursively(); val fresh = Backups(a.app, a.app.cards, b.places) { false }; File(a.app.noBackupFilesDir, "backup.id").delete()
        assertEquals(1, fresh.saves.link(listOf(uri("simA")))); val o = fresh.saves.offers(); assertEquals(was, o.map { it.line.key }.toSet()); for (x in o) { assertEquals(Ahead.MISSING, x.how); assertNull(fresh.saves.restore(x.from, x.line, x.line.now)) }
        assertEquals(was, b.places.saves().map { it.key }.toSet()); assertEquals("some save", File(saves, "PPSSPP/PSP/SAVEDATA/ULUS10566DATA00/DATA.BIN").readText()); assertTrue(fresh.saves.offers().isEmpty())
        // Nothing is put back while a game is open.
        val playing = Backups(a.app, a.app.cards, b.places) { true }; val l = playing.saves.history.lines().values.first(); assertEquals(Cards.PLAYING, playing.saves.restore(null, l, l.now))
    }

    @Test fun memoryCardBackupsFromBeforeStayUseful() {
        val cards = a.app.cards; val f = File(cards.saves(), "SwanStation/Crash.srm").apply { parentFile!!.mkdirs(); writeBytes(FakeCards.ps1("Old" to 1)); setLastModified(clock) }; cards.keepAll(); f.writeBytes(FakeCards.ps1("New" to 2)); f.setLastModified(clock + 60_000); cards.keepAll()
        store.settings["cards.file"] = uri("cards").toString(); a.app.cardBackup.run(); val zip = Cloud.files["content://cloud/cards"]!!; assertTrue(a.app.cardBackup.at > 0)
        // The new one takes over, with the older copies. The file of before isn't touched.
        store.settings["backup.saves.1.file"] = uri("A").toString(); b.run(); assertEquals(2, b.saves.history.lines().getValue("saves/SwanStation/Crash.srm").versions.size); assertSame(zip, Cloud.files["content://cloud/cards"])
        f.delete(); File(shared, "Simu").deleteRecursively(); assertEquals(1, a.app.cardBackup.bring(ByteArrayInputStream(zip))); assertTrue(f.exists())
    }

    private fun gone(went: () -> Boolean) { runCatching { ui.waitUntil(5_000) { ui.waitForIdle(); went() } }.onFailure { shot("b0-stuck"); fail("still asking: " + (a.nav.ask as? Choose)?.let { it.title + ": " + it.text }) } }

    @Test fun thePagesAndTheQuestionBeforeAGame() {
        load(); val d = Device("Tablet").own(); d.save("old 1", "Snes9x/Chrono Trigger (USA).srm"); d.box.run()
        ui.runOnUiThread { a.nav.open(ListPage("backup")) }; runCatching { waitText("Written by itself after every game") }.onFailure { shot("b0-failed"); throw it }; shot("b1-backup-off")
        store.settings["backup.saves.links"] = uri("TabletA").toString() + "\n" + uri("TabletB"); b.saves.look(true); store.settings["backup.saves.1.file"] = uri("A").toString(); store.settings["backup.saves.2.file"] = uri("B").toString()
        val f = File(a.app.emulators.retro.saves(), "Snes9x/Chrono Trigger (USA).srm"); val g = store.library.value.bySystem["snes"]!!.first { it.stem == "Chrono Trigger (USA)" }
        ui.runOnUiThread { a.nav.pages.clear(); a.nav.open(ListPage("saves")) }; waitText("Bring back everything"); shot("b2-saves"); ui.runOnUiThread { a.nav.open(ListPage("save:saves/Snes9x/Chrono Trigger (USA).srm")) }; waitText("1 KB"); press(A); waitText("There is none on this device"); ui.runOnUiThread { a.nav.ask = null }; shot("b3-versions")
        var went = false; ui.runOnUiThread { newerSaves(a, g) { went = true } }; waitText("A save from"); shot("b4-newer"); press(A); gone { went }; assertEquals("old 1", f.readText())
        // Played on both: the person chooses, and the next game starts without a word.
        f.writeText("here 2"); d.save("there 2", "Snes9x/Chrono Trigger (USA).srm"); d.box.run(); b.saves.look(true); went = false; ui.runOnUiThread { newerSaves(a, g) { went = true } }; waitText("Played on two devices"); shot("b5-both"); press(down, A); gone { went }; assertEquals("here 2", f.readText())
        went = false; ui.runOnUiThread { newerSaves(a, g) { went = true } }; gone { went }; assertNull(a.nav.ask)
        b.run(); ui.runOnUiThread { a.nav.pages.clear(); a.nav.open(ListPage("backup")) }; waitText("Written and checked"); shot("b6-backup-on")
    }
}
