package com.simu.app

import android.content.Context
import android.os.Environment
import android.util.Log
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** A memory card: one file (or a folder of PCSX2). game: RetroArch made it for one game, whose file has this name. */
class Card(val system: String, val file: File, val content: CardContent, val game: String? = null) {
    val title get() = game ?: file.nameWithoutExtension
    val at get() = file.lastModified()
}

/** An older copy of a card. */
class CardCopy(val file: File, val at: Long)

/**
 * The memory cards of PS1 and PS2 games played inside Simu. They stay where the cores have them, in the formats every emulator reads:
 * - PS1: RetroArch gives each game a card of its own, saves/<core>/<game>.srm. Cards of no single game are in saves/Simu cards.
 *   A card in slot 1 is written by RetroArch itself (Retro.card). In slot 2 a core only takes its own file name in its own folder, so the card is
 *   copied there before the game (put) and back after it (settle). What is on the way is written down, so a crash in between loses nothing.
 * - PS2: system/pcsx2/memcards, and ARMSX2's settings say which one is in which slot. LRPS2 has its own two; NetherSX2's can't be reached.
 * Nothing touches a card while a game runs. A card is copied to Simu/card-backups before anything writes to it.
 */
class Cards(private val ctx: Context, private val store: Store, private val retro: RetroFiles, private val busy: () -> Boolean) {
    private val lock = Any()
    /** Goes up when a card was changed here. */
    val version = MutableStateFlow(0)

    @Suppress("DEPRECATION") private val simu get() = File(Environment.getExternalStorageDirectory(), "Simu")
    val older get() = File(simu, "card-backups")
    private val stage get() = File(simu, "slot2")
    private val onTheWay get() = File(stage, "card.json")
    fun saves() = retro.saves()
    private val own get() = File(saves(), FOLDER)
    val memcards get() = File(Ps2.home(retro.system()), "memcards")
    private val ini get() = File(Ps2.home(retro.system()), "inis/armsx2-libretro.ini")

    // ---- What is there ----

    fun files(system: String): List<File> = when (system) {
        "psx" -> (listOf(own) + CORES.map { File(saves(), it) }).flatMap { it.listFiles().orEmpty().toList() }.filter { it.isFile && it.extension.lowercase() in PS1 && !it.name.startsWith(".") } +
            // In the folder itself are the saves of all consoles: only what begins like a card.
            saves().listFiles().orEmpty().filter { it.isFile && it.extension.lowercase() in PS1 && it.length() == Ps1Card.SIZE.toLong() && !it.name.startsWith(".") && begins(it) }
        else -> listOf(memcards, saves(), File(saves(), "LRPS2")).flatMap { d -> d.listFiles().orEmpty().filter { !it.name.startsWith(".") && it.extension.equals("ps2", true) && (d == memcards || Ps2Card.looksLike(it)) } }
    }.sortedBy { it.name.lowercase() }
    private fun begins(f: File) = runCatching { f.inputStream().use { it.read() == 'M'.code && it.read() == 'C'.code } }.getOrDefault(false)

    fun card(system: String, f: File) = Card(system, f, if (system == "psx") runCatching { if (f.length() > 1 shl 20) CardContent(problem = "This isn't a PlayStation card.") else Ps1Card.read(f.readBytes()) }.getOrElse { CardContent(problem = "It couldn't be read.") } else Ps2Card.read(f),
        if (system == "psx" && f.parentFile != own && f.extension.equals("srm", true)) f.nameWithoutExtension else null)
    fun all(system: String) = files(system).map { card(system, it) }

    // ---- Slots ----

    /** The card the person put in; null: none. In slot 1 of a PS1 every game then has its own. */
    fun slot(system: String, n: Int): File? = if (system == "psx") store.settings["card.psx.$n"].takeIf { it.isNotEmpty() }?.let(::File)
        else settings()?.let { s -> if (s["Slot${n}_Enable"].equals("false", true)) null else s["Slot${n}_Filename"]?.takeIf { it.isNotEmpty() }?.let { File(memcards, it) } }
    /** ARMSX2 writes its settings at its first start. Before that they can't be changed. */
    fun ready(system: String) = system == "psx" || settings() != null
    private fun settings(): Map<String, String>? = runCatching { ini.readLines() }.getOrNull()?.let { l ->
        l.dropWhile { it.trim() != SECTION }.drop(1).takeWhile { !it.trim().startsWith("[") }.filter { '=' in it }.associate { it.substringBefore('=').trim() to it.substringAfter('=').trim() }
    }?.takeIf { it.containsKey("Slot1_Filename") }

