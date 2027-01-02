package com.simu.app

import android.view.KeyEvent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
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
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

// ---- Gamepad ----

enum class Pad { UP, DOWN, LEFT, RIGHT, A, B, X, Y, L, R, START, SELECT }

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
    KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_BUTTON_THUMBR -> Pad.START
    KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_TAB -> Pad.SELECT
    else -> null
}

/** Whoever came on screen last hears a button first. A handler answers true (done), false (ask the one below) or null (leave it to Android). */
class Pads {
    private val handlers = ArrayList<(Pad) -> Boolean?>()
    /** For the sounds: a button did something, or the selection moved. */
    var heard: (Pad) -> Unit = {}
    var moved: () -> Unit = {}
    /** Select does the same on every page: it searches. */
    var select: () -> Boolean = { false }
    /** A handler sets this when the button had nothing to do after all. */
    var idle = false
    fun add(h: (Pad) -> Boolean?) { handlers += h }
    fun remove(h: (Pad) -> Boolean?) { handlers -= h }
    fun send(p: Pad): Boolean {
        if (p == Pad.SELECT) return select()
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

private const val TURN = 2 * Math.PI.toFloat()

/** One of the ribbons: where it lies, how thick and how wavy it is, how fast and with which shift it flows. */
private class Ribbon(val y: Float, val thick: Float, val bend: Float, val alpha: Float, val speed: Float, val shift: Float)
private val RIBBONS = listOf(Ribbon(.58f, .20f, .13f, .34f, .050f, 0f), Ribbon(.66f, .10f, .17f, .26f, -.037f, .35f), Ribbon(.44f, .05f, .10f, .20f, .068f, .7f))

/** Light from above, big ribbons that flow while moving is set, and a shiny floor. */
@Composable fun Backdrop(look: Look, moving: Boolean = false) {
    // Seconds, kept while it stands still. Thirty pictures a second are enough for something this slow.
    val time = remember { mutableFloatStateOf(0f) }
    if (moving) LaunchedEffect(Unit) {
        var last = 0L
        while (true) withInfiniteAnimationFrameNanos { now ->
            if (last == 0L) last = now
            if (now - last >= 30_000_000) { time.floatValue += minOf(now - last, 100_000_000L) / 1e9f; last = now }
        }
    }
    val path = remember { Path() }
    Canvas(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to look.top, .72f to look.bottom, .74f to lerp(look.bottom, look.top, .35f), 1f to look.bottom))) {
    val (w, h) = size
    val t = time.floatValue
    for (r in RIBBONS) {
        // Two waves that run against each other, and a thickness with a wave of its own, as if the ribbon turned. It rises to the right.
        fun top(x: Float) = h * (r.y - .16f * x * x - r.bend * (.75f * sin(TURN * (.80f * x - r.speed * t + r.shift)) + .35f * sin(TURN * (1.55f * x + r.speed * .7f * t + r.shift * 2))))
        fun thick(x: Float) = h * r.thick * (.62f + .38f * sin(TURN * (.95f * x + r.speed * 1.3f * t + r.shift)))
        path.rewind()
        for (i in 0..STEPS) { val x = i.toFloat() / STEPS; if (i == 0) path.moveTo(0f, top(x)) else path.lineTo(w * x, top(x)) }
        for (i in STEPS downTo 0) { val x = i.toFloat() / STEPS; path.lineTo(w * x, top(x) + thick(x)) }
        path.close()
        drawPath(path, Brush.horizontalGradient(listOf(look.swirl.copy(alpha = 0f), look.swirl.copy(alpha = r.alpha), look.swirl.copy(alpha = r.alpha * .4f))))
    }
    }
}
private const val STEPS = 56

/** Lies over a screenshot, so the words on top of it stay readable. */
@Composable fun Scrim(look: Look) = Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to look.top.copy(alpha = .9f), .3f to look.top.copy(alpha = .74f), .55f to look.top.copy(alpha = .22f), .85f to look.bottom.copy(alpha = .4f), 1f to look.bottom.copy(alpha = .88f))))

