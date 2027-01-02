package com.simu.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Environment
import android.util.Log
import com.github.luben.zstd.ZstdInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.Deflater
import java.util.zip.Inflater

/** What came over: saves, save states (which slots of which game), those left alone because RetroArch's are newer, and what didn't work. */
data class PspMove(val saves: Int = 0, val states: List<Pair<Game, Int>> = emptyList(), val kept: Int = 0, val replaced: Int = 0, val problems: List<String> = emptyList())

/**
 * Brings the saves and save states of the PPSSPP app to RetroArch's PPSSPP core. Both are PPSSPP, so a save is the same folder at another place, and a
 * save state the same data in another wrapping. The app's files are only read; what RetroArch had under the same name goes to a backup folder.
 */
class PspSaves(private val ctx: Context, private val store: Store, private val retro: RetroFiles) {
    private val record = File(ctx.filesDir, "psp-states.json")
    private val _work = MutableStateFlow<Work?>(null)
    val work: StateFlow<Work?> = _work
    private var job: Job? = null
    fun stop() { job?.cancel() }

    /** from: the folders to look in, null for everywhere. done hears what came over, null when there was no folder of PPSSPP; or what went wrong. Nothing when it was stopped. */
    @Synchronized fun bring(from: List<File>?, done: (PspMove?, String?) -> Unit) {
        if (_work.value != null) return
        _work.value = Work(TITLE, "Looking for the folder of PPSSPP", 0f)
        job = store.scope.launch {
            var why: String? = null
            val move = try {
                val games = store.library.value.bySystem["psp"].orEmpty()
                val config = runCatching { retro.config.readLines() }.getOrDefault(emptyList())
                @Suppress("DEPRECATION") val to = Target(config, File(Environment.getExternalStorageDirectory(), "RetroArch"))
                val own = to.saves(games.firstOrNull()).path.lowercase()
                val found = folders(from ?: storages(ctx)).filter { it.path.lowercase() != "$own/psp" }
                if (found.isEmpty()) null else Mover(to, games, record) { d, p -> ensureActive(); _work.value = Work(TITLE, d, p) }.run(found)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("PspSaves", e)
                why = (e as? DiscError)?.message ?: "Your PSP saves couldn't be copied. Nothing was lost: the originals are where they were."
                null
            } finally { _work.value = null }
            done(move, why)
        }
    }

    /** Where the PPSSPP core keeps things, by RetroArch's settings (runloop_path_set_redirect). */
    class Target(private val config: List<String>, val home: File) {
        private fun on(k: String, default: Boolean) = RetroFiles.read(config, k).ifEmpty { "$default" } == "true"
        private fun place(kind: String, folder: String, g: Game?): File {
            val near = g?.file?.parentFile
            var d = RetroFiles.read(config, "${kind}_directory").takeIf { it.startsWith("/") }?.let(::File) ?: File(home, folder)
            if (near != null && on("${kind}s_in_content_dir", false)) d = near
            if (near != null && on("sort_${kind}s_by_content_enable", false)) d = File(d, near.name)
            return if (on("sort_${kind}s_enable", true)) File(d, "PPSSPP") else d
        }
        /** The core's memory stick. */
        fun saves(g: Game?) = place("savefile", "saves", g)
        fun state(g: Game, slot: Int) = File(place("savestate", "states", g), "${g.stem}.state${if (slot == 0) "" else "$slot"}")
        val backup = File(home, "simu-backup/psp ${SimpleDateFormat("yyyy-MM-dd HH-mm-ss", Locale.ROOT).format(Date())}")
    }

    /** One run. step is told what is happening, and stops it by throwing. */
    class Mover(private val to: Target, private val games: List<Game>, private val record: File, private val step: (String, Float) -> Unit) {
        private var kept = 0; private var replaced = 0
        private val problems = ArrayList<String>()

