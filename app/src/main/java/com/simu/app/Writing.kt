package com.simu.app

import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File

/** What someone typed and hasn't sent: kept until it is sent, also when Simu is left or closed in the middle of it. stars: of a review. */
class Drafts(private val file: File, private val scope: CoroutineScope) {
    class Draft(val text: String, val stars: Int)
    private val all = LinkedHashMap<String, Draft>()
    private var later: Job? = null
    private var dirty = false
    /** Goes up when one appears or is gone. */
    val version = kotlinx.coroutines.flow.MutableStateFlow(0)
    init { runCatching { JSONObject(file.readText()).let { o -> o.keys().forEach { k -> o.getJSONObject(k).let { all[k] = Draft(it.getString("text"), it.optInt("stars")) } } } } }

    @Synchronized operator fun get(key: String): Draft? = all[key]
    @Synchronized fun keep(key: String, text: String, stars: Int = 0) { if (all.remove(key) == null) version.value++; all[key] = Draft(text, stars); while (all.size > 50) all.remove(all.keys.first()); changed() }
    @Synchronized fun drop(key: String) { if (all.remove(key) != null) { version.value++; changed() } }
    private fun changed() { dirty = true; if (later?.isActive != true) later = scope.launch(Dispatchers.IO) { delay(300); save() } }
    /** Also when Simu goes to the background, which may be its end. */
    @Synchronized fun save() {
        if (!dirty) return
        runCatching { val tmp = File(file.path + ".part"); tmp.writeText(JSONObject().also { o -> all.forEach { (k, d) -> o.put(k, JSONObject().put("text", d.text).put("stars", d.stars)) } }.toString()); tmp.replace(file); dirty = false }.onFailure { Log.w("Drafts", "not kept: ${it.javaClass.simpleName}") }
    }
}

/**
 * A longer text. While the keyboard is open, the field has everything above it. hint: what an empty field says; note: who can read it. Nothing is cut off: with more than max it isn't sent.
 * keep hears every change, back gets what was typed.
 */
class Words(val hint: String, val note: String, val start: String, val max: Int, val send: String = "Send", val stars: Int = 0, val keep: (String) -> Unit = {}, val back: (String) -> Unit = {}, val done: (String) -> Unit) : Ask

@Composable fun WriteView(ask: Words, close: () -> Unit) {
    val look = LocalLook.current
    val pads = LocalPads.current
    val focus = remember { FocusRequester() }
    val keys = LocalSoftwareKeyboardController.current
    var v by remember(ask) { mutableStateOf(TextFieldValue(ask.start, TextRange(ask.start.length))) }
    fun room() = ask.max - v.text.trim().length
    val left = room()
    fun send() { if (room() >= 0) { close(); ask.done(v.text.trim()) } else pads.idle = true }
    fun back() { close(); ask.back(v.text) }
    OnPad { when (it) { Pad.START -> { send(); true }; Pad.B -> { back(); true }; Pad.A -> { focus.requestFocus(); keys?.show(); true }; Pad.UP, Pad.DOWN, Pad.LEFT, Pad.RIGHT -> null; else -> { pads.idle = true; true } } }
    Row(Modifier.fillMaxSize().background(Color(0xFF232823)).imePadding().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)).testTag("writing")) {
        Box(Modifier.weight(1f).fillMaxHeight().background(Color.White).clickable(remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, null) { focus.requestFocus(); keys?.show() }) {
            BasicTextField(
                v, { new -> if (new.text != v.text) ask.keep(new.text); v = new }, Modifier.fillMaxSize().focusRequester(focus).testTag("text").padding(horizontal = 14.dp, vertical = 8.dp),
                textStyle = TextStyle(Color(0xFF222222), 18.sp),
                keyboardOptions = KeyboardOptions(KeyboardCapitalization.Sentences, true, KeyboardType.Text, ImeAction.Default),
                decorationBox = { field -> Box { if (v.text.isEmpty()) T(ask.hint, 18.sp, Color(0xFF777777), lines = 4); field() } },
            )
        }
        // At the side, so it takes no height from the text. Its letters grow only a little: there is no room for more.
        val d = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(d.density, minOf(d.fontScale, 1.25f)), LocalLook provides LOOKS.first { it.dark }) {
            Column(Modifier.width(164.dp).fillMaxHeight().padding(horizontal = 8.dp, vertical = 6.dp).focusProperties { canFocus = false }, Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.focusProperties { canFocus = false }) { Hints(Pad.B to "Back", modifier = Modifier.width(84.dp).height(30.dp)) }
                    T(if (left < 0) "${-left} too many" else "$left left", 11.sp, if (left < 0) Color(0xFFFF8A7A) else Color.White.copy(alpha = .8f), if (left < 0) FontWeight.SemiBold else FontWeight.Normal, 2)
                }
                if (ask.stars > 0) T(stars(ask.stars), 19.sp, GOLD, modifier = Modifier.padding(start = 8.dp).focusProperties { canFocus = false }.clickable { pads.heard(Pad.B); back() })
                Box(Modifier.weight(1f).clipToBounds()) { T(ask.note, 11.sp, Color.White.copy(alpha = .8f), lines = 3, modifier = Modifier.padding(start = 8.dp)) }
                val on = left >= 0
                Row(Modifier.fillMaxWidth().height(42.dp).clip(RoundedCornerShape(8.dp)).background(Brush.verticalGradient(if (on) listOf(Color(0xFF7CC32A), Color(0xFF4C8A0C)) else listOf(Color(0xFF6B7169), Color(0xFF4A504A)))).testTag("send").focusProperties { canFocus = false }.clickable(on) { pads.heard(Pad.A); send() }, Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
                    T(ask.send, 17.sp, Color.White, FontWeight.SemiBold)
                    T("≡", 15.sp, Color.White.copy(alpha = .85f))
                }
            }
        }
    }
    LaunchedEffect(ask) { focus.requestFocus() }
}