/** From black to whatever is below. */
@Composable fun FromBlack(done: () -> Unit) {
    val dark = remember { Animatable(1f) }
    LaunchedEffect(Unit) {
        repeat(2) { withFrameNanos {} }      // the first pictures of a new screen take their time: they stay in the dark
        dark.animateTo(0f, tween(1000))
        done()
    }
    Canvas(Modifier.fillMaxSize()) { drawRect(Color.Black, alpha = dark.value) }
}

// ---- Panels ----

/** The row of panels that recedes to the right. sel is the one in front. hero: how much wider than the others the first one is, 0 when it is like them. */
@OptIn(ExperimentalFoundationApi::class)
@Composable fun Deck(count: Int, sel: MutableIntState, aspect: Float, modifier: Modifier = Modifier, onOpen: (Int) -> Unit, name: (Int) -> String, onMenu: ((Int) -> Unit)? = null, hero: Float = 0f, panel: @Composable BoxScope.(Int) -> Unit) {
    if (count == 0) return
    val pads = LocalPads.current
    HearMoves(sel)
    LaunchedEffect(count) { if (sel.intValue >= count) sel.intValue = count - 1 }
    BoxWithConstraints(modifier.clipToSides()) {
        val w = minOf(maxHeight * .84f * aspect, maxWidth * .62f)
        val h = w / aspect
        val step = with(LocalDensity.current) { w.toPx() }
        val wide = if (hero > 0) minOf(w * hero, maxWidth * .9f) else w
        val extra = with(LocalDensity.current) { (wide - w).toPx() }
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
                    Modifier.align(Alignment.CenterStart).offset(y = -h * .08f).zIndex((1000 - i).toFloat()).size(if (i == 0) wide else w, if (i == 0 && hero > 0) h * 1.1f else h).graphicsLayer {
                        val d = i - pos
                        val s = if (d >= 0) .84f.pow(d) else 1f
                        scaleX = s; scaleY = s
                        transformOrigin = TransformOrigin(0f, .62f)
                        translationX = (if (d >= 0) size.width * .80f * (1 - .80f.pow(d)) / (1 - .80f) else d * size.width * 1.25f) + if (i > 0) extra * (1 - pos.coerceIn(0f, 1f)) else 0f
                        rotationY = -14f * d.coerceIn(0f, 1f)
                        cameraDistance = 14 * density
                    }.reflected(i - sel.intValue in 0..3)
                        // A layer of its own, inside the others: a faded layer is cut off at its edges, and the reflection lies outside them.
                        .graphicsLayer { val d = i - pos; alpha = if (d < 0) (1 + d * 1.2f).coerceIn(0f, 1f) else (3f - d * .28f).coerceIn(0f, 1f) }
                        .semantics { contentDescription = name(i); selected = i == sel.intValue }
                        .rightClick { onMenu?.let { sel.intValue = i; pads.heard(Pad.START); it(i) } }
                        .combinedClickable(remember { MutableInteractionSource() }, null, onLongClick = onMenu?.let { { sel.intValue = i; pads.heard(Pad.START); it(i) } }) { if (sel.intValue == i) { pads.heard(Pad.A); onOpen(i) } else sel.intValue = i },
                ) { panel(i) }
            }
        }
    }
}

