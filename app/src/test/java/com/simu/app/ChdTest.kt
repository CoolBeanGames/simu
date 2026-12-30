package com.simu.app

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Random
import java.util.concurrent.CancellationException

/** Converted files are kept in app/build/chd, where tools/chd.py checks them with MAME's chdman. */
class ChdTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dir = File("build/chd").apply { mkdirs() }
    private val r = Random(5)

    private fun text(n: Int) = ByteArray(n) { "Simu makes discs smaller. "[(it + it / 977) % 26].code.toByte() }
    private fun sector(mode: Int, n: Int, good: Boolean = true) = ByteArray(2352).also { s ->
        for (k in 1..10) s[k] = -1
        s[12] = (n / 4500).toByte(); s[13] = (n / 75 % 60).toByte(); s[14] = (n % 75).toByte(); s[15] = mode.toByte()
        (if (n % 5 == 0) ByteArray(2048).also(r::nextBytes) else text(2048)).copyInto(s, 16)
        if (mode == 1 && good) Chd.fixSector(s)
    }
    private fun audio(frames: Int) = ByteArray(frames * 2352).also { b -> for (k in b.indices step 2) { val v = (9000 * Math.sin(k / 90.0) + r.nextInt(300)).toInt(); b[k] = v.toByte(); b[k + 1] = (v shr 8).toByte() } }
    private fun join(n: Int, s: (Int) -> ByteArray) = (0 until n).map(s).fold(java.io.ByteArrayOutputStream()) { o, b -> o.apply { write(b) } }.toByteArray()
    private fun make(src: File, system: String): File = File(dir, "${src.nameWithoutExtension}.chd").also { it.delete(); var last = 0f; Chd.convert(src, it, system, { p -> assertTrue(p >= last); last = p }); assertEquals(1f, last, .001f) }

    @Test fun oneFileWithDataAndMusic() {
        File(dir, "mixed.bin").writeBytes(join(301) { sector(1, it, it % 7 != 3) } + audio(150 + 225) + audio(98))
        val cue = File(dir, "mixed.cue").apply { writeText("FILE \"mixed.bin\" BINARY\n  TRACK 01 MODE1/2352\n    INDEX 01 00:00:00\n  TRACK 02 AUDIO\n    INDEX 00 00:04:01\n    INDEX 01 00:06:01\n  TRACK 03 AUDIO\n    PREGAP 00:02:00\n    INDEX 01 00:09:01\n") }
        val t = Chd.cue(cue)
        assertEquals(listOf(301, 375, 98), t.map { it.frames }); assertEquals(listOf(0, 150, 150), t.map { it.gap }); assertEquals(listOf(false, true, false), t.map { it.stored })
        assertTrue(make(cue, "saturn").length() < File(dir, "mixed.bin").length())
    }
    @Test fun aFilePerTrack() {
        File(dir, "multi (Track 1).bin").writeBytes(join(260) { sector(2, it) }); File(dir, "multi (Track 2).bin").writeBytes(audio(150 + 77))
        make(File(dir, "multi.cue").apply { writeText("FILE \"MULTI (Track 1).bin\" BINARY\r\n  TRACK 01 MODE2/2352\r\n    INDEX 01 00:00:00\r\nFILE \"multi (Track 2).bin\" BINARY\r\n  TRACK 02 AUDIO\r\n    INDEX 00 00:00:00\r\n    INDEX 01 00:02:00\r\n") }, "psx")
    }
    @Test fun imagesWithoutASheet() {
        make(File(dir, "umd.iso").apply { writeBytes(join(2101) { if (it % 3 == 0) ByteArray(2048).also(r::nextBytes) else text(2048) }) }, "psp")
        make(File(dir, "dvd.iso").apply { writeBytes(join(2101) { if (it % 3 == 0) ByteArray(2048) else text(2048) }) }, "ps2")
        make(File(dir, "cd.iso").apply { writeBytes(join(403) { text(2048) }) }, "3do")
        make(File(dir, "raw.bin").apply { writeBytes(join(203) { sector(2, it) }) }, "psx")
    }
    @Test fun nothingIsLeftWhenItFails() {
        val out = File(tmp.root, "x.chd")
        fun fails(src: File, word: String) { val e = assertThrows(DiscError::class.java) { Chd.convert(src, out, "psx") }; assertTrue(e.message!!, word in e.message!!); assertFalse(out.exists()) }
        fails(tmp.newFile("a.cue").apply { writeText("FILE gone.bin BINARY\nTRACK 01 MODE2/2352\nINDEX 01 00:00:00") }, "“a.cue” needs “gone.bin”")
        fails(tmp.newFile("b.cue").apply { writeText("FILE x.wav WAVE\nTRACK 01 AUDIO\nINDEX 01 00:00:00") }, "WAVE")
        fails(tmp.newFile("c.iso").apply { writeText("not a disc") }, "isn't")
        val iso = tmp.newFile("d.iso").apply { writeBytes(ByteArray(2048 * 9000).also(r::nextBytes)) }
        var n = 0
        assertThrows(CancellationException::class.java) { Chd.convert(iso, out, "psx", stopped = { ++n > 2 }) }; assertFalse(out.exists())
    }
}
