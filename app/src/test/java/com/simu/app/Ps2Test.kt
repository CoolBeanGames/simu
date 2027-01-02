package com.simu.app

import android.os.Environment
import androidx.compose.ui.test.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

/** A ROM with a directory like a PS2 BIOS has, and nothing else of one. */
object FakeBios {
    fun make(version: String = "0200AC20040614", size: Int = 4 * 1024 * 1024, reset: Int = 0x2700): ByteArray {
        val b = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        val files = listOf("RESET" to reset, "ROMDIR" to 80, "EXTINFO" to 33, "ROMVER" to 14)
        var offset = 0
        files.forEachIndexed { i, (n, s) ->
            b.position(reset + i * 16); b.put(n.encodeToByteArray()); b.putInt(reset + i * 16 + 12, s)
            if (n == "ROMVER") { b.position(offset); b.put(version.encodeToByteArray()) }
            offset += (s + 15) / 16 * 16
        }
        return b.array()
    }
}

class Ps2Test : UiTest() {
    private val system get() = a.app.emulators.retro.system()

    @Test fun knowsABios() {
        val dir = Files.createTempDirectory("bios").toFile()
        fun f(n: String, b: ByteArray) = File(dir, n).apply { writeBytes(b) }
        assertEquals("USA, version 2.00", Ps2.read(f("a.bin", FakeBios.make()))!!.title)
        assertEquals("Europe", Ps2.read(f("b.bin", FakeBios.make("0160EC20020319")))!!.region)
        assertNull("PlayStation 1", Ps2.read(f("c.bin", ByteArray(512 * 1024))))
        assertNull("an arcade board", Ps2.read(f("d.bin", FakeBios.make("0100TZ20000603"))))
        assertNull("empty", Ps2.read(f("e.bin", ByteArray(4 * 1024 * 1024))))
        assertNull("cut in the directory", Ps2.read(f("f.bin", FakeBios.make().also { it.fill(0x41, 0x2710, it.size) })))
        assertEquals(listOf("a.bin", "b.bin"), Ps2.all(dir).map { it.file.name })
        val to = File(dir, "to")
        assertEquals("My_Bios.bin", Ps2.take("My?Bios.bin", File(dir, "a.bin").inputStream(), to)!!.file.name)
        assertEquals("the same one again", 1, Ps2.take("My?Bios.bin", File(dir, "a.bin").inputStream(), to).let { to.list()!!.size })
        assertEquals("another one of that name", "My_Bios 2.bin", Ps2.take("My?Bios.bin", File(dir, "b.bin").inputStream(), to)!!.file.name)
        assertNull(Ps2.take("x.bin", ByteArray(20 * 1024 * 1024).inputStream(), to)); assertEquals(2, to.list()!!.size)
        dir.deleteRecursively()
    }

    @Test fun cueSheetsBecomeTheirDisc() {
        val dir = Files.createTempDirectory("ps2").toFile(); val tmp = File(dir, "tmp")
        for (n in 1..2) { File(dir, "Game (Disc $n).bin").writeText("x"); File(dir, "Game (Disc $n).cue").writeText("FILE \"Game (Disc $n).bin\" BINARY\n  TRACK 01 MODE2/2352\n") }
        val iso = File(dir, "a.iso").apply { writeText("x") }
        assertEquals(iso, Ps2.disc(iso, tmp)); assertEquals("Game (Disc 1).bin", Ps2.disc(File(dir, "Game (Disc 1).cue"), tmp).name)
        val list = File(dir, "Game.m3u").apply { writeText("Game (Disc 1).cue\nGame (Disc 2).cue\n") }
        val made = Ps2.disc(list, tmp); assertEquals(File(tmp, "Game.m3u"), made); assertEquals(listOf(1, 2).map { File(dir, "Game (Disc $it).bin").path }, made.readLines())
        list.writeText("a.iso\n"); assertEquals("nothing to change", list, Ps2.disc(list, tmp))
        dir.deleteRecursively()
    }

    @Test fun aGameAsksForTheBiosOnceAndThenStarts() {
        system.deleteRecursively()
        File(root, "ps2").mkdirs(); File(root, "ps2/Ico (USA).iso").writeText("ico"); load(); cores(Ps2.CORE)
        val g = store.library.value.bySystem["ps2"]!!.single()
        ui.runOnUiThread { a.play(g) }; waitText("PS2 games need a BIOS"); shot("ps2-bios"); assertNull(org.robolectric.Shadows.shadowOf(a).nextStartedActivity)
        press(B)
        // One that lies where people keep them is offered.
        @Suppress("DEPRECATION") val near = File(Environment.getExternalStorageDirectory(), "bios/scph.bin").apply { parentFile!!.mkdirs(); writeBytes(FakeBios.make()) }
        ui.runOnUiThread { a.play(g) }; waitText("Use scph.bin"); press(A); waitText("BIOS is ready")
        assertTrue(near.exists()); assertArrayEquals(near.readBytes(), File(Ps2.bios(system), "scph.bin").readBytes())
        press(A); ui.waitUntil(10_000) { org.robolectric.Shadows.shadowOf(a).peekNextStartedActivity() != null }; val i = started(); assertEquals(g.path, i.getStringExtra("ROM")); assertTrue(i.getStringExtra("LIBRETRO")!!.endsWith("armsx2_libretro_android.so"))
        ui.runOnUiThread { a.nav.ask = null; a.play(g) }; ui.waitUntil(5000) { org.robolectric.Shadows.shadowOf(a).peekNextStartedActivity() != null }
        ui.runOnUiThread { a.nav.ask = null; a.nav.open(ListPage("core:ps2")) }; ui.waitForIdle(); see("PS2 BIOS"); shot("ps2-emulators")
        near.parentFile!!.deleteRecursively(); system.deleteRecursively()
    }
}
