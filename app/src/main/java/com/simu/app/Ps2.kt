package com.simu.app

import android.os.Build
import android.os.Environment
import android.util.Log
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Warning
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * PlayStation 2 inside Simu, with RetroArch's cores. ARMSX2 is the one that is furthest: PCSX2 for ARM, with its shaders and its list of games built in.
 * It keeps everything in pcsx2 in RetroArch's system folder: the BIOS in bios, the memory cards in memcards. LRPS2 (pcsx2) looks for the BIOS there too.
 */
object Ps2 {
    const val CORE = "armsx2"
    const val LRPS2 = "pcsx2"
    fun needsBios(core: String) = core == CORE || core == LRPS2
    fun home(system: File) = File(system, "pcsx2")
    fun bios(system: File) = File(home(system), "bios")

    /** A console's own BIOS. Simu never brings one or says where to get it. */
    data class Bios(val file: File, val region: String, val version: String) { val title get() = "$region, version $version" }

    private val SIZES = 4L * 1024 * 1024..8L * 1024 * 1024
    private val REGIONS = mapOf('J' to "Japan", 'A' to "USA", 'E' to "Europe", 'H' to "Asia", 'C' to "China", 'X' to "Test", 'P' to "Free")

    /** Null when the file is none the cores take. They read it the same way: a directory of the ROM that begins with RESET, and in it ROMVER. */
    fun read(f: File): Bios? = runCatching { if (!f.isFile || f.length() !in SIZES) null else read(f.readBytes())?.let { (r, v) -> Bios(f, r, v) } }.getOrNull()

    private fun read(b: ByteArray): Pair<String, String>? {
        fun name(at: Int) = String(b, at, 10, Charsets.ISO_8859_1).substringBefore('\u0000')
        fun size(at: Int) = (0..3).fold(0L) { n, i -> n or ((b[at + 12 + i].toLong() and 255) shl (8 * i)) }
        var at = (0 until b.size - 16 step 16).firstOrNull { b[it] == 'R'.code.toByte() && name(it) == "RESET" } ?: return null
        var offset = 0L
        while (at + 16 <= b.size && name(at).let { it.isNotEmpty() && it.length < 10 }) {
            if (name(at) == "ROMVER") {
                if (offset + 14 > b.size) return null
                val v = String(b, offset.toInt(), 14, Charsets.ISO_8859_1)
                if (!v.take(4).all(Char::isDigit) || v.startsWith("TZ", 4)) return null        // TZ: an arcade board's
                return (REGIONS[v[4]] ?: "Another region") to "${v.take(2).toInt()}.${v.substring(2, 4)}"
            }
            offset += (size(at) + 15) / 16 * 16
            at += 16
        }
        return null
    }

    fun all(dir: File): List<Bios> = dir.listFiles().orEmpty().sortedBy { it.name.lowercase() }.mapNotNull(::read)

    /** Takes a BIOS the person chose. What came out is read back before it gets its name. Null when it is none. */
    fun take(name: String, from: InputStream, to: File): Bios? {
        val data = from.use { i -> val b = java.io.ByteArrayOutputStream(); val part = ByteArray(1 shl 16); while (b.size() <= SIZES.last) { val n = i.read(part); if (n < 0) break; b.write(part, 0, n) }; b.toByteArray() }
        if (data.size.toLong() !in SIZES || read(data) == null) return null
        if (!to.isDirectory && !to.mkdirs()) throw IOException("no folder")
        val stem = name.substringAfterLast('/').replace(Regex("[^A-Za-z0-9 ._()-]"), "_").trimStart('.').ifEmpty { "bios.bin" }
        val end = File(stem).extension.let { if (it.isEmpty()) "" else ".$it" }
        val file = generateSequence(1) { it + 1 }.map { File(to, if (it == 1) stem else "${stem.removeSuffix(end)} $it$end") }.first { !it.exists() || it.readBytes().contentEquals(data) }
        if (!file.exists()) {
            val tmp = File(to, ".simu.part")
            try { tmp.writeBytes(data); if (!tmp.readBytes().contentEquals(data)) throw IOException("written badly"); tmp.replace(file) } finally { tmp.delete() }
        }
        return read(file)
    }

