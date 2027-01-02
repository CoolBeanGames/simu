package com.simu.app

import android.net.Uri
import android.os.Environment
import androidx.compose.ui.test.*
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.charset.Charset
import java.nio.file.Files

/** Cards like the consoles write them, made here. */
object FakeCards {
    private val sjis = Charset.forName("Shift_JIS")
    private fun ByteArray.p16(at: Int, v: Int) { this[at] = v.toByte(); this[at + 1] = (v shr 8).toByte() }
    private fun ByteArray.p32(at: Int, v: Long) { p16(at, v.toInt() and 0xFFFF); p16(at + 2, (v shr 16).toInt() and 0xFFFF) }
    private fun wide(s: String) = s.map { if (it == ' ') '\u3000' else if (it in '!'..'~') it + 0xFEE0 else it }.joinToString("")

    /** blocks: how many each save takes, one after the other. */
    fun ps1(vararg saves: Pair<String, Int>): ByteArray {
        val b = Ps1Card.blank()
        var at = 1
        for ((n, x) in saves.withIndex()) {
            val (title, size) = x
            for (i in 0 until size) {
                val e = (at + i) * 128
                b.fill(0, e, e + 128)
                b[e] = (if (i == 0) 0x51 else if (i == size - 1) 0x53 else 0x52).toByte()
                if (i == 0) { b.p32(e + 4, size * 8192L); "BASCUS-9416${n}TEST".encodeToByteArray().copyInto(b, e + 10) }
                b.p16(e + 8, if (i == size - 1) 0xFFFF else at + i)
                b[e + 127] = (0 until 127).fold(0) { s, k -> s xor b[e + k].toInt() }.toByte()
            }
            val s = at * 8192
            b[s] = 'S'.code.toByte(); b[s + 1] = 'C'.code.toByte(); b[s + 2] = 0x11; b[s + 3] = size.toByte()
            wide(title).toByteArray(sjis).copyInto(b, s + 4)
            b.p16(s + 0x60 + 2, 0x001F); b.p16(s + 0x60 + 4, 0x7C00)
            b.fill(0x21, s + 128, s + 256)
            at += size
        }
        return b
    }

    /** 8 MB, two pages a cluster, with the folders BESLES-5050xTEST, each with icon.sys and a file of 3000 bytes. */
    fun ps2(titles: List<String>, spare: Boolean = true): ByteArray {
        val page = if (spare) 528 else 512
        val out = ByteArray(16384 * page) { -1 }
        fun put(cluster: Int, data: ByteArray) { val d = data.copyOf(1024); for (p in 0..1) d.copyInto(out, (cluster * 2 + p) * page, p * 512, p * 512 + 512) }
        val first = 41; val count = 8135
        put(0, ByteArray(1024).also { s ->
            "Sony PS2 Memory Card Format 1.2.0.0".encodeToByteArray().copyInto(s)
            s.p16(0x28, 512); s.p16(0x2A, 2); s.p16(0x2C, 16); s.p32(0x30, 8192); s.p32(0x34, first.toLong()); s.p32(0x38, count.toLong()); s.p32(0x3C, 0); s.p32(0x50, 8); s[0x150] = 2
        })
        val fat = LongArray(32 * 256) { 0x7FFFFFFF }
        var free = 0
        fun store(data: ByteArray): Int {
            val n = maxOf(1, (data.size + 1023) / 1024); val start = free; free += n
            for (i in 0 until n) { put(first + start + i, data.copyOfRange(i * 1024, minOf(data.size, i * 1024 + 1024))); fat[start + i] = if (i == n - 1) 0xFFFFFFFF else 0x80000000 or (start + i + 1).toLong() }
            return start
        }
        fun entry(mode: Int, length: Int, cluster: Int, name: String) = ByteArray(512).also { e ->
            e.p16(0, mode); e.p32(4, length.toLong()); e.p32(16, cluster.toLong())
            e[25] = 30; e[26] = 15; e[27] = 20; e[28] = 24; e[29] = 12; e.p16(30, 2004)      // 2004-12-24 20:15:30 in Japan
            name.encodeToByteArray().copyInto(e, 64)
        }
        free = (titles.size + 2 + 1) / 2      // the root, at 0
        val root = ArrayList(listOf(entry(0x8427, titles.size + 2, 0, "."), entry(0xA426, 0, 0, "..")))
        titles.forEachIndexed { i, t ->
            val sys = ByteArray(964).also { s -> "PS2D".encodeToByteArray().copyInto(s); val two = t.split('|'); val a = wide(two[0]).toByteArray(sjis); s.p16(6, a.size); a.copyInto(s, 0xC0); two.getOrNull(1)?.let { wide(it).toByteArray(sjis).copyInto(s, 0xC0 + a.size) } }
            val icon = store(sys); val data = store(ByteArray(3000) { 7 })
            val dir = store(entry(0x8427, 4, 0, ".") + entry(0x8427, 0, 0, "..") + entry(0x8417, 964, icon, "icon.sys") + entry(0x8417, 3000, data, "DATA"))
            root += entry(0x8427, 4, dir, "BESLES-5050${i}TEST")
        }
        val all = root.reduce { a, b -> a + b }
        for (i in 0 until (all.size + 1023) / 1024) { put(first + i, all.copyOfRange(i * 1024, minOf(all.size, i * 1024 + 1024))); fat[i] = if ((i + 1) * 1024 >= all.size) 0xFFFFFFFF else 0x80000000 or (i + 1).toLong() }
        put(8, ByteArray(1024) { -1 }.also { for (i in 0 until 32) it.p32(i * 4, 9L + i) })
        for (i in 0 until 32) put(9 + i, ByteArray(1024).also { c -> for (k in 0 until 256) c.p32(k * 4, fat[i * 256 + k]) })
        return out
    }
}