        fun run(from: List<File>): PspMove {
            // The same save in two places: the newer one.
            val saves = from.flatMap { File(it, "SAVEDATA").listFiles().orEmpty().filter { d -> d.isDirectory && newest(d) > 0 } }
                .groupBy { it.name.uppercase() }.values.map { it.maxBy(::newest) }.sortedBy { it.name }
            val states = from.flatMap { File(it, "PPSSPP_STATE").listFiles().orEmpty().toList() }.filter { STATE.matches(it.name) && it.isFile && it.length() > HEAD }.sortedBy { it.name }
            val home = to.saves(games.firstOrNull())
            val goes = saves.filter { s -> File(home, "PSP/SAVEDATA/${s.name}").let { t -> (newest(t) + SLACK < newest(s)).also { if (!it && !same(s, t)) kept++ } } }
            val all = goes.sumOf(::size).coerceAtLeast(1)
            home.mkdirs()
            if (home.usableSpace < all + states.sumOf { it.length() } * 2 + SPARE) throw DiscError("There isn't enough space for your PSP saves. They need ${size(all + states.sumOf { it.length() } * 2)}.")
            var sum = 0L
            for (s in goes) { save(s, home) { n -> sum += n; step("${s.name} · ${sum / 1_000_000} of ${all / 1_000_000} MB", sum.toFloat() / all) } }
            val brought = if (states.isEmpty()) emptyList() else states(states)
            return PspMove(goes.size, brought, kept, replaced, problems)
        }

        private fun save(s: File, home: File, copied: (Int) -> Unit) {
            val psp = File(home, "PSP")
            val part = File(psp, "simu.part")
            val target = File(psp, "SAVEDATA/${s.name}")
            part.deleteRecursively()
            try {
                for (f in s.walkTopDown().filter { it.isFile }) {
                    val t = File(part, f.relativeTo(s).path)
                    t.parentFile!!.mkdirs()
                    f.inputStream().use { i -> t.outputStream().use { o -> val b = ByteArray(1 shl 18); while (true) { val n = i.read(b); if (n < 0) break; o.write(b, 0, n); copied(n) } } }
                    if (t.length() != f.length()) throw IOException("${f.name} was cut off")
                    t.setLastModified(f.lastModified())
                }
                target.parentFile!!.mkdirs()
                put(part, target, "SAVEDATA/${s.name}")
            } finally { part.deleteRecursively() }
        }

        /** part becomes target. What was there goes to the backup first, and comes back when that fails. */
        private fun put(part: File, target: File, name: String) {
            val old = File(to.backup, name)
            val had = target.exists()
            if (had) { move(target, old); replaced++ }
            if (!part.renameTo(target)) { if (had) move(old, target); throw IOException("rename ${target.path}") }
        }
        private fun move(a: File, b: File) {
            b.parentFile!!.mkdirs()
            if (a.renameTo(b)) return
            if (!a.copyRecursively(b) || size(a) != size(b)) throw IOException("backup of ${a.path}")
            a.deleteRecursively()
        }

        private fun states(list: List<File>): List<Pair<Game, Int>> {
            step("Looking which games they belong to", 1f)
            val byDisc = HashMap<String, Game>()
            for (g in games) Psp.discId(g.file)?.let { byDisc.putIfAbsent(it, g) }
            val done = runCatching { JSONObject(record.readText()) }.getOrDefault(JSONObject())
            val out = ArrayList<Pair<Game, Int>>()
            for ((n, f) in list.withIndex()) {
                val (disc, number) = STATE.find(f.name)!!.destructured
                val key = "${f.path} ${f.length()} ${f.lastModified()}"
                if (done.has(key) && File(done.getString(key)).exists()) { picture(f, File(done.getString(key))); continue }
                val title = Psp.stateTitle(f)
                val g = byDisc[disc] ?: games.firstOrNull { title.isNotEmpty() && matchKey(it.title) == matchKey(title) }
                if (g == null) { problems += "The game of the save state “${title.ifEmpty { disc }}” isn't in your psp folder."; continue }
                step("Save state ${n + 1} of ${list.size} · ${g.title}", n.toFloat() / list.size)
                var slot = number.toInt()
                // One made in RetroArch since is not touched: the next free slot then.
                if (to.state(g, slot).let { it.exists() && it.lastModified() > f.lastModified() }) slot = generateSequence(slot) { it + 1 }.first { !to.state(g, it).exists() }
                val target = to.state(g, slot)
                val part = File(target.path + ".part")
                try {
                    target.parentFile!!.mkdirs()
                    Psp.state(f, part) { step("Save state ${n + 1} of ${list.size} · ${g.title}", (n + it) / list.size) }
                    part.setLastModified(f.lastModified())
                    put(part, target, "states/${target.name}")
                    val shot = File(target.path + ".png")
                    if (shot.exists()) move(shot, File(to.backup, "states/${shot.name}"))
                    record.writeText(done.put(key, target.path).toString())
                    picture(f, target)
                    out += g to slot
                } catch (e: IOException) {
                    Log.w("PspSaves", e)
                    problems += "A save state of ${g.title} (slot $number) couldn't be read."
                } finally { part.delete() }
            }
            return out
        }

