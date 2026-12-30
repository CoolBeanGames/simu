package com.simu.app

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import java.util.zip.Deflater
import java.util.zip.Inflater

/** Something about a disc image that can't be converted; the message is for the person. */
class DiscError(message: String) : IOException(message)

/** One track. size: bytes per frame in the file, start: where it begins there, gap: frames of pregap, stored: whether these are in the file (and in frames). */
data class Track(val type: String, val size: Int, val file: File, val start: Long, val frames: Int, val gap: Int = 0, val stored: Boolean = false, val swap: Boolean = false, val after: Int = 0)

/**
 * Writes disc images as CHD (version 5), the compressed format of MAME that RetroArch and PPSSPP read, like chdman's createcd and createdvd.
 * Only zlib is used, because Android has it built in. tools/chd.py checks the result with the real chdman.
 */
object Chd {
    private const val FRAME = 2352
    private const val STORED = 2448        // a frame plus 96 bytes of subcode
    private val SYNC = ByteArray(12) { if (it == 0 || it == 11) 0 else -1 }

    /** What can be converted. */
    val SOURCES = setOf("cue", "iso", "bin", "img")
    /** Systems whose games come on DVD (or UMD): one run of 2048-byte sectors instead of tracks. */
    private val DVD = mapOf("psp" to 2048, "ps2" to 4096)      // PPSSPP asks for the small hunks

    /** Reads the source, writes out (which must not exist) and checks it by reading everything back. step: 0 to 1. */
    fun convert(src: File, out: File, system: String, step: (Float) -> Unit = {}, stopped: () -> Boolean = { false }) {
        val hunk = DVD[system]
        val raw = src.extension.lowercase() != "cue" && isRaw(src)
        val dvd = hunk != null && src.extension.lowercase() != "cue" && !raw
        val tracks = if (dvd) emptyList() else if (src.extension.lowercase() == "cue") cue(src) else listOf(single(src, raw))
        if (dvd && (src.length() == 0L || src.length() % 2048 != 0L)) throw DiscError("“${src.name}” isn't a complete disc image.")
        try {
            if (dvd) Writer(out, hunk!!, 2048, src.length(), "zlib", listOf("DVD " to ""), step, stopped).run { Plain(src) }
            else {
                val frames = tracks.sumOf { it.frames.toLong() + pad(it.frames) }
                Writer(out, 8 * STORED, STORED, frames * STORED, "cdzl", tracks.mapIndexed { n, t -> "CHT2" to about(n + 1, t) }, step, stopped).run { Frames(tracks) }
            }
        } catch (e: Throwable) {
            out.delete()
            throw e
        }
    }

    private fun pad(frames: Int) = (4 - frames % 4) % 4
    private fun about(n: Int, t: Track) = "TRACK:$n TYPE:${t.type} SUBTYPE:NONE FRAMES:${t.frames} PREGAP:${t.gap} PGTYPE:${if (t.stored) "V${t.type}" else "MODE1"} PGSUB:NONE POSTGAP:${t.after}"

    /** Raw images start every frame with a sync pattern. */
    private fun isRaw(f: File): Boolean = f.length() >= FRAME && f.length() % FRAME == 0L && ByteArray(12).also { b -> f.inputStream().use { it.read(b) } }.contentEquals(SYNC)

    private fun single(f: File, raw: Boolean): Track {
        if (raw) {
            val mode = RandomAccessFile(f, "r").use { it.seek(15); it.read() }
            return Track(if (mode == 2) "MODE2_RAW" else "MODE1_RAW", FRAME, f, 0, (f.length() / FRAME).toInt())
        }
        if (f.length() == 0L || f.length() % 2048 != 0L) throw DiscError("“${f.name}” isn't a disc image Simu knows. If it has a .cue file, convert that one.")
        return Track("MODE1", 2048, f, 0, (f.length() / 2048).toInt())
    }

