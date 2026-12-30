package com.simu.app

import android.view.KeyEvent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.flow.drop
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt

// ---- Gamepad ----

enum class Pad { UP, DOWN, LEFT, RIGHT, A, B, X, Y, L, R, START }

/** Android turns sticks and hats into the arrow keys by itself, with repeats. */
fun padOf(key: Int, swap: Boolean): Pad? = when (key) {
    KeyEvent.KEYCODE_DPAD_UP -> Pad.UP
    KeyEvent.KEYCODE_DPAD_DOWN -> Pad.DOWN
    KeyEvent.KEYCODE_DPAD_LEFT -> Pad.LEFT
    KeyEvent.KEYCODE_DPAD_RIGHT -> Pad.RIGHT
    KeyEvent.KEYCODE_BUTTON_A -> if (swap) Pad.B else Pad.A
    KeyEvent.KEYCODE_BUTTON_B -> if (swap) Pad.A else Pad.B
    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> Pad.A
    KeyEvent.KEYCODE_ESCAPE -> Pad.B
    KeyEvent.KEYCODE_BUTTON_X -> if (swap) Pad.Y else Pad.X
    KeyEvent.KEYCODE_BUTTON_Y -> if (swap) Pad.X else Pad.Y
    KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_PAGE_UP -> Pad.L
    KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_PAGE_DOWN -> Pad.R
    KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_MENU -> Pad.START
    else -> null
}

/** Whoever came on screen last hears a button first. A handler answers true (done), false (ask the one below) or null (leave it to Android). */
class Pads {
    private val handlers = ArrayList<(Pad) -> Boolean?>()
    /** For the sounds: a button did something, or the selection moved. */
    var heard: (Pad) -> Unit = {}
    var moved: () -> Unit = {}
    /** A handler sets this when the button had nothing to do after all. */
    var idle = false
    fun add(h: (Pad) -> Boolean?) { handlers += h }
    fun remove(h: (Pad) -> Boolean?) { handlers -= h }
    fun send(p: Pad): Boolean {
        idle = false
        for (h in handlers.toList().asReversed()) if ((h(p) ?: return false)) { if (!idle) heard(p); return true }
        return false
    }
}

val LocalPads = staticCompositionLocalOf { Pads() }

@Composable fun OnPad(handler: (Pad) -> Boolean?) {
    val pads = LocalPads.current
    val now by rememberUpdatedState(handler)
    DisposableEffect(pads) {
        val h: (Pad) -> Boolean? = { now(it) }
        pads.add(h)
        onDispose { pads.remove(h) }
    }
}

/** Sounds when a selection moves, however that happened. */
@Composable fun HearMoves(sel: MutableIntState) {
    val pads = LocalPads.current
    LaunchedEffect(sel) { snapshotFlow { sel.intValue }.drop(1).collect { pads.moved() } }
}

// ---- Look ----

class Look(val id: String, val title: String, val top: Color, val bottom: Color, val swirl: Color, val text: Color, val dim: Color, val accent: Color, val card: Color, val dark: Boolean = false)

val LOOKS = listOf(
    Look("nxe", "Silver and green", Color(0xFFFCFDFC), Color(0xFFB9C2B9), Color(0xFF8DC63F), Color(0xFF333A33), Color(0xFF677067), Color(0xFF5B9A10), Color(0xF2FFFFFF)),
    Look("blades", "Orange", Color(0xFFFFFBF6), Color(0xFFD3BBA2), Color(0xFFF08A24), Color(0xFF3B3028), Color(0xFF776557), Color(0xFFC25E05), Color(0xF2FFFFFF)),
    Look("ocean", "Blue", Color(0xFFF7FBFF), Color(0xFFA9BFD4), Color(0xFF3C9BE0), Color(0xFF26323D), Color(0xFF576878), Color(0xFF1B74B8), Color(0xF2FFFFFF)),
    Look("night", "Night", Color(0xFF1B211C), Color(0xFF070907), Color(0xFF5E9F17), Color(0xFFF1F5F0), Color(0xFFA3AEA2), Color(0xFF8DC63F), Color(0xF2242B25), true),
)
val LocalLook = staticCompositionLocalOf { LOOKS[0] }