/** The other button of a mouse. */
@Composable private fun Modifier.rightClick(op: () -> Unit): Modifier {
    val now by rememberUpdatedState(op)
    return pointerInput(Unit) { awaitPointerEventScope { while (true) {
        val e = awaitPointerEvent(PointerEventPass.Initial)
        if (e.type == PointerEventType.Press && e.buttons.isSecondaryPressed) { e.changes.forEach { it.consume() }; now() }
    } } }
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

/** Over a panel while bulk select is on. */
@Composable fun BoxScope.PickMark(on: Boolean) {
    val c = Color(0xFF6DB61B)
    Box(Modifier.matchParentSize().clip(RoundedCornerShape(5.dp)).background(if (on) c.copy(alpha = .22f) else Color.Black.copy(alpha = .25f)).then(if (on) Modifier.border(4.dp, c, RoundedCornerShape(5.dp)) else Modifier))
    Box(Modifier.align(Alignment.TopEnd).padding(10.dp).size(30.dp).clip(CircleShape).background(if (on) c else Color.Black.copy(alpha = .5f)).border(2.dp, Color.White, CircleShape), Alignment.Center) { if (on) Icon(Icons.Default.Check, "Selected", Modifier.size(20.dp), Color.White) }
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
            Box(Modifier.defaultMinSize(20.dp, 20.dp).clip(CircleShape).background(c).padding(horizontal = 5.dp), Alignment.Center) { T(when (p) { Pad.L -> "LB"; Pad.R -> "RB"; Pad.START -> "≡"; Pad.SELECT -> "SELECT"; else -> p.name }, 11.sp, Color.White, FontWeight.Bold) }
            T(text, 13.sp)
        }
    }
}

// ---- Lists ----

/** One line of a menu. value sits on the right; without onClick it only informs. big: a large button with this icon. trophy: how far its achievements are. shots: pictures that belong to it, large, below the text. */
class Item(val title: String, val detail: String = "", val value: String = "", val image: Any? = null, val head: Boolean = false, val big: ImageVector? = null, val trophy: RaMark? = null, val shots: List<Any> = emptyList(), /** Of music, as one large picture beside a larger text. */ val covers: List<AlbumCover> = emptyList(), val onClick: (() -> Unit)? = null) {
    fun doing(op: (() -> Unit)?) = Item(title, detail, value, image, head, big, trophy, shots, covers, op)
}

fun head(title: String) = Item(title, head = true)
fun toggle(title: String, detail: String, on: Boolean, set: (Boolean) -> Unit) = Item(title, detail, if (on) "On" else "Off") { set(!on) }

