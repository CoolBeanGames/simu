package com.simu.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.OpenableColumns
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** Where the emulators Simu can reach keep their saves. Keys begin with the kind of place, so that they fit another device with other folders. */
class SavePlaces(private val store: Store, private val retro: RetroFiles, private val cards: Cards) {
    private val memcards get() = cards.memcards
    /** The PPSSPP app's folder, where Android lets Simu see it. */
    private val psp get() = File(store.settings["save.ppsspp-saves"].ifEmpty { DriveSync.FOLDERS.first { it.id == "ppsspp-saves" }.path })

    fun place(key: String): File? {
        val root = when (key.substringBefore('/')) { SAVES -> retro.saves(); STATES -> retro.states(); CARDS -> memcards; PPSSPP -> psp; else -> return null }
        val to = File(root, key.substringAfter('/', ""))
        return to.takeIf { it.canonicalPath.startsWith(root.canonicalPath + File.separator) }
    }

    fun saves(): List<Save> = ArrayList<Save>().apply {
        val root = retro.saves()
        for (f in root.walkTopDown().maxDepth(8).onEnter { d -> d == root || !d.name.startsWith(".") && d.name.lowercase() !in SKIP && !inPsp(root, d) }) {
            if (!f.isFile || f.name.startsWith(".") || f.length() > MAX) continue
            val way = f.relativeTo(root).invariantSeparatorsPath.split('/')
            // Dolphin keeps all its settings and caches there too.
            if ("User" in way && f.extension.lowercase() !in setOf("raw", "gci", "gcp", "sav")) continue
            val s = system(way, f.nameWithoutExtension)
            add(Save("$SAVES/${way.joinToString("/")}", f.nameWithoutExtension, s, f, listOf("" to f)))
        }
        (root.listFiles().orEmpty().toList() + listOf(root)).forEach { folders(File(it, "PSP/SAVEDATA"), "$SAVES/${if (it == root) "" else it.name + "/"}PSP/SAVEDATA") }
        for (f in memcards.listFiles().orEmpty()) if (!f.name.startsWith(".") && f.extension.equals("ps2", true)) add(Save("$CARDS/${f.name}", f.nameWithoutExtension, "ps2", f, all(f)))
        if (psp.canonicalPath != root.canonicalPath) folders(psp, PPSSPP)
    }
    private fun inPsp(root: File, d: File) = d.name == "PSP" && d.relativeTo(root).path.count { it == File.separatorChar } <= 1
    /** PSP: a folder for each save, which only belongs together. */
    private fun ArrayList<Save>.folders(from: File, key: String) {
        // Simu was closed in the middle of putting a save back: the one of before returns.
        for (d in from.listFiles().orEmpty().filter { it.name.startsWith(OLD) }) File(from, d.name.removePrefix(OLD)).let { if (!it.exists()) d.renameTo(it) }
        for (d in from.listFiles().orEmpty()) if (d.isDirectory && !d.name.startsWith(".")) all(d).takeIf { it.isNotEmpty() }?.let { add(Save("$key/${d.name}", Psp.saveTitle(d) ?: d.name, "psp", d, it)) }
    }
    private fun all(f: File) = if (f.isFile) listOf("" to f) else f.walkTopDown().filter { it.isFile && it.length() <= MAX }.map { it.relativeTo(f).invariantSeparatorsPath to it }.toList()

    /** A state and its picture. */
    fun states(): List<Save> {
        val root = retro.states()
        return root.walkTopDown().maxDepth(4).filter { it.isFile && STATE.containsMatchIn(it.name) && it.length() <= MAX * 4 }.map { f ->
            val way = f.relativeTo(root).invariantSeparatorsPath.split('/')
            val stem = f.name.replace(STATE, "")
            Save("$STATES/${way.joinToString("/")}", stem, system(way, stem), f, listOf("" to f))
        }.toList()
    }

