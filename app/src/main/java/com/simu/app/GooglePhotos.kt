package com.simu.app

import android.content.Context
import android.media.MediaScannerConnection
import android.os.Environment
import android.util.Log
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhotoLibrary
import kotlinx.coroutines.launch
import java.io.File

/**
 * Screenshots for Google Photos. Simu can't send pictures there itself: that needs a review by Google. But Google Photos backs up folders of the
 * device that the person switches on in it. So, when the person wants this, every screenshot is also copied to Pictures/Simu, where gallery apps
 * look. They are copies, because Google Photos can free up space by deleting what it has uploaded: what is in Screenshots always stays.
 * Each is copied once: what was deleted from that folder doesn't come back.
 */
class PhotoCopies(private val ctx: Context, private val store: Store, private val from: File) {
    private val lock = Any()
    @Suppress("DEPRECATION") val folder get() = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "Simu")
    private val list get() = File(ctx.filesDir, "photos.done")
    val on get() = store.settings.on(KEY)

    private fun shots() = from.walkTopDown().maxDepth(3).onEnter { !it.name.startsWith(".") }.filter { it.isFile && it.extension.lowercase() in setOf("png", "jpg", "jpeg") && it.length() > 0 }.toList()
    private fun id(f: File) = "${f.parentFile?.name}/${f.name}"
    private fun done() = runCatching { list.readLines().toSet() }.getOrDefault(emptySet())
    /** Two consoles can have a game of the same name. */
    private fun copy(f: File) = File(folder, "${f.nameWithoutExtension} (${f.parentFile?.name}).${f.extension}")

    fun waiting(): Int { val d = done(); return shots().count { id(it) !in d } }

    /** old: the screenshots from before go too. */
    fun turnOn(old: Boolean) { synchronized(lock) { if (!old) { val d = done(); list.appendText(shots().map(::id).filter { it !in d }.joinToString("") { "$it\n" }) } }; store.settings[KEY] = "1"; run() }
    fun turnOff() { store.settings[KEY] = "0" }

    fun run(): Unit = synchronized(lock) {
        if (!on) return
        val d = done()
        val new = shots().filter { id(it) !in d }.sortedBy { it.lastModified() }
        if (new.isEmpty()) return
        folder.mkdirs()
        val made = ArrayList<String>()
        for (f in new) try {
            val to = copy(f); val tmp = File(folder, ".${to.name}")
            try { f.copyTo(tmp, true); tmp.setLastModified(f.lastModified()); tmp.replace(to) } finally { tmp.delete() }
            list.appendText("${id(f)}\n")
            made += to.path
        } catch (e: Exception) { Log.w("PhotoCopies", e); break }        // the rest next time
        if (made.isNotEmpty()) MediaScannerConnection.scanFile(ctx, made.toTypedArray(), null, null)
    }

    /** The screenshot is deleted in Simu: its copy too. What Google Photos has uploaded stays there. */
    fun deleted(f: File) { val c = copy(f); if (c.delete()) MediaScannerConnection.scanFile(ctx, arrayOf(c.path), null, null) }

    companion object { const val KEY = "photos"; const val APP = "com.google.android.apps.photos" }
}

fun photosItem(a: MainActivity) = Item("Google Photos", if (a.app.photos.on) "New screenshots are copied to Pictures/Simu, where Google Photos can back them up" else "Let Google Photos back up your screenshots", if (a.app.photos.on) "On" else "Off") { photosMenu(a) }

private fun openPhotos(a: MainActivity) { runCatching { a.startActivity(a.packageManager.getLaunchIntentForPackage(PhotoCopies.APP)!!) }.onFailure { a.app.store.say("Google Photos isn't on this device.") } }

private const val HOW = "In Google Photos, once: your picture at the top, Photos settings, Backup, Back up device folders. Turn on “Simu”. The folder shows up there after the first screenshot."
private fun photosMenu(a: MainActivity) {
    val p = a.app.photos
    val icon = Icons.Default.PhotoLibrary
    if (p.on) { a.nav.ask = Choose("Google Photos", "$HOW\nGoogle Photos does the uploading. Simu can't see whether a picture is there.", icon, listOf(Item("Open Google Photos") { openPhotos(a) }, Item("Turn off", "The copies in Pictures/Simu stay") { p.turnOff() }, Item("Back") {})); return }
    fun start(old: Boolean) { a.app.store.scope.launch { p.turnOn(old); a.ui { a.nav.ask = Choose("One more step", HOW, icon, listOf(Item("Open Google Photos") { openPhotos(a) }, Item("Later") {})) } } }
    a.app.store.scope.launch {
        val n = p.waiting()
        a.ui { a.nav.ask = Choose("Screenshots in Google Photos", "Simu copies each new screenshot to the folder Pictures/Simu. You turn on the backup of this folder once in Google Photos, and from then on they upload by themselves. Simu never sends them anywhere itself.", icon, listOfNotNull(
            Item("Turn on", "From the next screenshot on") { start(false) },
            if (n > 0) Item("Turn on, also for the ones you have", plural(n, "screenshot")) { start(true) } else null,
            Item("Cancel") {},
        )) }
    }
}