/** seen hears which rows are on screen while the list is scrolled by hand, hold is a long press. Without pad someone else moves the selection. */
@OptIn(ExperimentalFoundationApi::class)
@Composable fun Menu(items: List<Item>, sel: MutableIntState, modifier: Modifier = Modifier, tight: Boolean = false, seen: ((Int, Int) -> Unit)? = null, hold: ((Int) -> Unit)? = null, pad: Boolean = true, onPad: (Pad) -> Boolean? = { false }) {
    val look = LocalLook.current
    val list = rememberLazyListState()
    val density = LocalDensity.current.density
    val pads = LocalPads.current
    if (pad) HearMoves(sel)
    val now by rememberUpdatedState(items)
    if (seen != null) {
        val tell by rememberUpdatedState(seen)
        LaunchedEffect(list) { snapshotFlow { if (list.isScrollInProgress) list.layoutInfo.visibleItemsInfo.let { v -> if (v.isEmpty()) null else v.first().index to v.last().index } else null }.collect { it?.let { (a, b) -> tell(a, b) } } }
    }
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
        val shown = list.layoutInfo.visibleItemsInfo
        val cue = if (sel.intValue < items.lastIndex) 26 * density else 0f      // the last bit is under the arrow
        val fits = shown.firstOrNull { it.index == sel.intValue }?.let { it.offset >= 0 && it.offset + it.size + cue <= list.layoutInfo.viewportEndOffset } == true
        // Rows with pictures are tall: two of them above it would push the selected one out of sight.
        if (!fits) list.animateScrollToItem(if ((sel.intValue - 2..sel.intValue).any { now.getOrNull(it)?.run { shots.isNotEmpty() || covers.isNotEmpty() } == true }) sel.intValue else maxOf(0, sel.intValue - 2))
    }
    if (pad) OnPad { p ->
        when (p) {
            Pad.UP -> move(-1)
            Pad.DOWN -> move(1)
            Pad.L -> { repeat(6) { move(-1) }; true }
            Pad.R -> { repeat(6) { move(1) }; true }
            Pad.A -> { now.getOrNull(sel.intValue)?.onClick?.invoke() ?: run { pads.idle = true }; true }
            else -> onPad(p)
        }
    }
    Box(modifier) { LazyColumn(Modifier.clip(RoundedCornerShape(6.dp)).background(look.card), list, PaddingValues(vertical = if (tight) 2.dp else 6.dp)) {
        itemsIndexed(items) { i, x ->
            if (x.head) T(x.title.uppercase(), 11.sp, look.accent, FontWeight.Bold, modifier = Modifier.padding(start = 16.dp, top = if (tight) 6.dp else 12.dp, bottom = if (tight) 1.dp else 4.dp))
            else if (x.big != null) {
                val on = i == sel.intValue
                val c = Color(0xFFC98A00)
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 5.dp).clip(RoundedCornerShape(8.dp)).background(Brush.verticalGradient(if (on) listOf(lerp(c, Color.White, .22f), c, lerp(c, Color.Black, .25f)) else listOf(Color(0xFF6B7169), Color(0xFF4B514A))))
                        .border(2.dp, if (on) Color.White else Color.Transparent, RoundedCornerShape(8.dp)).semantics { selected = on }.clickable(x.onClick != null) { pads.heard(Pad.A); if (pad) sel.intValue = i; x.onClick?.invoke() }.padding(horizontal = 16.dp, vertical = 9.dp),
                    Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
                ) {
                    Icon(x.big, null, Modifier.size(34.dp), if (on) Color.White else GOLD)
                    Column { T(x.title, 19.sp, Color.White, FontWeight.SemiBold); if (x.detail.isNotEmpty()) T(x.detail, 12.sp, Color.White.copy(alpha = .92f)) }
                }
            } else {
                val on = i == sel.intValue
                val fg = if (on) Color.White else look.text
                Row(
                    Modifier.fillMaxWidth().then(if (on) Modifier.background(Brush.verticalGradient(listOf(lerp(look.swirl, Color.Black, .22f), lerp(look.swirl, Color.Black, .48f)))) else Modifier)
                        .semantics { selected = on }.combinedClickable(x.onClick != null, onLongClick = hold?.let { { it(i) } }) { pads.heard(Pad.A); if (pad) sel.intValue = i; x.onClick?.invoke() }.padding(horizontal = 16.dp, vertical = if (tight) 4.dp else 8.dp).heightIn(min = if (tight) 26.dp else 32.dp),
                    Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
                ) {
                    if (x.image != null) Picture(x.image, Modifier.size(40.dp).clip(RoundedCornerShape(4.dp)))
                    val large = x.covers.isNotEmpty()
                    if (large) CoverGrid(x.covers, if (x.covers.size == 1) 96.dp else 150.dp)
                    Column(Modifier.weight(1f)) {
                        T(x.title, if (large) 20.sp else 15.sp, fg, FontWeight.Medium, 2)
                        if (x.detail.isNotEmpty()) T(x.detail, if (large) 15.sp else 12.sp, if (on) fg.copy(alpha = .9f) else look.dim, lines = if (on || large) 5 else 2)
                        if (x.shots.isNotEmpty()) Row(Modifier.padding(top = 6.dp).fillMaxWidth().height(150.dp).testTag("shots"), Arrangement.spacedBy(6.dp)) {
                            // One is whole. Several share the width.
                            x.shots.forEach { s -> Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = .55f))) { if (x.shots.size == 1) LoadingPicture(s, Modifier.fillMaxSize()) else Picture(s, Modifier.fillMaxSize()) } }
                        }
                    }
                    if (x.value.isNotEmpty()) T(x.value, 13.sp, if (on) fg else look.accent, FontWeight.SemiBold, modifier = Modifier.widthIn(max = 200.dp))
                    Trophies(x.trophy, 15.dp, count = true)
                }
            }
        }
    }
        // There is more below.
        if (list.canScrollForward) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(26.dp).background(Brush.verticalGradient(listOf(look.card.copy(alpha = 0f), look.card.copy(alpha = 1f)))), Alignment.BottomCenter) {
            Icon(Icons.Default.KeyboardArrowDown, "More below", Modifier.size(22.dp), look.accent)
        }
    }
}