    /** Null takes the card out; the card itself stays. Answers why it can't be done, or null. */
    fun insert(system: String, n: Int, f: File?): String? = synchronized(lock) {
        if (busy()) return PLAYING
        if (f != null) {
            if (slot(system, 3 - n)?.let { same(it, f) } == true) return "This card is in the other slot. Take it out there first."
            if (system == "ps2" && f.parentFile?.let { same(it, memcards) } != true) return "ARMSX2 only takes cards from its own folder. Make a copy first, it goes there."
            if (system == "psx") { if (!f.isFile || f.length() != Ps1Card.SIZE.toLong()) return "This file isn't a whole card." } else if (!Ps2Card.looksLike(f)) return "This file isn't a whole card."
            keep(system, f)?.let { return it }
        }
        if (system == "psx") store.settings["card.psx.$n"] = f?.path.orEmpty()
        else try {
            val lines = ini.readLines()
            val at = lines.indexOfFirst { it.trim() == SECTION }
            val end = (at + 1 until lines.size).firstOrNull { lines[it].trim().startsWith("[") } ?: lines.size
            val set = buildMap { put("Slot${n}_Enable", if (f != null) "true" else "false"); if (f != null) put("Slot${n}_Filename", f.name) }
            val body = lines.subList(at + 1, end).filter { it.substringBefore('=').trim() !in set }
            val made = (lines.take(at + 1) + set.map { (k, v) -> "$k = $v" } + body + lines.drop(end)).joinToString("\n", postfix = "\n")
            val tmp = File(ini.path + ".simu")
            try { tmp.writeText(made); tmp.replace(ini) } finally { tmp.delete() }
        } catch (e: Exception) { Log.w("Cards", e); return "ARMSX2's settings couldn't be written." }
        version.value++
        null
    }
    private fun same(a: File, b: File) = a.absoluteFile == b.absoluteFile

    // ---- Changing cards ----

    /** An empty card. The first game formats a PS2 card. */
    fun make(system: String, name: String): Result<File> = act {
        val to = free(system, name)
        if (system == "psx") write(ByteArrayInputStream(Ps1Card.blank()), to)
        else write(object : InputStream() { var left = Ps2Card.BLANK; override fun read() = if (left-- > 0) 255 else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int { if (left <= 0) return -1; val n = minOf(len.toLong(), left).toInt(); b.fill(-1, off, off + n); left -= n; return n } }, to)
        to
    }

    /** Also how a game's own card becomes one for all games: the old one stays as it is. */
    fun copy(c: Card, name: String): Result<File> = act {
        val to = free(c.system, name, c.file.isDirectory)
        if (c.file.isDirectory) { val tmp = File(to.parentFile, ".simu-${to.name}"); tmp.deleteRecursively(); try { if (!c.file.copyRecursively(tmp) || sum(tmp) != sum(c.file)) throw IOException("copied badly"); tmp.replace(to) } finally { tmp.deleteRecursively() } }
        else { write(c.file.inputStream(), to); if (sum(to) != sum(c.file)) { to.delete(); throw IOException("copied badly") } }
        to
    }

    /** Away from the list. A last copy stays in the older copies. */
    fun delete(c: Card): String? = synchronized(lock) {
        if (busy()) return PLAYING
        if ((1..2).any { n -> slot(c.system, n)?.let { same(it, c.file) } == true }) return "Take the card out of its slot first."
        keep(c.system, c.file)?.let { return it }
        if (c.file.isDirectory) return "This card is a folder of PCSX2, which Simu doesn't delete."
        if (!c.file.delete()) return "Android couldn't delete it."
        version.value++; null
    }

    /** An older copy comes back as a card of its own; the one of today stays. */
    fun restore(system: String, name: String, c: CardCopy): Result<File> = act { free(system, "$name ${c.file.name.take(10)}").also { write(GZIPInputStream(c.file.inputStream()), it) } }

    /** From a backup. path: below the folder of saves or cards. In its old place when that is empty, else beside what is there; false when the same card is here already. */
    fun bring(system: String, path: String, from: File, at: Long): Boolean = synchronized(lock) {
        if (busy()) throw IOException(PLAYING)
        if (system !in SYSTEMS) return false
        val base = if (system == "psx") saves() else memcards
        val old = File(base, path)
        if (!old.canonicalPath.startsWith(base.canonicalPath + File.separator)) return false
        // A folder of PCSX2 comes back file by file, and only what isn't there.
        val piece = system == "ps2" && '/' in path
        if (old.exists() && piece) return false
        val now = sum(from)
        if (!piece && files(system).any { it.isFile && it.length() == from.length() && sum(it) == now }) return false
        val to = if (!old.exists()) old else free(system, old.nameWithoutExtension)
        write(from.inputStream(), to)
        if (at > 0) to.setLastModified(at)
        version.value++
        !piece || to.name == Ps2Card.FOLDER
    }

