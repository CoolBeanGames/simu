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
        assumeTrue(System.getenv("FIRESTORE_EMULATOR_HOST") != null); openSignUp()
        val open = "rules_version = '2'; service cloud.firestore { match /databases/{d}/documents { match /{x=**} { allow read: if true; allow write: if false; } } }"
        for (p in listOf("demo-sink", "demo-pod")) send("PUT", "emulator/v1/projects/$p:securityRules", JSONObject().put("rules", JSONObject().put("files", JSONArray().put(JSONObject().put("name", "r").put("content", open)))).toString())
        val face = android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888).run { eraseColor(android.graphics.Color.rgb(214, 90, 40)); java.io.ByteArrayOutputStream().also { compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray() }
        profile("ann$id", "Ann $id", "Music all day"); profile("bob$id", "Bob $id"); profile("gone$id", "Ann Gone"); has("demo-accounts", "profiles/ann$id", JSONObject().put("photo", Base64.getEncoder().encodeToString(face)))
        has("demo-sink", "removed/gone$id", JSONObject().put("by", "haptic"))
        has("demo-sink", "users/ann$id", JSONObject().put("user", "ann$id").put("name", "old name").put("level", 12)); has("demo-own", "users/ann$id", JSONObject().put("user", "ann$id").put("deletedPosts", JSONArray().put("p3")))
        val now = System.currentTimeMillis()
        fun post(p: String, n: String, text: String, min: Int) = has(p, "posts/ann$id-$n", JSONObject().put("user", "ann$id").put("text", text).put("at", now - min * 60_000L))
        // Of Simu: one in its own project, one in Sink Accounts, one that was deleted.
        post("demo-own", "p1", "Played with @bob$id", 5); post("demo-accounts", "p2", "My best picture", 90); has("demo-accounts", "posts/ann$id-p2", JSONObject().put("app", "simu")); post("demo-own", "p3", "deleted elsewhere", 1)
        // Of everything else: none of this may show anywhere in Simu.
        post("demo-sink", "s1", "Can't stop playing this one", 4); post("demo-pod", "s2", "New episode of The Show", 3)
        for (app in listOf("web", "sink", "pod", "tracker", "")) { post("demo-accounts", "x$app", "from elsewhere: $app", 2); if (app.isNotEmpty()) has("demo-accounts", "posts/ann$id-x$app", JSONObject().put("app", app)) }
        has("demo-sink", "users/bob$id", JSONObject().put("user", "bob$id").put("listening", JSONObject().put("playing", true).put("now", JSONObject().put("title", "Song").put("artist", "Someone").put("at", now - 60_000)).put("recent", JSONArray().put(JSONObject().put("title", "Song").put("artist", "Someone").put("at", now - 60_000)))))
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
        press(android.view.KeyEvent.KEYCODE_BUTTON_SELECT); assertTrue(a.nav.ask is Type); ui.onNodeWithTag("text").performTextInput("ann $id"); press(KeyEventStart)      // every test here makes an Ann, and only the first few people fit on the page
        waitText("Ann $id"); shot("111-people")
        assertEquals(listOf("ann$id"), social.search("ANN $id").map { it.handle } ); assertEquals(listOf("bob$id"), social.search("@bob$id").map { it.handle }); assertTrue(social.search("ann").none { it.handle == "gone$id" }); assertTrue(social.search("  ").isEmpty())
        // The page and its feed: what was made in Simu, from both places, newest first, without the deleted one.
        ui.runOnUiThread { a.nav.pages.clear(); a.nav.open(PersonPage("ann$id")) }; waitText("Played with @bob$id"); waitText("My best picture"); ui.onAllNodesWithText("from ", substring = true).assertCountEquals(0); waitText("Music all day"); ui.onAllNodesWithText("Level", substring = true).assertCountEquals(0); shot("112-person")
        assertEquals(listOf("Played with @bob$id", "My best picture"), social.feed("ann$id").map { it.text }); assertTrue(social.feed("bob$id").isEmpty())
        // Follow: in the shared list, and someone followed meanwhile in another app stays.
        has("demo-accounts", "profiles/$h", JSONObject().put("friends", JSONArray().put("bob$id")).put("friendsAt", System.currentTimeMillis() + 60_000)); val at = accounts.get(null, "profiles/$h")!!.fields.getLong("friendsAt")
        press(A); ui.waitUntil(10_000) { follows(h).contains("ann$id") }; assertEquals("""["bob$id","ann$id"]""", follows(h)); assertTrue(accounts.get(null, "profiles/$h")!!.fields.getLong("friendsAt") > at); waitText("You follow Ann"); ui.onNodeWithText("Follow").assertDoesNotExist(); press(KeyEventStart); waitText("Unfollow"); press(B)
        tab(); social.open(true); waitText("Bob $id"); ui.waitUntil(10_000) { !social.state.value.busy }; assertEquals(listOf("Ann $id", "Bob $id"), social.state.value.friends!!.map { it.title }); ui.waitForIdle(); shot("113-friends")
        ui.runOnUiThread { a.nav.spot("tab$FRIENDS").intValue = 1 }; ui.waitForIdle(); press(X); assertTrue(a.nav.ask is Choose); shot("114-friend-menu"); press(down, A); ui.waitUntil(10_000) { follows(h) == """["bob$id"]""" }
        // Without internet the tab still shows who they are; signed out it shows nobody.
        val kept = Social(a.app, a.app.account, Firebase("demo-accounts", "fake"), Firebase("demo-nowhere", ""), Firebase("demo-nowhere", "")); kept.open(); assertEquals(listOf("Bob $id"), kept.state.value.friends!!.map { it.title })
        a.app.account.signOut(); ui.waitUntil(5_000) { a.app.account.state.value.me == null }; ui.waitForIdle(); waitText("Sign in with Sink"); assertNull(social.state.value.friends)
    }

    private fun staffDid(h: String, vararg f: Pair<String, Any>) = has("demo-accounts", "moderated/$h", JSONObject().put("user", h).put("by", "haptic").also { o -> f.forEach { (k, v) -> o.put(k, v) } })

    @Test fun bannedBlockedAndDeletedByStaffStayHidden() {
        val h = "hid$id"; store.settings[NowPlaying.KEY] = "0"; store.settings[Posts.KEY] = "0"; signIn(h); val now = System.currentTimeMillis()
        val ann = "ann$id"; val bob = "bob$id"; val cat = "cat$id"; profile(cat, "Cat $id")
        has("demo-accounts", "profiles/$h", JSONObject().put("friends", JSONArray().put(ann).put(bob).put(cat)).put("friendsAt", 5L))
        for (p in listOf(bob, cat)) {
            has("demo-accounts", "playing/$p", JSONObject().put("user", p).put("app", "simu").put("title", "Final Fantasy VII").put("detail", "PlayStation").put("at", now - 60_000).put("on", true))
            has("demo-accounts", "posts/$p-n", JSONObject().put("user", p).put("text", "from $p").put("at", now - 60_000).put("app", "simu"))
        }
        fun names() = social.state.value.friends?.map { it.handle }.orEmpty().toSet()
        fun load(vararg who: String) { social.open(true); ui.waitUntil(20_000) { social.state.value.run { !busy && error == null && friends != null } && names() == who.toSet() } }
        load(ann, bob, cat); assertEquals(setOf(bob, cat), social.latest().map { it.user }.filter { it != ann }.toSet()); assertEquals(setOf(bob, cat), social.state.value.playing.keys)

        // Staff delete a post that is still in the old place, and ban Bob. This person blocked Cat.
        staffDid(ann, "posts" to JSONArray().put("p1")); staffDid(bob, "banned" to true, "reason" to "spam")
        has("demo-accounts", "blocks/$h", JSONObject().put("user", h).put("items", JSONArray().put(cat)))
        load(ann)
        assertEquals(emptySet<String>(), social.state.value.playing.keys); assertEquals(listOf("p2"), social.feed(ann).map { it.id.substringAfter('-') }); assertEquals(setOf("$ann-p2"), social.latest().map { it.id }.toSet())
        for (p in listOf(bob, cat)) { assertNull(social.person(p)); assertTrue(social.feed(p).isEmpty()); assertNull(social.playing(p)); assertTrue(social.search("@$p").isEmpty()) }
        // Still followed: only hidden, and nothing was written.
        assertEquals("""["$ann","$bob","$cat"]""", follows(h))
        // Nobody else is told of the ban; staff are.
        assertNull(social.away(bob)); assertEquals("You blocked @$cat", social.away(cat)!!.title)
        has("demo-accounts", "tags/$h", JSONObject().put("tags", JSONArray()).put("developer", false).put("mod", true).put("tester", false).put("by", "haptic")); assertEquals(Away("@$bob is banned", "spam"), social.away(bob))
        ui.runOnUiThread { a.nav.pages.clear(); a.nav.open(PersonPage(cat)) }; waitText("You blocked @$cat"); shot("123-blocked")
        // A list that is private stays in its own file, and another person on this device doesn't get it.
        val file = File(a.noBackupFilesDir, "blocks.json"); assertTrue(cat in file.readText()); assertFalse(cat in File(a.noBackupFilesDir, "moderated.json").readText())

        // Without internet: as it was known last.
        val off = Social(a.app, a.app.account, Firebase("demo-accounts", "fake"), Firebase("demo-nowhere", ""), Firebase("demo-nowhere", "")); File(a.noBackupFilesDir, "friends.json").writeText(JSONObject().put("owner", h).put("friends", JSONArray(listOf(ann, bob, cat).map { Person(it).toJson() })).toString())
        off.open(); assertEquals(listOf(ann), off.state.value.friends!!.map { it.handle })

        // The ban is lifted, the block taken back: both are there again.
        staffDid(bob, "banned" to false, "reason" to ""); has("demo-accounts", "blocks/$h", JSONObject().put("items", JSONArray())); load(ann, bob, cat); assertEquals(1, social.feed(bob).count { it.text == "from $bob" })
        // Banned oneself.
        staffDid(h, "banned" to true, "reason" to "too loud"); social.open(true); ui.waitUntil(20_000) { social.state.value.run { !busy && banned == "too loud" } }; tab(); waitText("You're banned"); waitText("too loud"); shot("124-you-are-banned")
        a.app.account.signOut(); ui.waitUntil(5_000) { a.app.account.state.value.me == null && !file.exists() }
    }

    /** What one look costs, and that it doesn't look more often than it should. */
    @Test fun lookingForTheHiddenReadsLittle() {
        val dir = File(a.cacheDir, "hidden$id").apply { mkdirs() }; var t = 1_000_000_000L
        staffDid("one$id", "banned" to true); Thread.sleep(50); staffDid("two$id", "posts" to JSONArray().put("x"))
        fun hidden(emulator: Boolean = true) = Hidden(dir, Firebase("demo-accounts", "fake", emulator), a.app.account) { t }
        val x = hidden(); x.refresh(); assertTrue(x.banned("one$id")); assertEquals(listOf("two$id-x"), x.posts("two$id")); assertEquals(1, x.version)
        staffDid("one$id", "banned" to false); t += 60_000; x.refresh(); assertTrue("not before two minutes", x.banned("one$id")); t += 61_000; x.refresh(); assertFalse(x.banned("one$id")); assertEquals(2, x.version); t += 121_000; x.refresh(); assertEquals(2, x.version)
        // After the first time only what changed is asked for.
        val from = JSONObject(File(dir, "moderated.json").readText()).getLong("newest"); assertEquals(listOf("one$id"), accounts.changed(null, "moderated", "ts", from, 10, listOf("ts")).map { it.id })
        // No answer: the last list. None at all yet: it says so instead of showing everyone.
        hidden(false).let { it.refresh(); assertEquals(listOf("two$id-x"), it.posts("two$id")) }
        File(dir, "moderated.json").delete(); assertThrows(Exception::class.java) { hidden(false).refresh() }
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
        ui.runOnUiThread { a.nav.pages.clear(); a.nav.open(ListPage("account")) }; waitText("Show what I play"); shot("118-account"); runBlocking { a.app.playing.share(false).join() }; assertNull(doc())
        // While a game runs: others look for changes, and a deleted one is none. So it's off first, and gone the next time.
        store.settings["session"] = "${System.currentTimeMillis()} ${g.id}"; runBlocking { a.app.playing.share(true).join() }; assertEquals(true, doc()?.optBoolean("on")); runBlocking { a.app.playing.share(false).join() }; assertEquals(false, doc()?.optBoolean("on")); assertEquals("$h off", store.settings[NowPlaying.SENT])
        runBlocking { a.app.playing.sync().join() }; assertNull(doc()); assertEquals("", store.settings[NowPlaying.SENT]); store.settings["session"] = ""
    }

    /** Latest, a friend's tile and page, and alerts: only what was made in Simu. Comments and likes on that count wherever they were written. */
    @Test fun onlyWhatWasMadeInSimu() {
        val h = "only$id"; val ann = "ann$id"; val bob = "bob$id"; store.settings[NowPlaying.KEY] = "0"; store.settings[Posts.KEY] = "0"; signIn(h); has("demo-accounts", "profiles/$h", JSONObject().put("friends", JSONArray().put(ann).put(bob)).put("friendsAt", 5L)); val now = System.currentTimeMillis()
        fun plays(app: String) = has("demo-accounts", "playing/$bob", JSONObject().put("user", bob).put("app", app).put("title", "Final Fantasy VII").put("detail", "PlayStation").put("at", now).put("on", true))
        for (app in listOf("tracker", "web")) { plays(app); social.open(true); ui.waitUntil(10_000) { social.state.value.run { !busy && friends?.size == 2 } }; assertTrue(app, social.state.value.playing.isEmpty()); assertNull(social.playing(bob)) }
        tab(); ui.runOnUiThread { a.nav.spot("tab$FRIENDS").intValue = 2 }; waitText("Bob $id"); ui.onAllNodesWithText("Listening", substring = true).assertCountEquals(0); shot("120-friend")
        plays("simu"); assertEquals("Final Fantasy VII", social.playing(bob)?.title)
        assertEquals(listOf("Played with @$bob", "My best picture"), social.latest().map { it.text })
        ui.runOnUiThread { a.nav.pages.clear(); a.nav.open(PersonPage(bob)) }; waitText("Nothing posted in Simu yet"); waitText("Playing Final Fantasy VII"); shot("122-person")
        // Back from an opened post: still at the same one.
        val pic = "https://sinkme.app/img/$ann/abcdefgh12345678.jpg"; has("demo-accounts", "posts/$ann-p2", JSONObject().put("text", "My best picture\n$pic"))
        ui.runOnUiThread { a.nav.pages.clear(); a.nav.open(FeedPage) }; waitText("My best picture"); ui.onAllNodesWithText("elsewhere", substring = true).assertCountEquals(0); press(down); shot("161-latest"); assertEquals(1, a.nav.spot("feed").intValue); press(A); assertTrue(a.nav.pages.last() is PostPage); press(B); waitText("Played with @$bob"); ui.waitUntil(10_000) { a.nav.spot("feed").intValue == 1 }
        // Alerts name a thread. A reply is found through the comment it hangs on.
        fun comment(n: String, on: String) = has("demo-accounts", "comments/$bob-$n", JSONObject().put("user", bob).put("on", on).put("text", "Nice").put("at", now).put("app", "web"))
        comment("c1", "post:$ann-shot-1"); comment("c2", "cm:$bob-c1"); comment("c3", "post:$ann-web-1"); comment("c4", "cm:$bob-c3"); comment("c5", "listen:$ann-1")
        for (on in listOf("post:$ann-play-20270102-aa-bb", "post:$ann-review-x", "cm:$bob-c1", "cm:$bob-c2")) assertTrue(on, social.ofSimu(on))
        for (on in listOf("", "post:$ann-web-1", "post:$ann-1767168900123", "listen:$ann-1", "cm:$bob-c3", "cm:$bob-c4", "cm:$bob-c5", "cm:$bob-none")) assertFalse(on, social.ofSimu(on))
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
        // Earned in another emulator: only what RetroAchievements tells about the time it was open, once, as one post.
        fun told(vararg x: RaAchievement) { a.app.wins.told(x.toList()); a.app.posts.sync() }
        told(won(1, "Morph")); runBlocking { a.app.posts.sync().join() }; assertEquals(1, mine().size)
        a.app.wins.outside(System.currentTimeMillis() - 3600_000, System.currentTimeMillis()); told(won(1, "Morph"), won(2, "Bombs"), won(9, "Long ago", "2020-01-01 10:00:00")); told(won(1, "Morph")); store.onAwards(listOf(Award("games-1", "Press start", "Play your first game", 25, 1, 1)))
        until("Played Chrono Trigger (Super Nintendo) for 1 h 20 min", "Earned 2 achievements in Super Metroid: Morph, Bombs", "Unlocked the trophy “Press start” in Simu")
        // Everyone's latest, with what friends posted in Simu.
        has("demo-accounts", "profiles/$h", JSONObject().put("friends", JSONArray().put("ann$id")).put("friendsAt", 5L)); social.open(true); ui.waitUntil(10_000) { social.state.value.run { !busy && friends?.size == 1 } }
        assertEquals(setOf(h, "ann$id"), social.latest().map { it.user }.toSet()); assertTrue("deleted ones stay away", social.latest().none { it.text == "deleted elsewhere" }); tab(); waitText("Latest"); ui.runOnUiThread { a.nav.spot("tab$FRIENDS").intValue = 0 }; shot("124-latest-tile"); press(A); waitText("Earned 2 achievements"); waitText("My best picture"); ui.onAllNodesWithText("elsewhere", substring = true).assertCountEquals(0); shot("125-latest")
        // The person deletes one: it goes, the other apps are told, and it doesn't come back.
        ui.runOnUiThread { a.nav.pages.clear(); a.nav.open(PersonPage(h)) }; waitText("Played Chrono Trigger"); shot("126-own-feed"); ui.onNodeWithText("Played Chrono Trigger", substring = true).performClick(); waitText("Delete this post"); shot("127-own-post"); press(down, A)
        until("Earned 2 achievements in Super Metroid: Morph, Bombs", "Unlocked the trophy “Press start” in Simu"); ui.waitUntil(10_000) { own.get(null, "users/$h")!!.fields.optJSONArray("deletedPosts")?.length() == 1 }
        val gone = own.get(null, "users/$h")!!.fields.getJSONArray("deletedPosts").getString(0); assertTrue(gone.startsWith("play-")); store.onPlayed(g.id, 3600); runBlocking { a.app.posts.sync().join() }; assertEquals(2, mine().size)
        // Off: what is there stays, nothing new comes.
        a.app.posts.share(false); store.onPlayed("snes/EarthBound (USA).sfc", 3600); runBlocking { a.app.posts.sync().join() }; assertEquals(2, mine().size)
        ui.runOnUiThread { a.nav.ask = null; a.nav.pages.clear(); a.nav.open(ListPage("account")) }; waitText("Post what I play and earn"); shot("128-account")
    }

    private val own = Firebase("demo-own", "fake", emulator = true)
    private fun put(project: String, h: String, n: String, kind: String, title: String, detail: String, text: String, at: Long, vararg more: Pair<String, Any>) =
        has(project, "posts/$h-$n", JSONObject().put("user", h).put("text", text).put("at", at).put("kind", kind).put("title", title).put("detail", detail).also { o -> more.forEach { o.put(it.first, it.second) } })
    private fun all(p: Firebase, h: String) = p.where(null, "posts", "user", h, Posts.FIELDS + "app").associate { it.id.removePrefix("$h-") to it }
    private fun words(h: String, p: Firebase = accounts) = all(p, h).mapValues { it.value.fields.getString("text") }
    private fun sync() = runBlocking { a.app.posts.sync(look = true).join() }
    private fun kept(h: String) = JSONObject(File(a.app.filesDir, "posts-$h.json").readText())
    private fun posted(text: String) = JSONObject().put("kind", "play").put("title", "X").put("detail", "PSP").put("text", text)

    @Test fun postsFromBeforeMoveToSinkAccounts() {
        val h = "mov$id"; store.settings[NowPlaying.KEY] = "0"; store.settings[Posts.KEY] = "0"; signIn(h)
        put("demo-own", h, "play-20261231-aa-bb", "play", "The 3rd Birthday", "PlayStation Portable", "Played The 3rd Birthday (PlayStation Portable) for 3 h 14 min", 1767168900123)
        put("demo-own", h, "trophy-hours-10", "trophy", "Settled in", "Simu", "Unlocked the trophy “Settled in” in Simu", 1767168900456)
        put("demo-own", h, "trophy-cut", "trophy", "Cut off", "Simu", "Unlocked the trophy “Cut off” in Simu", 5)
        put("demo-own", h, "trophy-edited", "trophy", "Edited", "Simu", "Unlocked the trophy “Edited” in Simu", 6)
        put("demo-own", h, "trophy-gone", "trophy", "Gone", "Simu", "Unlocked the trophy “Gone” in Simu", 7); put("demo-own", h, "trophy-web", "trophy", "Web", "Simu", "Unlocked the trophy “Web” in Simu", 8)
        put("demo-own", "bob$id", "trophy-x", "trophy", "Not mine", "Simu", "Unlocked the trophy “Not mine” in Simu", 9)
        has("demo-own", "users/$h", JSONObject().put("user", h).put("name", "M").put("level", 2).put("deletedPosts", JSONArray().put("trophy-gone").put("trophy-web")))
        // One arrived before an earlier move was cut off, one was changed on the website, one was deleted there, and one was written there.
        put("demo-accounts", h, "trophy-cut", "trophy", "Cut off", "Simu", "Unlocked the trophy “Cut off” in Simu", 5, "app" to "simu")
        put("demo-accounts", h, "trophy-edited", "trophy", "Edited", "Simu", "so proud of this one", 6, "app" to "simu"); val edited = all(accounts, h)["trophy-edited"]!!.updated
        has("demo-accounts", "deleted/$h", JSONObject().put("user", h).put("posts", JSONArray().put("trophy-web").put("web-1"))); has("demo-accounts", "posts/$h-web-2", JSONObject().put("user", h).put("text", "from the website").put("at", 10L).put("app", "web"))
        val before = all(own, h).mapValues { it.value.updated to it.value.fields.toString() }; val user = own.get(null, "users/$h")!!.updated
        // Before the move the feed shows each of them once, from both places.
        assertEquals(listOf("Unlocked the trophy “Settled in” in Simu", "Played The 3rd Birthday (PlayStation Portable) for 3 h 14 min", "so proud of this one", "Unlocked the trophy “Cut off” in Simu"), social.feed(h).map { it.text })
        sync()
        val now = all(accounts, h); assertEquals(setOf("play-20261231-aa-bb", "trophy-hours-10", "trophy-cut", "trophy-edited", "web-2"), now.keys)
        for (n in listOf("play-20261231-aa-bb", "trophy-hours-10", "trophy-cut")) { val o = all(own, h)[n]!!.fields; for (f in Posts.FIELDS) assertEquals("$n $f", o.get(f), now[n]!!.fields.get(f)); assertEquals("simu", now[n]!!.fields.getString("app")) }
        assertEquals("so proud of this one", now["trophy-edited"]!!.fields.getString("text")); assertEquals(edited, now["trophy-edited"]!!.updated)
        assertEquals(setOf("trophy-gone", "trophy-web", "web-1"), accounts.get(null, "deleted/$h")!!.fields.getJSONArray("posts").strings().toSet())
        assertEquals("the old place is as it was", before, all(own, h).mapValues { it.value.updated to it.value.fields.toString() }); assertEquals(user, own.get(null, "users/$h")!!.updated)
        assertTrue("nobody else's", words("bob$id").isEmpty()); assertEquals(4, social.feed(h).size); assertEquals("until they move them, others' are read from the old place", listOf("Unlocked the trophy “Not mine” in Simu"), social.feed("bob$id").map { it.text })
        // Again: nothing changes. An older Simu on another device goes on playing: the longer time is right.
        val first = now.mapValues { it.value.updated }; sync(); assertEquals(first, all(accounts, h).mapValues { it.value.updated }); assertFalse(a.app.posts.refused.value); assertFalse(a.app.posts.late.value)
        put("demo-own", h, "play-20261231-aa-bb", "play", "The 3rd Birthday", "PlayStation Portable", "Played The 3rd Birthday (PlayStation Portable) for 4 h", 1767168999000); assertTrue("Played The 3rd Birthday (PlayStation Portable) for 4 h" in social.feed(h).map { it.text }); sync(); assertEquals("Played The 3rd Birthday (PlayStation Portable) for 4 h", words(h)["play-20261231-aa-bb"])
        put("demo-own", h, "play-20261231-aa-bb", "play", "The 3rd Birthday", "PlayStation Portable", "Played The 3rd Birthday (PlayStation Portable) for 20 min", 1); sync(); assertEquals("Played The 3rd Birthday (PlayStation Portable) for 4 h", words(h)["play-20261231-aa-bb"])
        // Deleted here: it is gone in both places, and stays away.
        runBlocking { a.app.posts.delete("$h-trophy-cut").join() }; sync(); assertFalse("trophy-cut" in words(h)); assertFalse("trophy-cut" in words(h, own)); assertTrue("trophy-cut" in accounts.get(null, "deleted/$h")!!.fields.getJSONArray("posts").strings())
        assertEquals("what another device deleted stays in the list", listOf("trophy-gone", "trophy-web", "trophy-cut"), own.get(null, "users/$h")!!.fields.getJSONArray("deletedPosts").strings())
        // Deleted in any app: also away where the old copy still is.
        has("demo-accounts", "deleted/ann$id", JSONObject().put("user", "ann$id").put("posts", JSONArray().put("p2"))); assertEquals(listOf("p1"), social.feed("ann$id").map { it.id.substringAfter('-') })
        has("demo-accounts", "removed/ann$id", JSONObject().put("by", "haptic")); assertTrue(social.feed("ann$id").isEmpty()); assertNull(social.person("ann$id"))
    }

    private fun deleted(h: String, by: String) = has("demo-accounts", "removed/$h", JSONObject().put("by", by))
    private val account get() = a.app.account
    private val identity get() = File(a.app.noBackupFilesDir, "account.json")
    /** What is online of someone, in both projects. */
    private fun online(h: String) = listOf(accounts to "profiles/$h", accounts to "progress/$h", accounts to "playing/$h", accounts to "deleted/$h", own to "users/$h").associate { (p, x) -> p.project + x to p.get(Session("", "", "owner"), x)?.updated } +
        ("stats" to own.get(Session("", "", "owner"), "private/$h/files/stats")?.updated) + all(accounts, h).mapValues { it.value.updated } + all(own, h).mapValues { "own " + it.value.updated }

    /** Only games count, and what isn't there isn't shown as a 0. */
    @Test fun theLevelCountsGamesOnly() {
        val h = "lv$id"; store.settings[NowPlaying.KEY] = "0"; store.settings[Posts.KEY] = "0"; signIn(h); fun page() { ui.runOnUiThread { a.nav.pages.clear(); a.nav.open(ListPage("level")) }; waitText("Next level") }
        fun other(app: String, xp: Int) = accounts.merge(Session("", "", "owner"), "progress/$h", JSONObject().put("apps", JSONObject().put(app, JSONObject().put("xp", xp).put("unlocked", JSONObject().put("explorer", 1)))), listOf("apps.$app"))
        fun sync() { runBlocking { account.sync() }; assertNull(account.state.value.error); assertEquals(setOf("simu", "sink"), accounts.get(Session("", "", "owner"), "progress/$h")!!.fields.getJSONObject("apps").keys().asSequence().toSet() - "gametracker") }
        other("sink", 9000); sync(); assertEquals(0, store.elsewhere.value); page(); ui.onAllNodesWithText("Game Tracker", substring = true).assertCountEquals(0); ui.onAllNodesWithText("Other Sink apps").assertCountEquals(0); shot("128-level")
        other("gametracker", 250); sync(); assertEquals(250, store.elsewhere.value); page(); waitText("Game Tracker"); waitText("250 XP"); shot("129-level-tracker")
    }

    /** A Google account whose address isn't verified gets the same answer as everybody new when it's full, and disturbs no other test. */
    @Test fun whenItIsFullThereIsAWaitlist() {
        fun page(verified: Boolean) { account.signIn { """{"sub":"w$id","email":"w$id@example.com","email_verified":$verified}""" }; ui.waitUntil(15_000) { account.state.value.run { !busy && me != null } } }
        load(); page(false); assertTrue(account.state.value.full); ui.runOnUiThread { a.nav.pages.clear(); a.nav.open(ListPage("account")) }
        waitText("New accounts are full right now"); waitText("Join the waitlist and we'll write to you when there's room."); ui.onNodeWithText("Choose a user name").assertDoesNotExist(); shot("126-full")
        press(down); shot("127-waitlist"); press(A); assertEquals("https://sinkme.app/waitlist", started().dataString)
        press(down, A); ui.waitUntil(15_000) { !account.state.value.busy }; assertTrue("still full", account.state.value.full); assertNull(account.state.value.error)
        // The library is all there without an account, and nobody is half signed in after signing out.
        assertTrue(store.library.value.games.isNotEmpty()); press(down, A); ui.waitUntil(5_000) { account.state.value.me == null }; assertFalse(account.state.value.full); waitText("Sign in with Google")
    }

    @Test fun aDeletedAccountSignsOutAndNothingGoesUpAgain() {
        for ((by, said) in listOf("self" to "Your account is deleted.", "haptic" to "Your account was deleted.")) {
            val h = "del${by.take(1)}$id"; load(); store.settings[NowPlaying.KEY] = "1"; store.settings[Posts.KEY] = "1"; signIn(h); val g = store.library.value.byId["snes/Chrono Trigger (USA).sfc"]!!
            store.change { it.toggleFav(g.id, 5) }; runBlocking { account.sync(); a.app.share().join() }; account.pause = 0
            a.app.posts.won(listOf(Award("late", "Late", "", 1, 1, 1))); val save = File(root, "snes/Chrono Trigger (USA).srm").apply { writeText("save") }; val before = online(h); val played = store.stats.value; val waits = kept(h).toString()
            deleted(h, if (by == "self") h else by); val mark = accounts.get(null, "removed/$h")!!.updated
            // Every way in: a sync, what the Later job and the way back from a game do, and what is played.
            if (by == "self") runBlocking { account.sync() } else runBlocking { a.app.share(online = true).join() }
            assertNull(account.state.value.me); assertNull(account.state.value.error); assertFalse(identity.exists()); waitText(said)
            store.settings["session"] = "1 ${g.id}"; runBlocking { a.app.playing.sync().join(); a.app.posts.sync(look = true).join(); account.sync(); a.app.share(online = true).join() }; store.settings["session"] = ""
            assertEquals("nothing is written or deleted online", before, online(h)); assertEquals(mark, accounts.get(null, "removed/$h")!!.updated)
            assertEquals(played, store.stats.value); assertEquals(waits, kept(h).toString()); assertEquals("save", save.readText()); assertNull(a.app.waits())
            // The website didn't finish yet, so the sign-in still knows the name: it isn't joined again.
            account.signIn { """{"sub":"$h","email":"$h@example.com","email_verified":true}""" }; ui.waitUntil(15_000) { !account.state.value.busy && store.settings[AccountStore.LEFT].isEmpty() && store.notice.value?.text == said }; runBlocking { account.sync() }
            assertNull(account.state.value.me); assertFalse(identity.exists()); assertEquals(before, online(h)); ui.runOnUiThread { store.notice.value = null }; ui.waitForIdle()
        }
    }

    /** Only a deletion that was really read counts. */
    @Test fun noAnswerIsNoDeletion() {
        val h = "sta$id"; store.settings[NowPlaying.KEY] = "0"; store.settings[Posts.KEY] = "0"; signIn(h)
        var answer = ""; val server = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1")); val asked = java.util.concurrent.atomic.AtomicInteger()
        kotlin.concurrent.thread(isDaemon = true) { while (true) { val c = runCatching { server.accept() }.getOrNull() ?: break; runCatching { c.use { x -> val i = x.getInputStream().bufferedReader(); while (i.readLine().orEmpty().isNotEmpty()) Unit; asked.incrementAndGet(); x.getOutputStream().run { write(answer.encodeToByteArray()); flush() } } } } }
        fun http(status: Int, text: String) = "HTTP/1.1 $status X\r\nContent-Length: ${text.length}\r\nConnection: close\r\n\r\n$text"
        fun doc(who: String) = """{"name":"projects/p/databases/(default)/documents/removed/$who","fields":{"by":{"stringValue":"haptic"}},"updateTime":"2027-01-01T00:00:00Z"}"""
        fun device() = AccountStore(a.app, store, Firebase("demo-accounts", "fake", emulator = true, port = server.localPort), own).also { it.pause = 0 }
        // Windows doesn't rename over a file as Android does, so here the file still has the first step of signing in.
        if (Identity.fromJson(identity.readText()).handle.isEmpty()) assertTrue(File(identity.path + ".new").exists())
        identity.writeText(account.state.value.me!!.toJson())
        for (x in listOf("", http(403, """{"error":{"message":"no"}}"""), http(429, "{}"), http(500, "oops"), http(404, "{}"), http(200, "<html>Sign in to this Wi-Fi</html>"), http(200, "{}"), http(200, doc("someone")))) {
            answer = x; val n = asked.get(); val d = device(); runBlocking { d.look(); d.sync() }; assertEquals(x, h, d.state.value.me?.handle); assertTrue(identity.exists()); assertTrue(asked.get() > n); assertEquals("", store.settings[AccountStore.LEFT])
        }
        // The same way in, with a real answer: it is this that signs out. Then without internet.
        val before = identity.readBytes(); answer = http(200, doc(h)); val d = device(); runBlocking { d.look() }; assertNull(d.state.value.me); assertFalse(identity.exists())
        identity.writeBytes(before); server.close(); val off = device(); runBlocking { off.look(); off.sync() }; assertEquals(h, off.state.value.me?.handle); assertTrue(off.state.value.error!!.contains("Couldn't reach")); assertTrue(identity.exists())
    }

    /** Deleted, or signed out by the person, while many posts are being moved. */
    @Test fun signedOutInTheMiddleOfAnUpload() {
        for (how in listOf("deleted", "left")) {
            val h = "$how$id"; store.settings[NowPlaying.KEY] = "0"; store.settings[Posts.KEY] = "0"; signIn(h); account.pause = 0
            for (n in 10..69) put("demo-own", h, "trophy-$n", "trophy", "T$n", "Simu", "Unlocked the trophy “T$n” in Simu", n.toLong()); val old = all(own, h).mapValues { it.value.updated }
            val job = a.app.posts.sync(look = true); val end = System.currentTimeMillis() + 15_000; while (words(h).isEmpty() && System.currentTimeMillis() < end) Thread.sleep(5)
            if (how == "deleted") deleted(h, h) else account.signOut(); runBlocking { job.join() }; ui.waitUntil(5_000) { account.state.value.me == null }
            val n = words(h).size; assertTrue("$how: $n", n in 1..59); assertFalse("stopped, not refused", a.app.posts.refused.value); assertFalse(identity.exists()); runBlocking { a.app.share(online = true).join() }
            assertEquals(n, words(h).size); assertEquals("the old place is as it was", old, all(own, h).mapValues { it.value.updated }); assertNull(own.get(null, "users/$h"))
            // Signed in again, the rest follows.
            if (how == "left") { account.signIn { """{"sub":"$h","email":"$h@example.com","email_verified":true}""" }; ui.waitUntil(15_000) { account.state.value.run { !busy && me?.complete == true } }; sync(); assertEquals(60, words(h).size) }
        }
    }

    @Test fun refusedForGoodWaitsUntilABanIsLifted() {
        val h = "ban$id"; store.settings[NowPlaying.KEY] = "0"; store.settings[Posts.KEY] = "1"; signIn(h); fun no() = kept(h).optJSONArray("no").strings().toSet()
        fun old(n: String, t: Long) = put("demo-own", h, n, "trophy", n, "Simu", "Unlocked the trophy “$n” in Simu", t)
        // Staff removed one: the others move, it stays where it is, and that is no trouble worth a message.
        old("trophy-a", 1); old("trophy-b", 2); staffDid(h, "posts" to JSONArray().put("trophy-b")); val before = all(own, h).mapValues { it.value.updated }; sync()
        assertEquals(setOf("trophy-a"), words(h).keys); assertEquals(setOf("trophy-b"), no()); assertFalse(a.app.posts.refused.value); assertFalse(a.app.posts.late.value); assertEquals("", store.settings["posts.late"]); assertNull(a.app.posts.due())
        // Banned: what is old and what is new waits, on the device and where it is.
        staffDid(h, "posts" to JSONArray().put("trophy-b"), "banned" to true); old("trophy-c", 3); a.app.posts.won(listOf(Award("new", "New", "", 1, 1, 1))); sync(); sync()
        assertEquals(setOf("trophy-a"), words(h).keys); assertEquals(setOf("trophy-b", "trophy-c", "trophy-new"), no()); assertTrue(a.app.posts.refused.value); assertEquals("", store.settings["posts.late"]); assertNull(a.app.posts.due())
        assertEquals(setOf("trophy-a", "trophy-b", "trophy-c"), words(h, own).keys); assertEquals(before, all(own, h).filterKeys { it != "trophy-c" }.mapValues { it.value.updated }); assertNull("nothing counts as deleted", accounts.get(null, "deleted/$h"))
        // Another start of Simu knows it from the device, also when nobody can say how it is now.
        val dark = Posts(a.app, store, account, own, Firebase("demo-accounts", "fake", emulator = true, port = 1)); runBlocking { dark.sync(look = true).join() }; assertEquals(3, no().size)
        // Lifted: everything arrives but what staff removed.
        staffDid(h, "posts" to JSONArray().put("trophy-b"), "banned" to false); runBlocking { Posts(a.app, store, account, own, accounts).sync().join() }
        assertEquals(setOf("trophy-a", "trophy-c", "trophy-new"), words(h).keys); assertEquals(setOf("trophy-b"), no()); assertTrue("trophy-new" in words(h, own)); assertTrue("trophy-b" in words(h, own))
        sync(); assertFalse(a.app.posts.refused.value)
    }

    @Test fun postsWaitingOnTheDeviceArrive() {
        val h = "wai$id"; load(); store.settings[NowPlaying.KEY] = "0"; signIn(h); store.settings[Posts.KEY] = "1"; val g = store.library.value.byId["snes/Chrono Trigger (USA).sfc"]!!
        // As the Simu before this one left it: one sent, one not sent, one deleted without internet.
        fun old(kind: String, title: String, sent: Boolean) = JSONObject().put("kind", kind).put("title", title).put("detail", "Simu").put("at", System.currentTimeMillis()).put("seconds", 0).put("items", JSONObject()).put("sent", sent)
        File(a.app.filesDir, "posts-$h.json").writeText(JSONObject().put("posts", JSONObject().put("trophy-sent", old("trophy", "Sent", true)).put("trophy-waits", old("trophy", "Waits", false))).put("gone", JSONObject().put("trophy-away", false)).toString())
        put("demo-own", h, "trophy-away", "trophy", "Away", "Simu", "Unlocked the trophy “Away” in Simu", 7)
        // Can't get there: everything stays on the device, and nothing counts as moved.
        val nowhere = Posts(a.app, store, a.app.account, own, Firebase("demo-nowhere", "fake", emulator = true)); runBlocking { nowhere.sync(look = true).join() }
        assertTrue(nowhere.refused.value); assertEquals(2, kept(h).getJSONObject("posts").length()); assertFalse(kept(h).getJSONObject("posts").getJSONObject("trophy-sent").optBoolean("there")); assertNull(kept(h).optJSONObject("moved")); assertTrue(words(h).isEmpty())
        sync(); val both = mapOf("trophy-sent" to "Unlocked the trophy “Sent” in Simu", "trophy-waits" to "Unlocked the trophy “Waits” in Simu"); assertEquals(both, words(h)); assertEquals("trophy-waits only: the sent one was never in this old place", setOf("trophy-waits"), words(h, own).keys)
        assertTrue(kept(h).getJSONObject("posts").getJSONObject("trophy-waits").run { getBoolean("sent") && getBoolean("there") }); assertEquals(listOf("trophy-away"), accounts.get(null, "deleted/$h")!!.fields.getJSONArray("posts").strings())
        // A new one goes to both places and grows in both, until it is changed on the website.
        fun played(min: Int) { store.onPlayed(g.id, min * 60L); runBlocking { a.app.posts.sync().join() } }
        played(20); played(25); val n = words(h).keys.single { it.startsWith("play-") }; for (p in listOf(own, accounts)) assertEquals("Played Chrono Trigger (Super Nintendo) for 45 min", words(h, p)[n])
        has("demo-accounts", "posts/$h-$n", JSONObject().put("text", "best game ever")); played(30); assertEquals("best game ever", words(h)[n]); assertEquals("Played Chrono Trigger (Super Nintendo) for 1 h 15 min", words(h, own)[n]); assertTrue("best game ever" in social.feed(h).map { it.text })
        // Deleted on the website while this device still has it: it doesn't come back.
        accounts.merge(Session("", "", "owner"), "deleted/$h", JSONObject().put("user", h), listOf("user"), listOf("ts"), "posts" to listOf(n), without = listOf("posts/$h-$n")); played(40); assertFalse(n in words(h)); sync(); assertFalse(n in words(h)); assertTrue(n in own.get(null, "users/$h")!!.fields.getJSONArray("deletedPosts").strings()); assertTrue(social.feed(h).none { it.id.endsWith(n) })
        // Sharing off: what was public is still moved, nothing new is sent.
        a.app.posts.won(listOf(Award("later", "Later", "", 1, 1, 1))); store.settings[Posts.KEY] = "0"; put("demo-own", h, "trophy-tablet", "trophy", "Tablet", "Simu", "Unlocked the trophy “Tablet” in Simu", 9); sync(); assertTrue("trophy-tablet" in words(h)); assertFalse("trophy-later" in words(h)); assertFalse("trophy-later" in words(h, own))
        store.settings[Posts.KEY] = "1"; runBlocking { a.app.posts.sync().join() }; assertTrue("trophy-later" in words(h) && "trophy-later" in words(h, own))
    }

    @Test fun whichPostIsTheLaterOne() {
        fun play(t: String) = posted("Played X (PSP) for $t")
        fun won(t: String) = JSONObject().put("kind", "achievements").put("title", "X").put("text", t)
        assertTrue(outgrew(play("1 h"), play("59 min"))); assertTrue(outgrew(play("3 h 14 min"), play("3 h"))); assertFalse(outgrew(play("59 min"), play("1 h"))); assertFalse(outgrew(play("5 min"), play("5 min")))
        assertFalse("changed by the person", outgrew(play("2 h"), posted("Played X (PSP) for 1 h. Loved it"))); assertFalse(outgrew(play("2 h"), posted("wow")))
        assertTrue(outgrew(won("Earned 2 achievements in X: A, B"), won("Earned “A” in X"))); assertTrue(outgrew(won("Earned 7 achievements in X: A, B, C, D, E and 2 more"), won("Earned 6 achievements in X: A, B, C, D, E and 1 more"))); assertFalse(outgrew(won("Earned 3 achievements in X: A, B, C"), won("Earned 2 achievements in X: A, B!"))); assertFalse(outgrew(won("Earned “A” in X"), won("Earned 2 achievements in X: A, B")))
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
        val s = Social(a.app, a.app.account, Firebase("demo-accounts", "fake"), Firebase("demo-x", ""), Firebase("demo-x", ""))
        s.open(); assertNull("signed out: nothing to load", s.state.value.friends); assertFalse(s.state.value.busy)
    }

    @Test fun howLongAgo() {
        assertEquals("just now", ago(5, 6)); assertEquals("3 h ago", ago(0, 3 * 3600_000L + 5))
    }

    @Test fun reviewsOfGames() {
        val h = "rev$id"; load(); store.settings[NowPlaying.KEY] = "0"; store.settings[Posts.KEY] = "0"; val g = store.library.value.byId["snes/Chrono Trigger (USA).sfc"]!!; val r = a.app.reviews
        val game = "chronotrigger"; assertEquals(game, r.key(g)); val left = android.view.KeyEvent.KEYCODE_DPAD_LEFT; val right = android.view.KeyEvent.KEYCODE_DPAD_RIGHT
        fun doc(n: String) = accounts.get(null, "posts/$n")
        fun review(u: String, n: Int, words: String, at: Long, title: String = "Chrono Trigger (Europe)", tail: String = "") = has("demo-accounts", "posts/$u-review-$game$tail", JSONObject().put("user", u).put("text", reviewText(n, title, words)).put("at", at).put("app", "simu").put("kind", "review").put("title", title).put("detail", "Nintendo DS").put("stars", n).put("game", game))
        fun mineOf(rs: List<Review>) = rs.filter { it.user.endsWith(id) }
        // Without an account: everything can be read, writing leads to the sign-in.
        review("ann$id", 2, "Too long", 1000); review("bob$id", 5, "The older one", 1000); review("bob$id", 4, "Play it", 2000, tail = "-2"); review("gone$id", 1, "nobody sees this", 3000)
        assertEquals("the newest of each, and nobody who left", listOf("Play it", "Too long"), mineOf(social.reviews(game)).map { it.words }); assertEquals("Bob $id", mineOf(social.reviews(game))[0].name)
        ui.runOnUiThread { writeReview(a, g) }; waitText("Sign in first"); press(B); signIn(h); ui.runOnUiThread { a.nav.ask = null; a.nav.pages.clear() }
        // With the gamepad: stars, a last look with words, and only then it is public.
        ui.runOnUiThread { a.nav.open(ReviewsPage(g)) }; waitText("Write a review"); waitText("Too long"); press(A); waitText("How many stars?"); press(A); assertTrue("no stars chosen yet", a.nav.ask is Stars); press(right, right, right, right, right, right, left); shot("150-stars"); press(A); assertTrue("straight to writing", a.nav.ask is Words); waitText("Everyone can read it"); shot("151-writing")
        // Back to the stars and out: what was typed is still there. Only the first review asks whether everyone may read them.
        ui.onNodeWithTag("text").performTextInput("A clas"); press(B); waitText("Your words are kept"); press(B); assertNull(a.nav.ask); waitText("What you typed is still there"); press(A, A); ui.onNodeWithTag("text").assertTextContains("A clas")
        ui.onNodeWithTag("text").performTextInput("sic"); press(KeyEventStart); waitText("Share your review?"); waitText("“A classic”"); shot("151-first-time"); assertNull(doc("$h-review-$game")); assertNull(r.mine(game)); press(down, A); assertTrue(a.nav.ask is Words); press(KeyEventStart, A); ui.waitUntil(15_000) { r.mine(game)?.sent == true }
        doc("$h-review-$game")!!.fields.let { assertEquals("★★★★☆ Chrono Trigger\n\nA classic", it.getString("text")); assertEquals(4, it.getInt("stars")); assertEquals("Super Nintendo", it.getString("detail")); assertEquals("review", it.getString("kind")); assertEquals(game, it.getString("game")); assertEquals("simu", it.getString("app")) }
        waitText("Change your review"); shot("152-reviews"); assertEquals(listOf("A classic", "Play it", "Too long"), mineOf(r.with(game, r.all(game))).map { it.words })
        assertTrue("in the feed, with its console", social.feed(h).single().let { it.text.startsWith("★★★★☆ Chrono Trigger") && it.on == "Super Nintendo" }); assertTrue("not in Simu's own project", Firebase("demo-own", "fake", emulator = true).get(null, "posts/$h-review-$game") == null)
        ui.runOnUiThread { a.nav.pages.clear(); a.nav.open(GamePage(g)) }; waitText("★ "); shot("154-game-with-average")
        // Changed: the same post, with its old date.
        val at = doc("$h-review-$game")!!.fields.getLong("at"); runBlocking { r.write(g, 5, "")!!.join() }; doc("$h-review-$game")!!.fields.let { assertEquals("★★★★★ Chrono Trigger", it.getString("text")); assertEquals(at, it.getLong("at")) }
        // The same with the gamepad, without a question this time, and without words.
        ui.runOnUiThread { a.nav.ask = null; writeReview(a, g) }; waitText("How many stars?"); press(left, A); ui.onNodeWithTag("text").performTextReplacement("x"); ui.onNodeWithTag("text").performTextReplacement(""); press(KeyEventStart); assertNull(a.nav.ask); ui.waitUntil(15_000) { doc("$h-review-$game")!!.fields.getInt("stars") == 4 }; assertNull("nothing is left of the draft", a.app.drafts["$h/review/$game"]); ui.waitUntil(5_000) { r.mine(game)!!.sent }
        // Changed on another device.
        has("demo-accounts", "posts/$h-review-$game", JSONObject().put("stars", 3).put("text", reviewText(3, "Chrono Trigger", "From the tablet"))); assertEquals(listOf("From the tablet", "Play it", "Too long"), mineOf(r.with(game, r.all(game))).map { it.words })
        // Someone blocked is neither shown nor counted, and neither is what staff deleted.
        staffDid("ann$id", "posts" to JSONArray().put("review-$game")); has("demo-accounts", "blocks/$h", JSONObject().put("user", h).put("items", JSONArray().put("bob$id"))); social.open(true); ui.waitUntil(10_000) { mineOf(social.reviews(game)).map { it.user } == listOf(h) }
        // Deleted: gone everywhere. A new one gets another id, because the old one stays hidden for good.
        runBlocking { r.delete(game)!!.join() }; assertNull(r.mine(game)); ui.waitUntil(10_000) { doc("$h-review-$game") == null }; assertTrue(mineOf(r.with(game, r.all(game))).isEmpty())
        runBlocking { r.write(g, 1, "Changed my mind")!!.join() }; assertNotNull(doc("$h-review-$game-2")); assertEquals("review-$game-2", r.mine(game)!!.id)
        // Banned: it stays on the device and is sent when that is over.
        staffDid(h, "banned" to true); runBlocking { r.write(g, 2, "While banned")!!.join() }; assertTrue(r.refused.value); assertFalse(r.mine(game)!!.sent); assertNull("not tried all the time", r.due()); assertEquals(1, doc("$h-review-$game-2")!!.fields.getInt("stars"))
        staffDid(h, "banned" to false); runBlocking { r.sync().join() }; assertTrue(r.mine(game)!!.sent); assertEquals(2, doc("$h-review-$game-2")!!.fields.getInt("stars"))
    }

    /** Offline it is kept, and sent later. After a game it is offered once. */
    @Test fun aReviewWaitsAndIsOfferedOnce() {
        val h = "off$id"; load(); store.settings[NowPlaying.KEY] = "0"; store.settings[Posts.KEY] = "0"; signIn(h); val g = store.library.value.byId["snes/Chrono Trigger (USA).sfc"]!!; val e = store.library.value.byId["snes/EarthBound (USA).sfc"]!!; val m = store.library.value.byId["arcade/mslug.zip"]!!
        val off = Reviews(a.app, store, a.app.account, social, a.app.posts, Firebase("demo-accounts", "fake", emulator = true, port = 1), a.app.art::nameOf); val r = a.app.reviews
        runBlocking { off.write(g, 4, "On the train")!!.join() }; assertFalse(r.mine("chronotrigger")!!.sent); assertFalse(off.refused.value); assertNotNull(r.due())
        runBlocking { r.sync().join() }; assertTrue(r.mine("chronotrigger")!!.sent); assertNull(r.due()); assertEquals("On the train", reviewWords(accounts.get(null, "posts/$h-review-chronotrigger")!!.fields.getString("text")))
        // Never sent and deleted again: nothing is left of it.
        assertNotNull("arcade games have their real name", r.key(m)); assertNotEquals("mslug", r.key(m)); val x = Reviews(a.app, store, a.app.account, social, a.app.posts, Firebase("demo-accounts", "fake", emulator = true, port = 1), { null }); assertNull("a file name that says nothing", x.key(m))
        // Played for a while: once for each game, and one a day.
        fun played(z: Game, s: Long) { store.change { it.played(store.device, z.id, s, System.currentTimeMillis(), started = false) }; r.played(z, s) }
        played(g, 5000); assertNull("has one", r.after); played(e, 1500); assertNull("not long enough", r.after); played(e, 3000); assertEquals(e, r.after)
        ui.runOnUiThread { a.nav.pages.clear(); a.nav.ask = null; offerReview(a) }; waitText("How do you like it?"); shot("153-after-a-game"); press(down, A); assertNull(a.nav.ask); assertNull(r.after)
        played(e, 9000); assertNull("asked once", r.after); played(m, 9000); assertNull("one a day", r.after); store.settings["review.last"] = ""; played(m, 9000); assertEquals(m, r.after); ui.runOnUiThread { offerReview(a) }; waitText("How do you like it?"); press(down, down, A); assertEquals("0", store.settings[Reviews.ASK])
    }
}
private const val KeyEventStart = android.view.KeyEvent.KEYCODE_BUTTON_START
