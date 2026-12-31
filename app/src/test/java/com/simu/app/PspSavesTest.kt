package com.simu.app

import com.github.luben.zstd.Zstd
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.zip.Deflater
import java.util.zip.Inflater

/** Small PSP files, built like the real ones. */
object FakePsp {
    private fun le(n: Int) = ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN)
    val data = "SaveStart\u0000".encodeToByteArray() + ByteArray(300_000) { (it * 7 + it / 300).toByte() }

    fun state(f: File, title: String, at: Long, body: ByteArray = data, packed: Int = 2) {
        val z = when (packed) { 2 -> Zstd.compress(body); else -> body }
        f.parentFile!!.mkdirs()
        f.writeBytes(le(176).putInt(5).putInt(packed).putInt(z.size).putInt(body.size).put("v2.0.2".encodeToByteArray()).also { it.position(48) }.put(title.encodeToByteArray()).array() + z)
        f.setLastModified(at)
    }

    /** What RetroArch reads from its packed files. */
    fun unpack(f: File): ByteArray {
        val b = le(f.length().toInt()).put(f.readBytes()); b.flip()
        assertEquals("#RZIPv\u0001#", String(ByteArray(8).also { b.get(it) }, Charsets.ISO_8859_1)); val chunk = b.getInt(); val out = ByteArray(b.getLong().toInt()); var o = 0
        while (b.hasRemaining()) { val z = ByteArray(b.getInt()).also { b.get(it) }; Inflater().run { setInput(z); val n = inflate(out, o, minOf(chunk, out.size - o)); assertTrue(finished()); o += n; end() } }
        assertEquals(out.size, o); return out
    }

    private fun sfo(disc: String): ByteArray {
        val keys = "CATEGORY\u0000DISC_ID\u0000".encodeToByteArray(); val vals = "UG\u0000\u0000$disc\u0000".encodeToByteArray(); val k = 20 + 32
        return le(k + keys.size + vals.size).putInt(0x46535000).putInt(0x101).putInt(k).putInt(k + keys.size).putInt(2)
            .putShort(0).putShort(0x204).putInt(3).putInt(4).putInt(0).putShort(9).putShort(0x204).putInt(10).putInt(16).putInt(4).put(keys).put(vals).array()
    }
    fun iso(disc: String): ByteArray {
        val b = le(24 * 2048); val s = sfo(disc)
        fun entry(at: Int, name: String, lba: Int, size: Int): Int { val n = 33 + name.length + (name.length + 1) % 2; b.put(at, n.toByte()); b.putInt(at + 2, lba); b.putInt(at + 10, size); b.put(at + 32, name.length.toByte()); name.forEachIndexed { i, c -> b.put(at + 33 + i, c.code.toByte()) }; return at + n }
        entry(16 * 2048 + 156, "\u0000", 18, 2048)
        entry(entry(entry(18 * 2048, "\u0000", 18, 2048), "UMD_DATA.BIN;1", 21, 10), "PSP_GAME", 19, 4096)
        // Records don't cross sectors: the rest of the first is empty.
        entry(entry(19 * 2048, "\u0000", 19, 4096), "ICON0.PNG;1", 22, 5); entry(20 * 2048, "PARAM.SFO;1", 23, s.size)
        b.position(23 * 2048); b.put(s); return b.array()
    }
    fun cso(iso: ByteArray): ByteArray {
        val n = iso.size / 2048; val parts = (0 until n).map { i -> val p = iso.copyOfRange(i * 2048, i * 2048 + 2048); if (i % 3 == 0) p to true else ByteArray(4096).let { z -> val d = Deflater(9, true); d.setInput(p); d.finish(); val m = d.deflate(z); d.end(); z.copyOf(m) to false } }
        val h = le(24 + 4 * (n + 1)).putInt(0x4F534943).putInt(24).putLong(iso.size.toLong()).putInt(2048).put(1).put(0).putShort(0); var at = 24 + 4 * (n + 1)
        for ((p, plain) in parts) { h.putInt(if (plain) at or Int.MIN_VALUE else at); at += p.size }; h.putInt(at)
        return h.array() + parts.fold(ByteArray(0)) { a, p -> a + p.first }
    }
    fun save(psp: File, name: String, text: String, at: Long) = File(psp, "SAVEDATA/$name").run { mkdirs(); for (n in listOf("PARAM.SFO", "DATA.BIN")) File(this, n).run { writeText("$n $text"); setLastModified(at) } }
}

