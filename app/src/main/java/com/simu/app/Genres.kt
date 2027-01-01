package com.simu.app

import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream

/** One kind of game. letter: in assets/genres.txt.gz (tools/genres.py). id is part of the ids of awards: never change it. who: someone who plays these. */
class Genre(val id: String, val letter: Char, val title: String, val what: String)

/** Which genres a game belongs to, by its title, so every device of a person comes to the same answer. */
object Genres {
    val all = listOf(
        Genre("action", 'a', "Action", "action games"), Genre("adventure", 'v', "Adventure", "adventure games"), Genre("rpg", 'r', "RPG", "role-playing games"),
        Genre("platform", 'p', "Platform", "platform games"), Genre("racing", 'd', "Racing", "racing games"), Genre("fighting", 'f', "Fighting", "fighting games and beat 'em ups"),
        Genre("shooter", 's', "Shooter", "shooters"), Genre("puzzle", 'z', "Puzzle", "puzzle games"), Genre("sports", 'b', "Sports", "sports games"),
        Genre("strategy", 't', "Strategy", "strategy games"), Genre("simulation", 'm', "Simulation", "simulations"), Genre("horror", 'h', "Horror", "horror games"), Genre("music", 'u', "Music", "music and rhythm games"),
    )

    /** Where the list is. Until it is set, no game has a genre. */
    @Volatile var source: (() -> InputStream)? = null
        set(v) { field = v; seen.clear() }
    private val seen = ConcurrentHashMap<String, String>()

    /** The letters of each of these games; blank when it isn't in the list. The list is only read for games that weren't asked about before, and not kept. */
    fun of(ids: Collection<String>): Map<String, String> {
        val open = source ?: return emptyMap()
        val new = ids.filter { !seen.containsKey(it) }
        if (new.isNotEmpty()) {
            val names = new.associateWith { id -> keys(id.substringAfterLast('/').substringBeforeLast('.')) }
            val want = names.values.flatten().toHashSet()
            val found = HashMap<String, String>()
            runCatching { GZIPInputStream(open()).bufferedReader().useLines { l -> for (x in l) { val at = x.indexOf(' '); if (at > 0) x.substring(0, at).let { if (it in want) found[it] = x.substring(at + 1) } } } }.onFailure { return emptyMap() }
            for ((id, k) in names) seen[id] = k.firstNotNullOfOrNull(found::get).orEmpty()
        }
        return ids.associateWith { seen[it].orEmpty() }
    }

    /** The whole title, or else the series: "Crash Bandicoot" for "Crash Bandicoot - Something (USA)". */
    private fun keys(stem: String) = listOf(matchKey(stem)) + if (" - " in stem) listOf(matchKey(stem.substringBeforeLast(" - "))) else emptyList()
}
