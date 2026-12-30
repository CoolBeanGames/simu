package com.simu.app

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import android.util.Log
import java.io.File

enum class Sound(val volume: Float) { CHANGE(.35f), SELECT(.35f), BACK(.45f), TROPHY(.8f), UPDATE(.7f) }

/**
 * Short sounds for the menus. The files (change.wav, select.wav...) only come along in a personal build, as assets in "sounds".
 * They are kept in private storage, so updates without them don't take them away. Without files everything stays silent.
 */
open class Sounds(ctx: Context, private val settings: Settings) {
    private val dir = File(ctx.filesDir, "sounds")
    private val ids = HashMap<Sound, Int>()
    private val loaded = HashSet<Int>()
    private var waiting: Pair<Sound, Long>? = null
    private var acted = 0L
    private var pool: SoundPool? = null

    init {
        try {
            for (n in ctx.assets.list("sounds").orEmpty()) {
                dir.mkdirs()
                val tmp = File(dir, "$n.tmp")
                ctx.assets.open("sounds/$n").use { i -> tmp.outputStream().use { i.copyTo(it) } }
                tmp.replace(File(dir, n))
            }
        } catch (e: Exception) { Log.w("Sounds", e) }
        val have = Sound.entries.associateWith { File(dir, "${it.name.lowercase()}.wav") }.filterValues { it.length() > 0 }
        if (have.isNotEmpty()) pool = SoundPool.Builder().setMaxStreams(4)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()).build().also { p ->
                p.setOnLoadCompleteListener { _, id, status -> ready(id, status == 0) }
                synchronized(this) { have.forEach { (s, f) -> ids[s] = p.load(f.path, 1) } }
            }
    }

    /** Whether this copy of Simu has sounds at all. */
    val any get() = ids.isNotEmpty()

    fun play(s: Sound) {
        if (!settings.on("sounds", true)) return
        val now = System.nanoTime() / 1_000_000
        // Opening or closing something also moves the selection: that is one action, so one sound.
        if (s == Sound.CHANGE) { if (now - acted < TOGETHER) return } else acted = now
        start(s)
    }

    @Synchronized protected open fun start(s: Sound) {
        val id = ids[s] ?: return
        if (id in loaded) pool?.play(id, s.volume, s.volume, 1, 0, 1f) else waiting = s to System.nanoTime()
    }

    @Synchronized private fun ready(id: Int, ok: Boolean) {
        if (!ok) return
        loaded += id
        waiting?.let { (s, at) -> if (ids[s] == id) { waiting = null; if (System.nanoTime() - at < 2_000_000_000) start(s) } }
    }

    companion object { const val TOGETHER = 100L }
}