private val Font = FontFamily.SansSerif

@Composable fun T(text: String, size: TextUnit = 14.sp, color: Color = LocalLook.current.text, weight: FontWeight = FontWeight.Normal, lines: Int = 1, modifier: Modifier = Modifier) =
    Text(text, modifier, color, fontSize = size, fontWeight = weight, fontFamily = Font, maxLines = lines, overflow = TextOverflow.Ellipsis, lineHeight = size * 1.25f)

/** Light from above, two big ribbons and a shiny floor. */
@Composable fun Backdrop(look: Look) = Canvas(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to look.top, .72f to look.bottom, .74f to lerp(look.bottom, look.top, .35f), 1f to look.bottom))) {
    val (w, h) = size
    fun ribbon(y: Float, thick: Float, bend: Float, alpha: Float) = drawPath(Path().apply {
        moveTo(-w * .05f, h * y)
        cubicTo(w * .3f, h * (y - bend), w * .55f, h * (y + bend), w * 1.05f, h * (y - bend * 1.4f))
        lineTo(w * 1.05f, h * (y - bend * 1.4f + thick))
        cubicTo(w * .6f, h * (y + bend + thick * .6f), w * .3f, h * (y - bend + thick * 1.8f), -w * .05f, h * (y + thick * .3f))
        close()
    }, Brush.horizontalGradient(listOf(look.swirl.copy(alpha = 0f), look.swirl.copy(alpha = alpha), look.swirl.copy(alpha = alpha * .4f))))
    ribbon(.58f, .20f, .22f, .34f)
    ribbon(.70f, .10f, .30f, .26f)
    ribbon(.40f, .05f, .16f, .20f)
}

// ---- Panels ----

/** The row of panels that recedes to the right. sel is the one in front. */
@Composable fun Deck(count: Int, sel: MutableIntState, aspect: Float, modifier: Modifier = Modifier, onOpen: (Int) -> Unit, name: (Int) -> String, panel: @Composable BoxScope.(Int) -> Unit) {
    if (count == 0) return
    val pads = LocalPads.current
    HearMoves(sel)
    LaunchedEffect(count) { if (sel.intValue >= count) sel.intValue = count - 1 }
    BoxWithConstraints(modifier.clipToSides()) {
        val w = minOf(maxHeight * .84f * aspect, maxWidth * .62f)
        val h = w / aspect
        val step = with(LocalDensity.current) { w.toPx() }
        val pos by animateFloatAsState(sel.intValue.toFloat(), spring(stiffness = Spring.StiffnessMediumLow, visibilityThreshold = .001f), label = "deck")
        var dragged by remember { mutableFloatStateOf(0f) }
        val drag = rememberDraggableState { d ->
            dragged -= d
            val n = (dragged / (step * .5f)).toInt()
            if (n != 0) { dragged -= n * step * .5f; sel.intValue = (sel.intValue + n).coerceIn(0, count - 1) }
        }
        Box(Modifier.fillMaxSize().draggable(drag, Orientation.Horizontal, onDragStarted = { dragged = 0f }, onDragStopped = { v ->
            sel.intValue = (sel.intValue - (v / 2500).roundToInt()).coerceIn(0, count - 1)
        })) {
            val first = maxOf(0, floor(pos).toInt() - 1)
            for (i in first..minOf(count - 1, first + 10)) key(i) {
                Box(
                    Modifier.align(Alignment.CenterStart).offset(y = -h * .08f).zIndex((1000 - i).toFloat()).size(w, h).graphicsLayer {
                        val d = i - pos
                        val s = if (d >= 0) .84f.pow(d) else 1f
                        scaleX = s; scaleY = s
                        transformOrigin = TransformOrigin(0f, .62f)
                        translationX = if (d >= 0) size.width * .80f * (1 - .80f.pow(d)) / (1 - .80f) else d * size.width * 1.25f
                        rotationY = -14f * d.coerceIn(0f, 1f)
                        cameraDistance = 14 * density
                    }.reflected(i - sel.intValue in 0..3)
                        // A layer of its own, inside the others: a faded layer is cut off at its edges, and the reflection lies outside them.
                        .graphicsLayer { val d = i - pos; alpha = if (d < 0) (1 + d * 1.2f).coerceIn(0f, 1f) else (3f - d * .28f).coerceIn(0f, 1f) }
                        .semantics { contentDescription = name(i); selected = i == sel.intValue }
                        .clickable(remember { MutableInteractionSource() }, null) { if (sel.intValue == i) { pads.heard(Pad.A); onOpen(i) } else sel.intValue = i },
                ) { panel(i) }
            }
        }
    }
}

