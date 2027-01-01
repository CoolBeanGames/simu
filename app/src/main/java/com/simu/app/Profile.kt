package com.simu.app

/** An in-app award. Never change a shipped id. */
data class Award(val id: String, val title: String, val what: String, val xp: Int, val have: Long, val need: Long, val group: String = "") {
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
    val starts = games.values.sumOf { it.times }.toLong()
    val hourly = games.values.count { it.seconds >= 3600 }.toLong()
    fun on(vararg system: String) = games.keys.count { it.substringBefore('/') in system }.toLong()
    val kinds = Genres.of(games.keys).values.flatMap { it.toList() }.groupingBy { it }.eachCount()
    val awards = buildList {
        var group = ""
        fun tiers(id: String, titles: List<String>, steps: List<Pair<Int, Int>>, have: Long, what: (Int) -> String) =
            steps.forEachIndexed { n, (need, xp) -> add(Award("$id-$need", titles[n], what(need), xp, minOf(have, need.toLong()), need.toLong(), group)) }
        group = "Games"
        tiers("games", listOf("Press start", "Sampler", "Regular", "Connoisseur", "Hoarder"), listOf(1 to 25, 10 to 50, 25 to 100, 50 to 200, 100 to 400), played) { if (it == 1) "Play your first game" else "Play $it different games" }
        tiers("starts", listOf("Back for more", "Creature of habit", "Never off"), listOf(50 to 25, 250 to 75, 1000 to 200), starts) { "Start a game $it times" }
        tiers("deep", listOf("Gave it a chance", "Good taste", "No backlog"), listOf(5 to 50, 15 to 100, 40 to 250), hourly) { "Play $it games for an hour or longer" }
        tiers("favs", listOf("Shortlist"), listOf(10 to 25), favs) { "Mark $it favorites" }
        group = "Time"
        tiers("hours", listOf("Warmed up", "Settled in", "Dedicated", "Centurion", "No sunlight"), listOf(1 to 25, 10 to 75, 50 to 200, 100 to 400, 500 to 1000), seconds / 3600) { if (it == 1) "Play for an hour" else "Play for $it hours" }
        tiers("one", listOf("One more go", "Main game", "Second home"), listOf(5 to 75, 25 to 250, 100 to 500), longest / 3600) { "Spend $it hours in one game" }
        group = "Consoles"
        tiers("systems", listOf("Cross-platform", "Console collector", "Museum curator"), listOf(3 to 50, 7 to 150, 15 to 400), systems) { "Play games on $it systems" }
        tiers("nintendo", listOf("Plumber's apprentice", "Plumber"), listOf(5 to 25, 25 to 75), on("nes", "fds", "snes", "n64", "gc", "gb", "gbc", "gba", "nds", "3ds", "vb", "pokemini")) { "Play $it games on Nintendo consoles" }
        tiers("sega", listOf("Blue streak", "Blue blur"), listOf(5 to 25, 25 to 75), on("sg1000", "sms", "genesis", "segacd", "32x", "saturn", "dreamcast", "gg")) { "Play $it games on Sega consoles" }
        tiers("sony", listOf("Cross, circle", "Square, triangle"), listOf(5 to 25, 25 to 75), on("psx", "ps2", "psp")) { "Play $it games on PlayStation consoles" }
        tiers("pocket", listOf("Bus ride", "Long haul"), listOf(5 to 25, 25 to 75), on("gb", "gbc", "gba", "nds", "3ds", "pokemini", "gg", "psp", "ngp", "wswan", "lynx")) { "Play $it handheld games" }
        tiers("arcade", listOf("Insert coin", "Out of quarters"), listOf(5 to 25, 25 to 75), on("arcade", "neogeo")) { "Play $it arcade games" }
        tiers("android", listOf("Also a phone"), listOf(5 to 25), s.games.keys.count { it.startsWith("android/") }.toLong()) { "Play $it Android games from Simu" }
        group = "Genres"
        tiers("genres", listOf("Open mind", "A bit of everything"), listOf(5 to 50, 10 to 150), kinds.size.toLong()) { "Play games of $it genres" }
        for (g in Genres.all) tiers("genre-${g.id}", listOf("${g.title} rookie", "${g.title} regular", "${g.title} master"), listOf(3 to 15, 10 to 40, 25 to 100), (kinds[g.letter] ?: 0).toLong()) { "Play $it ${g.what}" }
        group = "Achievements"
        // Little XP, as for the achievements themselves.
        tiers("ra", listOf("First blood", "On a roll", "Hunter", "Trophy case", "Living legend"), listOf(1 to 5, 50 to 10, 250 to 25, 1000 to 50, 5000 to 100), s.ra.unlocked.toLong()) { if (it == 1) "Earn an achievement on RetroAchievements" else "Earn ${number(it)} achievements on RetroAchievements" }
        tiers("diamond", listOf("Flawless", "Gem cutter", "Jeweler", "Crown jewels", "Diamond mine"), listOf(1 to 50, 3 to 75, 5 to 100, 10 to 200, 25 to 400), s.ra.mastered.toLong()) { if (it == 1) "Earn a diamond trophy: every achievement in a game" else "Earn $it diamond trophies" }
    }
    val raXp = s.ra.unlocked * XP_PER_RA + s.ra.mastered * XP_PER_RA_MASTERY
    return Profile((seconds / 60 / MINUTES_PER_XP).toInt() + awards.filter { it.earned }.sumOf { it.xp } + raXp, played.toInt(), seconds, awards, raXp, elsewhere)
}