class CardsApp : TestApp() {
    override fun backupPlace(u: Uri) = object : BackupPlace {
        override fun read() = ByteArrayInputStream(box ?: throw IOException("nothing there"))
        override fun write() = object : ByteArrayOutputStream() { override fun close() { box = toByteArray().let { if (cut) it.copyOf(it.size / 2) else it } } }
    }
    companion object { var box: ByteArray? = null; var cut = false }
}

@org.robolectric.annotation.Config(application = CardsApp::class)
class CardsTest : UiTest() {
    private val cards get() = a.app.cards
    @Suppress("DEPRECATION") private val shared get() = Environment.getExternalStorageDirectory()
    private fun save(path: String, b: ByteArray) = File(cards.saves(), path).apply { parentFile!!.mkdirs(); writeBytes(b) }
    private fun bytes(c: CardCopy) = java.util.zip.GZIPInputStream(c.file.inputStream()).use { it.readBytes() }
    private fun titles(f: File) = cards.card("psx", f).content.saves.map { it.title }
    private val ini get() = File(Ps2.home(a.app.emulators.retro.system()), "inis/armsx2-libretro.ini")

    @Before fun empty() { clear(); CardsApp.box = null; CardsApp.cut = false }
    @After fun clear() { for (n in listOf("RetroArch", "Simu")) File(shared, n).deleteRecursively() }

    @Test fun readsPs1Cards() {
        val b = FakeCards.ps1("FF7 Save 01" to 1, "Crash" to 3)
        val c = Ps1Card.read(b)
        assertNull(c.problem); assertEquals(listOf("FF7 Save 01", "Crash"), c.saves.map { it.title }); assertEquals(listOf(8192L, 3 * 8192L), c.saves.map { it.size }); assertEquals(11 * 8192L, c.free)
        assertEquals("BASCUS-94160TEST", c.saves[0].code); assertEquals(0xFFFF0000.toInt(), c.saves[0].icon!!.getPixel(3, 3)); assertEquals(0xFF0000FF.toInt(), c.saves[0].icon!!.getPixel(9, 3))
        assertEquals(15 * 8192L, Ps1Card.read(Ps1Card.blank()).free); assertTrue(Ps1Card.read(Ps1Card.blank()).saves.isEmpty()); assertTrue(Ps1Card.read(ByteArray(Ps1Card.SIZE)).blank)
        assertNotNull("too short", Ps1Card.read(b.copyOf(5000)).problem); assertNotNull("something else", Ps1Card.read(ByteArray(Ps1Card.SIZE) { 9 }).problem)
        val ring = b.copyOf(); ring[4 * 128 + 8] = 1; ring[4 * 128 + 9] = 0; ring[4 * 128] = 0x52      // the last block of Crash leads back to its first
        ring[4 * 128 + 127] = (0 until 127).fold(0) { s, k -> s xor ring[4 * 128 + k].toInt() }.toByte()
        Ps1Card.read(ring).run { assertNotNull(problem); assertEquals(listOf("FF7 Save 01", "Crash"), saves.map { it.title }) }
        val bad = b.copyOf(); bad[128 + 12] = 1; Ps1Card.read(bad).run { assertNotNull("wrong checksum", problem); assertEquals(listOf("Crash"), saves.map { it.title }) }
        val random = java.util.Random(1); repeat(300) { val x = b.copyOf(); repeat(60) { x[random.nextInt(16 * 1024)] = random.nextInt().toByte() }; Ps1Card.read(x) }
    }

