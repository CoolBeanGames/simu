package com.simu.app

import androidx.compose.ui.test.*
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import java.util.UUID

/** Friends against the Firebase emulator, with the real rules of Sink Accounts. Sink's own projects are stand-ins that everyone may read and nobody may write. */
class SocialTest : UiTest() {
    /** With a letter first: the search has to cope with "Ann b2c4d5" as well as "Ann B2c4d5". */
    private val id = "b" + UUID.randomUUID().toString().take(5)
    private val accounts = Firebase("demo-accounts", "fake", emulator = true)

    private fun send(method: String, path: String, body: String) = (URL("http://127.0.0.1:8080/$path").openConnection() as HttpURLConnection).run {
        requestMethod = method; doOutput = true; setRequestProperty("Content-Type", "application/json"); setRequestProperty("Authorization", "Bearer owner")
        outputStream.use { it.write(body.encodeToByteArray()) }; assertEquals(200, responseCode)
    }
    /** As that app would have written it. */
    private fun has(project: String, path: String, fields: JSONObject) = Firebase(project, "", emulator = true).merge(Session("", "", "owner"), path, fields, fields.keys().asSequence().toList(), listOf("ts"))
    private fun profile(h: String, name: String, bio: String = "") = has("demo-accounts", "profiles/$h", JSONObject().put("user", h).put("name", name).put("photo", "").put("banner", "").put("bio", bio))
    private fun follows(h: String) = accounts.get(null, "profiles/$h", listOf("friends"))!!.fields.optJSONArray("friends")?.toString().orEmpty()

    @Before fun sink() {
        assumeTrue(System.getenv("FIRESTORE_EMULATOR_HOST") != null)
        val open = "rules_version = '2'; service cloud.firestore { match /databases/{d}/documents { match /{x=**} { allow read: if true; allow write: if false; } } }"
        for (p in listOf("demo-sink", "demo-pod")) send("PUT", "emulator/v1/projects/$p:securityRules", JSONObject().put("rules", JSONObject().put("files", JSONArray().put(JSONObject().put("name", "r").put("content", open)))).toString())
        val face = android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888).run { eraseColor(android.graphics.Color.rgb(214, 90, 40)); java.io.ByteArrayOutputStream().also { compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray() }
        profile("ann$id", "Ann $id", "Music all day"); profile("bob$id", "Bob $id"); profile("gone$id", "Ann Gone"); has("demo-accounts", "profiles/ann$id", JSONObject().put("photo", Base64.getEncoder().encodeToString(face)))
        has("demo-sink", "removed/gone$id", JSONObject().put("by", "haptic"))
        has("demo-sink", "users/ann$id", JSONObject().put("user", "ann$id").put("name", "old name").put("level", 12).put("deletedPosts", JSONArray().put("p3")))
        val now = System.currentTimeMillis()
        fun post(p: String, n: String, text: String, min: Int) = has(p, "posts/ann$id-$n", JSONObject().put("user", "ann$id").put("text", text).put("at", now - min * 60_000L))
        post("demo-sink", "p1", "Can't stop playing **this** one by ![Daft Punk] with @bob$id", 5); post("demo-pod", "p2", "New episode of ![The Show](https://example.com/feed) is great", 90); post("demo-sink", "p3", "deleted elsewhere", 1)
        has("demo-sink", "posts/bob$id-x", JSONObject().put("user", "bob$id").put("text", "not hers").put("at", now))
    }
    private fun signIn(h: String) {
        a.app.account.signIn { """{"sub":"$h","email":"$h@example.com","email_verified":true}""" }; ui.waitUntil(15_000) { a.app.account.state.value.run { !busy && me != null } }
        a.app.account.create(h); ui.waitUntil(15_000) { a.app.account.state.value.run { !busy && me?.complete == true } }
    }
    private val social get() = a.app.social
    private fun tab() { ui.runOnUiThread { a.nav.ask = null; a.nav.pages.clear(); a.nav.tab = FRIENDS }; ui.waitForIdle() }