/** A file with its date: a new picture under the same name is loaded again. */
@Composable private fun fresh(model: Any?): Any? {
    if (model !is java.io.File) return model
    val at = model.lastModified()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    return remember(model.path, at) { coil.request.ImageRequest.Builder(ctx).data(model).setParameter("at", at).build() }
}

@Composable fun Picture(model: Any?, modifier: Modifier = Modifier, fit: Boolean = false, align: Alignment = Alignment.Center) =
    coil.compose.AsyncImage(fresh(model), null, modifier, alignment = align, contentScale = if (fit) androidx.compose.ui.layout.ContentScale.Fit else androidx.compose.ui.layout.ContentScale.Crop)

/** Something is on its way. */
@Composable fun Spinner(size: Dp, modifier: Modifier = Modifier) = CircularProgressIndicator(modifier.size(size).testTag("spinner"), LocalLook.current.accent, size / 10, LocalLook.current.dim.copy(alpha = .25f))

/** A picture that shows whether it is still loading, or couldn't be. */
@Composable fun BoxScope.LoadingPicture(model: Any, modifier: Modifier) {
    var state by remember(model) { mutableStateOf<coil.compose.AsyncImagePainter.State>(coil.compose.AsyncImagePainter.State.Empty) }
    coil.compose.AsyncImage(fresh(model), null, modifier, onState = { state = it }, contentScale = androidx.compose.ui.layout.ContentScale.Fit)
    when (state) {
        is coil.compose.AsyncImagePainter.State.Loading -> Spinner(36.dp, Modifier.align(Alignment.Center))
        is coil.compose.AsyncImagePainter.State.Error -> T("Couldn't load", 13.sp, Color.White.copy(alpha = .7f), modifier = Modifier.align(Alignment.Center))
        else -> Unit
    }
}

@Composable fun Bar(part: Float, modifier: Modifier = Modifier) {
    val look = LocalLook.current
    Box(modifier.height(8.dp).clip(CircleShape).background(look.dim.copy(alpha = .3f))) { Box(Modifier.fillMaxHeight().fillMaxWidth(part.coerceIn(0f, 1f)).background(look.accent)) }
}

// ---- Questions on top of a page ----

/** Every popup in Simu is one of these, drawn by Popup. Inside the window instead of as dialogs, so the gamepad works in them the same way. */
sealed interface Ask
/** y: what the Y button does here, without closing it; label tells what it would do now. */
class Choose(val title: String, val text: String = "", val icon: ImageVector = Icons.Default.Tune, val items: List<Item>, val y: Flip? = null) : Ask
class Flip(val label: () -> String, val flip: () -> Unit)
class Type(val title: String, val text: String = "", val start: String = "", val secret: Boolean = false, val done: (String) -> Unit) : Ask
/** Something that is running; closes by itself when work becomes null. B hides it, and the work goes on. */
/** Waits for a button of the gamepad: MainActivity hands it over before anything else hears it. Buttons are RetroArch's (RetroPad). */
class Press(val title: String, val text: String = "", val skip: (() -> Unit)? = null, val heard: (Int) -> Unit) : Ask
/** One to five stars. start: 0 for none yet. */
class Stars(val title: String, val start: Int, val text: String = "", val done: (Int) -> Unit) : Ask
class Progress(val title: String, val icon: ImageVector, val work: StateFlow<Work?>, val stop: () -> Unit) : Ask

/** The round green badge of popups and messages. */
@Composable private fun Badge(icon: ImageVector, size: Dp, color: Color = Color(0xFF6DB61B)) = Box(
    Modifier.size(size).clip(CircleShape).background(Brush.verticalGradient(listOf(Color(0xFFF4F7F2), Color(0xFFB4BDB2)))).padding(size * .08f).clip(CircleShape)
        .background(Brush.verticalGradient(listOf(lerp(color, Color.White, .35f), color, lerp(color, Color.Black, .35f)))), Alignment.Center,
) { Icon(icon, null, Modifier.size(size * .52f), Color.White) }

