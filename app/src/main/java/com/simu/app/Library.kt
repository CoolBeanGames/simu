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
        for (f in files) parts(f).forEach { hidden += key(it) }
        // A converted game: the originals may still be there.
        if ("chd" in system.exts) for (f in files) if (f.extension.equals("chd", true)) Chd.SOURCES.forEach { hidden += key(File(f.parentFile, "${f.nameWithoutExtension}.$it")) }
        return files.filter { it.extension.lowercase() in system.exts && key(it) !in hidden }
            .map { Game(system.id, it.path, it.relativeTo(dir).invariantSeparatorsPath) }
    }

    /** The files a playlist or disc sheet is made of: they are played through it and not listed themselves. */
    fun parts(f: File): List<File> = runCatching {
        fun near(name: String) = name.trim().replace('\\', '/').let { if (it.startsWith("/")) File(it) else File(f.parentFile, it) }
        when (f.extension.lowercase()) {
            "m3u" -> f.readLines().map { it.trim().trimStart('\uFEFF') }.filter { it.isNotEmpty() && !it.startsWith("#") }.map { near(it.substringBefore('|')) }
            "cue" -> f.readLines().mapNotNull { Regex("^\\s*FILE\\s+(?:\"([^\"]+)\"|(\\S+))", RegexOption.IGNORE_CASE).find(it)?.let { m -> near(m.groupValues[1].ifEmpty { m.groupValues[2] }) } }
            "gdi" -> f.readLines().drop(1).mapNotNull { Regex("^\\s*\\d+\\s+\\d+\\s+\\d+\\s+\\d+\\s+(?:\"([^\"]+)\"|(\\S+))").find(it)?.let { m -> near(m.groupValues[1].ifEmpty { m.groupValues[2] }) } }
            "ccd" -> listOf("img", "sub", "bin").map { near("${f.nameWithoutExtension}.$it") }
            "mds" -> listOf(near("${f.nameWithoutExtension}.mdf"))
            else -> emptyList()
        }
    }.getOrDefault(emptyList())

    /** Android's shared storage ignores case, and so do playlists written on a PC. */
    private fun key(f: File) = f.toPath().normalize().toString().lowercase()

    fun toJson(games: List<Game>) = JSONArray().also { a -> games.forEach { a.put(JSONArray().put(it.system).put(it.path).put(it.rel)) } }.toString()
    fun fromJson(text: String): List<Game> = JSONArray(text).let { a -> List(a.length()) { n -> a.getJSONArray(n).let { Game(it.getString(0), it.getString(1), it.getString(2)) } } }
}

fun JSONObject.strings(): Map<String, String> = keys().asSequence().associateWith { getString(it) }