    @Test fun followingSearchingAndReadingAFeed() {
        tab(); waitText("Sign in with Sink"); shot("110-friends-signed-out")
        val h = "me$id"; store.settings[NowPlaying.KEY] = "0"; store.settings[Posts.KEY] = "0"; signIn(h); waitText("You don't follow anyone yet")
        // Search, by the start of a name in any capitals or of the user name. Deleted people aren't found.
        press(android.view.KeyEvent.KEYCODE_BUTTON_SELECT); assertTrue(a.nav.ask is Type); ui.onNodeWithTag("text").performTextInput("ann"); press(KeyEventStart); waitText("Ann $id"); shot("111-people")
        assertEquals(listOf("ann$id"), social.search("ANN $id").map { it.handle } ); assertEquals(listOf("bob$id"), social.search("@bob$id").map { it.handle }); assertTrue(social.search("ann").none { it.handle == "gone$id" }); assertTrue(social.search("  ").isEmpty())
        // The page and its feed: both apps, newest first, without the deleted one.
        ui.runOnUiThread { a.nav.pages.clear(); a.nav.open(PersonPage("ann$id")) }; waitText("Can't stop playing this one by Daft Punk with @bob$id"); waitText("from Pod-Sink"); waitText("Music all day"); waitText("Level 12"); shot("112-person")
        val feed = social.feed("ann$id"); assertEquals(listOf("sink", "pod"), feed.map { it.from }); assertEquals("New episode of The Show is great", feed[1].text)
        // Follow: in the shared list, and someone followed meanwhile in another app stays.
        has("demo-accounts", "profiles/$h", JSONObject().put("friends", JSONArray().put("bob$id")).put("friendsAt", System.currentTimeMillis() + 60_000)); val at = accounts.get(null, "profiles/$h")!!.fields.getLong("friendsAt")
        press(A); ui.waitUntil(10_000) { follows(h).contains("ann$id") }; assertEquals("""["bob$id","ann$id"]""", follows(h)); assertTrue(accounts.get(null, "profiles/$h")!!.fields.getLong("friendsAt") > at); waitText("You follow Ann"); ui.onNodeWithText("Follow").assertDoesNotExist(); press(KeyEventStart); waitText("Unfollow"); press(B)
        tab(); social.open(true); waitText("Bob $id"); ui.waitUntil(10_000) { !social.state.value.busy }; assertEquals(listOf("Ann $id", "Bob $id"), social.state.value.friends!!.map { it.title }); ui.waitForIdle(); shot("113-friends")
        ui.runOnUiThread { a.nav.spot("tab$FRIENDS").intValue = 1 }; ui.waitForIdle(); press(X); assertTrue(a.nav.ask is Choose); shot("114-friend-menu"); press(down, A); ui.waitUntil(10_000) { follows(h) == """["bob$id"]""" }
        // Without internet the tab still shows who they are; signed out it shows nobody.
        val kept = Social(a.app, a.app.account, Firebase("demo-accounts", "fake"), listOf(SinkApp("sink", "Sink", Firebase("demo-nowhere", "")))); kept.open(); assertEquals(listOf("Bob $id"), kept.state.value.friends!!.map { it.title })
        a.app.account.signOut(); ui.waitUntil(5_000) { a.app.account.state.value.me == null }; ui.waitForIdle(); waitText("Sign in with Sink"); assertNull(social.state.value.friends)
    }