    private fun act(op: () -> File): Result<File> = synchronized(lock) { runCatching { if (busy()) throw IOException(PLAYING); op().also { version.value++ } }.onFailure { Log.w("Cards", it) } }

    private fun free(system: String, name: String, folder: Boolean = false): File {
        val dir = (if (system == "psx") own else memcards).apply { mkdirs() }
        val end = if (system == "psx") "mcd" else "ps2"
        val stem = name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ").trim().trimStart('.').take(60).trim().ifEmpty { "Card" }
        return generateSequence(1) { it + 1 }.map { File(dir, if (it == 1) "$stem.$end" else "$stem $it.$end") }.first { !it.exists() }
    }

    /** Written beside it, read back, and only then under its name. */
    private fun write(from: InputStream, to: File) {
        to.parentFile!!.mkdirs()
        val tmp = File(to.parentFile, ".simu-${to.name}")
        try {
            val md = MessageDigest.getInstance("MD5")
            DigestInputStream(from, md).use { i -> tmp.outputStream().use { o -> i.copyTo(o, 1 shl 16); o.fd.sync() } }
            if (sum(tmp) != hex(md)) throw IOException("written badly")
            tmp.replace(to)
        } finally { tmp.delete() }
    }
    private fun hex(md: MessageDigest) = md.digest().joinToString("") { "%02x".format(it) }
    private fun sum(f: File): String { val md = MessageDigest.getInstance("MD5"); feed(f, md); return hex(md) }
    private fun feed(f: File, md: MessageDigest) { f.walkTopDown().filter { it.isFile }.sortedBy { it.path }.forEach { x -> if (x != f) md.update(x.relativeTo(f).path.encodeToByteArray()); DigestInputStream(x.inputStream(), md).use { i -> val b = ByteArray(1 shl 16); while (i.read(b) >= 0) Unit } } }

    // ---- Older copies ----

    private fun shelf(system: String, f: File): File {
        val base = if (system == "psx") saves() else memcards
        val name = if (f.startsWith(base)) f.relativeTo(base).invariantSeparatorsPath else f.name
        return File(older, "$system/${name.replace('/', '~')}")
    }
    fun copies(system: String, f: File): List<CardCopy> = shelf(system, f).listFiles().orEmpty().filter { it.name.endsWith(".gz") && !it.name.startsWith(".") }.sortedByDescending { it.name }.map { CardCopy(it, it.lastModified()) }

    /** A copy of the card as it is now, unless the newest one is the same. Answers why that didn't work. */
    fun keep(system: String, f: File): String? = synchronized(lock) {
        if (!f.exists() || f.isDirectory) return null
        val before = copies(system, f)
        val now = sum(f)
        if (before.firstOrNull()?.file?.name?.contains(now.take(8)) == true) return null
        val to = File(shelf(system, f), "${LocalDateTime.now().format(STAMP)} ${now.take(8)}.gz")
        val tmp = File(to.parentFile, ".part")
        try {
            to.parentFile!!.mkdirs()
            GZIPOutputStream(tmp.outputStream(), 1 shl 16).use { o -> f.inputStream().use { it.copyTo(o, 1 shl 16) } }
            val md = MessageDigest.getInstance("MD5")
            DigestInputStream(GZIPInputStream(tmp.inputStream(), 1 shl 16), md).use { i -> val b = ByteArray(1 shl 16); while (i.read(b) >= 0) Unit }
            if (hex(md) != now) throw IOException("copied badly")
            tmp.setLastModified(f.lastModified())
            tmp.replace(to)
            to.setLastModified(f.lastModified())
        } catch (e: Exception) { Log.w("Cards", e); return "The card couldn't be copied first. Is there enough space?" } finally { tmp.delete() }
        // The newest ones stay, and the newest one with saves on it: an emptied or damaged card never pushes out the last good copy.
        val list = copies(system, f)
        if (list.size > COPIES) { val good = list.firstOrNull { full(system, it) }; list.drop(COPIES).filter { it.file != good?.file }.forEach { it.file.delete() } }
        null
    }
    private fun full(system: String, c: CardCopy): Boolean {
        val tmp = File(ctx.cacheDir, "card.check")
        return try { GZIPInputStream(c.file.inputStream()).use { i -> tmp.outputStream().use { i.copyTo(it) } }; card(system, tmp).content.let { it.good && it.saves.isNotEmpty() } } catch (_: Exception) { false } finally { tmp.delete() }
    }
    /** Every card that changed since its newest copy. */
    fun keepAll() = SYSTEMS.forEach { s -> files(s).forEach { f -> if (copies(s, f).firstOrNull()?.at.let { it == null || kotlin.math.abs(it - f.lastModified()) > 2000 }) keep(s, f) } }