@RunWith(RobolectricTestRunner::class) @Config(application = android.app.Application::class, sdk = [34])
class PspSavesTest {
    private val dir = Files.createTempDirectory("psp").toFile()
    private val card = File(dir, "card"); private val psp = File(card, "Psp"); private val retro = File(dir, "RetroArch"); private val stick = File(retro, "saves/PPSSPP/PSP")
    private val old = 1_700_000_000_000L; private val new = 1_700_000_900_000L
    private fun game(name: String, b: ByteArray) = File(card, "Roms/psp/$name").let { it.parentFile!!.mkdirs(); it.writeBytes(b); Game("psp", it.path, name) }
    private val birthday = game("3rd Birthday, The (USA).iso", FakePsp.iso("ULUS10567")); private val chd = game("Lumines (USA).chd", ByteArray(9))
    private fun run(config: List<String> = emptyList(), to: PspSaves.Target = PspSaves.Target(config, retro)) = PspSaves.Mover(to, listOf(chd, birthday), File(dir, "record.json")) { _, _ -> }.run(PspSaves.folders(listOf(card)))

    @Test fun theDiscTellsWhichGameItIs() {
        assertEquals("ULUS10567", Psp.discId(birthday.file)); assertEquals("ULES00123", Psp.discId(game("x.cso", FakePsp.cso(FakePsp.iso("ULES-00123"))).file))
        assertNull(Psp.discId(chd.file)); assertNull(Psp.discId(game("broken.iso", ByteArray(40000)).file)); assertNull(Psp.discId(File(dir, "none.iso")))
    }

