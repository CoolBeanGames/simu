package com.simu.app

import android.view.KeyEvent
import android.view.MotionEvent
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipFile

@RunWith(RobolectricTestRunner::class) @Config(application = android.app.Application::class, sdk = [34])
class ButtonsTest {
    @Test fun aSetupIsARemapFileOfRetroArch() {
        val s = ButtonSetup().assign(0, 8).stick(1)
        assertEquals(listOf(8, 0), listOf(s.map[0], s.map[8]))
        val old = listOf("input_libretro_device_p1 = \"5\"", "input_player1_btn_l = \"3\"", "input_player1_key_b = \"97\"", "input_player2_analog_dpad_mode = \"0\"", "input_player7_btn_b = \"1\"")
        val l = s.lines(old)
        assertTrue(l.containsAll(listOf(old[0], old[2], old[4], "input_player1_btn_b = \"8\"", "input_player3_btn_a = \"0\"", "input_player2_analog_dpad_mode = \"1\""))); assertFalse(old[1] in l); assertFalse(old[3] in l)
        val r = ButtonSetup.of(l); assertEquals(s.map, r.map); assertEquals(1, r.stick)
        assertEquals("never chosen: RetroArch's own line stays", listOf(old[3]), ButtonSetup().lines(listOf(old[3])))
        assertEquals(emptyList<Int>(), ButtonSetup.of(ButtonSetup().clear(3).lines()).of(3)); assertNull(ButtonSetup.of(emptyList()).stick)
        // A stick can press a button, and nothing gets lost whatever is swapped.
        var x = ButtonSetup(); for ((b, t) in listOf(17 to 6, 6 to 0, 0 to 17, 3 to 3, 9 to 0)) x = x.assign(b, t).also { assertEquals(listOf(b), it.of(t)) }
        assertEquals(RetroPad.KEYS.indices.toList(), x.map.sorted()); assertTrue("input_player1_stk_l_x- = " in ButtonSetup().assign(17, 6).lines().joinToString("\n"))
    }

    @Test fun gamepadsAreReadAsRetroArchReadsThem() {
        val plain = PadMap.of(emptyList(), emptyList())
        assertEquals(listOf(0, 8, 1, 9, 12), listOf(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_BUTTON_L2).map(plain::key)); assertEquals("B", plain.names[8])
        fun held(m: PadMap, vararg v: Pair<Int, Float>) = m.held { x -> v.toMap()[x] ?: 0f }.filter { it.value > .6f }.keys
        assertEquals(setOf(12), held(plain, MotionEvent.AXIS_BRAKE to 1f)); assertEquals(setOf(17), held(plain, MotionEvent.AXIS_X to -1f)); assertEquals(setOf(4), held(plain, MotionEvent.AXIS_HAT_Y to -1f))
        // RetroArch's real files.
        val zip = File("src/main/assets/retroarch/autoconfig.zip"); org.junit.Assume.assumeTrue(zip.exists())
        val all = ZipFile(zip).use { z -> z.entries().toList().filter { it.name.endsWith(".cfg") }.map { e -> z.getInputStream(e).bufferedReader().readLines() } }
        val f = PadMap.file(all, 1118, 2835, "Xbox Wireless Controller"); val m = PadMap.of(f, emptyList())
        assertEquals("View", m.names[2]); assertEquals("this one sends Android's Back for it", 2, m.key(KeyEvent.KEYCODE_BACK)); assertEquals(setOf(13), held(m, MotionEvent.AXIS_RTRIGGER to 1f))
        assertEquals("bound by the person", 9, PadMap.of(f, listOf("input_player1_x_btn = \"188\"", "input_player1_b_btn = \"nul\"")).key(188)); assertTrue(PadMap.file(all, 0, 0, "nothing like it").isEmpty())
        for (c in all) PadMap.of(c, emptyList())
    }

    @Test fun aHeldTriggerAnswersOnce() {
        val e = PadEar()
        assertEquals(12, e.moved(mapOf(12 to .9f))); assertNull("some send a key as well", if (e.down(12)) 12 else null); assertNull(e.moved(mapOf(12 to 1f))); e.up(12); assertNull(e.moved(mapOf(12 to .5f))); assertNull(e.moved(mapOf(12 to .1f))); assertEquals(12, e.moved(mapOf(12 to .8f)))
        assertTrue(e.down(3)); assertFalse(e.down(3)); e.up(3); assertTrue(e.down(3)); assertEquals("the way it leans to most", 16, PadEar().moved(mapOf(16 to .9f, 18 to .7f)))
    }

    @Test fun coresNameTheirButtons() {
        assertNull(RetroPad.tidy(List(24) { "" })); assertNull(RetroPad.tidy(listOf("a")))
        val n = RetroPad.tidy(listOf("Cross") + List(15) { "" } + listOf("Left Analog X", "Left Analog X", "", "", "C-Right", "C-Left", "", ""))!!
        assertEquals(listOf("Cross", "Left Analog X right", "Left Analog X left", "C-Right", "C-Left"), listOf(n[0], n[16], n[17], n[20], n[21])); for (s in Systems.all) assertEquals(24, RetroPad.names(s.id).size)
    }
}