    /** By the game with this name, if its console has this core; else by the core, if it is for one console only. */
    private fun system(way: List<String>, stem: String): String {
        val core = way.first().takeIf { way.size > 1 }?.let(::plain)
        val can = if (core == null) emptyList() else Systems.all.filter { s -> s.cores.any { plain(it).let { c -> c.startsWith(core) || core.startsWith(c) } } }.map { it.id }
        val games = store.library.value.games.filter { it.stem == stem }.map { it.system }.distinct()
        return games.singleOrNull { it in can } ?: can.singleOrNull() ?: games.singleOrNull() ?: ""
    }
    private fun plain(s: String) = s.lowercase().replace("beetle", "mednafen").filter(Char::isLetterOrDigit)

    /** The saves this game will read: its own, and the memory cards it shares with others. */
    fun of(g: Game, lines: Collection<Line>): List<Line> {
        val disc = if (g.system == "psp") Psp.discId(g.file) else null
        val slots = if (g.system in Cards.SYSTEMS) listOfNotNull(cards.slot(g.system, 1), cards.slot(g.system, 2)).map { it.canonicalPath } else emptyList()
        return lines.filter { l -> when {
            l.key.startsWith("$STATES/") -> false
            l.key.contains("/SAVEDATA/") || l.key.startsWith("$PPSSPP/") -> disc != null && l.key.substringAfterLast('/').startsWith(disc, true)
            slots.isNotEmpty() && place(l.key)?.canonicalPath in slots -> true
            g.system == "gc" -> l.system == "gc"
            else -> l.title == g.stem && (l.system == g.system || l.system.isEmpty())
        } }
    }

    /** A card without a save on it isn't one worth keeping alone. */
    fun full(f: File): Boolean = when {
        f.extension.lowercase() in setOf("ps2") -> cards.card("ps2", f).content.let { it.good && it.saves.isNotEmpty() }
        f.length() == Ps1Card.SIZE.toLong() && f.inputStream().use { it.read() == 'M'.code && it.read() == 'C'.code } -> cards.card("psx", f).content.let { it.good && it.saves.isNotEmpty() }
        else -> SaveHistory.something(f)
    }

    companion object {
        const val SAVES = "saves"; const val STATES = "states"; const val CARDS = "cards"; const val PPSSPP = "ppsspp"
        private val SKIP = setOf("cache", "shadercache", "shaders", "logs", "dump", "textures", "backup")
        private val STATE = Regex("\\.state(\\d{0,3}|\\.auto)$")
        const val OLD = ".simu-old-"
        const val MAX = 64L * 1024 * 1024
    }
}

/**
 * The saves of all games in files the person chose, for example in Google Drive.
 *
 * A device only ever writes its own files and only reads those of others, so two devices can't overwrite each other.
 * It has two and writes them in turns: a write that breaks off hits the older one, and the newer stays whole. Written counts only after reading it back.
 * Google Drive's app does the uploading, and Simu can't see when; so it never says more than that the file was handed over.
 */
class SaveBackup(private val ctx: Context, private val s: Settings, val kind: String, val history: SaveHistory, private val busy: () -> Boolean, private val place: (Uri) -> BackupPlace, private val home: File = ctx.noBackupFilesDir) {
    /** lost: the person has to do something, trying again doesn't help. */
    data class State(val busy: Boolean = false, val problem: String? = null, val lost: Boolean = false)
    /** The backup of another device, as it was last read. */
    class Other(val id: String, val device: String, val at: Long, val lines: Map<String, Line>)
    val state = MutableStateFlow(State())
    val others = MutableStateFlow<List<Other>>(emptyList())
    private val lock = Any()
    private fun k(n: Int, what: String) = "backup.$kind.$n.$what"
    private val slots get() = (1..2).filter { s[k(it, "file")].isNotEmpty() }
    val count get() = slots.size
    val on get() = count > 0
    val at get() = (1..2).maxOf { s[k(it, "at")].toLongOrNull() ?: 0L }
    val name get() = s[k(1, "name")].ifEmpty { s[k(2, "name")] }
    val drive get() = slots.any { s[k(it, "file")].startsWith("content://com.google.android.apps.docs") }
    private val there = File(home, "backups-$kind")
    init { others.value = read() }

