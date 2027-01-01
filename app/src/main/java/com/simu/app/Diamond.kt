package com.simu.app

import android.content.Context
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/** A game with every achievement earned. */
data class Diamond(val id: Int, val title: String, val at: Long = System.nanoTime())

/** One diamond trophy for each game with every achievement. Which ones there are comes from RetroAchievements; here is only what was celebrated. */
class Diamonds(private val ctx: Context, private val store: Store) {
    /** Those to be celebrated now, one after the other. */
    val show = MutableStateFlow<List<Diamond>>(emptyList())
    /** Hears about new ones, also about those RetroArch has celebrated. */
    var onNew: (Int, String) -> Unit = { _, _ -> }

    fun seen(d: Diamond) = show.update { it - d }
    fun again(g: RaProgress) = show.update { listOf(Diamond(g.id, g.title)) }

    @Synchronized fun read(s: RaState) {
        val key = "diamonds:${s.user}"
        val now = s.games.filter { it.complete }
        val known = store.settings[key]
        val ids = known.split(',').toSet()
        val new = now.filter { "${it.id}" !in ids }
        // "-" is there from the first look on: those from before Simu were celebrated long ago.
        if (known.isEmpty() || new.isNotEmpty()) store.settings[key] = (listOf("-") + (ids - "-" - "") + new.map { "${it.id}" }).joinToString(",")
        if (known.isEmpty()) return
        val shown = runCatching { RetroLink.diamonds(ctx).readLines() }.getOrDefault(emptyList()).toSet()
        new.forEach { onNew(it.id, it.title) }
        show.update { l -> l + new.filter { "${it.id}" !in shown }.map { Diamond(it.id, it.title) } }
    }
}

private val ICE = Color(0xFFBDEBFF)
private val DEEP = Color(0xFF1C7FD0)
private const val LENGTH = 7000

/** The gem falls in, hits with a flash, and turns in the light. Without touch it lets everything through to the game below it. */
@Composable fun DiamondShow(title: String, touch: Boolean = false, done: () -> Unit) {
    val end by rememberUpdatedState(done)
    val time = remember { Animatable(0f) }
    LaunchedEffect(Unit) { time.animateTo(1f, tween(LENGTH, easing = LinearEasing)); end() }
    if (touch) OnPad { if (it == Pad.A || it == Pad.B || it == Pad.START) end(); true }
    val dust = remember { Random(7).let { r -> List(70) { floatArrayOf(r.nextFloat() * 2 * PI.toFloat(), .25f + r.nextFloat() * .95f, r.nextFloat(), .4f + r.nextFloat() * .9f) } } }
    Box(Modifier.fillMaxSize().testTag("diamond").then(if (touch) Modifier.clickable(remember { MutableInteractionSource() }, null) { end() } else Modifier), Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) { scene(time.value * LENGTH / 1000f, dust) }
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = 34.dp, start = 40.dp, end = 40.dp).graphicsLayer {
            val t = time.value * LENGTH / 1000f
            val s = ((t - 1.1f) / .45f).coerceIn(0f, 1f)
            alpha = s * ((LENGTH / 1000f - t) / .6f).coerceIn(0f, 1f)
            val x = 1f + .7f * (1 - s).pow(3)
            scaleX = x; scaleY = x
        }, Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally) {
            T("DIAMOND TROPHY", 34.sp, Color.White, FontWeight.Black)
            T(title, 20.sp, ICE, FontWeight.Medium, 2)
            T("Every achievement earned", 14.sp, Color.White.copy(alpha = .85f))
        }
    }
}

private const val LAND = .75f

private fun DrawScope.scene(t: Float, dust: List<FloatArray>) {
    val out = ((LENGTH / 1000f - t) / .6f).coerceIn(0f, 1f)
    val hit = t - LAND
    val mid = Offset(size.width / 2, size.height * .40f)
    val r = min(size.width, size.height) * .21f
    drawRect(Brush.radialGradient(listOf(Color(0xFF03162B).copy(alpha = .78f), Color.Black.copy(alpha = .93f)), mid, size.maxDimension * .6f), alpha = (t / .35f).coerceIn(0f, 1f) * out)
    if (hit > 0) {
        val on = (hit / .5f).coerceIn(0f, 1f) * out
        // Two wheels of light against each other.
        for ((n, speed, a) in listOf(Triple(9, 14f, .30f), Triple(14, -9f, .17f))) rotate(t * speed, mid) {
            for (i in 0 until n) rotate(i * 360f / n, mid) {
                val w = size.maxDimension * .035f
                drawPath(Path().apply { moveTo(mid.x, mid.y); lineTo(mid.x - w, mid.y - size.maxDimension * .62f); lineTo(mid.x + w, mid.y - size.maxDimension * .62f); close() },
                    Brush.radialGradient(listOf(ICE.copy(alpha = a * on), Color.Transparent), mid, size.maxDimension * .5f * on.coerceAtLeast(.05f)), blendMode = BlendMode.Plus)
            }
        }
        drawCircle(Brush.radialGradient(listOf(ICE.copy(alpha = .55f * on), DEEP.copy(alpha = .22f * on), Color.Transparent), mid, r * 2.5f), r * 2.5f, mid, blendMode = BlendMode.Plus)
        for (late in listOf(0f, .16f, 1.9f)) {
            val x = (hit - late) / .9f
            if (x in 0f..1f) drawCircle(ICE.copy(alpha = (1 - x) * .8f * out), r * (.8f + 5f * x), mid, style = Stroke(r * .10f * (1 - x) + 1f), blendMode = BlendMode.Plus)
        }
        // Splinters fly off at the hit, slow down and sink.
        for (d in dust) {
            val x = hit / (1.6f + 2.6f * d[2])
            if (x > 1) continue
            val far = r * 4.2f * d[1] * (1 - exp(-3.2f * x * 1.4f))
            val at = mid + Offset(cos(d[0]) * far * 1.5f, sin(d[0]) * far + r * 1.5f * x * x)
            val glint = .55f + .45f * sin(t * 11f * d[3] + d[2] * 20)
            star(at, r * .10f * d[3] * (1 - x * .6f), (1 - x) * glint * out)
        }
    }
    val fall = (t / LAND).coerceIn(0f, 1f)
    val squash = if (hit > 0) 1f + .16f * exp(-7f * hit) * cos(hit * 22f) else 1f
    val big = (1f + 3.2f * (1 - fall).pow(2)) * squash
    val at = mid - Offset(0f, size.height * .75f * (1 - fall * fall)) + if (hit > .8f) Offset(0f, r * .05f * sin((hit - .8f) * 2f)) else Offset.Zero
    gem(at, r * big, t * 2.1f + (1 - fall) * 7f, out)
    if (hit > 0) {
        for ((a, b, s) in listOf(Triple(-.62f, -.55f, 0f), Triple(.55f, -.30f, 2.1f), Triple(.10f, .42f, 4.2f), Triple(-.30f, -.05f, 1.1f))) sin(t * 3.1f + s).let { g -> if (g > .35f) star(at + Offset(a * r, b * r), r * .42f * g, g * out) }
        drawRect(Color.White, alpha = .9f * exp(-6f * hit) * out)
    }
}

