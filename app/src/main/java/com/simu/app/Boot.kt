package com.simu.app

import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.widget.VideoView
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay

private const val SHAPE = 16f / 9
/** Where the video begins; also the window's color in themes.xml, so nothing flashes before it. */
private val FIRST = Color(0xFFEEEEEC)

/** Fills the screen when that costs at most 30% of the picture, otherwise shows all of it. */
fun bootSize(w: Dp, h: Dp): Pair<Dp, Dp> {
    val wide = w / h > SHAPE
    val lost = 1 - minOf(w / h / SHAPE, SHAPE / (w / h))
    return if (wide == (lost <= .3f)) w to w / SHAPE else h * SHAPE to h
}

/** The start video (res/raw/boot.mp4). Whatever goes wrong with it, Simu opens. */
@Composable fun BootVideo(a: MainActivity) {
    var seen by remember { mutableStateOf(false) }
    var view by remember { mutableStateOf<VideoView?>(null) }
    LaunchedEffect(Unit) {
        delay(4000)
        if (!seen && view?.isPlaying != true) return@LaunchedEffect a.booted()
        seen = true
        delay(10_000)
        a.booted()
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).clipToBounds().testTag("boot").pointerInput(Unit) { detectTapGestures { a.booted() } }, Alignment.Center) {
        val (w, h) = bootSize(maxWidth, maxHeight)
        AndroidView({ ctx ->
            VideoView(ctx).apply {
                setAudioFocusRequest(AudioManager.AUDIOFOCUS_NONE)
                setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
                setOnPreparedListener { p -> val v = if (a.app.store.settings.on("sounds", true) && !a.app.music.yields) .5f else 0f; p.setVolume(v, v) }
                setOnInfoListener { _, what, _ -> if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) seen = true; false }
                setOnCompletionListener { a.booted() }
                setOnErrorListener { _, _, _ -> a.booted(); true }
                setVideoURI(Uri.parse("android.resource://${ctx.packageName}/${R.raw.boot}"))
                start()
                view = this
            }
        }, Modifier.requiredSize(w, h), onRelease = { it.stopPlayback() })
        if (!seen) Box(Modifier.fillMaxSize().background(FIRST))
    }
}
