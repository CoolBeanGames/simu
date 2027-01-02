package com.simu.app

import android.graphics.Bitmap
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.Charset
import java.text.Normalizer
import java.time.LocalDateTime
import java.time.ZoneOffset

/** A save on a memory card. code is its name on the card, which begins with the number of the disc. at is 0 where the card knows no dates (PS1). */
class CardSave(val title: String, val code: String, val size: Long, val at: Long = 0, val icon: Bitmap? = null)

/** What is on a card. problem: why it can't be read, or what is odd about it. blank: no game has formatted it yet. */
class CardContent(val saves: List<CardSave> = emptyList(), val free: Long = 0, val problem: String? = null, val blank: Boolean = false) { val good get() = problem == null }

private val SJIS = Charset.forName("Shift_JIS")
/** Titles are in Shift-JIS, and Latin letters in them are the wide ones. */
private fun title(b: ByteArray, at: Int, n: Int) = clean(String(b.copyOfRange(at, at + n).let { x -> x.copyOf(x.indexOf(0).let { if (it < 0) n else it }) }, SJIS))
private fun clean(s: String) = Normalizer.normalize(s, Normalizer.Form.NFKC).map { if (it.isISOControl() || it == '\uFFFD') ' ' else it }.joinToString("").replace(Regex("\\s+"), " ").trim()
private fun ByteArray.u8(at: Int) = this[at].toInt() and 255
private fun ByteArray.u16(at: Int) = u8(at) or (u8(at + 1) shl 8)
private fun ByteArray.u32(at: Int) = (u16(at).toLong()) or (u16(at + 2).toLong() shl 16)

/** PlayStation 1: 128 KB as they come from the card, what .mcr, .mcd and RetroArch's .srm are. 16 blocks of 8 KB; the first is the directory. */
object Ps1Card {
    const val SIZE = 128 * 1024
    private const val BLOCK = 8192
    private const val FRAME = 128

    fun read(b: ByteArray): CardContent {
        if (b.size != SIZE) return CardContent(problem = "It has ${b.size} bytes instead of $SIZE.")
        if (b.all { it == 0.toByte() } || b.all { it == (-1).toByte() }) return CardContent(free = 15L * BLOCK, blank = true)
        if (b[0] != 'M'.code.toByte() || b[1] != 'C'.code.toByte()) return CardContent(problem = "It isn't a PlayStation card, or its beginning is damaged.")
        var damaged = 0
        val used = HashSet<Int>()
        val saves = ArrayList<CardSave>()
        fun entry(n: Int) = n * FRAME
        fun sound(n: Int) = (0 until FRAME - 1).fold(0) { x, i -> x xor b.u8(entry(n) + i) } == b.u8(entry(n) + FRAME - 1)
        for (n in 1..15) {
            if (b.u8(entry(n)) != 0x51) continue
            if (!sound(n)) { damaged++; used += n; continue }
            // The chain of its blocks. One that runs in a circle or out of the card is damaged, but what is known is still shown.
            val chain = ArrayList<Int>()
            var at = n
            while (at in 1..15 && at !in chain && at !in used) { chain += at; val next = b.u16(entry(at) + 8); at = if (next == 0xFFFF) 0 else if (next < 15) next + 1 else -1 }
            if (at != 0) damaged++
            used += chain
            val code = String(b, entry(n) + 10, 20, Charsets.ISO_8859_1).substringBefore('\u0000').filter { it in ' '..'~' }
            val start = n * BLOCK
            val named = b[start] == 'S'.code.toByte() && b[start + 1] == 'C'.code.toByte()
            if (!named) damaged++
            saves += CardSave((if (named) title(b, start + 4, 64) else "").ifEmpty { code.ifEmpty { "A save without a name" } }, code, chain.size.toLong() * BLOCK, icon = if (named) runCatching { icon(b, start) }.getOrNull() else null)
        }
        val open = (1..15).count { it !in used && b.u8(entry(it)) and 0xF0 == 0xA0 }
        return CardContent(saves, open.toLong() * BLOCK, if (damaged > 0) "Part of this card is damaged." else null)
    }

