package com.simu.app

import android.app.NotificationManager
import android.content.Intent
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

/** Alerts and hints against a pretend sinkme.app and a pretend Google. */
class AlertsTest : UiTest() {
    private val day = 24 * 3600_000L
    private val said = CopyOnWriteArrayList<String>()
    @Volatile private var code = 204
    @Volatile private var fcm = true
    @Volatile private var others = "{}"
    private val web = object : Http() {
        override fun bytes(url: String, headers: Map<String, String>, method: String, body: ByteArray?): ByteArray {
            if (!online) throw java.io.IOException("offline")
            val path = url.removePrefix("https://test")
            if (method == "GET") return """{"web":"k","fcm":$fcm,"apps":$others}""".encodeToByteArray()
            said += "$method $path${if ("Authorization" in headers) " signed" else ""} ${body?.decodeToString().orEmpty()}"
            if (code !in 200..299) throw HttpError(code, "")
            return ByteArray(0)
        }
    }
    private var token = "one"; @Volatile private var online = true; private var on = true; private var time = 1000 * day; private var allowed = true; private val here = HashSet<String>()
    private val google = object : Courier {
        override val there get() = on
        override fun address() = token
        override fun forget() { if (!online) throw java.io.IOException("offline"); said += "forget $token"; token += "+" }
    }
    /** One for all: on Windows such a file can't be written twice. */
    private val kept by lazy { Settings(java.io.File(a.noBackupFilesDir, "alerts.json")) }
    private fun make() = Alerts(a.app, store, a.app.account, a.app.social, AlertServer("https://test", web, Alerts.token(a.app.account)), google, { allowed }, { it in here }, kept, { time })
    private fun said(op: () -> Unit): List<String> { said.clear(); op(); return said.toList() }
    private fun Alerts.now() = runBlocking { sync().join() }
    private fun signIn(h: String) {
        a.app.account.signIn { """{"sub":"$h","email":"$h@example.com","email_verified":true}""" }; ui.waitUntil(15_000) { a.app.account.state.value.run { !busy && me != null } }
        a.app.account.create(h); ui.waitUntil(15_000) { a.app.account.state.value.run { !busy && me?.complete == true } }
    }
    private fun reg(a: String, vararg want: String) = "POST /api/alerts signed " + JSONObject().put("app", "simu").put("fcm", a).put("want", org.json.JSONArray(want.toList()))
    private val usual = arrayOf("comments", "mentions", "likes", "follows")

    @Before fun begin() { assumeTrue(System.getenv("FIRESTORE_EMULATOR_HOST") != null); openSignUp() }

