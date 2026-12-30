package com.simu.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Something with artwork and a song of its own: a game file or an Android app. */
interface Entry {
    val id: String
    val title: String
}

/** One entry in a system's list. id ("snes/Super Metroid (USA).sfc") is the same on every device with the same folders, so history can follow the person. */
data class Game(val system: String, val path: String, val rel: String) : Entry {
    override val id get() = "$system/$rel"
    val file get() = File(path)
    val stem = rel.substringAfterLast('/').substringBeforeLast('.')
    override val title = titleOf(stem)
}

/** "Legend of Zelda, The - A Link to the Past (USA) (Rev 1)" → "The Legend of Zelda - A Link to the Past". Disc numbers stay. */
fun titleOf(stem: String): String {
    val disc = Regex("[(\\[]((?:disc|disk|side) ?[0-9A-Z]+)", RegexOption.IGNORE_CASE).find(stem)?.groupValues?.get(1)
    var t = stem.replace('_', ' ').replace(Regex("\\s*(\\([^)]*\\)|\\[[^]]*])"), "").trim()
    t = t.replace(Regex("^(.+?), (The|A|An|Le|La|Les|Der|Die|Das|El)\\b(.*)$"), "$2 $1$3")
    if (t.isEmpty()) t = stem
    return if (disc != null) "$t ($disc)" else t
}

/** For comparing titles from different sources. */
fun matchKey(title: String): String = plainName(
    java.text.Normalizer.normalize(titleOf(title).replace(Regex("\\((?:disc|disk|side)[^)]*\\)", RegexOption.IGNORE_CASE), ""), java.text.Normalizer.Form.NFD).lowercase()
        .replace("&", " and ").replace(Regex("^(the|a|an) "), "").replace(Regex("~[^~]*~"), ""),
)

object Scanner {
    /** Everything under root: one folder per system, games inside it. assigned: folder name → system id, chosen by the person; "" hides a folder. */
    fun scan(root: File, assigned: Map<String, String> = emptyMap()): List<Game> = folders(root).flatMap { dir ->
        val system = systemOf(dir.name, assigned) ?: return@flatMap emptyList()
        scanSystem(system, dir)
    }.distinctBy { it.id }.sortedBy { it.title.lowercase() }

    /** The folders every games folder gets. */
    val STARTERS = listOf("nes", "snes", "psx", "ps2", "psp", "gb", "gbc", "gba", "n64", "gcn", "dreamcast", "genesis", "saturn", "jaguar")

    /** Makes the missing ones. A system that already has a folder under another name ("PS1") keeps just that one. */
    fun addFolders(root: File, assigned: Map<String, String> = emptyMap()) {
        val there = folders(root).mapNotNull { systemOf(it.name, assigned)?.id }.toSet()
        for (n in STARTERS) if (Systems.forFolder(n)!!.id !in there) File(root, n).mkdir()
    }

    fun folders(root: File): List<File> = root.listFiles { f -> f.isDirectory && !f.name.startsWith(".") }.orEmpty().sortedBy { it.name.lowercase() }

    fun systemOf(folder: String, assigned: Map<String, String>): GameSystem? = assigned[folder]?.let { Systems[it] ?: return null } ?: Systems.forFolder(folder)

    fun scanSystem(system: GameSystem, dir: File): List<Game> {
        val files = dir.walkTopDown().maxDepth(5).onEnter { it == dir || (!it.name.startsWith(".") && !File(it, ".nomedia-games").exists()) }.filter { it.isFile && !it.name.startsWith(".") }.toList()
        val hidden = HashSet<String>()
        val seen = Folders()
        for (f in files) parts(f, seen).forEach { hidden += key(it) }
        // A converted game: the originals may still be there.
        if ("chd" in system.exts) for (f in files) if (f.extension.equals("chd", true)) Chd.SOURCES.forEach { hidden += key(File(f.parentFile, "${f.nameWithoutExtension}.$it")) }
        return files.filter { it.extension.lowercase() in system.exts && key(it) !in hidden }
            .map { Game(system.id, it.path, it.relativeTo(dir).invariantSeparatorsPath) }
    }