private val BAND = listOf(Color(0xFF5D665C), Color(0xFF363D36), Color(0xFF232823))

/** The one frame around all of them: a dark glass band with badge and title, the content, and the buttons. short: for typing. Over a keyboard there is no height for the band, so title and buttons share one line. */
@Composable fun Popup(title: String, icon: ImageVector, close: () -> Unit, hints: List<Pair<Pad, String>>, short: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    val look = LocalLook.current
    val pads = LocalPads.current
    val show = remember { Animatable(0f) }
    LaunchedEffect(Unit) { show.animateTo(1f, spring(dampingRatio = .8f, stiffness = Spring.StiffnessMedium)) }
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .55f)).clickable(remember { MutableInteractionSource() }, null) { pads.heard(Pad.B); close() }.imePadding(), Alignment.Center) {
        val tight = short && maxHeight < 240.dp * androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceAtLeast(1f)
        Column(
            Modifier.padding(if (tight) 4.dp else 12.dp).widthIn(max = 520.dp).fillMaxWidth().graphicsLayer { alpha = show.value.coerceIn(0f, 1f); scaleX = .9f + .1f * show.value; scaleY = scaleX }
                .clip(RoundedCornerShape(10.dp)).background(look.card.copy(alpha = 1f)).border(2.dp, Color.White.copy(alpha = .8f), RoundedCornerShape(10.dp)).clickable(remember { MutableInteractionSource() }, null) {},
        ) {
            if (tight) Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                T(title, 14.sp, look.text, FontWeight.SemiBold, 2, Modifier.weight(1f))
                Hints(*hints.toTypedArray(), modifier = Modifier.weight(1.1f))
            } else Row(Modifier.fillMaxWidth().background(Brush.verticalGradient(BAND)).padding(horizontal = 14.dp, vertical = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Badge(icon, 34.dp)
                T(title, 19.sp, Color.White, FontWeight.Light, 2, Modifier.weight(1f))
            }
            if (!tight) Box(Modifier.fillMaxWidth().height(3.dp).background(Brush.horizontalGradient(listOf(look.swirl, look.swirl.copy(alpha = .15f)))))
            Column(Modifier.weight(1f, false).padding(start = 14.dp, end = 14.dp, top = if (tight) 2.dp else 10.dp, bottom = if (tight) 10.dp else 0.dp), Arrangement.spacedBy(if (tight) 4.dp else 8.dp), content = content)
            if (!tight) Hints(*hints.toTypedArray(), modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
        }
    }
}

