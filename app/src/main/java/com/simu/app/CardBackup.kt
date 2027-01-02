package com.simu.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** What the backup needs from the file the person chose; tests use a pretend one. */
interface BackupPlace { fun read(): InputStream; fun write(): OutputStream }

/**
 * All memory cards and their older copies in one zip, in a file the person chose once in Android's file picker, for example in Google Drive.
 * Simu may write to that file again until it is uninstalled. It counts as written only when reading it back gives the same bytes.
 * Google Drive's app does the uploading, and Simu can't see when: so the page never says more than that the file was handed over.
 */
class CardBackup(private val ctx: Context, private val store: Store, private val cards: Cards, private val place: (Uri) -> BackupPlace = { u -> Document(ctx, u) }) {
    data class State(val busy: Boolean = false, val problem: String? = null)
    val state = MutableStateFlow(State())
    private val lock = Any()
    val on get() = store.settings[FILE].isNotEmpty()
    val at get() = store.settings[AT].toLongOrNull() ?: 0
    val name get() = store.settings[NAME]
    val drive get() = store.settings[FILE].startsWith("content://com.google.android.apps.docs")

    /** A new file the person just made. */
    fun choose(uri: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val kept = runCatching { ctx.contentResolver.takePersistableUriPermission(uri, flags) }.isSuccess
        if (!kept) { state.value = State(problem = "This place doesn't let Simu write again later. Choose another one."); return }
        forget()
        store.settings[FILE] = uri.toString()
        store.settings[NAME] = runCatching { ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } }.getOrNull() ?: TITLE
        run(true)
    }
    /** The file stays where it is. */
    fun forget() {
        store.settings[FILE].takeIf { it.isNotEmpty() }?.let { runCatching { ctx.contentResolver.releasePersistableUriPermission(Uri.parse(it), Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } }
        for (k in listOf(FILE, NAME, AT, MARK, TRIED, WHAT)) store.settings[k] = ""
        state.value = State()
    }

    private fun content(): List<Pair<String, File>> = Cards.SYSTEMS.flatMap { s ->
        cards.files(s).flatMap { f -> if (f.isDirectory) f.walkTopDown().filter { it.isFile }.map { "cards/$s/${f.name}/${it.relativeTo(f).invariantSeparatorsPath}" to it }.toList() else listOf("cards/$s/${if (s == "psx") f.relativeTo(cards.saves()).invariantSeparatorsPath else f.name}" to f) }
    } + cards.older.walkTopDown().filter { it.isFile && !it.name.startsWith(".") }.map { "older/${it.relativeTo(cards.older).invariantSeparatorsPath}" to it }

    /** always: also when nothing changed since the last time. */
    fun run(always: Boolean = false): Unit = synchronized(lock) {
        if (!on) return
        val tmp = File(ctx.cacheDir, "cards.zip")
        try {
            val all = content()
            val what = md5(all.joinToString("\n") { (n, f) -> "$n ${f.length()} ${f.lastModified()}" }.encodeToByteArray())
            if (!always && what == store.settings[WHAT] && state.value.problem == null) return
            if (all.isEmpty() && at > 0) throw Told("There are no cards on this device any more, so the backup was left as it is.")
            state.value = State(busy = true)
            val to = place(Uri.parse(store.settings[FILE]))
            // Someone else's newer backup in the same file isn't overwritten. Drive may show an older one than ours for a while: that is no reason to stop.
            val there = runCatching { to.read().use(::info) }.getOrNull()
            if (there != null && there.optString("mark").let { it != store.settings[MARK] && it != store.settings[TRIED] } && there.optLong("at") > at) throw Told("Another device wrote to this file. Choose a new file, so that no backup replaces the other.")
            val now = System.currentTimeMillis()
            val mark = UUID.randomUUID().toString()
            ZipOutputStream(tmp.outputStream().buffered()).use { z ->
                z.putNextEntry(ZipEntry(INFO)); z.write(JSONObject().put("at", now).put("mark", mark).put("cards", all.count { it.first.startsWith("cards/") }).toString().encodeToByteArray()); z.closeEntry()
                for ((n, f) in all) { z.putNextEntry(ZipEntry(n).apply { time = f.lastModified() }); f.inputStream().use { it.copyTo(z, 1 shl 16) }; z.closeEntry() }
            }
            store.settings[TRIED] = mark       // also a write that breaks off is ours
            to.write().use { o -> tmp.inputStream().use { it.copyTo(o, 1 shl 16) }; o.flush() }
            if (!tmp.inputStream().buffered().use { a -> to.read().buffered().use { b -> same(a, b) } }) throw Told("What was written couldn't be read back. It's tried again after the next game.")
            store.settings[AT] = now.toString(); store.settings[MARK] = mark; store.settings[WHAT] = what
            state.value = State()
        } catch (e: Told) { state.value = State(problem = e.message) } catch (e: SecurityException) { Log.w("CardBackup", e); state.value = State(problem = "Simu may not write to the file any more. Choose it again.") }
        catch (e: Exception) { Log.w("CardBackup", e); state.value = State(problem = "The file couldn't be written. Are you online? It's tried again after the next game.") } finally { tmp.delete() }
    }
    private class Told(m: String) : IOException(m)

    private fun info(i: InputStream): JSONObject? = ZipInputStream(i.buffered()).let { z -> if (z.nextEntry?.name == INFO) JSONObject(z.readBytes().decodeToString()) else null }
    private fun same(a: InputStream, b: InputStream): Boolean { while (true) { val x = a.read(); if (x != b.read()) return false; if (x < 0) return true } }

    /** Cards of a backup come in beside those that are here; nothing is replaced. Answers how many, or null when the file is no backup. */
    fun bring(from: InputStream): Int? {
        var n = 0
        ZipInputStream(from.buffered()).use { z ->
            if (z.nextEntry?.name != INFO) return null
            while (true) {
                val e = z.nextEntry ?: break
                val p = e.name.split('/')
                if (e.isDirectory || p.size < 3 || p[0] != "cards" || p.any { it == ".." || it.isEmpty() }) continue
                val tmp = File(ctx.cacheDir, "card.in")
                try { tmp.outputStream().use { z.copyTo(it, 1 shl 16) }; if (cards.bring(p[1], p.drop(2).joinToString("/"), tmp, e.time)) n++ } finally { tmp.delete() }
            }
        }
        return n
    }

    /** A file of another app. Some know "wt" (write, and cut off what was there), some only "rwt" or "w". */
    class Document(private val ctx: Context, private val uri: Uri) : BackupPlace {
        override fun read() = ctx.contentResolver.openInputStream(uri) ?: throw IOException("no file")
        override fun write(): OutputStream {
            var last: Exception? = null
            for (mode in listOf("wt", "rwt", "w")) try { return ctx.contentResolver.openOutputStream(uri, mode) ?: continue } catch (e: SecurityException) { throw e } catch (e: Exception) { last = e }
            throw last ?: IOException("no file")
        }
    }

    companion object {
        const val TITLE = "Simu memory cards.zip"
        private const val INFO = "simu-cards.json"
        private const val FILE = "cards.file"; private const val NAME = "cards.file.name"; private const val AT = "cards.file.at"; private const val MARK = "cards.file.mark"; private const val TRIED = "cards.file.tried"; private const val WHAT = "cards.file.what"
    }
}