    @Test fun whatIsPlayedShowsWhileItRuns() {
        val h = "play$id"; store.settings[Posts.KEY] = "0"; load(); cores("snes9x"); signIn(h); val g = store.library.value.byId["snes/Chrono Trigger (USA).sfc"]!!
        fun doc() = accounts.get(null, "playing/$h")?.fields
        // Nothing leaves the device before the person agreed.
        ui.runOnUiThread { a.play(g) }; ui.waitUntil(10_000) { store.settings["session"].isNotEmpty() }; runBlocking { a.app.playing.sync().join() }; assertNull(doc())
        tab(); waitText("Show what you play?"); shot("115-ask-to-share"); press(A); ui.waitUntil(10_000) { doc() != null }
        doc()!!.let { assertEquals("Chrono Trigger", it.getString("title")); assertEquals("Super Nintendo", it.getString("detail")); assertEquals("simu", it.getString("app")); assertTrue(it.getBoolean("on")); assertTrue(Now.of(it).live()); assertFalse(Now.of(it).live(System.currentTimeMillis() + 5 * 3600_000L)) }
        RetroLink.running(a).delete(); a.app.emulators.ended(); ui.waitUntil(10_000) { doc()?.getBoolean("on") == false }
        ui.waitUntil(5_000) { store.settings[NowPlaying.SENT] == h }
        // Friends who play come first, and whoever was selected stays selected.
        has("demo-accounts", "profiles/$h", JSONObject().put("friends", JSONArray().put("ann$id").put("bob$id")).put("friendsAt", 5L)); tab(); social.open(true); ui.waitUntil(10_000) { social.state.value.run { !busy && friends?.size == 2 } }; ui.waitForIdle(); ui.runOnUiThread { a.nav.spot("tab$FRIENDS").intValue = 1 }; ui.waitForIdle()
        has("demo-accounts", "playing/bob$id", JSONObject().put("user", "bob$id").put("app", "simu").put("title", "Final Fantasy VII").put("detail", "PlayStation").put("at", System.currentTimeMillis() - 20 * 60_000).put("on", true)); social.open(true); waitText("Playing Final Fantasy VII"); assertEquals("bob$id", social.state.value.friends!![0].handle); assertEquals(2, a.nav.spot("tab$FRIENDS").intValue); ui.runOnUiThread { a.nav.spot("tab$FRIENDS").intValue = 1 }; shot("116-friend-plays")
        press(A); waitText("started 20 min ago"); shot("117-person-plays")
        // Turned off, it is gone.
        ui.runOnUiThread { a.nav.pages.clear(); a.nav.open(ListPage("account")) }; waitText("Show what I play"); shot("118-account"); a.app.playing.share(false); ui.waitUntil(10_000) { doc() == null }
    }

    @Test fun whatFriendsListenToInSinkAndPodSink() {
        val h = "ear$id"; store.settings[NowPlaying.KEY] = "0"; store.settings[Posts.KEY] = "0"; signIn(h); has("demo-accounts", "profiles/$h", JSONObject().put("friends", JSONArray().put("ann$id").put("bob$id")).put("friendsAt", 5L)); val now = System.currentTimeMillis()
        fun song(t: String, min: Int, album: String = "Discovery", podcast: Boolean = false) = JSONObject().put("title", t).put("artist", if (podcast) "The Show" else "Daft Punk").put("album", album).put("podcast", podcast).put("at", now - min * 60_000L)
        fun user(p: String, who: String, playing: Boolean, n: JSONObject, vararg recent: JSONObject) = has(p, "users/$who$id", JSONObject().put("user", who + id).put("listening", JSONObject().put("playing", playing).put("now", n).put("recent", JSONArray(recent.toList()))))
        user("demo-sink", "bob", true, song("Digital Love", 2), song("Digital Love", 2), song("Aerodynamic", 6), song("Voyager", 9), song("Thriller", 200, "Thriller")); user("demo-pod", "bob", true, song("Episode 12", 30, "", true), song("Episode 12", 30, "", true))
        user("demo-pod", "ann", true, song("Too long ago", 50, "", true))
        social.open(true); ui.waitUntil(10_000) { social.state.value.run { !busy && listening.isNotEmpty() } }
        assertEquals("the newer of both, and nobody whose phone went silent", mapOf("bob$id" to "Digital Love"), social.state.value.listening.mapValues { it.value.title }); assertEquals(listOf("bob$id", "ann$id"), social.state.value.friends!!.map { it.handle })
        tab(); ui.runOnUiThread { a.nav.spot("tab$FRIENDS").intValue = 1 }; waitText("Listening to Digital Love by Daft Punk"); waitText("in Sink"); shot("120-friend-listens")
        has("demo-accounts", "playing/bob$id", JSONObject().put("user", "bob$id").put("app", "simu").put("title", "Final Fantasy VII").put("detail", "PlayStation").put("at", now).put("on", true)); social.open(true); waitText("Playing Final Fantasy VII"); waitText("PlayStation · Listening to Digital Love"); shot("121-plays-and-listens")
        press(A); waitText("Listened to 3 songs of Discovery by Daft Punk"); waitText("Listened to Episode 12 from The Show"); shot("122-person-listens")
        assertEquals(listOf("not hers", "Listened to 3 songs of Discovery by Daft Punk", "Listened to Episode 12 from The Show", "Listened to Thriller by Daft Punk"), social.feed("bob$id").map { it.text }.let { it.sortedBy { t -> if (t == "not hers") 0 else 1 } })
        assertNull(listensNow(JSONObject().put("playing", false).put("now", song("x", 1)), "sink", now)); assertNull(listensNow(null, "sink", now))
    }