private fun Modifier.clipToSides() = clip(object : Shape {
    override fun createOutline(size: androidx.compose.ui.geometry.Size, layoutDirection: androidx.compose.ui.unit.LayoutDirection, density: androidx.compose.ui.unit.Density) = Outline.Rectangle(Rect(-size.width, -size.height, size.width, size.height))
})

private fun Modifier.reflected(on: Boolean) = if (!on) this else drawWithContent {
    drawContent()
    val top = size.height + 2
    val end = size.height * 1.17f
    drawIntoCanvas { c ->
        c.saveLayer(Rect(0f, top, size.width, end), Paint())
        scale(1f, -1f, Offset(0f, size.height + 1)) { this@drawWithContent.drawContent() }
        drawRect(Brush.verticalGradient(listOf(Color.White.copy(alpha = .32f), Color.Transparent), top, end), Offset(-4f, top - 4), androidx.compose.ui.geometry.Size(size.width + 8, end - top + 12), blendMode = BlendMode.DstIn)
        c.restore()
    }
}

/** A panel's glass: color fill, light edge, gloss. */
@Composable fun BoxScope.Glass(color: Color, content: @Composable BoxScope.() -> Unit) = Box(
    Modifier.matchParentSize().clip(RoundedCornerShape(5.dp)).background(Brush.linearGradient(listOf(lerp(color, Color.White, .22f), color, lerp(color, Color.Black, .28f))))
        .border(2.dp, Color.White.copy(alpha = .75f), RoundedCornerShape(5.dp)),
) {
    Canvas(Modifier.matchParentSize()) {
        drawPath(Path().apply { moveTo(0f, 0f); lineTo(size.width, 0f); lineTo(size.width, size.height * .22f); quadraticTo(size.width * .4f, size.height * .30f, 0f, size.height * .52f); close() }, Color.White.copy(alpha = .13f))
    }
    content()
}

@Composable fun BoxScope.PanelLabel(title: String, detail: String = "") = Column(
    Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .72f)))).padding(start = 12.dp, end = 12.dp, top = 22.dp, bottom = 9.dp),
) {
    T(title, 16.sp, Color.White, FontWeight.SemiBold, 2)
    if (detail.isNotEmpty()) T(detail, 12.sp, Color.White.copy(alpha = .85f), lines = 2)
}

// ---- Buttons at the bottom ----