    @Test fun readsPs2Cards() {
        val dir = Files.createTempDirectory("ps2").toFile(); fun f(b: ByteArray) = File(dir, "card.ps2").apply { writeBytes(b) }
        for (spare in listOf(true, false)) {
            val c = Ps2Card.read(f(FakeCards.ps2(listOf("Okami|Save 1", "ICO", "Ratchet"), spare)))
            assertNull(c.problem); assertEquals(listOf("Okami Save 1", "ICO", "Ratchet"), c.saves.map { it.title }); assertEquals(3964L, c.saves[0].size); assertEquals("BESLES-50500TEST", c.saves[0].code)
            assertEquals(java.time.Instant.parse("2004-12-24T11:15:30Z").toEpochMilli(), c.saves[0].at); assertTrue(c.free in (7L shl 20)..(8L shl 20))
        }
        assertTrue(Ps2Card.read(f(ByteArray(Ps2Card.BLANK.toInt()) { -1 })).blank)
        assertNotNull(Ps2Card.read(f(ByteArray(Ps2Card.BLANK.toInt()) { 5 })).problem); assertNotNull(Ps2Card.read(f(ByteArray(100))).problem); assertNotNull(Ps2Card.read(f(ByteArray(0))).problem)
        val b = FakeCards.ps2(listOf("Okami", "ICO")); assertNotNull("cut", Ps2Card.read(f(b.copyOf(50_000))).problem)
        // The list of the first save leads into nowhere: the other one is still there.
        val one = b.copyOf(); val e = (41 * 2 + 2) * 528 + 16; one[e] = -1; one[e + 1] = 0x7F; Ps2Card.read(f(one)).run { assertNotNull(problem); assertEquals(listOf("BESLES-50500TEST", "ICO"), saves.map { it.title }) }
        val random = java.util.Random(2); repeat(40) { val x = b.copyOf(); repeat(40) { x[random.nextInt(60_000)] = random.nextInt().toByte() }; Ps2Card.read(f(x)) }
        val folder = File(dir, "Mcd.ps2x").apply { mkdirs() }; File(folder, Ps2Card.FOLDER).writeText("x"); File(folder, "BESLES-1").mkdirs(); File(folder, "BESLES-1/DATA").writeText("12345")
        assertEquals(listOf("BESLES-1"), Ps2Card.read(folder).saves.map { it.title })
        dir.deleteRecursively()
    }