    @Test fun whatIsPlayedAndEarnedGoesToTheFeed() {
        val h = "post$id"; load(); signIn(h); val own = Firebase("demo-own", "fake", emulator = true); val g = store.library.value.byId["snes/Chrono Trigger (USA).sfc"]!!
        fun mine() = social.feed(h).map { it.text }
        fun until(vararg t: String) = ui.waitUntil(10_000) { mine().toSet() == t.toSet() }
        // Nothing before the person agreed, and nothing from before that either.
        store.onPlayed(g.id, 3600); runBlocking { a.app.posts.sync().join() }; assertTrue(mine().isEmpty())
        tab(); waitText("Show what you play?"); press(down, A); waitText("Post what you play and earn?"); shot("123-ask-to-post"); press(A); assertTrue(a.app.posts.on); assertFalse(a.app.playing.on); Thread.sleep(1100)
        store.onPlayed(g.id, 60); store.onPlayed(g.id, 42 * 60); until("Played Chrono Trigger (Super Nintendo) for 42 min"); store.onPlayed(g.id, 38 * 60); until("Played Chrono Trigger (Super Nintendo) for 1 h 20 min")
        val date = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.ROOT).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date()); fun won(n: Int, t: String, at: String = date) = RaAchievement(n, t, "", 5, "1", at, false, "Super Metroid")
        a.app.posts.earned(listOf(won(1, "Morph"), won(9, "Long ago", "2020-01-01 10:00:00"))); a.app.posts.sync(); until("Played Chrono Trigger (Super Nintendo) for 1 h 20 min", "Earned “Morph” in Super Metroid")
        a.app.posts.earned(listOf(won(2, "Bombs"), won(1, "Morph"))); store.onAwards(listOf(Award("games-1", "Press start", "Play your first game", 25, 1, 1)))
        until("Played Chrono Trigger (Super Nintendo) for 1 h 20 min", "Earned 2 achievements in Super Metroid: Morph, Bombs", "Unlocked the trophy “Press start” in Simu")
        // Everyone's latest, with the friends' posts from Sink.
        has("demo-accounts", "profiles/$h", JSONObject().put("friends", JSONArray().put("ann$id")).put("friendsAt", 5L)); social.open(true); ui.waitUntil(10_000) { social.state.value.run { !busy && friends?.size == 1 } }
        assertEquals(setOf(h, "ann$id"), social.latest().map { it.user }.toSet()); assertTrue("deleted ones stay away", social.latest().none { it.text == "deleted elsewhere" }); tab(); waitText("Latest"); ui.runOnUiThread { a.nav.spot("tab$FRIENDS").intValue = 0 }; shot("124-latest-tile"); press(A); waitText("Earned 2 achievements"); waitText("from Pod-Sink"); shot("125-latest")
        // The person deletes one: it goes, the other apps are told, and it doesn't come back.
        ui.runOnUiThread { a.nav.pages.clear(); a.nav.open(PersonPage(h)) }; waitText("Played Chrono Trigger"); shot("126-own-feed"); ui.onNodeWithText("Played Chrono Trigger", substring = true).performClick(); waitText("Delete this post"); shot("127-own-post"); press(down, A)
        until("Earned 2 achievements in Super Metroid: Morph, Bombs", "Unlocked the trophy “Press start” in Simu"); ui.waitUntil(10_000) { own.get(null, "users/$h")!!.fields.optJSONArray("deletedPosts")?.length() == 1 }
        val gone = own.get(null, "users/$h")!!.fields.getJSONArray("deletedPosts").getString(0); assertTrue(gone.startsWith("play-")); store.onPlayed(g.id, 3600); runBlocking { a.app.posts.sync().join() }; assertEquals(2, mine().size)
        // Off: what is there stays, nothing new comes.
        a.app.posts.share(false); store.onPlayed("snes/EarthBound (USA).sfc", 3600); runBlocking { a.app.posts.sync().join() }; assertEquals(2, mine().size)
        ui.runOnUiThread { a.nav.ask = null; a.nav.pages.clear(); a.nav.open(ListPage("account")) }; waitText("Post what I play and earn"); shot("128-account")
    }

    @Test fun aPostSaysWhatHappened() {
        val many = (1..7).associate { "$it" to "A$it" }
        assertEquals("Earned 7 achievements in X: A1, A2, A3, A4, A5 and 2 more", Own("", Own.EARNED, "X", "", 0, items = many).text); assertEquals("Played X (PSP) for 2 h", Own("", Own.PLAY, "X", "PSP", 0, 7200).text)
        assertEquals(1767168900000, Posts.utc("2025-12-31 08:15:00")); assertNull(Posts.utc("?")); assertTrue(Own("", Own.EARNED, "x".repeat(2000), "", 0, items = many).text.length <= 1000)
    }

    @Test fun followsFromBeforeSinkAccountsKeptThem() {
        val h = "old$id"; signIn(h); has("demo-sink", "users/$h", JSONObject().put("user", h).put("friends", JSONArray().put("bob$id")))
        social.open(true); ui.waitUntil(10_000) { social.state.value.friends?.size == 1 }
        val said = ArrayList<String>(); social.follow(Person("ann$id", "Ann"), true) { said += it }; ui.waitUntil(10_000) { said.isNotEmpty() }; assertEquals("You follow Ann", said[0]); assertEquals("the old ones stay", """["bob$id","ann$id"]""", follows(h))
    }

    @Test fun offlineIsSaidOnce() {
        val s = Social(a.app, a.app.account, Firebase("demo-accounts", "fake"), listOf(SinkApp("sink", "Sink", Firebase("demo-x", ""))))
        s.open(); assertNull("signed out: nothing to load", s.state.value.friends); assertFalse(s.state.value.busy)
    }

    @Test fun wordsOfAPost() {
        assertEquals("Hi Name and The Show\nquote it", plainPost("# Hi ![Name] and [The Show](https://x.org/a)\n> `quote` it")); assertEquals("my__name 2 * 3 [", plainPost("my__name 2 * 3 ["))
        assertEquals("just now", ago(5, 6)); assertEquals("3 h ago", ago(0, 3 * 3600_000L + 5))
    }
}
private const val KeyEventStart = android.view.KeyEvent.KEYCODE_BUTTON_START