@Composable fun Hints(vararg hints: Pair<Pad, String>, modifier: Modifier = Modifier) {
    val pads = LocalPads.current
    val look = LocalLook.current
    Row(modifier.fillMaxWidth().height(34.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        for ((p, text) in hints) Row(Modifier.clip(CircleShape).clickable { pads.send(p) }.padding(horizontal = 8.dp, vertical = 5.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            val c = when (p) { Pad.A -> Color(0xFF5FA913); Pad.B -> Color(0xFFCB2B22); Pad.X -> Color(0xFF1F72C4); Pad.Y -> Color(0xFFD99A00); else -> look.dim }
            Box(Modifier.defaultMinSize(20.dp, 20.dp).clip(CircleShape).background(c).padding(horizontal = 5.dp), Alignment.Center) { T(when (p) { Pad.L -> "LB"; Pad.R -> "RB"; Pad.START -> "≡"; else -> p.name }, 11.sp, Color.White, FontWeight.Bold) }
            T(text, 13.sp)
        }
    }
}

// ---- Lists ----

/** One line of a menu. value sits on the right; without onClick it only informs. */
class Item(val title: String, val detail: String = "", val value: String = "", val image: Any? = null, val head: Boolean = false, val onClick: (() -> Unit)? = null)

fun head(title: String) = Item(title, head = true)
fun toggle(title: String, detail: String, on: Boolean, set: (Boolean) -> Unit) = Item(title, detail, if (on) "On" else "Off") { set(!on) }

@Composable fun Menu(items: List<Item>, sel: MutableIntState, modifier: Modifier = Modifier, onPad: (Pad) -> Boolean? = { false }) {
    val look = LocalLook.current
    val list = rememberLazyListState()
    val pads = LocalPads.current
    HearMoves(sel)
    val now by rememberUpdatedState(items)
    fun move(by: Int): Boolean {
        val to = generateSequence(sel.intValue + by) { it + by }.takeWhile { it in now.indices }.firstOrNull { !now[it].head } ?: return true
        sel.intValue = to
        return true
    }
    LaunchedEffect(items.size) {
        if (sel.intValue > items.lastIndex) sel.intValue = maxOf(0, items.lastIndex)
        if (items.getOrNull(sel.intValue)?.head == true) items.indices.firstOrNull { it > sel.intValue && !items[it].head }?.let { sel.intValue = it }
    }
    LaunchedEffect(sel.intValue) {
        val seen = list.layoutInfo.visibleItemsInfo
        val fits = seen.firstOrNull { it.index == sel.intValue }?.let { it.offset >= 0 && it.offset + it.size <= list.layoutInfo.viewportEndOffset } == true
        if (!fits) list.animateScrollToItem(maxOf(0, sel.intValue - 2))
    }
    OnPad { p ->
        when (p) {
            Pad.UP -> move(-1)
            Pad.DOWN -> move(1)
            Pad.L -> { repeat(6) { move(-1) }; true }
            Pad.R -> { repeat(6) { move(1) }; true }
            Pad.A -> { now.getOrNull(sel.intValue)?.onClick?.invoke() ?: run { pads.idle = true }; true }
            else -> onPad(p)
        }
    }
    LazyColumn(modifier.clip(RoundedCornerShape(6.dp)).background(look.card), list, PaddingValues(vertical = 6.dp)) {
        itemsIndexed(items) { i, x ->
            if (x.head) T(x.title.uppercase(), 11.sp, look.accent, FontWeight.Bold, modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp))
            else {
                val on = i == sel.intValue
                val fg = if (on) Color.White else look.text
                Row(
                    Modifier.fillMaxWidth().then(if (on) Modifier.background(Brush.verticalGradient(listOf(lerp(look.swirl, Color.Black, .22f), lerp(look.swirl, Color.Black, .48f)))) else Modifier)
                        .semantics { selected = on }.clickable(x.onClick != null) { pads.heard(Pad.A); sel.intValue = i; x.onClick?.invoke() }.padding(horizontal = 16.dp, vertical = 8.dp).heightIn(min = 32.dp),
                    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
                ) {
                    if (x.image != null) Picture(x.image, Modifier.size(40.dp).clip(RoundedCornerShape(4.dp)))
                    Column(Modifier.weight(1f)) {
                        T(x.title, 15.sp, fg, FontWeight.Medium, 2)
                        if (x.detail.isNotEmpty()) T(x.detail, 12.sp, if (on) fg.copy(alpha = .9f) else look.dim, lines = if (on) 5 else 2)
                    }
                    if (x.value.isNotEmpty()) T(x.value, 13.sp, if (on) fg else look.accent, FontWeight.SemiBold, modifier = Modifier.widthIn(max = 200.dp))
                }
            }
        }
    }
}

@Composable fun Picture(model: Any?, modifier: Modifier = Modifier, fit: Boolean = false) =
    coil.compose.AsyncImage(model, null, modifier, contentScale = if (fit) androidx.compose.ui.layout.ContentScale.Fit else androidx.compose.ui.layout.ContentScale.Crop)

@Composable fun Bar(part: Float, modifier: Modifier = Modifier) {
    val look = LocalLook.current
    Box(modifier.height(8.dp).clip(CircleShape).background(look.dim.copy(alpha = .3f))) { Box(Modifier.fillMaxHeight().fillMaxWidth(part.coerceIn(0f, 1f)).background(look.accent)) }
}

// ---- Questions on top of a page ----

/** Drawn inside the window instead of as dialogs, so the gamepad works in them the same way. */
sealed interface Ask
class Choose(val title: String, val text: String = "", val items: List<Item>) : Ask
class Type(val title: String, val text: String = "", val start: String = "", val secret: Boolean = false, val done: (String) -> Unit) : Ask

@Composable fun AskOverlay(ask: Ask, close: () -> Unit) {
    val look = LocalLook.current
    val pads = LocalPads.current
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .5f)).clickable(remember { MutableInteractionSource() }, null) { pads.heard(Pad.B); close() }.imePadding(), Alignment.Center) {
        Column(
            Modifier.padding(12.dp).widthIn(max = 520.dp).fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(look.card.copy(alpha = 1f)).border(2.dp, Color.White.copy(alpha = .8f), RoundedCornerShape(8.dp))
                .clickable(remember { MutableInteractionSource() }, null) {}.padding(16.dp),
            Arrangement.spacedBy(8.dp),
        ) {
            when (ask) {
                is Choose -> {
                    T(ask.title, 20.sp, weight = FontWeight.Light, lines = 2)
                    if (ask.text.isNotEmpty()) T(ask.text, 13.sp, look.dim, lines = 8)
                    val sel = remember(ask) { mutableIntStateOf(0) }
                    Menu(ask.items.map { x -> Item(x.title, x.detail, x.value, x.image, x.head, x.onClick?.let { { close(); it() } }) }, sel, Modifier.weight(1f, false)) { if (it == Pad.B) close(); true }
                    Hints(Pad.A to "Select", Pad.B to "Back")
                }
                is Type -> {
                    T(ask.title, 20.sp, weight = FontWeight.Light)
                    if (ask.text.isNotEmpty()) T(ask.text, 13.sp, look.dim, lines = 4)
                    var v by remember(ask) { mutableStateOf(TextFieldValue(ask.start, TextRange(ask.start.length))) }
                    val focus = remember { FocusRequester() }
                    fun done() { close(); ask.done(v.text) }
                    OnPad { when (it) { Pad.A, Pad.START -> { done(); true }; Pad.B -> { close(); true }; else -> null } }
                    BasicTextField(
                        v, { v = it }, Modifier.fillMaxWidth().focusRequester(focus).testTag("text").background(Color.White, RoundedCornerShape(4.dp)).border(2.dp, look.accent, RoundedCornerShape(4.dp)).padding(12.dp),
                        singleLine = true, textStyle = TextStyle(Color(0xFF222222), 17.sp),
                        visualTransformation = if (ask.secret) PasswordVisualTransformation() else VisualTransformation.None,
                        keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, false, if (ask.secret) KeyboardType.Password else KeyboardType.Text, ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { pads.heard(Pad.A); done() }),
                    )
                    LaunchedEffect(ask) { focus.requestFocus() }
                    Hints(Pad.A to "Done", Pad.B to "Cancel")
                }
            }
        }
    }
}
