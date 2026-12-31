package com.simu.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.security.MessageDigest

/** A small RetroAchievements that follows the real one's rules (RAWeb, AwardAchievementAction). */
class FakeRa : Http() {
    var up = true; var broken = false; var html = false; var token = "TOKEN"
    val unlocks = LinkedHashMap<Int, Long>(); val asked = ArrayList<Map<String, String>>(); val agents = HashSet<String>()
    var now = 1_800_000_000L
    fun ask(vararg q: Pair<String, String>) = q.joinToString("&") { "${it.first}=${enc(it.second)}" }
    private fun a(id: Int, flags: Int = 3) = JSONObject(mapOf("ID" to id, "Title" to "A$id", "Description" to "Do $id", "Points" to 5, "BadgeName" to "$id", "Flags" to flags, "BadgeURL" to "https://media.retroachievements.org/Badge/$id.png"))

    override fun bytes(url: String, headers: Map<String, String>, method: String, body: ByteArray?): ByteArray {
        if (!up) throw IOException("no connection")
        if (url.startsWith(RetroAchievements.MEDIA)) return "PNG$url".encodeToByteArray()
        assertEquals(RaOffline.SERVER, url)
        if (broken) throw HttpError(503, "busy")
        if (html) return "<html>Welcome to our hotel".encodeToByteArray()
        agents += headers.getValue("User-Agent")
        val q = body!!.decodeToString().split('&').associate { it.substringBefore('=') to java.net.URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        asked += q
        if (q["r"] == "login2" && q["p"] != "right" && q["t"] != token) throw HttpError(401, """{"Success":false,"Error":"Invalid user/password combination. Please try again."}""")
        if (q["r"] != "login2" && q["t"] != token) throw HttpError(401, """{"Success":false,"Error":"Invalid user/token combination."}""")
        return when (q["r"]) {
            "login2" -> JSONObject(mapOf("Success" to true, "User" to "Ada", "Token" to token, "Score" to 0, "SoftcoreScore" to 100))
            "achievementsets" -> if (q["m"] == "unknown") throw HttpError(404, """{"Success":false,"Error":"Unknown game."}""") else JSONObject(mapOf("Success" to true, "GameId" to 7, "Title" to "Quest", "ImageIconUrl" to "https://media.retroachievements.org/Images/1.png",
                "Sets" to JSONArray().put(JSONObject(mapOf("GameId" to 7, "Achievements" to JSONArray(listOf(a(RaOffline.WARNING), a(1), a(2), a(3), a(9, 5))))))))
            "startsession" -> JSONObject(mapOf("Success" to true, "ServerNow" to now, "HardcoreUnlocks" to JSONArray(), "Unlocks" to JSONArray(unlocks.map { (k, v) -> JSONObject(mapOf("ID" to k, "When" to v)) })))
            "unlocks" -> JSONObject(mapOf("Success" to true, "UserUnlocks" to JSONArray(if (q["h"] == "1") emptyList<Int>() else unlocks.keys.toList())))
            "awardachievement" -> {
                val id = q["a"]!!.toInt(); val o = q["o"]?.toLong() ?: 0
                val sum = MessageDigest.getInstance("MD5").digest("$id${q["u"]}${q["h"]}${if (o != 0L) "$id$o" else ""}".encodeToByteArray()).joinToString("") { "%02x".format(it) }
                assertEquals("the server checks this", sum, q["v"]); assertTrue(o in 0..14 * 86400)
                if (id !in 1..3) throw HttpError(404, """{"Success":false,"Error":"Unknown achievement."}""")
                if (id in unlocks) JSONObject(mapOf("Success" to false, "Error" to "User already has this achievement unlocked.", "AchievementID" to id, "AchievementsRemaining" to 3 - unlocks.size)) else { unlocks[id] = now - o; JSONObject(mapOf("Success" to true, "AchievementID" to id, "AchievementsRemaining" to 3 - unlocks.size)) }
            }
            else -> JSONObject(mapOf("Success" to true))
        }.toString().encodeToByteArray()
    }
}

@RunWith(RobolectricTestRunner::class) @Config(application = android.app.Application::class, sdk = [34])
class RaOfflineTest {
    private val dir = Files.createTempDirectory("ra").toFile()
    private val web = FakeRa()
    private fun ra() = RaOffline(dir, web) { web.now * 1000 }.also { }
    private fun RaOffline(dir: File, http: Http, now: () -> Long) = RaOffline(dir, http, { true }, now)
    private val me = arrayOf("u" to "Ada", "t" to "TOKEN")
    private fun RaOffline.ask(r: String, vararg q: Pair<String, String>) = answer(web.ask("r" to r, *me, *q), "Simu/1 (Android 14) snes9x_libretro/1.6")
    private fun award(id: Int) = arrayOf("a" to "$id", "h" to "0", "m" to "abc", "v" to MessageDigest.getInstance("MD5").digest("${id}Ada0".encodeToByteArray()).joinToString("") { "%02x".format(it) })
    private fun ids(r: RaReply) = r.json!!.getJSONArray("Unlocks").objects().map { it.getInt("ID") }.toSet()