    @Test fun registersTakesBackAndShows() {
        val h = "al" + UUID.randomUUID().toString().take(6); store.settings[NowPlaying.KEY] = "0"; store.settings[Posts.KEY] = "0"
        assertFalse("switched off until the owner's key is there", a.app.alerts.there); assertFalse(Push.there)
        var x = make(); assertEquals("nobody is signed in", emptyList<String>(), said { x.now() }); signIn(h)
        // Not before the server can send, and not without Android's permission.
        fcm = false; assertEquals(emptyList<String>(), said { x.now() }); fcm = true; assertEquals("not asked again at once", emptyList<String>(), said { x.now() }); time += day
        allowed = false; assertEquals(emptyList<String>(), said { x.now() }); allowed = true
        assertEquals(listOf(reg("one", *usual)), said { x.now() }); assertEquals(emptyList<String>(), said { x.now(); make().now() }); assertNull(x.due())
        // Again after a week, for a new address and for another switch.
        time += 8 * day; assertEquals(listOf(reg("one", *usual)), said { x.now() })
        token = "two"; assertEquals(setOf(reg("two", *usual), "DELETE /api/alerts {\"address\":\"one\"}"), said { x.now() }.toSet())
        assertEquals(listOf(reg("two", *usual, "posts")), said { runBlocking { x.want(Alert.POSTS, true).join() } })
        // SinkMe is on this phone and alerts there: off by itself, but what was chosen stays.
        others = """{"sinkme":$time}"""; x.now(); assertEquals("installed isn't asked, so nothing changes", "", x.elsewhere.value); here += "app.sinkme.mobile"; assertEquals(listOf(reg("two", "posts")), said { x.now() }); assertEquals("sinkme", x.elsewhere.value)
        // What the person sees.
        a.app.alerts = x; ui.runOnUiThread { a.nav.ask = null; a.nav.pages.clear(); a.nav.open(ListPage("account")) }; waitText("Alerts"); ui.runOnUiThread { a.nav.open(ListPage("alerts")) }; waitText("SinkMe can show these"); waitText("New followers"); shot("160-alerts")
        others = "{}"; time += 9 * day; x.now(); assertEquals("", x.elsewhere.value)
        // An alert: once, for this person only, never about someone hidden or a kind that is off.
        val m = mapOf("v" to "1", "to" to h, "id" to "c:ann-12", "kind" to "comments", "by" to "ann", "name" to "Ann", "what" to "commented on your post", "text" to "Nice", "on" to "post:$h-shot-1", "at" to "5", "url" to "https://sinkme.app/p/1")
        val shown = a.getSystemService(NotificationManager::class.java)
        assertEquals("Ann commented on your post", x.arrived(m)!!.title); assertNull("once", x.arrived(m)); assertNull("also after a restart", make().arrived(m)); assertEquals(listOf("c:ann-12"), shown.activeNotifications.map { it.tag })
        for (bad in listOf("v" to "2", "to" to "eve", "kind" to "other", "by" to h, "by" to "A B", "what" to "", "on" to "post:$h-web-1", "on" to "listen:$h-1", "on" to "")) assertNull("$bad", x.arrived(m + ("id" to "c:z") + bad))
        assertEquals("https://sinkme.app/", x.arrived(m + ("id" to "c:b") + ("url" to "https://evil.example/"))!!.url)
        runBlocking { x.want(Alert.LIKES, false).join() }; assertNull(x.arrived(m + ("id" to "l:1") + ("kind" to "likes")))
        Firebase("demo-accounts", "fake", emulator = true).merge(Session("", "", "owner"), "moderated/bad$h", JSONObject().put("user", "bad$h").put("banned", true).put("by", "haptic"), listOf("user", "banned", "by"), listOf("ts")); a.app.social.open(true); ui.waitUntil(20_000) { a.app.social.hides("bad$h") }
        assertNull("banned", x.arrived(m + ("id" to "c:c") + ("by" to "bad$h")))
        // Signed out without internet: finished later, by whoever starts Simu next.
        online = false; code = 503; runBlocking { a.app.account.signOut().join() }; assertTrue(said { x.now() }.none { "POST" in it }); assertNotNull(x.due()); assertNull("nobody is signed in", x.arrived(m + ("id" to "c:d")))
        x = make(); online = true; code = 204; val back = said { x.now() }; assertEquals("forget two", back[0]); assertEquals("DELETE /api/alerts {\"address\":\"two\"}", back[1]); assertNull(x.due()); assertEquals(emptyList<String>(), said { x.now() })
        // A build without the values asks nobody anything.
        on = false; assertEquals(emptyList<String>(), said { make().now() })
    }

    @Test fun hintsAreSaidOnceAndOpeningAFollower() {
        val h = "hi" + UUID.randomUUID().toString().take(6); store.settings[NowPlaying.KEY] = "0"; store.settings[Posts.KEY] = "0"; val x = make()
        said.clear(); x.hint("posts"); Thread.sleep(2600); assertEquals("nobody is signed in", emptyList<String>(), said.toList()); signIn(h)
        code = 503; x.hint("posts"); x.hint("deleted"); x.hint("posts"); ui.waitUntil(5_000) { said.isNotEmpty() }; Thread.sleep(300)
        assertEquals("together, and never again", listOf("POST /api/live signed {\"look\":[\"posts\",\"deleted\"]}"), said.toList())
        ui.runOnUiThread { a.nav.pages.clear(); androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(a, Intent().putExtra(Alerts.PERSON, "ann")) }; assertEquals(PersonPage("ann"), a.nav.pages.single())
        ui.runOnUiThread { a.nav.pages.clear(); androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(a, Intent().putExtra(Alerts.PERSON, "../x")) }; assertTrue(a.nav.pages.isEmpty())
    }
}