    /** 16 by 16 pixels of 16 colors: the first picture of its animation. */
    private fun icon(b: ByteArray, start: Int): Bitmap {
        fun color(c: Int): Int {
            if (c == 0) return 0
            fun part(s: Int) = (c.shr(s) and 31) * 255 / 31
            return (0xFF shl 24) or (part(0) shl 16) or (part(5) shl 8) or part(10)
        }
        val colors = IntArray(16) { color(b.u16(start + 0x60 + it * 2)) }
        val px = IntArray(256) { val two = b.u8(start + FRAME + it / 2); colors[if (it % 2 == 0) (two and 15) else (two shr 4)] }
        // Made bigger here, so that it stays sharp.
        return Bitmap.createScaledBitmap(Bitmap.createBitmap(px, 16, 16, Bitmap.Config.ARGB_8888), 96, 96, false)
    }

    /** An empty formatted card, the way the console leaves one. */
    fun blank(): ByteArray {
        val b = ByteArray(SIZE)
        fun end(n: Int) { b[n * FRAME + 127] = (0 until 127).fold(0) { x, i -> x xor b.u8(n * FRAME + i) }.toByte() }
        for (n in listOf(0, 63)) { b[n * FRAME] = 'M'.code.toByte(); b[n * FRAME + 1] = 'C'.code.toByte(); end(n) }
        for (n in 1..15) { b[n * FRAME] = 0xA0.toByte(); b[n * FRAME + 8] = -1; b[n * FRAME + 9] = -1; end(n) }
        for (n in 16..35) { for (i in 0..3) b[n * FRAME + i] = -1; b[n * FRAME + 8] = -1; b[n * FRAME + 9] = -1; end(n) }
        return b
    }
}

/**
 * PlayStation 2: a small file system. 8 MB and more, with (.ps2, what PCSX2 makes) or without 16 extra bytes after every 512; or as a folder of PCSX2.
 * The layout is the one in PCSX2's "PS2 Memory Card File System".
 */
object Ps2Card {
    private const val PAGE = 512
    private const val DATA = PAGE + 16
    const val BLANK = 16384L * DATA
    private const val MAGIC = "Sony PS2 Memory Card Format "
    const val FOLDER = "_pcsx2_superblock"

    /** Any size a card has: 8 to 64 MB. */
    fun looksLike(f: File) = if (f.isDirectory) File(f, FOLDER).exists() else f.length().let { n -> (n % DATA == 0L && n / DATA in 16384L..131072L && n / DATA % 16384 == 0L) || (n % (8L shl 20) == 0L && n in (8L shl 20)..(64L shl 20)) }

    fun read(f: File): CardContent = try {
        if (f.isDirectory) folder(f) else RandomAccessFile(f, "r").use { Reader(it).all() }
    } catch (_: Exception) { CardContent(problem = "This card is damaged, or it isn't a PlayStation 2 card.") }

    private class Entry(val mode: Int, val length: Long, val cluster: Long, val at: Long, val name: String) { val dir get() = mode and 0x20 != 0; val there get() = mode and 0x8000 != 0 }

    private class Reader(private val f: RandomAccessFile) {
        private val step = if (f.length() % DATA == 0L) DATA else PAGE
        private val pages = f.length() / step
        private fun page(n: Long): ByteArray { if (n !in 0 until pages) throw IllegalStateException("outside"); val b = ByteArray(PAGE); f.seek(n * step); f.readFully(b); return b }
        private val top = page(0)
        private val perCluster = top.u16(0x2A)
        private val first = top.u32(0x34)
        private val count = top.u32(0x38)
        private val fats = HashMap<Long, ByteArray>()
        private var damaged = false