    @Test fun aGameKnownOnceWorksWithoutInternet() {
        ra().run { assertTrue(ask("login2").good); assertTrue(ask("achievementsets", "m" to "ABC").good); ask("startsession", "g" to "7"); ask("awardachievement", *award(1)) }
        assertEquals(setOf(1), web.unlocks.keys); assertTrue(ra().waiting("Ada").isEmpty())
        web.up = false
        // Simu and RetroArch were closed meanwhile.
        ra().run {
            assertEquals("TOKEN", ask("login2").json!!.getString("Token"))
            assertEquals("Quest", ask("achievementsets", "m" to "abc").json!!.getString("Title"))
            assertEquals(setOf(1, RaOffline.WARNING), ids(ask("startsession", "g" to "7", "m" to "abc")))
            assertTrue(ask("ping", "g" to "7").good)
            ask("awardachievement", *award(2)).json!!.let { assertTrue(it.getBoolean("Success")); assertEquals(1, it.getInt("AchievementsRemaining")); assertEquals(105, it.getInt("SoftcoreScore")) }
            assertEquals("unofficial ones and the warning don't count", 0, ask("awardachievement", *award(3)).json!!.getInt("AchievementsRemaining"))
        }
        assertEquals("a new start knows them", setOf(1, 2, 3, RaOffline.WARNING), ids(ra().ask("startsession", "g" to "7")))
        val earned = web.now; web.now += 3 * 86400
        assertEquals("Couldn't reach RetroAchievements.", ra().send("Ada", "TOKEN"))
        ra().game(7, "ada")!!.run { assertEquals(3, have); assertEquals(3, total); assertEquals(listOf(false, true, true), achievements.map { it.waiting }) }
        web.up = true
        assertNull(ra().send("Ada", "TOKEN"))
        assertEquals("with the time it really happened", earned, web.unlocks[2]); assertEquals(earned, web.unlocks[3]); assertTrue(ra().waiting("Ada").isEmpty())
        assertTrue("always by its own name", web.agents.all { it.startsWith("Simu/") })
    }

    @Test fun nothingIsLostWhenTheServerHasTrouble() {
        ra().run { ask("login2"); ask("achievementsets", "m" to "abc") }
        web.broken = true; assertTrue(ra().ask("awardachievement", *award(1)).good); web.broken = false
        web.html = true; assertTrue("a hotel's sign-in page is no answer", ra().ask("awardachievement", *award(2)).good); web.html = false
        assertEquals(listOf(1, 2), ra().waiting("Ada").map { it.id }.sorted())
        // An expired sign-in keeps them too.
        web.token = "NEW"; assertEquals("RetroAchievements wants you to sign in again.", ra().send("Ada", "TOKEN")); assertEquals(2, ra().waiting("Ada").size)
        assertTrue("somebody else's aren't sent", ra().waiting("Bob").isEmpty())
        web.now += 60 * 86400; assertNull(ra().send("Ada", "NEW")); assertEquals("14 days at most", setOf(web.now - 14 * 86400), web.unlocks.values.toSet())
        // What it has already, or doesn't know, is done.
        assertFalse(RaOffline(dir, web) { web.now * 1000 }.answer(web.ask("r" to "awardachievement", "u" to "Ada", "t" to "NEW", *award(1)), "Simu/1").good); assertTrue(ra().waiting("Ada").isEmpty())
        assertEquals(404, ra().answer(web.ask("r" to "awardachievement", "u" to "Ada", "t" to "NEW", *award(50)), "Simu/1").status); assertTrue(ra().waiting("Ada").isEmpty())
    }