    // ---- Writing ----

    /** n: 1 or 2. A new file the person just made. Answers why not, or null. */
    fun choose(n: Int, uri: Uri): String? = synchronized(lock) {
        if ((1..2).any { it != n && s[k(it, "file")] == uri.toString() }) return "That is the same file again. Two different ones are needed, so that one is always whole."
        if (!hold(uri, true)) return "This place doesn't let Simu write again later. Choose another one."
        drop(n)
        s[k(n, "file")] = uri.toString()
        s[k(n, "name")] = nameOf(uri)
        null
    }
    private fun hold(uri: Uri, write: Boolean) = runCatching { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or if (write) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0) }.isSuccess
    private fun nameOf(uri: Uri) = runCatching { ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } }.getOrNull() ?: "Backup"
    private fun drop(n: Int) {
        s[k(n, "file")].takeIf { it.isNotEmpty() }?.let { runCatching { ctx.contentResolver.releasePersistableUriPermission(Uri.parse(it), Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } }
        for (x in listOf("file", "name", "at", "what", "bad")) s[k(n, x)] = ""
    }
    /** The files stay where they are. */
    fun forget() = synchronized(lock) { (1..2).forEach(::drop); state.value = State() }

    /** always: also when nothing changed. hurry: a game is open, so only what rests. Answers whether everything there is now stands in a file. */
    fun run(always: Boolean = false, hurry: Boolean = false): Boolean = synchronized(lock) {
        if (!on) return true
        val tmp = File(ctx.cacheDir, "backup-$kind.zip")
        try {
            history.keep(hurry)
            val lines = history.lines()
            val what = md5(lines.values.joinToString("\n") { l -> l.key + l.versions.joinToString { it.sum } + l.known.joinToString() }.encodeToByteArray())
            if (!always && slots.any { s[k(it, "what")] == what && s[k(it, "bad")].isEmpty() }) { state.value = State(); return true }
            if (lines.isEmpty()) { state.value = State(problem = "There are no saves on this device yet."); return true }
            state.value = State(busy = true)
            val now = System.currentTimeMillis()
            zip(tmp, lines, now)
            // The older one, or the one that isn't whole. When it can't be written, the other.
            var why: Exception? = null
            for (n in slots.sortedWith(compareBy({ s[k(it, "bad")].isEmpty() }, { s[k(it, "at")].toLongOrNull() ?: 0L }))) {
                // A single good file isn't risked because its partner is out of reach.
                if (why != null && s[k(n, "bad")].isEmpty() && (s[k(n, "at")].toLongOrNull() ?: 0L) > 0) break
                try { write(n, tmp); s[k(n, "at")] = "$now"; s[k(n, "what")] = what; s[k(n, "bad")] = ""; why = null; break } catch (e: Exception) { Log.w("SaveBackup", e); why = e }
            }
            why?.let { throw it }
            state.value = State()
            true
        } catch (e: SecurityException) { state.value = State(problem = "Simu may not write to the backup any more. Choose its place again.", lost = true); false }
        catch (e: Told) { state.value = State(problem = e.message); false }
        catch (e: Exception) { Log.w("SaveBackup", e); state.value = State(problem = "The backup couldn't be written. Are you online, and is there enough space? It's tried again by itself."); false } finally { tmp.delete() }
    }
    private class Told(m: String) : IOException(m)

    private fun write(n: Int, tmp: File) {
        val to = place(Uri.parse(s[k(n, "file")]))
        s[k(n, "bad")] = "1"       // until it was read back
        to.write().use { o -> tmp.inputStream().use { it.copyTo(o, 1 shl 16) }; o.flush() }
        if (!tmp.inputStream().buffered().use { a -> to.read().buffered().use { b -> same(a, b) } }) throw Told("What was written couldn't be read back. It's tried again by itself.")
    }
    private fun same(a: InputStream, b: InputStream): Boolean { while (true) { val x = a.read(); if (x != b.read()) return false; if (x < 0) return true } }

    private fun zip(to: File, lines: Map<String, Line>, now: Long) = ZipOutputStream(to.outputStream().buffered()).use { z ->
        z.putNextEntry(ZipEntry(INFO)); z.write(JSONObject().put("kind", kind).put("id", id()).put("device", Build.MODEL.orEmpty().ifEmpty { "Android" }).put("at", now).put("files", count)
            .put("saves", JSONObject().also { o -> lines.values.forEach { o.put(it.key, it.toJson()) } }).toString().encodeToByteArray()); z.closeEntry()
        // Packed already: put in as they are.
        for (sum in lines.values.flatMap { l -> l.versions.flatMap { v -> v.files.map { it.sum } } }.distinct()) {
            val f = history.packed(sum); val crc = CRC32(); f.inputStream().use { i -> val b = ByteArray(1 shl 16); while (true) { val n = i.read(b); if (n < 0) break; crc.update(b, 0, n) } }
            z.putNextEntry(ZipEntry("files/$sum.gz").apply { method = ZipEntry.STORED; size = f.length(); compressedSize = f.length(); this.crc = crc.value }); f.inputStream().use { it.copyTo(z, 1 shl 16) }; z.closeEntry()
        }
    }
    /** This installation, not the phone: after a new install the files of before count as another device's. */
    // Not in the settings: Android copies those to a new phone, and two devices with one name would take each other's files for their own.
    private fun id() = File(home, "backup.id").run { runCatching { readText() }.getOrNull()?.takeIf(ID_OK::matches) ?: UUID.randomUUID().toString().also { writeText(it) } }

    // ---- Other devices, and this one before it was set up anew ----

    private fun links() = s["backup.$kind.links"].split('\n').filter { it.isNotEmpty() }

    /** Files of another device, or of this one from before. Answers how many were backups of this kind. */
    fun link(uris: List<Uri>): Int = synchronized(lock) {
        var n = 0
        for (u in uris) { if (runCatching { place(u).read().use(::head) }.onFailure { Log.w("SaveBackup", it) }.getOrNull() == null) continue
            hold(u, false); s["backup.$kind.links"] = (links() + u.toString()).distinct().joinToString("\n"); n++ }
        if (n > 0) look(true)
        n
    }
    fun unlink(o: Other) = synchronized(lock) {
        for (l in links()) if (runCatching { place(Uri.parse(l)).read().use(::head)?.optString("id") == o.id }.getOrDefault(s["backup.$kind.of.${md5(l.encodeToByteArray())}"] == o.id)) s["backup.$kind.links"] = (links() - l).joinToString("\n")
        File(there, o.id).deleteRecursively(); others.value = read()
    }

    /** Reads what other devices wrote, and keeps it here: so a newer save can be offered at once and without internet. */
    fun look(all: Boolean = false, pause: Long = 5 * 60_000): Unit = synchronized(lock) {
        val now = System.currentTimeMillis()
        if (!all && now - (s["backup.$kind.looked"].toLongOrNull() ?: 0L) in 0 until pause) return
        for (l in links()) try {
            val head = place(Uri.parse(l)).read().use(::head) ?: continue
            val who = head.getString("id"); if (who == id() || !ID_OK.matches(who)) continue
            s["backup.$kind.of.${md5(l.encodeToByteArray())}"] = who
            val dir = File(there, who)
            if ((others.value.firstOrNull { it.id == who }?.at ?: 0) >= head.getLong("at")) continue
            take(Uri.parse(l), head, dir)
            others.value = read()       // its second file may be the older one
        } catch (e: Exception) { Log.w("SaveBackup", "another device's file: ${e.javaClass.simpleName}") }
        s["backup.$kind.looked"] = "$now"
        others.value = read()
    }
    /** All of it or nothing: a file that is being written right now is left for the next time. */
    private fun take(u: Uri, head: JSONObject, dir: File) {
        val lines = Line.map(head.getJSONObject("saves"))
        val want = lines.values.flatMap { l -> l.versions.flatMap { v -> v.files.map { it.sum } } }.toHashSet()
        val files = File(dir, "files").apply { mkdirs() }
        ZipInputStream(place(u).read().buffered()).use { z -> while (true) {
            val e = z.nextEntry ?: break
            val sum = e.name.removePrefix("files/").removeSuffix(".gz")
            if (sum !in want || File(files, "$sum.gz").exists()) continue
            val tmp = File(files, ".part"); tmp.outputStream().use { z.copyTo(it, 1 shl 16) }
            if (runCatching { SaveHistory.sum(java.util.zip.GZIPInputStream(tmp.inputStream())) }.getOrNull() == sum) tmp.replace(File(files, "$sum.gz")) else tmp.delete()
        } }
        if (want.any { !File(files, "$it.gz").exists() }) throw IOException("not whole")
        val tmp = File(dir, ".part"); tmp.writeText(head.toString()); tmp.replace(File(dir, "index.json"))
        files.listFiles().orEmpty().filter { it.name.removeSuffix(".gz") !in want }.forEach { it.delete() }
    }
    private fun read(): List<Other> = there.listFiles().orEmpty().mapNotNull { d -> runCatching { JSONObject(File(d, "index.json").readText()).let { Other(d.name, it.optString("device"), it.getLong("at"), Line.map(it.getJSONObject("saves"))) } }.getOrNull() }.sortedByDescending { it.at }
    private fun head(i: InputStream): JSONObject? = ZipInputStream(i.buffered()).let { z -> if (z.nextEntry?.name == INFO) JSONObject(z.readBytes().decodeToString()).takeIf { it.optString("kind") == kind } else null }

    /** What another device has that is newer, missing here, or changed on both sides. */
    class Offer(val from: Other, val line: Line, val how: Ahead)
    fun offers(): List<Offer> { val no = s[NO].split(' ').toHashSet(); return others.value.flatMap { o -> o.lines.values.mapNotNull { l -> history.ahead(l).takeIf { it != Ahead.NO && l.now.sum !in no }?.let { Offer(o, l, it) } } }
        .groupBy { it.line.key }.values.map { x -> x.maxBy { it.line.now.at } } }
    /** The person goes on with what is here, also when that is nothing. */
    fun decline(l: Line) { history.decline(l); s[NO] = (s[NO].split(' ').filter { it.isNotEmpty() && it != l.now.sum } + l.now.sum).takeLast(300).joinToString(" ") }

    /** Answers why it didn't work, or null. from: null for a version of this device. */
    fun restore(from: Other?, line: Line, v: Version): String? = synchronized(lock) {
        if (busy()) return Cards.PLAYING
        try { if (from == null) history.restore(line, v) else history.restore(line, v) { File(there, "${from.id}/files/$it.gz").inputStream() }; null }
        catch (e: Exception) { Log.w("SaveBackup", e); e.message ?: "It couldn't be put back." }
    }

    companion object {
        fun title(kind: String, n: Int) = "Simu ${if (kind == STATES) "save states" else "saves"} - ${Build.MODEL.orEmpty().ifEmpty { "Android" }.replace(Regex("[^A-Za-z0-9 _-]"), "")} ${if (n == 1) "A" else "B"}.zip"
        const val SAVES = "saves"; const val STATES = "states"
        private const val INFO = "simu-saves.json"
        private const val NO = "backup.no"
        private val ID_OK = Regex("[0-9a-f-]{36}")
        @Suppress("DEPRECATION") fun home() = File(Environment.getExternalStorageDirectory(), "Simu/save-history")
    }
}
