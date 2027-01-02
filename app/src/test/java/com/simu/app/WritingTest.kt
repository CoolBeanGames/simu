package com.simu.app

import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Typing on a phone that lies on its side: 360 dp high, and the keyboard takes more than half of it. */
class WritingTest : UiTest() {
    private fun keyboard(dp: Int) {
        val px = (dp * a.resources.displayMetrics.density).toInt()
        ui.runOnUiThread { ViewCompat.dispatchApplyWindowInsets(a.window.decorView, WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, px)).setVisible(WindowInsetsCompat.Type.ime(), dp > 0).build()) }; ui.waitForIdle()
    }
    @Suppress("DEPRECATION") private fun letters(x: Float) { ui.runOnUiThread { val c = android.content.res.Configuration(a.resources.configuration).apply { fontScale = x }; a.resources.updateConfiguration(c, a.resources.displayMetrics); a.window.decorView.dispatchConfigurationChanged(c) }; ui.waitForIdle() }
    private fun ask(q: Ask) { ui.runOnUiThread { a.nav.ask = q }; ui.waitForIdle() }
    private fun box(tag: String) = ui.onNodeWithTag(tag, useUnmergedTree = true).getBoundsInRoot()
    private fun typed() = ui.onNodeWithTag("text").fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)!!.text
    private val start = KeyEvent.KEYCODE_BUTTON_START
    private fun androidx.compose.ui.unit.DpRect.h() = (bottom - top).value

    @Test fun theFieldHasEverythingAboveTheKeyboard() {
        val kept = ArrayList<String>(); var sent: String? = null; var back: String? = null
        fun open(words: String = "") = ask(Words("What do you think of The 3rd Birthday?\nLeave it empty for stars only.", "Everyone can read it", words, 750, stars = 4, keep = { kept += it }, back = { back = it }) { sent = it })
        open(); keyboard(200); shot("165-writing-empty")
        for (x in listOf(1f, 2f)) for (k in listOf(180, 210)) {
            letters(x); keyboard(k); val f = box("text"); val s = box("send")
            assertEquals("the whole height at $k, letters $x", 360f - k - 16, f.h(), 1f); assertEquals("only its margin", 8f, f.top.value, 1f); assertTrue("wide", (f.right - f.left).value > 600)
            assertTrue("Send is whole, above the keyboard", s.bottom.value <= 360 - k && s.h() > 40); if (x == 2f && k == 210) shot("166-writing-large-letters")
        }
        // A long text: the line that is being written stays in sight, also when the keyboard comes up again.
        letters(1f); keyboard(0); val long = (1..30).joinToString("\n") { "Line $it" }; ui.onNodeWithTag("text").performTextInput(long); assertEquals(long, kept.last()); keyboard(200); shot("167-writing-long")
        ui.onNodeWithTag("text").performTextInput(" and the end"); shot("168-writing-end")
        // Too long: nothing is cut off, and it isn't sent.
        ui.onNodeWithTag("text").performTextReplacement("x".repeat(760)); waitText("10 too many"); press(start); assertNull(sent); assertTrue(a.nav.ask is Words); assertEquals(760, typed().length); shot("169-writing-too-long")
        // With the gamepad and with a real keyboard. Enter is a new line.
        ui.onNodeWithTag("text").performTextReplacement("Good"); press(A); assertTrue("A only opens the keyboard", a.nav.ask is Words); press(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_LEFT, up, down, right); ui.onNodeWithTag("text").assertIsFocused()
        press(KeyEvent.KEYCODE_ENTER); assertTrue(a.nav.ask is Words); assertEquals("Good", typed().replace("\n", "")); assertTrue("a new line", "\n" in typed()); press(B); assertNull(a.nav.ask); assertTrue("\n" in back!!)
        keyboard(0); open("Good"); press(start); assertEquals("Good", sent); assertNull(a.nav.ask)
        sent = null; open(""); ui.onNodeWithTag("send").performClick(); assertEquals("stars only", "", sent)
        open("Good"); ui.runOnUiThread { val t = android.os.SystemClock.uptimeMillis(); a.dispatchKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 0, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON)) }; ui.waitForIdle(); assertEquals("Good", sent)
    }

    @Test fun shortQuestionsFitToo() {
        for (x in listOf(1f, 2f)) for (k in listOf(180, 210)) {
            letters(x); keyboard(0); ask(Type("Find people", "The start of their name or user name in Sink.") {}); val whole = box("text").h(); ui.onNodeWithTag("text").performTextInput("ann"); keyboard(k)
            val f = box("text"); assertTrue("the field has its height at $k, letters $x: ${f.h()} of $whole", f.h() >= whole - 1); assertTrue("above the keyboard", f.bottom.value <= 360 - k); ui.onNodeWithTag("text").assertIsFocused(); assertEquals("ann", typed())
            if (k == 210) shot(if (x == 1f) "170-type" else "171-type-large-letters")
        }
        letters(1f); ask(Type("RetroAchievements password", "It is only used to sign in, and isn't kept.", secret = true) {}); keyboard(200); assertTrue(box("text").bottom.value <= 160); shot("172-type-password")
    }

    @Test fun whatWasTypedIsKept() {
        val f = File(a.filesDir, "drafts-test.json")
        fun make() = Drafts(f, CoroutineScope(Dispatchers.Default))
        val d = make()
        d.keep("a", "one"); d.keep("a", "one two", 3); ui.waitUntil(5_000) { f.exists() && "one two" in f.readText() }; assertEquals(3, make()["a"]!!.stars)
        d.keep("b", ""); d.save(); assertEquals("", make()["b"]!!.text); d.drop("a"); d.save(); assertNull(make()["a"])
        // Simu goes to the background.
        a.app.drafts.keep("x", "at once"); ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED); assertEquals("at once", Drafts(File(a.noBackupFilesDir, "drafts.json"), CoroutineScope(Dispatchers.Default))["x"]!!.text)
    }
}