        private fun cluster(n: Long): ByteArray { val b = ByteArray(perCluster * PAGE); for (i in 0 until perCluster) page(n * perCluster + i).copyInto(b, i * PAGE); return b }
        private fun kept(n: Long) = fats.getOrPut(n) { cluster(n) }
        /** Where the chain goes on: bit 31 says that the cluster is used. */
        private fun next(n: Long): Long {
            val per = perCluster * PAGE / 4
            val list = kept(top.u32(0x50 + (n / per / per).toInt() * 4))
            return kept(list.u32((n / per % per).toInt() * 4)).u32((n % per).toInt() * 4)
        }
        private fun bytes(start: Long, length: Long): ByteArray {
            val out = java.io.ByteArrayOutputStream()
            var at = start
            val seen = HashSet<Long>()
            while (out.size() < length) {
                if (at !in 0 until count || !seen.add(at)) throw IllegalStateException("broken chain")
                out.write(cluster(first + at))
                val n = next(at)
                if (n == 0xFFFFFFFFL) break
                if (n and 0x80000000L == 0L) throw IllegalStateException("chain into free space")
                at = n and 0x7FFFFFFF
            }
            if (out.size() < length) throw IllegalStateException("cut")
            return out.toByteArray().copyOf(length.toInt())
        }
        private fun entries(start: Long, n: Long): List<Entry> {
            if (n !in 0..4096) throw IllegalStateException("too many")
            val b = bytes(start, n * 512)
            return (0 until n.toInt()).map { i -> val o = i * 512; Entry(b.u16(o), b.u32(o + 4), b.u32(o + 16), time(b, o + 24), String(b, o + 64, 32, Charsets.ISO_8859_1).substringBefore('\u0000')) }
        }

        fun all(): CardContent {
            if (!String(top, 0, 28, Charsets.ISO_8859_1).startsWith(MAGIC.trimEnd())) {
                val fresh = (listOf(0L, 1L, 2L, pages / 2, pages - 1)).all { n -> page(n).let { p -> p.all { it == (-1).toByte() } || p.all { it == 0.toByte() } } }
                return if (fresh) CardContent(free = pages * PAGE, blank = true) else CardContent(problem = "This card is damaged, or it isn't a PlayStation 2 card.")
            }
            if (top.u16(0x28) != PAGE || perCluster !in 1..8 || count !in 1..pages) throw IllegalStateException("odd layout")
            val root = top.u32(0x3C)
            val n = entries(root, 1).single().length
            val saves = entries(root, n).drop(2).filter { it.there && it.dir }.map { d ->
                runCatching {
                    val files = entries(d.cluster, d.length).drop(2).filter { it.there && !it.dir }
                    val sys = files.firstOrNull { it.name.equals("icon.sys", true) }?.takeIf { it.length in 0x104..4096 }?.let { bytes(it.cluster, it.length) }
                    CardSave(sys?.let(::named).orEmpty().ifEmpty { d.name }, d.name, files.sumOf { it.length }, d.at)
                }.getOrElse { damaged = true; CardSave(d.name.ifEmpty { "A save without a name" }, d.name, 0, d.at) }
            }
            val free = runCatching { (0 until count).count { next(it) and 0x80000000L == 0L }.toLong() * perCluster * PAGE }.getOrElse { damaged = true; 0 }
            return CardContent(saves, free, if (damaged) "Part of this card is damaged." else null)
        }
    }

    /** The title of icon.sys is in two lines. */
    private fun named(b: ByteArray): String {
        if (b.size < 0x104 || String(b, 0, 4, Charsets.ISO_8859_1) != "PS2D") return ""
        val cut = b.u16(6)
        return if (cut in 1..66) clean(title(b, 0xC0, cut) + " " + title(b, 0xC0 + cut, 68 - cut)) else title(b, 0xC0, 68)
    }

    /** The console's clock runs on Japanese time on the card. */
    private fun time(b: ByteArray, at: Int) = runCatching { LocalDateTime.of(b.u16(at + 6), b.u8(at + 5), b.u8(at + 4), b.u8(at + 3), b.u8(at + 2), b.u8(at + 1)).toInstant(ZoneOffset.ofHours(9)).toEpochMilli() }.getOrDefault(0L)

    private fun folder(f: File): CardContent {
        val saves = f.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith("_") }.sortedBy { it.name }.map { d ->
            val files = d.listFiles().orEmpty().filter { it.isFile && !it.name.startsWith("_") }
            CardSave(files.firstOrNull { it.name.equals("icon.sys", true) && it.length() in 0x104..4096 }?.let { named(it.readBytes()) }.orEmpty().ifEmpty { d.name }, d.name, files.sumOf { it.length() }, files.maxOfOrNull { it.lastModified() } ?: 0)
        }
        return CardContent(saves, maxOf(0, (8L shl 20) - saves.sumOf { it.size }))
    }
}