    @Test fun cardsGoInAndOutAndNothingIsLost() {
        val mine = save("SwanStation/Crash Bandicoot (USA).srm", FakeCards.ps1("Crash" to 1)); val was = mine.readBytes()
        save("Zelda.srm", ByteArray(32768)); save("Pokemon.srm", ByteArray(Ps1Card.SIZE) { 3 })
        assertEquals("other consoles' saves aren't cards", listOf("Crash Bandicoot (USA)"), cards.all("psx").map { it.title })
        assertNull("nothing chosen: nothing changes", cards.put("swanstation", "psx")); assertEquals("but it is copied", 1, cards.copies("psx", mine).size)
        val one = cards.copy(cards.all("psx").single(), "All: games").getOrThrow(); assertEquals("All  games.mcd", one.name); assertArrayEquals(was, one.readBytes())
        val two = cards.make("psx", "Second").getOrThrow(); assertEquals("Second 2.mcd", cards.make("psx", "Second").getOrThrow().name)
        assertNull(cards.insert("psx", 1, one)); assertNotNull("in the other slot", cards.insert("psx", 2, one)); assertNull(cards.insert("psx", 2, two)); assertNotNull(cards.delete(cards.card("psx", two)))
        // A game: the core gets a copy of slot 2, and what it writes goes back.
        val s = cards.put("swanstation", "psx")!!; assertEquals(one.path, s.one); assertEquals("Shared", s.value); val there = File(s.folder, "duckstation_shared_card_2.mcd"); assertArrayEquals(two.readBytes(), there.readBytes())
        there.writeBytes(FakeCards.ps1("Spyro" to 2)); cards.settle(); assertEquals(listOf("Spyro"), titles(two)); assertFalse(there.exists()); assertEquals("the one before", 1, cards.copies("psx", two).size); cards.settle()
        // Changed on both sides, or damaged: both stay.
        cards.put("pcsx_rearmed", "psx"); File(s.folder, "pcsx-card2.mcd").writeBytes(FakeCards.ps1("New" to 1)); two.writeBytes(FakeCards.ps1("Other" to 1)); cards.settle()
        assertEquals(listOf("Other"), titles(two)); assertEquals(listOf("New"), titles(File(two.parentFile, "Second (slot 2).mcd")))
        cards.put("swanstation", "psx"); there.writeBytes(ByteArray(10)); cards.settle(); assertEquals(listOf("Other"), titles(two)); assertEquals(10L, File(two.parentFile, "Second (slot 2) 2.mcd").length())
        // What can't work is said before the game.
        assertThrows(IOException::class.java) { cards.put("mednafen_psx_hw", "psx") }
        val opt = File(a.app.emulators.retro.options(), "SwanStation/SwanStation.opt").apply { parentFile!!.mkdirs(); writeText("swanstation_MemoryCards_Card1Type = \"PerGame\"\n") }; assertThrows(IOException::class.java) { cards.put("swanstation", "psx") }; opt.delete()
        assertNull(cards.insert("psx", 2, null)); assertNull(cards.insert("psx", 1, null)); assertArrayEquals("never touched", was, mine.readBytes())
        assertNull(cards.delete(cards.card("psx", two))); assertFalse(two.exists()); assertEquals("still there as a copy", listOf("Other"), Ps1Card.read(bytes(cards.copies("psx", two).first())).saves.map { it.title })
    }

    @Test fun anEmptiedCardNeverPushesOutTheLastGoodCopy() {
        val f = save("Simu cards/A.mcd", FakeCards.ps1("Good" to 1)); assertNull(cards.keep("psx", f)); assertNull(cards.keep("psx", f)); assertEquals("the same one once", 1, cards.copies("psx", f).size)
        repeat(15) { n -> f.writeBytes(Ps1Card.blank().also { it[9000] = n.toByte() }); Thread.sleep(3); assertNull(cards.keep("psx", f)) }
        val all = cards.copies("psx", f); assertEquals(Cards.COPIES + 1, all.size); assertEquals(listOf("Good"), Ps1Card.read(bytes(all.last())).saves.map { it.title })
        val back = cards.restore("psx", "A", all.last()).getOrThrow(); assertNotEquals(f, back); assertEquals(listOf("Good"), titles(back))
    }

    @Test fun ps2SlotsAreArmsx2sOwnSettings() {
        assertFalse(cards.ready("ps2")); cards.memcards.mkdirs()
        val before = "[UI]\nSettingsVersion = 1\n\n[MemoryCards]\nSlot1_Enable = true\nSlot1_Filename = Mcd001.ps2\nSlot2_Enable = true\nSlot2_Filename = Mcd002.ps2\nMultitap1_Slot2_Enable = false\n\n[EmuCore]\nx = 1\n"
        ini.apply { parentFile!!.mkdirs(); writeText(before) }; assertEquals("Mcd002.ps2", cards.slot("ps2", 2)!!.name)
        val c = cards.make("ps2", "RPGs").getOrThrow(); assertEquals(Ps2Card.BLANK, c.length()); assertTrue(cards.card("ps2", c).content.blank)
        assertNull(cards.insert("ps2", 1, c)); assertEquals(c, cards.slot("ps2", 1)); assertNull(cards.insert("ps2", 2, null)); assertNull(cards.slot("ps2", 2))
        val now = ini.readText(); for (l in listOf("SettingsVersion = 1", "Multitap1_Slot2_Enable = false", "x = 1", "Slot2_Filename = Mcd002.ps2")) assertTrue(l, l in now); assertEquals(1, Regex("Slot1_Filename").findAll(now).count())
    }

