package com.simu.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.InputStream

/**
 * Quiet music while Simu is on screen. It never plays over someone else's music and stops the moment a game starts.
 * It plays Simu's own theme (asset "theme.ogg", made by tools/theme.py), or a song in private storage: chosen by the person, or brought along
 * by a personal build (asset "music").
 */
class Music(private val ctx: Context, private val store: Store) {
    private val file = File(ctx.filesDir, "music")
    private val audio = ctx.getSystemService(AudioManager::class.java)
    private var player: MediaPlayer? = null
    private var shown = false
    /** The song of the game in front. Simu's own music waits where it was. */
    private var guest: MediaPlayer? = null
    private var visiting: File? = null
    private var stamp = 0L
    private val current get() = guest ?: player
    /** Other music was playing when Simu came on screen. */
    var yields = false
        private set
    /** The start video is on, and music comes after it. */
    var waits = false
    /** Whether there is a song besides the theme. */
    val song = MutableStateFlow(file.length() > 0)

    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(LOOK).setWillPauseWhenDucked(false)
        .setOnAudioFocusChangeListener { change -> if (change == AudioManager.AUDIOFOCUS_GAIN) { if (shown && !waits) begin() } else if (change != AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) current?.takeIf { it.isPlaying }?.pause() }
        .build()

    init {
        // Kept from then on, so updates that come without a song don't take it away.
        if (!file.exists()) runCatching { ctx.assets.open("music") }.getOrNull()?.let(::keep)
    }

    private fun keep(from: InputStream) {
        val tmp = File(ctx.filesDir, "music.tmp")
        try { from.use { i -> tmp.outputStream().use { i.copyTo(it) } }; tmp.replace(file) } finally { tmp.delete() }
        song.value = file.length() > 0
    }

    /** False when it isn't something Android can play; the old song stays then. */
    fun choose(uri: Uri): Boolean = try {
        MediaPlayer().run { try { setDataSource(ctx, uri); prepare() } finally { release() } }
        keep(ctx.contentResolver.openInputStream(uri)!!)
        store.settings["music"] = "1"
        store.settings["music.theme"] = ""
        true
    } catch (e: Exception) {
        Log.w("Music", e); false
    }

    /** Simu came on screen. */
    fun show() { shown = true; yields = current?.isPlaying != true && audio.isMusicActive; update() }

    /** Simu went away. */
    fun hide() {
        shown = false
        current?.takeIf { it.isPlaying }?.pause()
        audio.abandonAudioFocusRequest(focus)
    }

    /** After a change in the settings. again: with another song. asked: the person wants music now, whatever else plays. */
    fun update(again: Boolean = false, asked: Boolean = again) {
        if (again) { player?.release(); player = null }
        if (asked) yields = false
        if (!shown || waits) return
        if (!store.settings.on("music", true)) { hide(); shown = true; return }
        if (current?.isPlaying == true && (visiting == null || guest != null)) return level()
        if (yields) return
        if (audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) begin()
    }

    /** Another game is in front: its song, or null when it has none. */
    fun visit(song: File?) {
        val at = song?.lastModified() ?: 0
        if (song == visiting && at == stamp) return
        visiting = song; stamp = at
        guest?.release(); guest = null
        update()
    }

    private fun open(source: MediaPlayer.() -> Unit): MediaPlayer? = MediaPlayer().run {
        try { setAudioAttributes(LOOK); source(); isLooping = true; prepare(); this } catch (e: Exception) { Log.w("Music", e); release(); null }
    }

    private fun begin() {
        if (guest == null) guest = visiting?.let { f -> open { setDataSource(f.path) } }
        if (guest == null && player == null) player = open { if (song.value && !store.settings.on("music.theme")) setDataSource(file.path) else ctx.assets.openFd("theme.ogg").use { setDataSource(it.fileDescriptor, it.startOffset, it.length) } }
        if (guest != null) player?.takeIf { it.isPlaying }?.pause()
        level()
        current?.start()
    }

    private fun level() { val v = (LEVELS[store.settings["music.level"]] ?: LEVELS.getValue("")).second; current?.setVolume(v, v) }

    companion object {
        private val LOOK = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        val LEVELS = linkedMapOf("" to ("Quiet" to .15f), "medium" to ("Medium" to .35f), "loud" to ("Loud" to .8f))
    }
}

/** One song per game, for while it is in front. Copies in private storage. */
class Songs(private val ctx: Context) {
    private val dir = File(ctx.filesDir, "songs").apply { mkdirs() }
    /** Goes up whenever a song changed. */
    val version = MutableStateFlow(0)
    private fun file(e: Entry) = File(dir, sha1(e.id))
    fun of(e: Entry): File? = file(e).takeIf { it.length() > 0 }

    /** False when it isn't something Android can play; the old song stays then. */
    fun choose(e: Entry, uri: Uri): Boolean {
        val tmp = File(dir, "${file(e).name}.tmp")
        return try {
            MediaPlayer().run { try { setDataSource(ctx, uri); prepare() } finally { release() } }
            ctx.contentResolver.openInputStream(uri)!!.use { i -> tmp.outputStream().use { i.copyTo(it) } }
            tmp.replace(file(e))
            version.update { it + 1 }
            true
        } catch (x: Exception) {
            Log.w("Songs", x); false
        } finally { tmp.delete() }
    }
    fun remove(e: Entry) { file(e).delete(); version.update { it + 1 } }
    fun copy(from: Entry, to: Entry) { of(from)?.copyTo(file(to), overwrite = true)?.let { version.update { v -> v + 1 } } }
}