private fun DrawScope.star(at: Offset, size: Float, alpha: Float) {
    if (alpha <= 0f || size <= 0f) return
    drawPath(Path().apply {
        for (i in 0 until 8) { val l = if (i % 2 == 0) size else size * .16f; val w = i * PI.toFloat() / 4; val p = at + Offset(sin(w) * l, -cos(w) * l); if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y) }
        close()
    }, Color.White, alpha.coerceIn(0f, 1f), blendMode = BlendMode.Plus)
}

/** A cut diamond from the side, turned by spin: eight corners around it, a flat top, a point below. */
private fun DrawScope.gem(at: Offset, r: Float, spin: Float, alpha: Float) {
    val n = 8
    fun ring(k: Float, wide: Float, y: Float): Triple<Offset, Float, Float> { val w = spin + k * 2 * PI.toFloat() / n; return Triple(at + Offset(sin(w) * r * wide, y * r + cos(w) * r * wide * .13f), cos(w), w) }
    val low = at + Offset(0f, r * 1.02f)
    class Facet(val depth: Float, val turn: Float, val up: Float, val points: List<Offset>)
    val all = ArrayList<Facet>()
    for (k in 0 until n) {
        val a = ring(k.toFloat(), 1f, -.28f); val b = ring(k + 1f, 1f, -.28f); val m = ring(k + .5f, 1f, -.28f)
        val c = ring(k + .5f, .60f, -.68f); val d = ring(k - .5f, .60f, -.68f); val q = ring(k + .5f, .52f, .36f)
        val depth = m.second
        all += Facet(depth, m.third, .55f, listOf(a.first, b.first, c.first))
        all += Facet(a.second, a.third, .8f, listOf(a.first, c.first, d.first))
        all += Facet(depth, m.third + .35f, -.1f, listOf(a.first, b.first, q.first))
        all += Facet(a.second, a.third - .3f, -.45f, listOf(a.first, q.first, low, ring(k - .5f, .52f, .36f).first))
    }
    val table = List(n) { ring(it + .5f, .60f, -.68f).first }
    fun path(p: List<Offset>) = Path().apply { p.forEachIndexed { i, x -> if (i == 0) moveTo(x.x, x.y) else lineTo(x.x, x.y) }; close() }
    fun light(f: Facet) = (.5f + .5f * sin(f.turn * 2f + f.up * 3f)).let { it * it * .75f + .25f * (.5f + .5f * f.up) }
    // The far side shows through the near one.
    for (f in all.sortedBy { it.depth }) {
        val near = f.depth > 0
        val l = light(f)
        val c = if (l < .5f) lerp(DEEP, Color(0xFF58BDF2), l * 2) else lerp(Color(0xFF58BDF2), Color.White, (l - .5f) * 2)
        val p = path(f.points)
        drawPath(p, c, (if (near) .74f else .95f) * alpha)
        drawPath(p, Color.White, (if (near) .55f else .2f) * alpha, Stroke(r * .010f + .5f))
    }
    val top = path(table)
    drawPath(top, Brush.linearGradient(listOf(Color.White, Color(0xFF9BDCFA), Color.White), at + Offset(-r * .6f, -r), at + Offset(r * .6f, -r * .5f)), .88f * alpha)
    drawPath(top, Color.White, alpha, Stroke(r * .014f + .5f))
    // A gleam runs over it every two seconds.
    val whole = Path().apply { moveTo(at.x - r, at.y - r * .28f); lineTo(at.x - r * .6f, at.y - r * .74f); lineTo(at.x + r * .6f, at.y - r * .74f); lineTo(at.x + r, at.y - r * .28f); lineTo(low.x, low.y); close() }
    val g = ((spin / 2.1f) % 2f) / .8f
    if (g in 0f..1f) clipPath(whole) { rotate(24f, at) { val x = at.x - r * 1.6f + 3.2f * r * g; drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Color.White.copy(alpha = .8f * alpha * (1 - abs(g - .5f))), Color.Transparent), x - r * .22f, x + r * .22f), Offset(x - r * .22f, at.y - r * 2), Size(r * .44f, r * 4), blendMode = BlendMode.Plus) } }
}