    /** The tracks of a cue sheet. */
    fun cue(sheet: File): List<Track> {
        class T(val type: String, val size: Int, val file: File, val swap: Boolean) { var zero = -1; var one = -1; var gap = 0; var after = 0 }
        val list = ArrayList<T>()
        var file: File? = null
        var swap = true
        for (line in sheet.readLines()) {
            val w = Regex("\"([^\"]*)\"|(\\S+)").findAll(line.trimStart('\uFEFF')).map { it.groupValues[1].ifEmpty { it.groupValues[2] } }.toList()
            fun time() = w.last().split(':').mapNotNull { it.toIntOrNull() }.let { if (it.size != 3) throw DiscError("“${sheet.name}” has a time Simu can't read.") else (it[0] * 60 + it[1]) * 75 + it[2] }
            when (w.firstOrNull()?.uppercase()) {
                "FILE" -> {
                    val kind = w.last().uppercase()
                    if (kind != "BINARY" && kind != "MOTOROLA") throw DiscError("“${sheet.name}” uses $kind audio files, which Simu can't convert.")
                    file = near(sheet, w[1])
                    if (!file.isFile) throw DiscError("“${w[1]}” is missing. It belongs to “${sheet.name}”.")
                    swap = kind == "BINARY"
                }
                "TRACK" -> {
                    val (type, size) = when (val m = w.getOrNull(2)?.uppercase()) {
                        "AUDIO" -> "AUDIO" to 2352
                        "MODE1/2048" -> "MODE1" to 2048
                        "MODE1/2352" -> "MODE1_RAW" to 2352
                        "MODE2/2336" -> "MODE2" to 2336
                        "MODE2/2352", "CDI/2352" -> "MODE2_RAW" to 2352
                        else -> throw DiscError("“${sheet.name}” has a track of a kind Simu can't convert ($m).")
                    }
                    list += T(type, size, file ?: throw DiscError("“${sheet.name}” names no file."), swap && type == "AUDIO")
                }
                "INDEX" -> list.lastOrNull()?.let { if (w.getOrNull(1)?.toIntOrNull() == 0) it.zero = time() else if (w.getOrNull(1)?.toIntOrNull() == 1) it.one = time() }
                "PREGAP" -> list.lastOrNull()?.gap = time()
                "POSTGAP" -> list.lastOrNull()?.after = time()
            }
        }
        if (list.isEmpty() || list.any { it.one < 0 }) throw DiscError("“${sheet.name}” has no complete track list.")
        return list.groupBy { it.file }.flatMap { (f, ts) ->
            var at = 0L
            ts.mapIndexed { n, t ->
                fun from(x: T) = if (x.zero >= 0) x.zero else x.one
                val first = if (n == 0) 0 else from(t)
                val frames = if (n < ts.lastIndex) from(ts[n + 1]) - first else ((f.length() - at) / t.size).toInt()
                if (frames <= 0) throw DiscError("“${f.name}” is shorter than “${sheet.name}” says.")
                val stored = t.one - first
                Track(t.type, t.size, f, at, frames, if (stored > 0) stored else t.gap, stored > 0, t.swap, t.after).also { at += frames.toLong() * t.size }
            }
        }
    }

    /** Sheets written on Windows don't care about upper and lower case. */
    private fun near(sheet: File, name: String): File {
        val f = File(sheet.absoluteFile.parentFile, name.replace('\\', '/'))
        return if (f.exists()) f else f.parentFile?.listFiles()?.firstOrNull { it.name.equals(f.name, true) } ?: f
    }

    // ---- Where the bytes come from ----

    private interface Source : AutoCloseable { fun fill(b: ByteArray, n: Int) }

    private class Plain(f: File) : Source {
        private val i = f.inputStream().buffered(1 shl 20)
        override fun fill(b: ByteArray, n: Int) { if (i.readFully(b, 0, n) < n) throw EOFException() }
        override fun close() = i.close()
    }

    /** All tracks as frames of one size, each track filled up to a multiple of 4 frames. */
    private class Frames(private val tracks: List<Track>) : Source {
        private var n = -1
        private var left = 0
        private var fill = 0
        private var i: java.io.InputStream? = null
        override fun fill(b: ByteArray, n: Int) { b.fill(0, 0, n); for (at in 0 until n step STORED) frame(b, at) }
        private fun frame(b: ByteArray, at: Int) {
            if (left == 0 && fill > 0) { fill--; return }
            if (left == 0) {
                val t = tracks[++n]
                i?.close()
                i = java.io.FileInputStream(t.file).also { it.channel.position(t.start) }.buffered(1 shl 20)
                left = t.frames; fill = pad(t.frames)
            }
            val t = tracks[n]
            if (i!!.readFully(b, at, t.size) < t.size) throw EOFException()
            if (t.swap) for (k in at until at + FRAME step 2) { val x = b[k]; b[k] = b[k + 1]; b[k + 1] = x }      // CHD keeps audio with the high byte first
            left--
        }
        override fun close() { i?.close() }
    }

