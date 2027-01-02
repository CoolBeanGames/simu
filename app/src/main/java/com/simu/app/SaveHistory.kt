package com.simu.app

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** One file of a save. rel: its place inside the save, blank when the save is this one file. sum: of its bytes, and the name of the packed copy. */
data class Piece(val rel: String, val sum: String, val size: Long, val at: Long)

/** A save as it was at one moment. full: there is something in it, as far as Simu can tell. */
data class Version(val at: Long, val sum: String, val files: List<Piece>, val full: Boolean = true) { val size get() = files.sumOf { it.size } }

/**
 * Everything known of one save, newest version first. key: its place, the same on every device: "saves/Snes9x/Chrono Trigger.srm".
 * known: every version this device has ever had or turned down. From this, and never from clocks, follows who is ahead.
 */
data class Line(val key: String, val title: String, val system: String, val versions: List<Version>, val known: List<String>) {
    val now get() = versions.first()
    fun toJson(): JSONObject = JSONObject().put("title", title).put("system", system).put("known", JSONArray(known)).put("versions", JSONArray(versions.map { v ->
        JSONObject().put("at", v.at).put("sum", v.sum).put("full", v.full).put("files", JSONArray(v.files.map { JSONObject().put("rel", it.rel).put("sum", it.sum).put("size", it.size).put("at", it.at) })) }))
    companion object {
        private val SUM = Regex("[0-9a-f]{32}")
        fun of(key: String, o: JSONObject) = Line(key, o.getString("title"), o.optString("system"), o.getJSONArray("versions").objects().map { v ->
            Version(v.getLong("at"), v.getString("sum"), v.getJSONArray("files").objects().map { Piece(it.getString("rel"), it.getString("sum").also { s -> if (!SUM.matches(s)) throw IOException("no sum") }, it.getLong("size"), it.getLong("at")) }, v.optBoolean("full", true))
        }, o.getJSONArray("known").strings())
        fun map(o: JSONObject): Map<String, Line> = o.keys().asSequence().map { of(it, o.getJSONObject(it)) }.filter { it.versions.isNotEmpty() }.associateBy { it.key }
    }
}

/** A save on this device. base: the file, or the folder that belongs together. */
class Save(val key: String, val title: String, val system: String, val base: File, val files: List<Pair<String, File>>)

/** How a save somewhere else stands to the one here. */
enum class Ahead { NO, THERE, MISSING, BOTH }

/**
 * The versions of all saves on this device, beside the saves themselves: each file packed once under its checksum, and a list of what belongs to which save.
 * A version is only in the list when all its files were read back. find: the saves that are here now. place: where a save goes, or null.
 */
class SaveHistory(private val dir: File, private val newest: Int, private val find: () -> List<Save>, private val place: (String) -> File?, private val full: (File) -> Boolean = ::something) {
    private val list = File(dir, "index.json")
    private val copy = File(dir, "index.copy.json")
    private val objects = File(dir, "files")
    /** What a save looked like when it was last read: size and time of its files. Saves reading everything every time. */
    private val seen = File(dir, "seen.json")
    @Volatile private var all: Map<String, Line>? = null

    @Synchronized fun lines(): Map<String, Line> = all ?: load().also { all = it }
    /** When the list can't be read its copy counts. When neither can, the packed files go aside, so that the next list doesn't clear them away. */
    private fun load(): Map<String, Line> {
        fun of(f: File) = runCatching { Line.map(JSONObject(f.readText())) }.getOrNull()
        val first = of(list)
        val got = first ?: of(copy)
        if (first == null && (list.exists() || copy.exists())) {
            Log.w("Saves", "the list of versions couldn't be read, its copy ${if (got == null) "neither" else "could"}")
            seen.delete()
            if (list.exists()) list.copyTo(File(dir, "index.bad.json"), overwrite = true)
        }
        if (got == null) { if (objects.list().orEmpty().isNotEmpty()) { seen.delete(); if (!objects.renameTo(File(dir, "files-${System.currentTimeMillis()}"))) File(objects, KEEP).createNewFile() }; return emptyMap() }
        // Someone may have cleared files away: a version without them is none, and would stop every backup.
        val there = objects.list().orEmpty().toHashSet()
        val whole = got.mapValues { (_, l) -> l.copy(versions = l.versions.filter { v -> v.files.all { "${it.sum}.gz" in there } }) }
        if (whole.any { (k, l) -> l.versions.size != got.getValue(k).versions.size }) seen.delete()
        return whole.filterValues { it.versions.isNotEmpty() }
    }
    fun packed(sum: String) = File(objects, "$sum.gz")

