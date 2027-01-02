package com.simu.app

import android.app.Application
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** One post for an hour of listening. The cases are those of the website (test/listens.test.ts): every Sink app has to make the same posts with the same keys. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class ListensTest {
    private val h = 3600_000L; private val min = 60_000L; private val hour = 1_800_000_000_000L / h * h
    private fun song(title: String, at: Long, album: String = "L", artist: String = "X", g: Long = 0, art: String = "") = JSONObject().put("title", title).put("artist", artist).put("album", album).put("podcast", false).put("at", at).apply { if (g > 0) put("g", g); if (art.isNotEmpty()) put("art", art) }
    private fun pod(title: String, at: Long, show: String = "Show") = song(title, at, "", show).put("podcast", true)
    private fun of(recent: List<JSONObject>, more: List<JSONObject> = emptyList(), app: String = "sink") = plays(JSONObject().put("recent", JSONArray(recent)).put("more", JSONArray(more)), app)
    private fun l(vararg x: JSONObject) = groupListens(of(x.toList()))[0].listens

    @Test fun groups() {
        val g = groupListens(of(listOf(song("c", hour + h), song("b", hour + h - 1)), listOf(song("a", hour), song("z", hour - 1))) + of(listOf(pod("ep", hour + 5)), app = "pod"))
        assertEquals(listOf(Triple(hour + h, hour + h, "c"), Triple(hour, hour + h - 1, "b,ep,a"), Triple(hour - h, hour - 1, "z")), g.map { Triple(it.id, it.at, it.listens.joinToString(",") { l -> l.title }) })
        assertEquals("listen:bob-$hour", g[1].key("bob")); assertEquals("listen:bob-$hour", g[1].post("bob").id); assertEquals(listOf("sink", "sink"), g.take(2).map { it.post("bob").from })
        assertEquals("only from Pod-Sink", "pod", groupListens(of(listOf(pod("ep", hour)), app = "pod"))[0].post("bob").from)
        // The key stays while it grows and while old plays drop off.
        fun key(vararg at: Long) = groupListens(of(at.map { song("s$it", it) }))[0].id
        assertEquals(listOf(hour, hour, hour), listOf(key(hour + 1), key(hour + 50 * min, hour + 1), key(hour + 50 * min)))
        // Played offline: one post, at the moment of going online.
        val on = hour + 20 * min; assertEquals(listOf(Triple(hour, hour + 30 * min, 1), Triple(on, on, 2)), groupListens(of(listOf(song("later", hour + 30 * min), song("b", hour - 3 * h, g = on), song("a", hour - 9 * h, g = on)))).map { Triple(it.id, it.at, it.listens.size) })
        assertEquals("on both lists", 1, of(listOf(song("a", hour)), listOf(song("a", hour))).size)
        assertEquals("a broken one hides nobody else's", listOf("a"), plays(JSONObject().put("recent", JSONArray().put("x").put(JSONObject.NULL).put(JSONObject()).put(song("a", hour))), "sink").map { it.title }); assertTrue(plays(null, "sink").isEmpty())
        fun now(after: Long) = groupListens(of(listOf(song("a", hour), song("old", hour - 2 * h))), of(listOf(song("n", hour + after)))[0]).map { it.now }
        assertEquals(listOf(listOf(true, false), listOf(false, false)), listOf(now(20 * min), now(61 * min))); assertTrue(groupListens(of(listOf(song("a", hour))), of(listOf(song("n", hour + 1)))[0])[0].post("bob").text.startsWith("Listening to a"))
    }

    @Test fun whatItSays() {
        assertEquals("a", listenTitle(l(song("a", hour)))); assertEquals("A ", listenTitle(l(song("a", hour), song("A ", hour + 1))))
        assertEquals("2 songs from L", listenTitle(l(song("a", hour), song("b", hour + 1), song("b", hour + 2)))); assertEquals("2 songs from 2 albums", listenTitle(l(song("a", hour), song("b", hour + 1, "K")))); assertEquals("2 songs", listenTitle(l(song("a", hour), song("b", hour + 1, ""))))
        assertEquals("2 episodes of Show", listenTitle(l(pod("1", hour + 1), pod("2", hour + 2)))); assertEquals("3 podcast episodes", listenTitle(l(pod("1", hour + 1), pod("2", hour + 2), pod("3", hour + 3, "Other"))))
        assertEquals("2 songs from 2 albums and 1 podcast episode", listenTitle(l(song("a", hour), song("b", hour + 1, "K"), pod("1", hour + 2)))); assertEquals("1 song from L and 1 podcast episode", listenTitle(l(song("a", hour), pod("1", hour + 2))))
        assertEquals("B, E, D and 2 more", byWhom(l(*listOf("A", "B", "B", "C", "D", "E").mapIndexed { i, x -> song("s$i", hour + i, "L", x) }.toTypedArray())))
        assertEquals("X\nLiked 1 song", groupListens(of(listOf(song("a", hour).put("liked", true), song("b", hour + 1))))[0].about()); assertEquals("X · L\nLiked", groupListens(of(listOf(song("a", hour).put("liked", true))))[0].about()); assertEquals("Show", groupListens(of(listOf(pod("1", hour))))[0].about())
    }

    @Test fun covers() {
        fun c(vararg x: JSONObject) = coversOf(l(*x)).map { it.title }
        assertEquals(listOf("one", "Two"), c(song("a", hour, "One"), song("b", hour + 1, "Two"), song("c", hour + 2, "one ")))
        assertEquals(listOf("Hits"), c(song("a", hour, "Hits", "A"), song("b", hour + 1, "Hits", "B"))); assertEquals(listOf("Hits", "Y", "Hits"), c(song("a", hour, "Hits", "A"), song("x", hour + 1, "Y"), song("b", hour + 2, "Hits", "B")))
        assertEquals(listOf("One", "Y"), c(song("a", hour, "One", "A, B"), song("x", hour + 1, "Y"), song("b", hour + 2, "One", "A"))); assertEquals(listOf("Show", "b", "a"), c(song("a", hour, ""), song("b", hour + 1, ""), pod("1", hour + 2), pod("2", hour + 3)))
        val apple = "https://is1-ssl.mzstatic.com/a.jpg"
        assertEquals(listOf(true, false, false, false, false, false), listOf(apple, "https://mzstatic.com.evil.example/a.jpg", "https://evilmzstatic.com/a", "http://a.mzstatic.com/a", "", "https://a.mzstatic.com/" + "x".repeat(300)).map { artOf(it).isNotEmpty() })
        assertEquals("from any play of the album", apple, coversOf(l(song("a", hour, art = apple), song("b", hour + 1)))[0].art); assertEquals("", coversOf(l(song("a", hour, art = "https://evil.example/a.jpg")))[0].art)
    }

    @Test fun coversFromApple() {
        val asked = ArrayList<String>(); var answer = ""; var down = false; var time = 1_000_000L
        val http = object : Http() { override fun bytes(url: String, headers: Map<String, String>, method: String, body: ByteArray?): ByteArray { asked += url; if (down) throw HttpError(403, ""); return answer.encodeToByteArray() } }
        val file = File.createTempFile("covers", ".json"); fun make() = ListenCovers(file, http, 0) { time }
        fun hit(album: String, by: String, n: Int, host: String = "is1-ssl.mzstatic.com") = JSONObject().put("collectionName", album).put("artistName", by).put("artworkUrl100", "https://$host/$n/100x100bb.jpg")
        fun says(vararg x: JSONObject) { answer = JSONObject().put("results", JSONArray(x.toList())).toString() }
        fun find(x: ListenCovers, l: Listen) = runBlocking { x.find(coversOf(listOf(l))[0]) }
        val a = of(listOf(song("One More Time", hour, "Discovery", "Daft Punk")))[0]; val x = make()
        says(hit("Other", "Daft Punk", 1), hit("Discovery", "Someone", 2), hit("Discovery (Deluxe)", "Daft Punk", 3)); assertEquals("https://is1-ssl.mzstatic.com/3/300x300bb.jpg", find(x, a))
        assertEquals(listOf("https://itunes.apple.com/search?entity=album&limit=10&term=Daft%20Punk%20Discovery"), asked.toList()); asked.clear()
        // Asked once for an album, whatever the song, also after a restart; again after a week.
        find(x, a.copy(title = "Aerodynamic")); find(make(), a); assertTrue(asked.isEmpty()); time += 8 * 24 * h; find(make(), a); assertEquals(1, asked.size); asked.clear()
        // An album of many artists, by its name alone. Nothing fitting, or another server: none, and that is remembered too.
        says(hit("Hits", "Various", 4)); assertEquals("https://is1-ssl.mzstatic.com/4/300x300bb.jpg", find(x, a.copy(album = "Hits")))
        says(hit("Hits 2", "Various", 4)); assertEquals("", find(x, a.copy(album = "Hits", artist = "B"))); says(hit("Evil", "Daft Punk", 5, "evil.example")); assertEquals("", find(x, a.copy(album = "Evil"))); asked.clear(); find(x, a.copy(album = "Evil")); assertTrue(asked.isEmpty())
        // What Sink sent needs no question. When Apple says no, nobody asks for a minute, and nothing is remembered.
        assertEquals("https://a.mzstatic.com/x", find(x, a.copy(album = "New", art = "https://a.mzstatic.com/x"))); assertTrue(asked.isEmpty())
        down = true; find(x, a.copy(album = "New")); find(x, a.copy(album = "Newer")); assertEquals(1, asked.size); down = false; time += 61_000; says(hit("New", "Daft Punk", 6)); assertEquals("https://is1-ssl.mzstatic.com/6/300x300bb.jpg", find(x, a.copy(album = "New")))
        says(hit("The Show", "", 7)); assertEquals("https://is1-ssl.mzstatic.com/7/300x300bb.jpg", find(x, Listen("Ep", "The Show", "", true, hour, "pod"))); assertTrue("media=podcast" in asked.last())
    }
}