    @Test fun startingOnlineSendsWhatWaitsFirst() {
        ra().run { ask("login2"); ask("achievementsets", "m" to "abc") }
        web.up = false; ra().ask("awardachievement", *award(2)); web.up = true
        assertEquals(setOf(2, RaOffline.WARNING), ids(ra().ask("startsession", "g" to "7"))); assertEquals(setOf(2), web.unlocks.keys)
    }

    @Test fun strangersGetNothing() {
        web.up = false
        assertEquals(503, ra().ask("login2").status); assertEquals(503, ra().ask("achievementsets", "m" to "abc").status)
        web.up = true; assertEquals("Invalid user/password combination. Please try again.", ra().signIn("Ada", "wrong", "Simu/1").first)
        assertNull(ra().signIn("Ada", "right", "Simu/1").first); assertFalse("the password isn't kept", dir.walk().filter { it.isFile }.any { "right" in it.readText() })
        web.up = false; assertEquals("another key", 503, ra().answer(web.ask("r" to "login2", "u" to "Ada", "t" to "OTHER"), "x").status)
    }

    @Test fun listsComeBeforeTheFirstStart() {
        web.unlocks[1] = 5
        assertTrue(ra().fetch("Ada", "TOKEN", "Simu/1", 7, listOf("AAA", "bbb"), earned = true)!!); assertEquals(1, ra().count())
        ra().badges(7); assertTrue(ra().badge("1_lock").exists())
        web.up = false
        assertTrue(ra().ask("achievementsets", "m" to "bbb").good); assertEquals(setOf(1, RaOffline.WARNING), ids(ra().ask("startsession", "g" to "7")))
        assertNull("offline isn't a refusal", ra().fetch("Ada", "TOKEN", "Simu/1", 8, listOf("ccc"), earned = false))
    }

    @Test fun emulatorsReachItOverTheirOwnConnection() {
        ra().run { ask("login2"); ask("achievementsets", "m" to "abc"); badges(7) }
        web.up = false
        val s = RaServer(ra())
        assertTrue("RetroArch has 64 bytes for it", s.host.length < 64)
        fun get(url: String, post: String? = null) = (URL(url).openConnection() as HttpURLConnection).run {
            if (post != null) { doOutput = true; outputStream.use { it.write(post.encodeToByteArray()) } }
            responseCode to (if (responseCode < 400) inputStream else errorStream)?.readBytes()?.decodeToString().orEmpty()
        }
        repeat(3) { assertEquals(200, get("${s.host}/dorequest.php", web.ask("r" to "login2", *me)).first) }
        val set = get("${s.host}/dorequest.php", web.ask("r" to "achievementsets", *me, "m" to "abc")).second
        val badge = JSONObject(set).getJSONArray("Sets").getJSONObject(0).getJSONArray("Achievements").getJSONObject(1).getString("BadgeURL")
        assertEquals("${s.host}/Badge/1.png", badge); assertEquals("PNGhttps://media.retroachievements.org/Badge/1.png", get(badge).second)
        assertEquals("only who knows the address", 404, get(s.host.dropLast(1) + "x/dorequest.php", web.ask("r" to "login2", *me)).first)
        assertEquals(503, get("${s.host}/Badge/../login.json").first.let { if (it == 404) 503 else it })
        s.close()
    }
}
