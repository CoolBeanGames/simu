package com.simu.app

import android.content.Context
import android.graphics.Color.TRANSPARENT
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager.LayoutParams
import androidx.activity.ComponentDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

/** What buttons held together do in a game: RetroPad's numbers, which simu.c listens for. normal: the usual ones, and what to take when those are in use already. */
enum class HotKey(val key: String, val label: String, val title: String, val detail: String, val does: String, vararg val normal: Set<Int>) {
    SHOT(ShotButtons.KEY, "Screenshot", "Screenshot button", "In games. The pictures are in Screenshots on the home tab", "take screenshots", setOf(2, 11)),
    REC(RecButtons.KEY, "Record", "Video button", "Starts and stops a recording in games that run inside Simu", "record videos", setOf(2, 10), setOf(2, 12), setOf(2, 13)),
    MENU("menu.buttons", "Quick menu", "Quick menu button", "Opens and closes the menu in games that run inside Simu", "open the quick menu", setOf(2, 3), setOf(2, 13), setOf(2, 15)),
    STATES("states.buttons", "Save states", "Save states button", "Opens the save states in games that run inside Simu", "open the save states", setOf(2, 9), setOf(2, 8), setOf(2, 1), setOf(2, 14));

    companion object {
        /** Those of each, none empty by accident: what the person chose, and for the others the first that nothing else uses. */
        fun of(s: (String) -> String): Map<HotKey, Set<Int>> {
            val out = entries.filter { s(it.key).isNotEmpty() }.associateWith { ShotButtons.of(s(it.key)) }.toMutableMap()
            for (k in entries) if (k !in out) out[k] = k.normal.firstOrNull { n -> out.values.none { RecButtons.clash(n, it) } } ?: emptySet()
            return entries.associateWith { out.getValue(it) }
        }
        fun of(s: Settings) = of { s[it] }
    }
}

fun hotItem(a: MainActivity, k: HotKey) = Item(k.title, k.detail, ShotButtons.names(HotKey.of(a.app.store.settings).getValue(k), a.pad.value.names)) { chooseHotKey(a, k) }

fun chooseHotKey(a: MainActivity, k: HotKey) {
    a.lookAtPad()
    val store = a.app.store
    fun set(b: Set<Int>) {
        ShotButtons.problem(b)?.let { return store.say(it) }
        val now = HotKey.of(store.settings)
        now.entries.firstOrNull { it.key != k && RecButtons.clash(b, it.value) }?.let { return store.say("These ${it.key.does} already. Choose others.") }
        // What is usual for the others can depend on this one: what they are now stays.
        for ((other, x) in now) if (other != k && store.settings[other.key].isEmpty()) store.settings[other.key] = ShotButtons.text(x)
        store.settings[k.key] = ShotButtons.text(b)
        store.say(if (b.isEmpty()) "No buttons ${k.does} now." else "${ShotButtons.names(b, a.pad.value.names)}: ${k.label}, from the next game you start.")
    }
    fun press(title: String, then: (Int) -> Unit) { if (PadMap.connected()) a.nav.ask = Press(title, "On your gamepad.", heard = then) else store.say("Connect a gamepad first.") }
    val others = HotKey.of(store.settings) - k
    val normal = k.normal.firstOrNull { n -> others.values.none { RecButtons.clash(n, it) } }
    a.nav.ask = Choose(k.title, "The game hears these buttons too, so choose some it doesn't need.", if (k == HotKey.SHOT) Icons.Default.PhotoCamera else Icons.Default.SportsEsports, listOfNotNull(
        Item("Two buttons together", "Hold the first and press the second") { press("Press the first button") { x -> press("Now the second one") { y -> set(setOf(x, y)) } } },
        Item("One button") { press("Press the button") { set(setOf(it)) } },
        normal?.let { Item(ShotButtons.names(it, a.pad.value.names), "As normal") { set(it) } },
        Item("Off") { set(emptySet()) },
    ))
}

// ---- Over a game, while Select is held ----

/** What the buttons do, in the look of Hints. With Select in all of them it is said once, at the front: it is held already. names: of the gamepad in the hand. */
@Composable fun KeyBar(keys: Map<HotKey, Set<Int>>, names: List<String>, recording: Boolean) {
    val set = keys.filterValues { it.isNotEmpty() }
    val together = set.values.all { SELECT in it && it.size > 1 }
    val d = LocalDensity.current
    @Composable fun badge(t: String) {
        val c = when (t) { "A" -> Color(0xFF5FA913); "B" -> Color(0xFFCB2B22); "X" -> Color(0xFF1F72C4); "Y" -> Color(0xFFD99A00); else -> Color(0xFF6B756A) }
        Box(Modifier.defaultMinSize(24.dp, 24.dp).clip(CircleShape).background(c).padding(horizontal = 7.dp), Alignment.Center) { T(t, 13.sp, Color.White, FontWeight.Bold) }
    }
    if (set.isNotEmpty()) CompositionLocalProvider(LocalDensity provides Density(d.density, minOf(d.fontScale, 1.3f))) {
        @OptIn(ExperimentalLayoutApi::class)
        FlowRow(
            Modifier.padding(10.dp).clip(RoundedCornerShape(22.dp)).background(Color.Black.copy(alpha = .8f)).border(1.5.dp, Color.White.copy(alpha = .45f), RoundedCornerShape(22.dp)).padding(horizontal = 16.dp, vertical = 8.dp).testTag("keys"),
            Arrangement.spacedBy(18.dp, Alignment.CenterHorizontally), Arrangement.spacedBy(6.dp),
        ) {
            @Composable fun line(buttons: Set<Int>, text: String) = Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                buttons.sortedBy { if (it == SELECT) 0 else 1 }.forEachIndexed { i, b -> if (i > 0) T("+", 15.sp, Color.White); badge(names.getOrElse(b) { "?" }) }
                T(text, 15.sp, Color.White)
            }
            if (together) line(setOf(SELECT), "+")
            for ((k, b) in set) line(if (together) b - SELECT else b, if (k == HotKey.REC && recording) "Stop recording" else k.label)
        }
    }
}
private const val SELECT = 2

/** A window as small as the bar: one over the whole game would make the game slower. It takes neither buttons nor touches, and as a window of its own it is in no screenshot and no video. */
class KeyWindow(ctx: Context, private val content: @Composable () -> Unit) : ComponentDialog(ctx, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen) {
    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        setCancelable(false)
        window!!.apply {
            setBackgroundDrawable(ColorDrawable(TRANSPARENT))
            setLayout(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            setWindowAnimations(0)
            clearFlags(LayoutParams.FLAG_DIM_BEHIND)
            addFlags(LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCHABLE or LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_HARDWARE_ACCELERATED)
            WindowCompat.setDecorFitsSystemWindows(this, false)
        }
        setContentView(ComposeView(context).apply { setContent { this@KeyWindow.content() } })
    }
}
