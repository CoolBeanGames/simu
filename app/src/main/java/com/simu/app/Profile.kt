package com.simu.app

/** An in-app award. Never change a shipped id. */
data class Award(val id: String, val title: String, val what: String, val xp: Int, val have: Long, val need: Long) {
    val earned get() = have >= need
}

/** XP and level, always worked out from the history and never stored. elsewhere: XP from the person's other Sink apps; the level counts both. */
data class Profile(val xp: Int, val games: Int, val seconds: Long, val awards: List<Award>, val raXp: Int, val elsewhere: Int = 0) {
    val total = xp + elsewhere
    val level = levelAt(total)
    val earned = awards.count { it.earned }
    /** How far into the level, 0 to 1. */
    val part = (total - levelStart(level)).toFloat() / (levelStart(level + 1) - levelStart(level))
}

/** Total XP at which a level starts, the same in every Sink app: 0, 100, 300, 600, 1000, ... */
fun levelStart(level: Int) = 50 * level * (level - 1)
fun levelAt(xp: Int): Int { var l = 1; while (levelStart(l + 1) <= xp) l++; return l }

const val MINUTES_PER_XP = 3

/** On purpose next to nothing: people arrive with thousands of these, while a Sink trophy gives 50 to 1000. */
const val XP_PER_RA = 1
const val XP_PER_RA_MASTERY = 10

fun buildProfile(s: Stats, elsewhere: Int = 0): Profile {
    val games = s.games.filterKeys { !it.startsWith("android/") }
    val seconds = games.values.sumOf { it.seconds }
    val played = games.size.toLong()
    val systems = games.keys.map { it.substringBefore('/') }.distinct().size.toLong()
    val longest = games.values.maxOfOrNull { it.seconds } ?: 0
    val favs = s.favs.count { it.value.on }.toLong()
    val awards = buildList {
        fun tiers(id: String, titles: List<String>, steps: List<Pair<Int, Int>>, have: Long, what: (Int) -> String) =
            steps.forEachIndexed { n, (need, xp) -> add(Award("$id-$need", titles[n], what(need), xp, minOf(have, need.toLong()), need.toLong())) }
        tiers("games", listOf("Press start", "Sampler", "Regular", "Connoisseur", "Hoarder"), listOf(1 to 25, 10 to 50, 25 to 100, 50 to 200, 100 to 400), played) { if (it == 1) "Play your first game" else "Play $it different games" }
        tiers("systems", listOf("Cross-platform", "Console collector", "Museum curator"), listOf(3 to 50, 7 to 150, 15 to 400), systems) { "Play games on $it systems" }
        tiers("hours", listOf("Warmed up", "Settled in", "Dedicated", "Centurion", "No sunlight"), listOf(1 to 25, 10 to 75, 50 to 200, 100 to 400, 500 to 1000), seconds / 3600) { if (it == 1) "Play for an hour" else "Play for $it hours" }
        tiers("one", listOf("One more go", "Main game"), listOf(5 to 75, 25 to 250), longest / 3600) { "Spend $it hours in one game" }
        tiers("favs", listOf("Shortlist"), listOf(10 to 25), favs) { "Mark $it favorites" }
    }
    val raXp = s.ra.unlocked * XP_PER_RA + s.ra.mastered * XP_PER_RA_MASTERY
    return Profile((seconds / 60 / MINUTES_PER_XP).toInt() + awards.filter { it.earned }.sumOf { it.xp } + raXp, played.toInt(), seconds, awards, raXp, elsewhere)
}