@Composable fun AskOverlay(ask: Ask, close: () -> Unit) {
    val look = LocalLook.current
    val pads = LocalPads.current
    when (ask) {
        is Choose -> {
            var y by remember(ask) { mutableStateOf(ask.y?.label?.invoke()) }
            Popup(ask.title, ask.icon, close, listOfNotNull(Pad.A to "Select", Pad.B to "Back", y?.let { Pad.Y to it })) {
            if (ask.text.isNotEmpty()) T(ask.text, 13.sp, look.dim, lines = 10)
            val sel = remember(ask) { mutableIntStateOf(0) }
            Menu(ask.items.map { x -> x.doing(x.onClick?.let { { close(); it() } }) }, sel, Modifier.weight(1f, false), true) {
                if (it == Pad.B || it == Pad.START) close()
                if (it == Pad.Y) ask.y?.let { f -> f.flip(); y = f.label(); pads.heard(Pad.A) }
                true
            }
            }
        }
        is Stars -> StarsAsk(ask, close)
        is Words -> WriteView(ask, close)
        is Press -> Popup(ask.title, Icons.Default.SportsEsports, close, emptyList()) {
            // The gamepad can't close it, so it closes by itself.
            var left by remember(ask) { mutableIntStateOf(10) }
            LaunchedEffect(ask) { while (left > 0) { kotlinx.coroutines.delay(1000); left-- }; close() }
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Spinner(26.dp)
                T(listOf(ask.text, "Closes in $left s").filter { it.isNotEmpty() }.joinToString("\n"), 14.sp, look.dim, lines = 4, modifier = Modifier.weight(1f))
            }
            Menu(listOfNotNull(ask.skip?.let { Item("Skip", "Touch here to leave this one as it is") { close(); it() } }, Item("Cancel", if (ask.skip == null) "Touch here" else "", onClick = close)), remember(ask) { mutableIntStateOf(0) }, Modifier.weight(1f, false), true) { true }
        }
        is Progress -> {
            val w by ask.work.collectAsState()
            LaunchedEffect(w == null) { if (w == null) close() }
            Popup(ask.title, ask.icon, close, listOf(Pad.A to "Select", Pad.B to "Hide")) {
                T(w?.detail.orEmpty(), 14.sp, lines = 2)
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    Bar(w?.part ?: 0f, Modifier.weight(1f))
                    T("${((w?.part ?: 0f) * 100).toInt()}%", 14.sp, look.accent, FontWeight.SemiBold)
                }
                Menu(listOf(Item("Hide", "It goes on while you do something else", onClick = close), Item("Stop") { ask.stop(); close() }), remember(ask) { mutableIntStateOf(0) }, Modifier.weight(1f, false), true) { if (it == Pad.B) close(); true }
            }
        }
        is Type -> {
            var v by remember(ask) { mutableStateOf(TextFieldValue(ask.start, TextRange(ask.start.length))) }
            fun done() { close(); ask.done(v.text) }
            Popup(ask.title, Icons.Default.Keyboard, close, listOf(Pad.A to "Done", Pad.B to "Cancel"), short = true) {
                // The field gets its height first.
                if (ask.text.isNotEmpty()) T(ask.text, 13.sp, look.dim, lines = 4, modifier = Modifier.weight(1f, false))
                val focus = remember { FocusRequester() }
                OnPad { when (it) { Pad.A, Pad.START -> { done(); true }; Pad.B -> { close(); true }; else -> null } }
                BasicTextField(
                    v, { v = it }, Modifier.fillMaxWidth().focusRequester(focus).testTag("text").background(Color.White, RoundedCornerShape(4.dp)).border(2.dp, look.accent, RoundedCornerShape(4.dp)).padding(12.dp),
                    singleLine = true, textStyle = TextStyle(Color(0xFF222222), 17.sp),
                    visualTransformation = if (ask.secret) PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, false, if (ask.secret) KeyboardType.Password else KeyboardType.Text, ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { pads.heard(Pad.A); done() }),
                )
                LaunchedEffect(ask) { focus.requestFocus() }
            }
        }
    }
}

/** A short message in the same style: a glass capsule that opens from its badge. */
@Composable fun BoxScope.NoticeView(n: Notice) {
    val show = remember(n) { Animatable(0f) }
    LaunchedEffect(n) { show.animateTo(1f, spring(dampingRatio = .75f, stiffness = Spring.StiffnessMediumLow)) }
    Row(
        Modifier.align(Alignment.BottomCenter).imePadding().padding(24.dp).widthIn(max = 560.dp).graphicsLayer { alpha = (show.value * 2).coerceIn(0f, 1f); scaleX = .35f + .65f * show.value; scaleY = .8f + .2f * show.value }
            .clip(CircleShape).background(Brush.verticalGradient(BAND)).border(2.dp, Color.White.copy(alpha = .55f), CircleShape).padding(start = 6.dp, end = 24.dp, top = 6.dp, bottom = 6.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        Badge(if (n.title.isEmpty()) Icons.Default.Info else Icons.Default.EmojiEvents, 42.dp, if (n.title.isEmpty()) Color(0xFF6DB61B) else Color(0xFFD99A00))
        Column {
            if (n.title.isNotEmpty()) T(n.title, 14.sp, Color.White, FontWeight.SemiBold)
            T(n.text, 13.sp, Color.White.copy(alpha = .92f), lines = 4)
        }
    }
}