    /** Looks for what changed. Answers how many saves have a new version. hurry: leaves files alone that were written a moment ago; a game may be at it. */
    @Synchronized fun keep(hurry: Boolean = false, only: Set<String>? = null): Int {
        val before = lines()       // first: it may clear what was seen
        val was = HashMap(runCatching { JSONObject(seen.readText()).strings() }.getOrDefault(emptyMap()))
        val now = LinkedHashMap(before)
        var n = 0
        for (s in find()) {
            if (only != null && s.key !in only) continue
            val look = look(s)
            val old = now[s.key]
            if (old != null && was[s.key] == look || s.files.isEmpty()) continue
            if (hurry && s.files.any { System.currentTimeMillis() - it.second.lastModified() < 10_000 }) continue
            val v = try { pack(s) } catch (e: Exception) { Log.w("Saves", "a save couldn't be read: ${e.javaClass.simpleName}"); continue }
            if (look(s) != look) continue       // written to in the meantime: next time
            was[s.key] = look
            if (v.sum == old?.now?.sum) continue
            now[s.key] = Line(s.key, s.title, s.system.ifEmpty { old?.system.orEmpty() }, trim(listOf(v) + old?.versions.orEmpty().filter { it.sum != v.sum }), (listOf(v.sum) + old?.known.orEmpty()).distinct().take(KNOWN))
            n++
        }
        if (n > 0) write(now)
        write(seen, JSONObject(was as Map<*, *>))
        return n
    }
    private fun look(s: Save) = s.files.joinToString("|") { (r, f) -> "$r ${f.length()} ${f.lastModified()}" }

    private fun pack(s: Save): Version {
        val files = s.files.map { (rel, f) ->
            val sum = sum(f.inputStream())
            val to = packed(sum)
            if (!to.exists()) take(sum) { f.inputStream() }
            Piece(rel, sum, f.length(), f.lastModified())
        }.sortedBy { it.rel }
        return Version(files.maxOf { it.at }, if (files.size == 1 && files[0].rel.isEmpty()) files[0].sum else md5(files.joinToString("\n") { "${it.rel} ${it.sum}" }.encodeToByteArray()), files, s.files.any { full(it.second) })
    }

    /** Packs one file and counts it only when unpacking gives the same. */
    private fun take(sum: String, from: () -> InputStream) {
        objects.mkdirs()
        val tmp = File(objects, ".part")
        try {
            GZIPOutputStream(tmp.outputStream(), 1 shl 16).use { o -> from().use { it.copyTo(o, 1 shl 16) } }
            if (sum(GZIPInputStream(tmp.inputStream(), 1 shl 16)) != sum) throw IOException("copied badly")
            tmp.replace(packed(sum))
        } finally { tmp.delete() }
    }

    /** The newest ones, one of each of five days and four weeks before (a long evening must not push out yesterday), and the newest that has something in it: an emptied save never pushes out the last good one. */
    private fun trim(v: List<Version>): List<Version> {
        val stay = v.take(newest).toMutableSet()
        v.drop(newest).groupBy { it.at / DAY }.toSortedMap(reverseOrder()).values.take(5).forEach { stay += it.first() }
        v.drop(newest).groupBy { it.at / WEEK }.toSortedMap(reverseOrder()).values.take(4).forEach { stay += it.first() }
        v.firstOrNull { it.full }?.let { stay += it }
        return v.filter { it in stay }
    }
    /** Packed files that belong to no version any more go, after the list without them is safe. */
    private fun write(now: Map<String, Line>) {
        val o = JSONObject().also { o -> now.values.forEach { o.put(it.key, it.toJson()) } }
        write(list, o); write(copy, o)
        all = now
        if (File(objects, KEEP).exists()) return       // they couldn't be put aside
        val used = now.values.flatMap { l -> l.versions.flatMap { v -> v.files.map { it.sum + ".gz" } } }.toHashSet()
        objects.listFiles().orEmpty().filter { it.name !in used && !it.name.startsWith(".") }.forEach { it.delete() }
    }
    private fun write(f: File, o: JSONObject) { dir.mkdirs(); val tmp = File(f.path + ".part"); tmp.outputStream().use { it.write(o.toString().encodeToByteArray()); it.fd.sync() }; tmp.replace(f) }

    // ---- Beside another device ----

    /** there: the same save on another device, by its backup. */
    fun ahead(there: Line): Ahead {
        val here = lines()[there.key]
        return when {
            here != null && there.now.sum in here.known -> Ahead.NO
            place(there.key)?.exists() != true -> if (here == null) Ahead.MISSING else Ahead.THERE
            here == null -> Ahead.BOTH
            here.now.sum in there.known -> Ahead.THERE
            else -> Ahead.BOTH
        }
    }
    /** The person keeps what is here: from now on this device is the one that is ahead. */
    @Synchronized fun decline(there: Line) { lines()[there.key]?.let { l -> write(lines() + (l.key to l.copy(known = (listOf(l.now.sum) + there.known + l.known).distinct().take(KNOWN)))) } }