    /** Folders where people keep one: looked through only when the cores' own folder has none. Not NetherSX2's, which Android closes to others. */
    fun elsewhere(system: File, games: File?): List<Bios> {
        @Suppress("DEPRECATION") val shared = Environment.getExternalStorageDirectory()
        return listOfNotNull(system, File(system, "bios"), games?.let { File(it, "bios") }, games?.parentFile?.let { File(it, "bios") }, games?.let { File(it, "ps2") }, File(shared, "bios"), File(shared, "BIOS"), File(shared, "Download"))
            .distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.path) }.flatMap(::all).distinctBy { it.file.name to it.file.length() }
    }

    /** ARMSX2 knows no cue sheets, neither alone nor in a playlist: it gets the disc they are about. tmp: for a playlist without them, under the same name, because save states are named after it. */
    fun disc(f: File, tmp: File): File {
        fun plain(x: File): File = if (x.extension.equals("cue", true)) Scanner.parts(x).firstOrNull { it.isFile } ?: throw IOException("The disc this file names is missing.") else x
        if (!f.extension.equals("m3u", true)) return plain(f)
        val discs = Scanner.parts(f)
        if (discs.none { it.extension.equals("cue", true) }) return f
        return File(tmp, f.name).apply { parentFile!!.mkdirs(); writeText(discs.joinToString("\n", postfix = "\n") { plain(it).path }) }
    }

    /** Why it can't run on this device, or null. */
    fun problem(core: String) = if (core == CORE && Build.VERSION.SDK_INT < 28) "ARMSX2 needs Android 9 or newer." else null
}

/** PS2 games need the BIOS of the person's own console. then goes on when there is one. */
fun withBios(a: MainActivity, g: Game, then: () -> Unit) {
    val app = a.app
    if (g.system != "ps2" || !Ps2.needsBios(app.emulators.chosen(g))) return then()
    app.store.scope.launch {
        val system = app.emulators.retro.system()
        if (Ps2.all(Ps2.bios(system)).isNotEmpty()) return@launch a.runOnUiThread(then)
        val found = Ps2.elsewhere(system, app.store.root)
        a.runOnUiThread { a.nav.ask = askForBios(a, g, found, then) }
    }
}

/** From the PS2's emulator page: which one is here, or how to get it in. */
fun showBios(a: MainActivity) {
    val system = a.app.emulators.retro.system()
    a.app.store.scope.launch {
        val have = Ps2.all(Ps2.bios(system))
        val found = if (have.isEmpty()) Ps2.elsewhere(system, a.app.store.root) else emptyList()
        a.runOnUiThread {
            a.nav.ask = if (have.isEmpty()) askForBios(a, null, found) {}
            else Choose("PS2 BIOS", have.take(6).joinToString("\n") { "${it.file.name}: ${it.title}" } + "\nIn ${Ps2.bios(system).path}" + if (have.size > 1) "\nARMSX2 takes the first good one. Its core options have a setting for it." else "", Icons.Default.Memory, listOf(Item("OK") {}, Item("Add another") { a.nav.ask = askForBios(a, null, emptyList()) {} }))
        }
    }
}

private fun askForBios(a: MainActivity, g: Game?, found: List<Ps2.Bios>, then: () -> Unit): Choose {
    val to = Ps2.bios(a.app.emulators.retro.system())
    fun have(b: Ps2.Bios) { a.nav.ask = Choose("BIOS is ready", "${b.title}. Every PS2 game in Simu uses it.", Icons.Default.Memory, if (g == null) listOf(Item("OK") {}) else listOf(Item("Play ${g.title}") { then() }, Item("Not now") {})) }
    fun take(name: String, open: () -> InputStream) { a.app.store.scope.launch {
        val got = runCatching { Ps2.take(name, open(), to) }.onFailure { Log.w("Ps2", it) }
        a.runOnUiThread {
            val b = got.getOrNull()
            if (b != null) have(b)
            else a.nav.ask = Choose(if (got.isFailure) "The file couldn't be copied" else "This isn't a PS2 BIOS", if (got.isFailure) "Is there enough space on this device?" else "“$name” isn't a file ARMSX2 can start with. A PS2 BIOS is one file of at least 4 MB. The one of a PlayStation 1 has 512 KB and doesn't work.", Icons.Default.Warning, listOf(Item("Choose another file") { a.pickFile { n, o -> take(n, o) } }, Item("Cancel") {}))
        }
    } }
    return Choose("PS2 games need a BIOS", "It is the software inside a PlayStation 2, and has to come from your own console. Simu can't bring it along. It's needed once.\nYou can also copy it here yourself:\n${to.path}", Icons.Default.Memory,
        found.take(3).map { b -> Item("Use ${b.file.name}", "Found on this device: ${b.title}") { take(b.file.name) { b.file.inputStream() } } } + listOf(
            Item("Choose the file", "Simu checks it and keeps a copy") { a.pickFile { n, o -> take(n, o) } },
        ) + listOfNotNull(if (g != null) Item("Choose another emulator") { a.nav.open(ListPage("core:${g.id}")) } else null, Item("Cancel") {}))
}

/** What to know about a PS2 core before choosing it. */
fun aboutCore(id: String) = when (id) {
    Ps2.CORE -> "The most complete one inside Simu. No RetroAchievements with it yet"
    Ps2.LRPS2 -> "Less finished on phones, but it can earn achievements"
    "play" -> "Needs no BIOS, but plays far fewer games"
    else -> ""
}
