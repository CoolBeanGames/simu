package com.simu.app

import android.view.WindowManager.LayoutParams
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.test.*
import org.junit.Assert.*
import org.junit.Test

/** What buttons do in a game, and the bar that shows it while Select is held. simu.c itself only runs on a phone. */
class HotKeysTest : UiTest() {
    private fun set(k: HotKey) = HotKey.of(store.settings).getValue(k)

    @Test fun theBarShowsTheButtonsThatAreSet() {
        val keys = mutableStateOf(HotKey.of { "" }); val names = mutableStateOf(RetroPad.PLAIN); val rec = mutableStateOf(false)
        ui.runOnUiThread { a.setContentView(ComposeView(a).apply { setBackgroundColor(0xFF2255AA.toInt()); setContent { androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize(), androidx.compose.ui.Alignment.BottomCenter) { KeyBar(keys.value, names.value, rec.value) } } }) }
        for (t in listOf("Select", "RB", "Screenshot", "LB", "Record", "Start", "Quick menu", "Y", "Save states")) ui.onNodeWithText(t).assertIsDisplayed()
        val b = ui.onNodeWithTag("keys").getBoundsInRoot(); assertTrue("one low line at the bottom: $b", b.bottom.value > 335 && (b.bottom - b.top).value < 50 && b.left.value >= 0 && b.right.value <= 800); shot("173-keys")
        rec.value = true; ui.waitForIdle(); ui.onNodeWithText("Stop recording").assertIsDisplayed(); ui.onNodeWithText("Record").assertDoesNotExist(); shot("174-keys-recording")
        // Without Select in one of them each says all its buttons. What is off isn't there. Long names get a second line.
        keys.value = HotKey.of { if (it == HotKey.SHOT.key) "15" else if (it == HotKey.REC.key) "off" else "" }; ui.waitForIdle(); ui.onNodeWithText("Right stick press").assertIsDisplayed(); ui.onAllNodesWithText("Select").assertCountEquals(2); ui.onNodeWithText("Stop recording").assertDoesNotExist(); shot("175-keys-other")
        keys.value = HotKey.of { "off" }; ui.waitForIdle(); ui.onNodeWithTag("keys").assertDoesNotExist()
    }

    /** Small, and deaf to buttons and touches, so the game goes on as if it weren't there. */
    @Test fun itsWindowLeavesTheGameAlone() {
        var w: KeyWindow? = null; ui.runOnUiThread { w = KeyWindow(a) { KeyBar(HotKey.of { "" }, RetroPad.PLAIN, false) }.also { it.show() } }; ui.waitForIdle()
        val p = w!!.window!!.attributes; for (f in listOf(LayoutParams.FLAG_NOT_FOCUSABLE, LayoutParams.FLAG_NOT_TOUCHABLE)) assertTrue(p.flags and f != 0); assertEquals(0, p.flags and LayoutParams.FLAG_DIM_BEHIND)
        assertEquals(LayoutParams.WRAP_CONTENT, p.height); assertEquals(LayoutParams.WRAP_CONTENT, p.width); ui.runOnUiThread { w!!.hide(); w!!.show(); w!!.dismiss() }
        assertTrue(RetroPage.of("""{"alive":0,"game":1,"held":1}""").held); assertFalse(RetroPage.of("""{"alive":0,"game":1}""").held)
    }

    @Test fun eachCanBeChanged() {
        ui.runOnUiThread { a.nav.open(ListPage("display")) }; for (k in HotKey.entries) see(k.title); shot("176-key-settings"); ui.onNodeWithText("Quick menu button").performClick(); waitText("Two buttons together"); shot("177-quick-menu-button"); ui.runOnUiThread { a.nav.ask = null }
        // Chosen for the quick menu: what the others were stays. Taken ones and Select alone aren't accepted.
        ui.onNodeWithText("Quick menu button").performClick(); ui.waitForIdle(); ui.onAllNodesWithText("Off").onLast().performClick(); ui.waitForIdle(); assertTrue(set(HotKey.MENU).isEmpty()); assertEquals("2+11", store.settings[HotKey.SHOT.key]); assertEquals("2+9", store.settings[HotKey.STATES.key])
        assertNotNull(ShotButtons.problem(setOf(2)))
        // RetroArch's own pair would open and close the menu at once. Another one the person chose there stays.
        val f = a.app.emulators.retro.config; fun now(v: String): String { f.parentFile!!.mkdirs(); f.writeText("input_menu_toggle_gamepad_combo = \"$v\"\n"); a.app.emulators.retro.configure(); return RetroFiles.read(f.readLines(), "input_menu_toggle_gamepad_combo") }
        assertEquals("0", now("4")); assertEquals("2", now("2")); f.delete(); a.app.emulators.retro.configure(); assertEquals("0", RetroFiles.read(f.readLines(), "input_menu_toggle_gamepad_combo"))
    }
}
