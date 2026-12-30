package com.simu.app

import org.json.JSONArray
import org.json.JSONObject

/** How much one game was played on one device. */
data class Play(val times: Int, val seconds: Long, val last: Long) {
    fun max(o: Play) = Play(maxOf(times, o.times), maxOf(seconds, o.seconds), maxOf(last, o.last))
    operator fun plus(o: Play) = Play(times + o.times, seconds + o.seconds, maxOf(last, o.last))
}

data class Fav(val on: Boolean, val at: Long)

/** The person's RetroAchievements totals when they were last read. */
data class RaTotals(val user: String = "", val unlocked: Int = 0, val mastered: Int = 0, val at: Long = 0)

/**
 * Play history and favorites. Every device only ever raises its own numbers, so merging two copies in any order gives the same
 * answer and nothing is counted twice. Immutable.
 */
data class Stats(val plays: Map<String, Map<String, Play>> = emptyMap(), val favs: Map<String, Fav> = emptyMap(), val ra: RaTotals = RaTotals()) {
    /** Per game, over all devices. */
    val games: Map<String, Play> by lazy {
        val out = HashMap<String, Play>()
        for (d in plays.values) for ((g, p) in d) out[g] = out[g]?.plus(p) ?: p
        out
    }

    fun fav(game: String) = favs[game]?.on == true

    fun played(device: String, game: String, seconds: Long, at: Long, started: Boolean): Stats {
        val mine = plays[device].orEmpty()
        val p = mine[game] ?: Play(0, 0, 0)
        return copy(plays = plays + (device to mine + (game to Play(p.times + if (started) 1 else 0, p.seconds + seconds, maxOf(p.last, at)))))
    }

    fun toggleFav(game: String, now: Long) = copy(favs = favs + (game to Fav(!fav(game), maxOf(now, (favs[game]?.at ?: 0) + 1))))

    fun merge(o: Stats): Stats = Stats(
        (plays.keys + o.plays.keys).associateWith { d ->
            val a = plays[d].orEmpty(); val b = o.plays[d].orEmpty()
            (a.keys + b.keys).associateWith { g -> val x = a[g]; val y = b[g]; if (x != null && y != null) x.max(y) else x ?: y!! }
        },
        (favs.keys + o.favs.keys).associateWith { g ->
            val x = favs[g]; val y = o.favs[g]
            if (x == null) y!! else if (y == null) x else if (y.at > x.at || (y.at == x.at && y.on)) y else x
        },
        if (o.ra.at > ra.at) o.ra else ra,
    )

    fun toJson(): String = JSONObject().put("app", APP).put("v", 1)
        .put("plays", JSONObject().also { o -> plays.toSortedMap().forEach { (d, g) -> o.put(d, JSONObject().also { x -> g.toSortedMap().forEach { (k, p) -> x.put(k, JSONArray().put(p.times).put(p.seconds).put(p.last)) } }) } })
        .put("favs", JSONObject().also { o -> favs.toSortedMap().forEach { (k, f) -> o.put(k, JSONArray().put(if (f.on) 1 else 0).put(f.at)) } })
        .put("ra", JSONObject().put("user", ra.user).put("unlocked", ra.unlocked).put("mastered", ra.mastered).put("at", ra.at)).toString()

    companion object {
        const val APP = "simu"

        /** Anything that is not our file throws, so it is never overwritten. */
        fun fromJson(text: String): Stats {
            if (text.isBlank()) return Stats()
            val o = JSONObject(text)
            require(o.optString("app") == APP) { "not a Simu file" }
            require(o.optInt("v") <= 1) { "made by a newer version of the app" }
            val plays = o.getJSONObject("plays"); val favs = o.getJSONObject("favs"); val ra = o.getJSONObject("ra")
            return Stats(
                plays.keys().asSequence().associateWith { d -> plays.getJSONObject(d).let { x -> x.keys().asSequence().associateWith { k -> x.getJSONArray(k).let { Play(it.getInt(0), it.getLong(1), it.getLong(2)) } } } },
                favs.keys().asSequence().associateWith { k -> favs.getJSONArray(k).let { Fav(it.getInt(0) == 1, it.getLong(1)) } },
                RaTotals(ra.getString("user"), ra.getInt("unlocked"), ra.getInt("mastered"), ra.getLong("at")),
            )
        }
    }
}