    /**
     * Puts a version where it belongs. What is there is in the list first, or nothing happens. open: the packed file by its checksum.
     * line: where the version comes from; also when that is this device.
     */
    @Synchronized fun restore(line: Line, v: Version, open: (String) -> InputStream = { packed(it).inputStream() }) {
        val to = place(line.key) ?: throw IOException("This save has no place on this device.")
        val files = v.files
        if (files.isEmpty() || files.any { p -> p.rel.startsWith("/") || p.rel.split('/').any { it == ".." } } || files.any { it.rel.isEmpty() } && files.size > 1) throw IOException("This version is damaged.")
        if (to.exists()) {
            keep(only = setOf(line.key))
            val s = find().firstOrNull { it.key == line.key }
            val safe = lines()[line.key]?.now
            if (s != null && s.files.isNotEmpty() && (safe == null || s.files.size != safe.files.size || s.files.any { (r, f) -> safe.files.none { it.rel == r && it.size == f.length() && it.sum == sum(f.inputStream()) } })) throw IOException("The save that is here couldn't be kept first. Is there enough space?")
        }
        val whole = files[0].rel.isEmpty()
        val tmp = File(to.parentFile, ".simu-${to.name}"); val old = File(to.parentFile, "${SavePlaces.OLD}${to.name}")
        tmp.deleteRecursively()
        try {
            for (p in files) {
                val f = if (whole) tmp else File(tmp, p.rel)
                f.parentFile!!.mkdirs()
                val md = MessageDigest.getInstance("MD5")
                DigestInputStream(GZIPInputStream(open(p.sum), 1 shl 16), md).use { i -> f.outputStream().use { o -> i.copyTo(o, 1 shl 16); o.fd.sync() } }
                if (hex(md) != p.sum) throw IOException("This version is damaged. Nothing was changed.")
                f.setLastModified(p.at)
            }
            if (whole) tmp.replace(to) else {
                // A folder can't be replaced in one step: the old one goes aside and comes back when this fails.
                if (to.exists() && !to.renameTo(old)) throw IOException("The save that is here couldn't be replaced.")
                if (!tmp.renameTo(to)) { old.renameTo(to); throw IOException("The save couldn't be put in its place.") }
                old.deleteRecursively()
            }
        } finally { tmp.deleteRecursively() }
        // Remembered with all the other device knew, so that both agree from now on.
        for (p in files) if (!packed(p.sum).exists()) take(p.sum) { GZIPInputStream(open(p.sum), 1 shl 16) }
        val l = lines()[line.key]
        write(lines() + (line.key to Line(line.key, line.title, line.system, trim(listOf(v) + l?.versions.orEmpty().filter { it.sum != v.sum }), (listOf(v.sum) + l?.known.orEmpty() + line.known).distinct().take(KNOWN))))
    }

    /** An older copy from before there was this list. Goes behind the versions there are. */
    @Synchronized fun add(key: String, title: String, system: String, at: Long, open: () -> InputStream) {
        val sum = open().use(::sum)
        val l = lines()[key]
        if (l != null && sum in l.known) return
        val size = open().use { i -> var n = 0L; val b = ByteArray(1 shl 16); while (true) { val r = i.read(b); if (r < 0) break; n += r }; n }
        take(sum, open)
        val v = Version(at, sum, listOf(Piece("", sum, size, at)))
        write(lines() + (key to Line(key, title, system, trim((l?.versions.orEmpty() + v).sortedByDescending { it.at }.let { x -> l?.now?.let { n -> listOf(n) + (x - n) } ?: x }), (l?.known.orEmpty() + sum).take(KNOWN))))
    }

    companion object {
        private const val KNOWN = 300
        private const val KEEP = ".keep"
        private const val DAY = 24 * 3600_000L
        private const val WEEK = 7 * DAY
        private fun hex(md: MessageDigest) = md.digest().joinToString("") { "%02x".format(it) }
        fun sum(i: InputStream): String { val md = MessageDigest.getInstance("MD5"); DigestInputStream(i, md).use { val b = ByteArray(1 shl 16); while (it.read(b) >= 0) Unit }; return hex(md) }
        /** More than one value: an empty file, or one of only 00 or FF, is no save. */
        fun something(f: File): Boolean = f.inputStream().buffered().use { i -> val a = i.read(); if (a < 0) return false; val b = ByteArray(1 shl 16); while (true) { val n = i.read(b); if (n < 0) break; for (k in 0 until n) if (b[k] != a.toByte()) return true }; false }
    }
}
