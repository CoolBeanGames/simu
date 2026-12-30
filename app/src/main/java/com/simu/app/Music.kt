package com.simu.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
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
    /** Other music was playing when Simu came on screen. */
    var yields = false
        private set
    /** The start video is on, and music comes after it. */
    var waits = false
    /** Whether there is a song besides the theme. */
    val song = MutableStateFlow(file.length() > 0)

    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(LOOK).setWillPauseWhenDucked(false)
        .setOnAudioFocusChangeListener { change -> if (change == AudioManager.AUDIOFOCUS_GAIN) { if (shown && !waits) begin() } else if (change != AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) player?.takeIf { it.isPlaying }?.pause() }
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
    fun show() { shown = true; yields = player?.isPlaying != true && audio.isMusicActive; update() }

    /** Simu went away. */
    fun hide() {
        shown = false
        player?.takeIf { it.isPlaying }?.pause()
        audio.abandonAudioFocusRequest(focus)
    }

    /** After a change in the settings. again: with another song. asked: the person wants music now, whatever else plays. */
    fun update(again: Boolean = false, asked: Boolean = again) {
        if (again) { player?.release(); player = null }
        if (asked) yields = false
        if (!shown || waits) return
        if (!store.settings.on("music", true)) { hide(); shown = true; return }
        if (player?.isPlaying == true) return level()
        if (yields) return
        if (audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) begin()
    }

    private fun begin() {
        if (player == null) player = try {
            MediaPlayer().apply { setAudioAttributes(LOOK); if (song.value && !store.settings.on("music.theme")) setDataSource(file.path) else ctx.assets.openFd("theme.ogg").use { setDataSource(it.fileDescriptor, it.startOffset, it.length) }; isLooping = true; prepare() }
        } catch (e: Exception) {
            Log.w("Music", e); return
        }
        level()
        player?.start()
    }

    private fun level() { val v = (LEVELS[store.settings["music.level"]] ?: LEVELS.getValue("")).second; player?.setVolume(v, v) }

    companion object {
        private val LOOK = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        val LEVELS = linkedMapOf("" to ("Quiet" to .15f), "medium" to ("Medium" to .35f), "loud" to ("Loud" to .8f))
    }
}