        /** PPSSPP keeps a picture beside each state too. Only for a state that is still the one that came over. */
        private fun picture(from: File, state: File) {
            val own = File(from.path.removeSuffix("ppst") + "jpg"); val shot = File(state.path + ".png")
            if (shot.exists() || !own.exists() || kotlin.math.abs(state.lastModified() - from.lastModified()) > SLACK) return
            runCatching {
                val b = BitmapFactory.decodeFile(own.path) ?: return
                val part = File(shot.path + ".part")
                if (!part.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } || !part.renameTo(shot)) part.delete()
                shot.setLastModified(state.lastModified())
            }.onFailure { Log.w("PspSaves", it) }
        }

        private fun newest(d: File) = d.walkTopDown().filter { it.isFile }.maxOfOrNull { it.lastModified() } ?: 0L
        private fun size(d: File) = d.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        private fun same(a: File, b: File) = kotlin.math.abs(newest(a) - newest(b)) <= SLACK && size(a) == size(b)
    }

    companion object {
        const val TITLE = "Bringing your PSP saves"
        /** Set once they came over by themselves. */
        const val DONE = "psp.saves"
        /** Memory cards count time in steps of two seconds. */
        private const val SLACK = 2000L
        private const val SPARE = 100_000_000L
        private const val HEAD = Psp.HEAD
        /** Disc, version, slot. Not PPSSPP's undo files. */
        private val STATE = Regex("^([A-Z0-9]{9})_[^_]+_(\\d{1,3})\\.ppst$")

        /** The folders named PSP, or what the person called theirs: known by what is in them. Up to three levels deep, RetroArch's own left out. */
        fun folders(roots: List<File>): List<File> {
            val out = LinkedHashMap<String, File>()
            fun look(d: File) { for (x in listOf(d, File(d, "PSP"))) if (File(x, "SAVEDATA").isDirectory || File(x, "PPSSPP_STATE").isDirectory) out.putIfAbsent(x.path.lowercase(), x) }
            fun inside(d: File) = d.listFiles { f -> !f.name.startsWith(".") && f.name.lowercase() !in setOf("android", "retroarch") && f.isDirectory }.orEmpty()
            for (r in roots) { look(r); for (a in inside(r)) { look(a); inside(a).forEach(::look) } }
            return out.values.toList()
        }
    }
}

/** PSP discs and PPSSPP's save states. */
object Psp {
    /** Revision, compression, size, size unpacked, version (32), title (128). Core/SaveState and Common/Serialize in PPSSPP. */
    const val HEAD = 176
    private const val CHUNK = 131072

