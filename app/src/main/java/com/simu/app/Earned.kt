package com.simu.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import java.io.File
import kotlin.math.ceil
import kotlin.math.sqrt

/** An achievement earned in RetroArch, and the picture of that moment, if one was taken. */
data class Win(val id: Int, val title: String, val game: String, val picture: String, val at: Long = 0) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("title", title).put("game", game).put("file", picture).put("at", at)
    companion object { fun of(o: JSONObject) = Win(o.getInt("id"), o.optString("title"), o.optString("game"), o.optString("file"), o.optLong("at")) }
}

/**
 * What was earned while playing, as one post when the game is over, with one picture that has every moment in it.
 * RetroActivity writes the achievements down as they happen (RetroLink.won), so this also works without internet; the post has the time of the last one.
 */
class Wins(private val ctx: Context, private val store: Store, private val posts: Posts, private val pictures: Pictures) {
    private val dir = RetroLink.won(ctx)
    /** The person has to say whether pictures may go along. Until then the post waits. */
    val asks = MutableStateFlow(false)

    fun choose(yes: Boolean) { store.settings[PICTURES] = if (yes) "1" else "0"; asks.value = false }

    /** Not while the game runs: it isn't over. */
    @Synchronized fun collect() {
        if (RetroLink.running(ctx).exists()) return
        val all = runCatching { File(dir, LOG).readLines() }.getOrDefault(emptyList()).mapNotNull { l -> runCatching { Win.of(JSONObject(l)) }.getOrNull() }
        if (all.isNotEmpty() && posts.on && posts.signedIn) {
            val seen = all.any { File(it.picture).isFile }
            if (seen && store.settings[PICTURES].isEmpty()) { asks.value = true; return }
            for ((game, some) in all.distinctBy { it.id }.groupBy { it.game }) {
                val own = own(game, some.map { Triple(it.id, it.title, it.at) })
                val grid = if (seen && store.settings.on(PICTURES)) runCatching { grid(some) }.onFailure { Log.w("Wins", it) }.getOrNull() else null
                // Done twice, after Simu was ended right here, it is still the same post.
                if (grid != null) pictures.add(own, Small.jpeg(grid)) else posts.put(own)
            }
        }
        asks.value = false
        dir.listFiles()?.forEach { it.delete() }
    }

    private fun own(game: String, all: List<Triple<Int, String, Long>>): Own {
        val own = Own("earned-${Posts.day(all.first().third)}-${Posts.short(game)}-${all.first().third.toString(36)}", Own.EARNED, game, "RetroAchievements", all.maxOf { it.third }, items = all.associate { "${it.first}" to it.second })
        return own.copy(words = own.text)
    }

    /** Another emulator was open from start to end. Only RetroAchievements knows what was earned in it. */
    fun outside(start: Long, end: Long) { if (posts.on) store.settings[OUTSIDE] = (store.settings[OUTSIDE].split(',').filter(String::isNotEmpty) + "$start-$end").takeLast(50).joinToString(",") }
    /** all: the newest ones, as RetroAchievements has just told them. */
    fun told(all: List<RaAchievement>) {
        val times = store.settings[OUTSIDE].split(',').mapNotNull { t -> t.split('-').mapNotNull(String::toLongOrNull).takeIf { it.size == 2 } }
        if (times.isEmpty()) return
        if (posts.on) for ((from, to) in times) all.mapNotNull { a -> a.earned?.let(Posts::utc)?.takeIf { it in from - 1000..to + 60_000 }?.let { Triple(a.id, a.title, it) to a.game } }.groupBy({ it.second }, { it.first }).forEach { (game, some) -> posts.put(own(game, some.sortedBy { it.third })) }
        store.settings[OUTSIDE] = ""
    }

    companion object {
        const val PICTURES = "share.shots"; const val LOG = "log"; private const val OUTSIDE = "ra.outside"
        /** As many as simu.c takes of one sitting (WON_PICTURES). */
        private const val MOST = 16

        private fun fit(s: String, p: Paint, room: Float) = if (p.measureText(s) <= room) s else s.take(p.breakText(s, true, room - p.measureText("…"), null)).trimEnd() + "…"

        /** Every moment in one picture, with the name of what was earned in it. Null when there is no picture at all. */
        fun grid(all: List<Win>): Bitmap? {
            val some = all.filter { File(it.picture).isFile }.take(MOST)
            val first = some.firstNotNullOfOrNull { Small.read(File(it.picture)) } ?: return null
            val columns = ceil(sqrt(some.size.toDouble())).toInt()
            val rows = (some.size + columns - 1) / columns
            val gap = if (some.size == 1) 0 else 8
            val shape = first.height.toFloat() / first.width
            val title = { w: Int -> maxOf(30, w / 15) }
            // Also with upright pictures it fits into 2048 by 2048.
            var w = minOf((2048 - gap * (columns + 1)) / columns, maxOf(first.width, 960))
            while ((w * shape + title(w) + gap) * rows + gap > 2048) w -= 8
            val h = (w * shape).toInt()
            val bar = title(w)
            val out = Bitmap.createBitmap(columns * (w + gap) + gap, rows * (h + bar + gap) + gap, Bitmap.Config.ARGB_8888)
            val c = Canvas(out)
            c.drawColor(Color.rgb(20, 26, 20))
            val words = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = bar * .58f; typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) }
            val star = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 200, 61) }
            for ((i, x) in some.withIndex()) {
                val b = if (i == 0) first else Small.read(File(x.picture), maxOf(w, h)) ?: continue
                val row = i / columns
                // What doesn't fill the last row is in its middle.
                val inRow = if (row == rows - 1) some.size - row * columns else columns
                val left = gap + (i % columns) * (w + gap) + (columns - inRow) * (w + gap) / 2
                val top = gap + row * (h + bar + gap)
                val k = minOf(w.toFloat() / b.width, h.toFloat() / b.height)
                val at = RectF(0f, 0f, b.width * k, b.height * k).apply { offset(left + (w - width()) / 2, top + (h - height()) / 2) }
                // Old consoles have large pixels: they stay sharp.
                c.drawBitmap(b, Rect(0, 0, b.width, b.height), at, Paint().apply { isFilterBitmap = k < 2 })
                val middle = top + h + bar / 2f
                c.drawCircle(left + bar * .5f, middle, bar * .2f, star)
                c.drawText(fit(x.title, words, w - bar * 1.3f), left + bar.toFloat(), middle - (words.ascent() + words.descent()) / 2, words)
            }
            return out
        }
    }
}