    @Test fun theBackupIsOnlyCalledDoneWhenItIs() {
        val b = a.app.cardBackup; val f = save("SwanStation/Crash.srm", FakeCards.ps1("Crash" to 1)); cards.keepAll()
        store.settings["cards.file"] = "content://test/1"; store.settings["cards.file.name"] = "x.zip"
        CardsApp.cut = true; b.run(); assertEquals("cut: not done", 0L, b.at); assertNotNull(b.state.value.problem)
        CardsApp.cut = false; b.run(); assertTrue(b.at > 0); assertNull(b.state.value.problem); val first = CardsApp.box!!
        b.run(); assertSame("nothing changed", first, CardsApp.box)
        // No cards any more: the good backup stays.
        val bytes = f.readBytes(); File(shared, "RetroArch").deleteRecursively(); File(shared, "Simu").deleteRecursively(); b.run(); assertSame(first, CardsApp.box); assertNotNull(b.state.value.problem)
        assertEquals(1, b.bring(ByteArrayInputStream(first))); assertArrayEquals(bytes, f.readBytes()); assertEquals("here already", 0, b.bring(ByteArrayInputStream(first)))
        f.writeBytes(FakeCards.ps1("Newer" to 1)); assertEquals(1, b.bring(ByteArrayInputStream(first))); assertEquals("not replaced", listOf("Newer"), titles(f)); assertEquals(listOf("Crash"), titles(File(cards.saves(), "Simu cards/Crash.mcd")))
        assertNull(b.bring(ByteArrayInputStream(byteArrayOf(1, 2))))
        // Another device wrote to the same file: it isn't replaced.
        store.settings["cards.file.mark"] = "x"; store.settings["cards.file.tried"] = "y"; store.settings["cards.file.at"] = "5"; b.run(true); assertSame(first, CardsApp.box); assertTrue("Another device" in b.state.value.problem!!)
    }

    @Test fun thePages() {
        save("SwanStation/Crash Bandicoot (USA).srm", FakeCards.ps1("Crash Bandicoot" to 1, "Spyro the Dragon" to 2)); cards.make("psx", "My card").getOrThrow()
        cards.memcards.mkdirs(); File(cards.memcards, "Mcd001.ps2").writeBytes(FakeCards.ps2(listOf("Okami", "ICO")))
        ui.runOnUiThread { a.nav.open(ListPage("cards")) }; waitText("Each game's own card"); waitText("Crash Bandicoot (USA)"); shot("cards"); see("Mcd001"); shot("cards-ps2")
        ui.runOnUiThread { a.nav.open(ListPage("card:psx:${File(cards.saves(), "SwanStation/Crash Bandicoot (USA).srm").path}")) }; waitText("Spyro the Dragon"); shot("card")
        see("Put in slot 1"); ui.onNodeWithText("Put in slot 1").performClick(); ui.waitUntil(5000) { cards.slot("psx", 1) != null }; waitText("in slot 1"); shot("card-slot")
        // The game gets it.
        load(); cores("swanstation"); val g = store.library.value.bySystem["psx"]!!.first { "Crash" in it.title }
        ui.runOnUiThread { a.play(g) }; ui.waitUntil(10_000) { org.robolectric.Shadows.shadowOf(a).peekNextStartedActivity() != null }
        assertEquals(File(cards.saves(), "SwanStation/Crash Bandicoot (USA).srm").path, started().getStringArrayExtra(RetroLink.CARDS)!![0])
        runBlocking { cards.played() }
    }
}