    private fun le(b: ByteArray) = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)

    fun stateTitle(f: File): String = runCatching { DataInputStream(f.inputStream()).use { val b = ByteArray(HEAD); it.readFully(b); String(b, 48, 128, Charsets.UTF_8).substringBefore('\u0000') } }.getOrDefault("")

    /** A .ppst as RetroArch writes states: the same data, packed in its own way (rzip_stream.c). */
    fun state(from: File, to: File, step: (Float) -> Unit = {}) {
        from.inputStream().buffered(1 shl 16).use { raw ->
            val h = ByteArray(HEAD)
            DataInputStream(raw).readFully(h)
            val b = le(h)
            if (b.getInt(0) < 5) throw IOException("an old kind of state")
            val packed = b.getInt(4)
            val size = (if (packed == 0) b.getInt(8) else b.getInt(12)).toLong() and 0xFFFFFFFFL
            if (from.length() - HEAD != b.getInt(8).toLong() and 0xFFFFFFFFL || size !in 1..0x10000000L) throw IOException("cut off")
            val src = when (packed) { 0 -> raw; 2 -> ZstdInputStream(raw); else -> throw IOException("packed in a way Simu doesn't know: $packed") }
            to.outputStream().buffered(1 shl 16).use { out ->
                out.write(le(ByteArray(20)).put("#RZIPv".encodeToByteArray()).put(1).put('#'.code.toByte()).putInt(CHUNK).putLong(size).array())
                val d = Deflater(6)
                try {
                    val block = ByteArray(CHUNK); val z = ByteArray(CHUNK * 2)
                    var left = size
                    while (left > 0) {
                        val want = minOf(left, CHUNK.toLong()).toInt()
                        var got = 0
                        while (got < want) { val n = src.read(block, got, want - got); if (n < 0) throw EOFException(); got += n }
                        if (left == size && !String(block, 0, 9, Charsets.ISO_8859_1).equals("SaveStart")) throw IOException("not a save state")
                        d.reset(); d.setInput(block, 0, want); d.finish()
                        val n = d.deflate(z)
                        out.write(le(ByteArray(4)).putInt(n).array()); out.write(z, 0, n)
                        left -= want
                        step(1 - left.toFloat() / size)
                    }
                    if (src.read() >= 0) throw IOException("longer than it says")
                } finally { d.end() }
            }
        }
    }

    /** "ULUS10567", from the disc's PARAM.SFO; null when it can't be read (such as a CHD). */
    fun discId(f: File): String? = runCatching {
        RandomAccessFile(f, "r").use { r ->
            fun file(at: Long, n: Int) = ByteArray(n).also { r.seek(at); r.readFully(it) }
            when (f.extension.lowercase()) {
                "iso" -> sfo(disc { at, n -> file(at, n) })
                "cso" -> {
                    val h = le(file(0, 24))
                    if (h.getInt(0) != 0x4F534943 || h.get(20) > 1) return@use null
                    val block = h.getInt(16); val shift = h.get(21).toInt()
                    if (block !in 512..(1 shl 20)) return@use null
                    fun unpack(n: Long): ByteArray {
                        val i = le(file(24 + n * 4, 8)); val a = i.getInt(0); val e = i.getInt(4)
                        fun pos(x: Int) = (x.toLong() and 0x7FFFFFFF) shl shift
                        if (a < 0) return file(pos(a), block)
                        val out = ByteArray(block)
                        Inflater(true).run { setInput(file(pos(a), (pos(e) - pos(a)).toInt().coerceIn(1, block * 2))); inflate(out); end() }
                        return out
                    }
                    sfo(disc { at, n -> ByteArray(n).also { o -> var k = 0; while (k < n) { val p = at + k; val b = unpack(p / block); val off = (p % block).toInt(); val m = minOf(n - k, block - off); b.copyInto(o, k, off, off + m); k += m } } })
                }
                "pbp" -> { val h = le(file(0, 16)); if (h.getInt(0) != 0x50425000) null else sfo(file(h.getInt(8).toLong(), (h.getInt(12) - h.getInt(8)).coerceIn(20, 65536))) }
                else -> null
            }
        }
    }.getOrNull()?.replace("-", "")?.takeIf { it.length == 9 }

    /** PSP_GAME/PARAM.SFO of an ISO 9660 disc. */
    private fun disc(read: (Long, Int) -> ByteArray): ByteArray {
        fun find(dir: Pair<Int, Int>, name: String): Pair<Int, Int> {
            val b = read(dir.first * 2048L, dir.second.coerceIn(0, 1 shl 20)); val x = le(b)
            var o = 0
            while (o + 33 < b.size) {
                val n = b[o].toInt() and 255
                if (n == 0) { o = (o / 2048 + 1) * 2048; continue }
                if (String(b, o + 33, b[o + 32].toInt() and 255, Charsets.ISO_8859_1).substringBefore(';').equals(name, true)) return x.getInt(o + 2) to x.getInt(o + 10)
                o += n
            }
            throw IOException(name)
        }
        val top = le(read(16 * 2048L, 2048))
        val f = find(find(top.getInt(156 + 2) to top.getInt(156 + 10), "PSP_GAME"), "PARAM.SFO")
        return read(f.first * 2048L, f.second.coerceIn(20, 65536))
    }

    /** What the game calls its save, from the PARAM.SFO in the save's folder. */
    fun saveTitle(folder: File): String? = runCatching { File(folder, "PARAM.SFO").takeIf { it.length() in 20..65536 }?.readBytes()?.let { sfo(it, "TITLE") } }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }

    private fun sfo(b: ByteArray, key: String = "DISC_ID"): String? {
        val x = le(b)
        if (x.getInt(0) != 0x46535000) return null
        fun text(o: Int) = String(b, o, b.size - o, Charsets.UTF_8).substringBefore('\u0000')
        return (0 until x.getInt(16)).map { 20 + it * 16 }.firstOrNull { text(x.getInt(8) + x.getShort(it)) == key }?.let { text(x.getInt(12) + x.getInt(it + 12)) }
    }
}