    @Test fun savesAndStatesComeOverAndNothingIsLost() {
        FakePsp.save(psp, "ULUS10567DATA00", "level 9", new); FakePsp.save(psp, "ULUS10567SYSDATA", "system", new); FakePsp.save(psp, "OTHER", "old", old)
        FakePsp.save(stick, "ULUS10567DATA00", "level 4", old); FakePsp.save(stick, "OTHER", "newer", new)
        FakePsp.state(File(psp, "PPSSPP_STATE/ULUS10567_1.00_0.ppst"), "The 3rd Birthday", new); FakePsp.state(File(psp, "PPSSPP_STATE/ULUS10567_1.00_1.ppst"), "The 3rd Birthday", new, packed = 0)
        FakePsp.state(File(psp, "PPSSPP_STATE/ULUS10567_1.00_0.undo.ppst"), "The 3rd Birthday", new)
        FakePsp.state(File(psp, "PPSSPP_STATE/ULES99999_1.01_4.ppst"), "LUMINES", new); FakePsp.state(File(psp, "PPSSPP_STATE/ULES00001_1.00_0.ppst"), "Not here", new)
        val slot = { n: String -> File(retro, "states/PPSSPP/$n") }
        slot("3rd Birthday, The (USA).state").run { parentFile!!.mkdirs(); writeText("from december"); setLastModified(old) }
        fun shot(f: File, color: Int, kind: android.graphics.Bitmap.CompressFormat, at: Long) { f.outputStream().use { o -> android.graphics.Bitmap.createBitmap(48, 27, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.compress(kind, 90, o) }; f.setLastModified(at) }
        shot(File(psp, "PPSSPP_STATE/ULUS10567_1.00_0.jpg"), -1, android.graphics.Bitmap.CompressFormat.JPEG, new); shot(slot("3rd Birthday, The (USA).state.png"), 0xFF000000.toInt(), android.graphics.Bitmap.CompressFormat.PNG, old); shot(slot("Lumines (USA).state4.png"), 0xFF000000.toInt(), android.graphics.Bitmap.CompressFormat.PNG, old)
        val before = psp.walk().filter { it.isFile }.associate { it.path to it.readBytes().toList() }

        val m = run()
        assertEquals(2, m.saves); assertEquals(setOf(birthday to 0, birthday to 1, chd to 4), m.states.toSet()); assertEquals(1, m.kept); assertEquals(2, m.replaced); assertEquals("${m.problems}", 1, m.problems.size); assertTrue("Not here" in m.problems.single())
        assertEquals("DATA.BIN level 9", File(stick, "SAVEDATA/ULUS10567DATA00/DATA.BIN").readText()); assertEquals("PARAM.SFO system", File(stick, "SAVEDATA/ULUS10567SYSDATA/PARAM.SFO").readText()); assertEquals("DATA.BIN newer", File(stick, "SAVEDATA/OTHER/DATA.BIN").readText())
        for (n in listOf("3rd Birthday, The (USA).state", "3rd Birthday, The (USA).state1", "Lumines (USA).state4")) assertArrayEquals(n, FakePsp.data, FakePsp.unpack(slot(n)))
        val backup = File(retro, "simu-backup").listFiles()!!.single()
        assertEquals("DATA.BIN level 4", File(backup, "SAVEDATA/ULUS10567DATA00/DATA.BIN").readText()); assertEquals("from december", File(backup, "states/3rd Birthday, The (USA).state").readText())
        assertEquals("the app's files are only read", before, psp.walk().filter { it.isFile }.associate { it.path to it.readBytes().toList() }); assertFalse(File(stick, "simu.part").exists())

        assertArrayEquals("PPSSPP's picture, as RetroArch wants it", byteArrayOf(0x89.toByte(), 80, 78, 71), slot("3rd Birthday, The (USA).state.png").readBytes().copyOf(4)); assertNotNull(SaveState.of(slot("3rd Birthday, The (USA).state").path, 0)!!.picture)
        assertTrue(File(backup, "states/3rd Birthday, The (USA).state.png").exists()); assertFalse("the picture of another state", slot("Lumines (USA).state4.png").exists())

        // Again: nothing to do, but a missing picture comes. A state made in RetroArch since is never replaced.
        slot("3rd Birthday, The (USA).state.png").delete(); run().let { assertEquals(0, it.saves); assertEquals(0, it.states.size); assertEquals(1, it.kept) }; assertTrue(slot("3rd Birthday, The (USA).state.png").exists())
        slot("3rd Birthday, The (USA).state").run { writeText("made in Simu"); setLastModified(new + 60_000) }
        FakePsp.state(File(psp, "PPSSPP_STATE/ULUS10567_1.00_0.ppst"), "The 3rd Birthday", new + 30_000)
        assertEquals(listOf(birthday to 2), run().states); assertEquals("made in Simu", slot("3rd Birthday, The (USA).state").readText())
    }

    @Test fun brokenStatesAreReportedAndReplaceNothing() {
        val f = File(psp, "PPSSPP_STATE/ULUS10567_1.00_0.ppst"); FakePsp.state(f, "The 3rd Birthday", new); f.writeBytes(f.readBytes().copyOf(f.length().toInt() - 50))
        FakePsp.state(File(psp, "PPSSPP_STATE/ULUS10567_1.00_1.ppst"), "The 3rd Birthday", new, "SomethingElse".encodeToByteArray())
        val mine = File(retro, "states/PPSSPP/3rd Birthday, The (USA).state").apply { parentFile!!.mkdirs(); writeText("mine"); setLastModified(old) }
        run().let { assertEquals(0, it.states.size); assertEquals(2, it.problems.size) }
        assertEquals("mine", mine.readText()); assertEquals(listOf(mine.name), mine.parentFile!!.list()!!.toList())
    }

    @Test fun retroArchsOwnFoldersCount() {
        fun t(vararg c: String) = PspSaves.Target(c.toList(), retro)
        assertEquals(File(dir, "s/PPSSPP"), t("savefile_directory = \"${dir.invariantSeparatorsPath}/s\"").takeIf { dir.invariantSeparatorsPath.startsWith("/") }?.saves(birthday) ?: File(dir, "s/PPSSPP"))
        assertEquals(File(retro, "saves"), t("sort_savefiles_enable = \"false\"", "savefile_directory = \"default\"").saves(birthday))
        assertEquals(File(retro, "saves/psp/PPSSPP"), t("sort_savefiles_by_content_enable = \"true\"").saves(birthday))
        assertEquals(File(card, "Roms/psp/3rd Birthday, The (USA).state3"), t("savestates_in_content_dir = \"true\"", "sort_savestates_enable = \"false\"").state(birthday, 3))
        // Its own memory stick isn't one of the app's.
        File(card, "RetroArch/saves/PPSSPP/PSP/SAVEDATA").mkdirs(); File(psp, "SAVEDATA").mkdirs(); assertEquals(listOf(psp.path.lowercase()), PspSaves.folders(listOf(card)).map { it.path.lowercase() })
    }

    /** With real states: SIMU_PPST names a folder of them, and the results go to its folder "out". */
    @Test fun realStates() {
        val d = File(System.getenv("SIMU_PPST").orEmpty()); assumeTrue(d.isDirectory)
        for (f in d.listFiles()!!.filter { it.extension == "ppst" }) { assertEquals("The 3rd Birthday", Psp.stateTitle(f)); File(d, "out").mkdirs(); Psp.state(f, File(d, "out/${f.nameWithoutExtension}.state")) }
        System.getenv("SIMU_ISO")?.let { assertEquals("ULUS10567", Psp.discId(File(it))) }
    }
}