    private fun java.io.InputStream.readFully(b: ByteArray, off: Int, n: Int): Int { var got = 0; while (got < n) { val r = read(b, off + got, n - got); if (r < 0) break; got += r }; return got }

    // ---- The file ----

    private class Hunk(val type: Int, val data: ByteArray, val size: Int, val crc: Int)

    private class Writer(val out: File, val hunk: Int, val unit: Int, val total: Long, val codec: String, val notes: List<Pair<String, String>>, val step: (Float) -> Unit, val stopped: () -> Boolean) {
        private val count = ((total + hunk - 1) / hunk).toInt()
        private val sizes = IntArray(count)
        private val crcs = ShortArray(count)
        private val types = ByteArray(count)
        private val threads = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 6)

        fun run(open: () -> Source) {
            val pool = Executors.newFixedThreadPool(threads)
            try {
                val sha = MessageDigest.getInstance("SHA-1")
                RandomAccessFile(out, "rw").use { f ->
                    val notesAt = 124L
                    val hashes = ArrayList<ByteArray>()
                    f.seek(notesAt)
                    notes.forEachIndexed { n, (tag, text) ->
                        val data = text.encodeToByteArray() + 0
                        f.writeBytes(tag); f.writeInt((1 shl 24) or data.size)
                        f.writeLong(if (n < notes.lastIndex) f.filePointer + 8 + data.size else 0L)
                        f.write(data)
                        hashes += tag.encodeToByteArray() + MessageDigest.getInstance("SHA-1").digest(data)
                    }
                    val dataAt = f.filePointer
                    open().use { src -> batches(pool, { n, b, len -> src.fill(b, len); sha.update(b, 0, len); if (len < hunk) b.fill(0, len, hunk) }, ::pack) { n, h ->
                        types[n] = h.type.toByte(); sizes[n] = h.size; crcs[n] = h.crc.toShort()
                        f.write(h.data, 0, h.size)
                    } }
                    val mapAt = f.filePointer
                    f.write(map(dataAt))
                    val raw = sha.digest()
                    val all = MessageDigest.getInstance("SHA-1").apply { update(raw); hashes.sortedWith { a, b -> compare(a, b) }.forEach(::update) }.digest()
                    f.seek(0)
                    f.writeBytes("MComprHD"); f.writeInt(124); f.writeInt(5)
                    f.writeBytes(codec); repeat(3) { f.writeInt(0) }
                    f.writeLong(total); f.writeLong(mapAt); f.writeLong(notesAt); f.writeInt(hunk); f.writeInt(unit)
                    f.write(raw); f.write(all); f.write(ByteArray(20))
                    f.fd.sync()
                    check(pool, f, dataAt, raw)
                }
            } finally {
                pool.shutdownNow()
            }
        }