    // ---- Around a game ----

    /** What RetroArch has to know for this game: the card of slot 1, the folder for slot 2, and the core's setting for it. */
    class Slots(val one: String = "", val folder: String = "", val key: String = "", val value: String = "") { val list get() = arrayOf(one, folder, key, value) }

    /** Before a game: an IOException says why it can't start with these cards. */
    fun put(core: String, system: String): Slots? = synchronized(lock) {
        settle()
        if (system !in SYSTEMS) return null
        keepAll()
        if (system != "psx") return null
        val one = slot("psx", 1); val two = slot("psx", 2)
        if (one == null && two == null) return null
        for ((n, f) in listOf(1 to one, 2 to two)) if (f != null && (!f.isFile || f.length() != Ps1Card.SIZE.toLong())) throw IOException("The memory card in slot $n isn't there any more or is damaged:\n${f.path}\nChoose another one under Memory cards.")
        val way = WAYS[core]
        if (way != null && File(retro.options(), way.folder).let { d -> (d.listFiles().orEmpty().toList()).filter { it.extension == "opt" } }.any { o -> RetroFiles.read(o.readLines(), way.first).let { it.isNotEmpty() && !it.equals("libretro", true) } })
            throw IOException("RetroArch's core options have their own setting for memory card 1. Set it to Libretro there, or take the cards out of the slots in Simu.")
        if (two == null) return Slots(one!!.path)
        if (way == null) throw IOException("${coreName(core)} can't use a card from Simu in slot 2. Take it out, or play with swanstation.")
        stage.mkdirs()
        val there = File(stage, way.file)
        write(two.inputStream(), there)
        // Last, and only when the copy is whole.
        write(ByteArrayInputStream(JSONObject().put("card", two.path).put("copy", way.file).put("sum", sum(there)).toString().encodeToByteArray()), onTheWay)
        Slots(one?.path.orEmpty(), stage.path, way.second, way.shared)
    }

    /** After a game, also after one that crashed: what it saved in slot 2 goes back to its card. */
    fun settle() { synchronized(lock) {
        if (busy() || !onTheWay.exists()) return
        try {
            val o = JSONObject(onTheWay.readText())
            val card = File(o.getString("card")); val copy = File(stage, o.getString("copy")); val was = o.getString("sum")
            if (copy.exists() && sum(copy).let { it != was && !(card.exists() && it == sum(card)) }) {
                val whole = copy.length() == Ps1Card.SIZE.toLong() && Ps1Card.read(copy.readBytes()).problem == null
                if (whole && card.exists() && sum(card) == was) { keep("psx", card)?.let { throw IOException(it) }; write(copy.inputStream(), card) }
                // Damaged, or the card was changed in the meantime: both stay.
                else { val to = free("psx", "${card.nameWithoutExtension} (slot 2)"); write(copy.inputStream(), to); store.say("The card in slot 2 is now also there as “${to.nameWithoutExtension}”.") }
                version.value++
            }
            onTheWay.delete(); copy.delete()
        } catch (e: Exception) { Log.w("Cards", e); throw IOException("The card in slot 2 of the last game couldn't be put back yet. It's safe in ${stage.path}. Is there enough space on this device?") }
    } }

    /** Back in Simu. */
    suspend fun played() {
        for (i in 1..100) { if (!busy()) break; delay(100) }
        if (busy()) return
        runCatching { settle() }.onFailure { store.say(it.message.orEmpty()) }
        runCatching { keepAll() }.onFailure { Log.w("Cards", it) }
        version.value++
    }

    private class Way(val folder: String, val first: String, val second: String, val shared: String, val file: String)

    companion object {
        const val FOLDER = "Simu cards"
        const val COPIES = 10
        const val PLAYING = "A game is open. Close it first, so that no save gets lost."
        private const val SECTION = "[MemoryCards]"
        val SYSTEMS = listOf("psx", "ps2")
        private val PS1 = setOf("srm", "mcd", "mcr")
        private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH-mm-ss-SSS")
        /** The PS1 cores' folders in RetroArch's saves: their names as they call themselves. */
        val CORES = listOf("SwanStation", "Beetle PSX HW", "Beetle PSX", "PCSX-ReARMed")
        private val WAYS = mapOf(
            "swanstation" to Way("SwanStation", "swanstation_MemoryCards_Card1Type", "swanstation_MemoryCards_Card2Type", "Shared", "duckstation_shared_card_2.mcd"),
            "pcsx_rearmed" to Way("PCSX-ReARMed", "pcsx_rearmed_memcard1", "pcsx_rearmed_memcard2", "shared", "pcsx-card2.mcd"),
        )
    }
}