    /** The files a playlist or disc sheet is made of: they are played through it and not listed themselves. */
    fun parts(f: File, seen: Folders = Folders()): List<File> = runCatching {
        fun near(name: String) = name.trim().replace('\\', '/').let { if (it.startsWith("/")) File(it) else File(f.parentFile, it) }
        when (f.extension.lowercase()) {
            "m3u" -> f.readLines().map { it.trim().trimStart('\uFEFF') }.filter { it.isNotEmpty() && !it.startsWith("#") }.map { near(it.substringBefore('|')) }
            "cue" -> tracks(f, seen).map { it.second }
            "gdi" -> f.readLines().drop(1).mapNotNull { Regex("^\\s*\\d+\\s+\\d+\\s+\\d+\\s+\\d+\\s+(?:\"([^\"]+)\"|(\\S+))").find(it)?.let { m -> near(m.groupValues[1].ifEmpty { m.groupValues[2] }) } }
            "ccd" -> listOf("img", "sub", "bin").map { near("${f.nameWithoutExtension}.$it") }
            "mds" -> listOf(near("${f.nameWithoutExtension}.mdf"))
            else -> emptyList()
        }
    }.getOrDefault(emptyList())

    /** What is in a folder, read once. */
    class Folders { private val lists = HashMap<String, List<File>>(); fun of(d: File): List<File> = lists.getOrPut(d.path) { d.listFiles()?.toList().orEmpty() } }

    private val FILE = Regex("^\\s*FILE\\s+(?:\"([^\"]+)\"|(.+?))(?:\\s+(?:BINARY|MOTOROLA|WAVE|MP3|AIFF))?\\s*$", RegexOption.IGNORE_CASE)

    /**
     * The names in a cue sheet, in order, and the files they mean. Games are often renamed without their sheets, so when a name isn't there,
     * files of the same name elsewhere nearby count, and then those named after the sheet itself. A file that isn't found keeps its written name.
     */
    fun tracks(sheet: File, seen: Folders = Folders()): List<Pair<String, File>> {
        val names = sheet.readLines().mapNotNull { FILE.find(it.trimStart('\uFEFF'))?.let { m -> m.groupValues[1].ifEmpty { m.groupValues[2] }.trim().replace('\\', '/') } }
        val dir = sheet.absoluteFile.parentFile!!
        val stem = sheet.nameWithoutExtension
        fun image(f: File) = f.extension.lowercase() in setOf("bin", "img", "iso")
        return names.mapIndexed { n, name ->
            val written = if (name.startsWith("/")) File(name) else File(dir, name)
            if (written.isFile) return@mapIndexed name to written
            val base = name.substringAfterLast('/')
            val here = seen.of(dir)
            fun List<File>.named(x: String) = firstOrNull { it.name.equals(x, true) && it.isFile }
            val found = here.named(base)
                ?: here.filter { it.isDirectory && it.name.equals(stem, true) }.firstNotNullOfOrNull { seen.of(it).named(base) }
                ?: if (names.size == 1) here.firstOrNull { image(it) && it.nameWithoutExtension.equals(stem, true) } ?: here.firstOrNull { image(it) && track(it, stem) == 1 }
                else here.firstOrNull { image(it) && track(it, stem) == n + 1 }
            name to (found ?: written)
        }
    }
    /** 2 for "Game (Track 02).bin", when the sheet is "Game.cue". */
    private fun track(f: File, stem: String): Int? = f.nameWithoutExtension.takeIf { it.startsWith(stem, true) }?.drop(stem.length)?.let { Regex("^[\\s_-]*[(\\[]?track\\s*0*(\\d+)[)\\]]?$", RegexOption.IGNORE_CASE).find(it.trim())?.groupValues?.get(1)?.toIntOrNull() }

    /** Android's shared storage ignores case, and so do playlists written on a PC. */
    private fun key(f: File) = f.toPath().normalize().toString().lowercase()

    fun toJson(games: List<Game>) = JSONArray().also { a -> games.forEach { a.put(JSONArray().put(it.system).put(it.path).put(it.rel)) } }.toString()
    fun fromJson(text: String): List<Game> = JSONArray(text).let { a -> List(a.length()) { n -> a.getJSONArray(n).let { Game(it.getString(0), it.getString(1), it.getString(2)) } } }
}

fun JSONObject.strings(): Map<String, String> = keys().asSequence().associateWith { getString(it) }