        private var done = 0L
        /** Runs all hunks through work on several threads, a few at a time, and hands them on in order. */
        private fun <R> batches(pool: java.util.concurrent.ExecutorService, read: (Int, ByteArray, Int) -> Unit, work: (Int, ByteArray) -> R, then: (Int, R) -> Unit) {
            val per = maxOf(1, 262_144 / hunk)      // hunks per job
            val room = Array(threads * 2 * per) { ByteArray(hunk) }
            var n = 0
            while (n < count) {
                if (stopped()) throw CancellationException()
                val size = minOf(room.size, count - n)
                for (k in 0 until size) read(n + k, room[k], minOf(hunk.toLong(), total - (n + k).toLong() * hunk).toInt())
                val first = n
                val jobs = (0 until size step per).map { from -> pool.submit(Callable { (from until minOf(from + per, size)).map { work(first + it, room[it]) } }) }
                var k = n
                for (j in jobs) for (r in try { j.get() } catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e }) then(k++, r)
                n += size; done += size
                step(done / (count * 2f))
            }
        }

        private fun pack(n: Int, b: ByteArray): Hunk {
            val crc = crc16(b, hunk)
            val out = ByteArray(hunk + 1024)
            val size = if (codec == "zlib") deflate(b, 0, hunk, out, 0) else packCd(b, out)
            return if (size in 1 until hunk) Hunk(0, out, size, crc) else Hunk(4, b.copyOf(hunk), hunk, crc)
        }

        /** Frame data and subcode are packed apart. What can be worked out again (sync and error correction) is left out. */
        private fun packCd(b: ByteArray, out: ByteArray): Int {
            val frames = hunk / STORED
            val head = (frames + 7) / 8 + if (hunk < 65536) 2 else 3
            val data = ByteArray(frames * FRAME); val sub = ByteArray(frames * 96)
            for (k in 0 until frames) {
                System.arraycopy(b, k * STORED, data, k * FRAME, FRAME); System.arraycopy(b, k * STORED + FRAME, sub, k * 96, 96)
                val at = k * FRAME
                if ((0 until 12).all { data[at + it] == SYNC[it] } && Ecc.matches(data, at)) {
                    out[k / 8] = (out[k / 8].toInt() or (1 shl (k % 8))).toByte()
                    data.fill(0, at, at + 12); data.fill(0, at + Ecc.P, at + FRAME)
                }
            }
            val size = deflate(data, 0, data.size, out, head)
            if (size == 0) return 0
            for (k in 0 until head - frames / 8 - (if (frames % 8 > 0) 1 else 0)) out[head - 1 - k] = (size shr (8 * k)).toByte()
            val rest = deflate(sub, 0, sub.size, out, head + size)
            return if (rest == 0) 0 else head + size + rest
        }

        private val deflaters = ThreadLocal.withInitial { Deflater(Deflater.BEST_COMPRESSION, true) }
        /** 0 when it doesn't fit. */
        private fun deflate(b: ByteArray, off: Int, n: Int, out: ByteArray, at: Int): Int {
            val d = deflaters.get()!!
            d.reset(); d.setInput(b, off, n); d.finish()
            var size = 0
            while (!d.finished()) { val k = d.deflate(out, at + size, out.size - at - size); if (k == 0) return 0; size += k }
            return size
        }

        /** Where every hunk is. The reader expects Huffman codes for the types; 16 codes of 4 bits each are simply the types themselves. */
        private fun map(dataAt: Long): ByteArray {
            var crc = 0xFFFF
            var at = dataAt
            val e = ByteArray(12)
            for (n in 0 until count) {
                e[0] = types[n]
                for (k in 0..2) e[1 + k] = (sizes[n] shr (16 - 8 * k)).toByte()
                for (k in 0..5) e[4 + k] = (at shr (40 - 8 * k)).toByte()
                e[10] = (crcs[n].toInt() shr 8).toByte(); e[11] = crcs[n].toByte()
                crc = crc16(e, 12, crc)
                at += sizes[n]
            }
            val lengthBits = 32 - Integer.numberOfLeadingZeros((0 until count).maxOf { if (types[it].toInt() == 0) sizes[it] else 0 })
            val bits = Bits()
            repeat(16) { bits.put(4, 4) }
            for (t in types) bits.put(t.toInt(), 4)
            for (n in 0 until count) { if (types[n].toInt() == 0) bits.put(sizes[n], lengthBits); bits.put(crcs[n].toInt() and 0xFFFF, 16) }
            val body = bits.done()
            return ByteArrayOutputStream().also { o -> java.io.DataOutputStream(o).run {
                writeInt(body.size); writeShort((dataAt shr 32).toInt()); writeInt(dataAt.toInt()); writeShort(crc); writeByte(lengthBits); writeByte(0); writeByte(0); writeByte(0); write(body)
            } }.toByteArray()
        }

        /** Reads the finished file back from the storage and compares it with what went in. */
        private fun check(pool: java.util.concurrent.ExecutorService, f: RandomAccessFile, dataAt: Long, want: ByteArray) {
            val sha = MessageDigest.getInstance("SHA-1")
            f.seek(dataAt)
            val packed = HashMap<Int, ByteArray>()
            batches(pool, { n, _, _ -> val b = ByteArray(sizes[n]); f.readFully(b); synchronized(packed) { packed[n] = b } }, { n, b -> unpack(n, synchronized(packed) { packed.remove(n)!! }, b); b }) { n, b -> sha.update(b, 0, minOf(hunk.toLong(), total - n.toLong() * hunk).toInt()) }
            if (!sha.digest().contentEquals(want)) throw DiscError("The finished file didn't match the original, so it was thrown away.")
        }

        private fun unpack(n: Int, p: ByteArray, b: ByteArray) {
            if (types[n].toInt() == 4) { System.arraycopy(p, 0, b, 0, hunk); return }
            if (codec == "zlib") { inflate(p, 0, p.size, b, hunk); return }
            val frames = hunk / STORED
            val flags = (frames + 7) / 8
            val head = flags + if (hunk < 65536) 2 else 3
            val size = (flags until head).fold(0) { x, k -> (x shl 8) or (p[k].toInt() and 255) }
            val data = ByteArray(frames * FRAME); val sub = ByteArray(frames * 96)
            inflate(p, head, size, data, data.size); inflate(p, head + size, p.size - head - size, sub, sub.size)
            for (k in 0 until frames) {
                val at = k * FRAME
                if (p[k / 8].toInt() and (1 shl (k % 8)) != 0) { System.arraycopy(SYNC, 0, data, at, 12); Ecc.write(data, at) }
                System.arraycopy(data, at, b, k * STORED, FRAME); System.arraycopy(sub, k * 96, b, k * STORED + FRAME, 96)
            }
        }

        private fun inflate(p: ByteArray, off: Int, n: Int, out: ByteArray, size: Int) {
            val i = Inflater(true)
            try {
                i.setInput(p, off, n)
                var got = 0
                while (got < size) { val k = i.inflate(out, got, size - got); if (k == 0) throw DiscError("The finished file couldn't be read back, so it was thrown away."); got += k }
            } catch (e: java.util.zip.DataFormatException) {
                throw DiscError("The finished file couldn't be read back, so it was thrown away.")
            } finally { i.end() }
        }
    }

    private fun compare(a: ByteArray, b: ByteArray): Int { for (k in a.indices) (a[k].toInt() and 255).compareTo(b[k].toInt() and 255).let { if (it != 0) return it }; return 0 }

    private class Bits {
        private val out = ByteArrayOutputStream()
        private var hold = 0L
        private var have = 0
        fun put(v: Int, n: Int) { hold = (hold shl n) or v.toLong(); have += n; while (have >= 8) { have -= 8; out.write((hold shr have).toInt()) }; hold = hold and ((1L shl have) - 1) }
        fun done(): ByteArray { if (have > 0) put(0, 8 - have); return out.toByteArray() }
    }

    private val CRC = IntArray(256) { n -> var c = n shl 8; repeat(8) { c = if (c and 0x8000 != 0) (c shl 1) xor 0x1021 else c shl 1 }; c and 0xFFFF }
    private fun crc16(b: ByteArray, n: Int, start: Int = 0xFFFF): Int { var c = start; for (k in 0 until n) c = ((c shl 8) and 0xFFFF) xor CRC[(c shr 8) xor (b[k].toInt() and 255)]; return c }

    /** The two layers of error correction at the end of a data sector (ECMA-130). */
    private object Ecc {
        const val P = 2076
        private const val Q = 2248
        private val F = IntArray(256) { (it shl 1) xor (if (it and 0x80 != 0) 0x11D else 0) }
        private val B = IntArray(256).also { b -> for (i in 0..255) b[i xor F[i]] = i }

        private inline fun each(s: ByteArray, at: Int, major: Int, minor: Int, mult: Int, inc: Int, to: Int, use: (Int, Int) -> Unit) {
            val size = major * minor
            for (m in 0 until major) {
                var i = (m shr 1) * mult + (m and 1)
                var x = 0; var y = 0
                for (k in 0 until minor) {
                    val v = s[at + 12 + i].toInt() and 255
                    i += inc; if (i >= size) i -= size
                    x = F[x xor v]; y = y xor v
                }
                x = B[F[x] xor y]
                use(at + to + m, x); use(at + to + m + major, x xor y)
            }
        }
        fun write(s: ByteArray, at: Int) { each(s, at, 86, 24, 2, 86, P) { i, v -> s[i] = v.toByte() }; each(s, at, 52, 43, 86, 88, Q) { i, v -> s[i] = v.toByte() } }
        fun matches(s: ByteArray, at: Int): Boolean {
            each(s, at, 86, 24, 2, 86, P) { i, v -> if (s[i] != v.toByte()) return false }
            each(s, at, 52, 43, 86, 88, Q) { i, v -> if (s[i] != v.toByte()) return false }
            return true
        }
        /** For tests: a correct data sector. */
        fun fix(s: ByteArray, at: Int) = write(s, at)
    }
    internal fun fixSector(s: ByteArray) = Ecc.fix(s, 0)
}
