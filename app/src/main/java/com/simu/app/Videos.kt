package com.simu.app

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.net.Uri
import android.util.Log
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.Warning
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The buttons that start and stop a recording in a game, held together, like ShotButtons. */
object RecButtons {
    const val KEY = "rec.buttons"
    /** Select and the left shoulder; the left trigger when screenshots have those already. */
    val NORMAL = setOf(2, 10)
    private val OTHER = setOf(2, 12)
    fun of(rec: String, shot: String): Set<Int> = if (rec.isNotEmpty()) ShotButtons.of(rec) else if (clash(NORMAL, ShotButtons.of(shot))) OTHER else NORMAL
    fun of(s: Settings) = of(s[KEY], s[ShotButtons.KEY])
    /** One press would do both. */
    fun clash(a: Set<Int>, b: Set<Int>) = a.isNotEmpty() && b.isNotEmpty() && (a.containsAll(b) || b.containsAll(a))
}

fun recItem(a: MainActivity) = Item("Video button", "Starts and stops a recording in games that run inside Simu", ShotButtons.names(RecButtons.of(a.app.store.settings), a.pad.value.names)) { chooseButtons(a, true) }

/** What was recorded in games: Simu/videos, a folder for each console. */
class Videos(private val ctx: Context, private val store: Store, private val dir: File, private val busy: () -> Boolean) {
    private val lock = Any()
    /** Recordings that the game couldn't finish itself: it was closed, or it crashed. */
    fun finish(): Unit = synchronized(lock) {
        if (busy()) return
        val parts = File(dir, RecFile.PARTS).listFiles().orEmpty()
        parts.filter { it.extension == "mp4" }.forEach { it.delete() }      // half a video; its recording is still there
        for (p in parts.filter { it.extension == RecFile.END }) try {
            val v = RecFile.finish(p) ?: continue
            scan(ctx, v); store.say("Video saved")
        } catch (e: Exception) { Log.w("Videos", e); store.say("A video couldn't be finished yet. Is there enough space on this device?") }
    }
    companion object {
        /** Android's own address of the file, for other apps; null when it gives none. */
        fun scan(ctx: Context, f: File): Uri? {
            var uri: Uri? = null; val got = CountDownLatch(1)
            MediaScannerConnection.scanFile(ctx, arrayOf(f.path), arrayOf("video/mp4")) { _, u -> uri = u; got.countDown() }
            got.await(4, TimeUnit.SECONDS)
            return uri
        }
    }
}

private const val YOUTUBE = "com.google.android.youtube"

fun videoMenu(a: MainActivity, s: Shot) {
    a.nav.ask = Choose(s.title, listOf(Systems[s.system]?.name.orEmpty(), moment(s.at), "${maxOf(1, s.file.length() shr 20)} MB").filter(String::isNotEmpty).joinToString(" · "), Icons.Default.Videocam, listOf(
        Item("Play") { playVideo(a, s) },
        Item("Upload to YouTube", "Opens YouTube with this video. You finish it there") { youtube(a, s) },
        Item("Share", "With any app on this device") { hand(a, s, null) },
        Item("Delete", "Removes the video from this device") { a.nav.ask = Choose("Delete this video?", "It can't be undone. What you uploaded stays.", Icons.Default.Warning, listOf(Item("Cancel") {}, Item("Delete") { a.app.store.scope.launch { if (!a.app.shots.delete(s)) a.app.store.say("The video couldn't be deleted.") } })) },
        head("In games"),
        recItem(a),
    ))
}

fun playVideo(a: MainActivity, s: Shot) = give(a, s) { uri -> a.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
fun youtube(a: MainActivity, s: Shot) = hand(a, s, YOUTUBE)

/** Hands the file to an app; to Android's list of apps when that one isn't there. Nothing is uploaded by Simu. */
private fun hand(a: MainActivity, s: Shot, pkg: String?) = give(a, s) { uri ->
    val i = Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_TITLE, s.title).putExtra(Intent.EXTRA_SUBJECT, s.title).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    i.clipData = ClipData.newUri(a.contentResolver, s.title, uri)
    try { if (pkg == null) throw ActivityNotFoundException(); a.startActivity(Intent(i).setPackage(pkg)) } catch (_: ActivityNotFoundException) { a.startActivity(Intent.createChooser(i, s.title)) }
}
private fun give(a: MainActivity, s: Shot, to: (Uri) -> Unit) { a.app.store.scope.launch {
    val uri = if (s.file.exists()) Videos.scan(a, s.file) ?: GameProvider.video(a, s.file) else null
    a.ui { if (uri == null) a.app.store.say("This video isn't there any more.") else runCatching { to(uri) }.onFailure { a.app.store.say("No app on this device can do that.") } }
} }
