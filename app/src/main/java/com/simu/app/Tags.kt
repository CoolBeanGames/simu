package com.simu.app

/** What stands in brackets in the names of games: their region, and whether they are a demo, a prototype and so on. */
object Tags {
    class Tag(val name: String, val region: Boolean, vararg val also: String)

    private fun region(name: String, vararg also: String) = Tag(name, true, *also)
    private fun kind(name: String, vararg also: String) = Tag(name, false, *also)

    /** also: other spellings, in small letters. */
    val ALL = listOf(
        region("USA", "us", "u", "ntsc-u", "united states", "america", "north america"), region("Europe", "eu", "eur", "e", "pal"), region("Japan", "jp", "jpn", "jap", "j", "ntsc-j"), region("World", "w", "worldwide"),
        region("Asia", "as"), region("Australia", "au", "aus"), region("Austria"), region("Argentina"), region("Belgium"), region("Brazil", "br", "bra"), region("Canada", "ca", "can"), region("China", "cn", "chn"),
        region("Croatia"), region("Czech Republic", "czech"), region("Denmark", "dk"), region("Finland"), region("France", "fra", "f"), region("Germany", "ger", "deu", "g"), region("Greece"), region("Hong Kong", "hk"),
        region("Hungary"), region("India"), region("Ireland"), region("Israel"), region("Italy", "ita"), region("Korea", "kr", "kor", "k", "south korea"), region("Latin America", "latam"), region("Mexico"),
        region("Netherlands", "nl", "holland"), region("New Zealand"), region("Norway"), region("Poland"), region("Portugal"), region("Russia", "rus"), region("Scandinavia"), region("South Africa"),
        region("Spain", "spa", "esp"), region("Sweden", "swe"), region("Switzerland"), region("Taiwan", "tw", "twn"), region("Turkey"), region("UK", "united kingdom", "gb", "gbr", "england"), region("Unknown"),
        kind("Prototype", "proto", "possible proto"), kind("Beta"), kind("Alpha"), kind("Demo", "tech demo", "demo disc", "kiosk", "kiosk demo", "taikenban", "trial"), kind("Sample"), kind("Preview", "review"), kind("Promo", "promotional"),
        kind("Unlicensed", "unl"), kind("Pirate", "p"), kind("Bootleg"), kind("Hack", "h"), kind("Translation", "t+", "t-"), kind("Homebrew"), kind("Aftermarket"), kind("Public Domain", "pd"),
        kind("Test Program", "test"), kind("Program"), kind("Debug"), kind("Alternate", "alt", "a"), kind("Bad dump", "b", "bad"), kind("Overdump", "o"), kind("Trainer", "t"),
        kind("Virtual Console"), kind("Switch Online"), kind("Reprint", "re-release"),
    )
    private val names = HashMap<String, Tag>().also { m -> ALL.forEach { t -> (t.also.toList() + t.name.lowercase()).forEach { m[it] = t } } }
    /** One letter means something else in [these], which mark how a file was copied, than in (these), which mark regions. */
    private val DUMP = setOf("a", "b", "h", "o", "p", "t")
    private val GROUP = Regex("\\(([^()]*)\\)|\\[([^\\[\\]]*)]")

    fun of(stem: String): Set<Tag> {
        val found = LinkedHashSet<Tag>()
        for (m in GROUP.findAll(stem)) {
            val square = m.value[0] == '['
            for (part in m.value.drop(1).dropLast(1).split(',', '/', '&').map { it.trim() }) {
                val x = part.lowercase()
                if (x.isEmpty()) continue
                // (JU), (UE), (JUE)
                if (!square && part.length in 2..4 && part.all { it in "JUEW" } && part.toSet().size == part.length && x !in names) { part.forEach { found += names.getValue(it.lowercase()) }; continue }
                if (square && Regex("t[+-].*").matches(x)) { found += names.getValue("t+"); continue }
                // [b1], [h2C], Beta 3, Proto 1
                val plain = if (square && Regex("[abhopt]\\d+\\w*").matches(x)) x.take(1) else x.replace(Regex("\\s+(\\d+|v?\\d[\\d.]*)$"), "")
                if (plain.length == 1 && ((plain in DUMP) != square || part[0].isLowerCase() != square)) continue
                // Two small letters are a language: (En,Fr,De).
                if (part.length == 2 && !square && part != part.uppercase()) continue
                names[plain]?.let { found += it }
            }
        }
        return found
    }
}

/**
 * Which games go. Nothing ticked: none.
 * without: those that have none of the ticked tags, instead of those that have one. any: with several regions, one ticked one is enough.
 * untagged: with without, also games whose name says nothing at all. systems: only these; empty means all.
 */
data class TagRule(val tags: Set<String> = emptySet(), val without: Boolean = false, val any: Boolean = false, val untagged: Boolean = false, val systems: Set<String> = emptySet()) {
    fun covers(g: Game) = systems.isEmpty() || g.system in systems
    fun matches(found: Set<Tags.Tag>): Boolean {
        if (tags.isEmpty()) return false
        if (without) return if (found.isEmpty()) untagged else found.none { it.name in tags }
        val (regions, kinds) = found.partition { it.region }
        return kinds.any { it.name in tags } || regions.isNotEmpty() && if (any) regions.any { it.name in tags } else regions.all { it.name in tags }
    }
    val title get() = (if (without) "Without " else "") + tags.sorted().joinToString(", ")
}
