package com.simu.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.view.KeyEvent
import androidx.compose.ui.test.*
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** sinkme.app/api/images as its guide describes it, on this computer. The real one is never used in tests: its storage is the owner's. */
class FakeImages {
    class Asked(val method: String, val path: String, val head: Map<String, String>, val body: ByteArray)
    private val s = ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
    val url = "http://127.0.0.1:${s.localPort}/api/images"
    val asked = CopyOnWriteArrayList<Asked>()
    val pictures = ConcurrentHashMap<String, ByteArray>()
    /** What the next ones are told, before it works again. 0: the connection ends without an answer, after the picture was taken. */
    val answers = java.util.concurrent.ConcurrentLinkedQueue<Int>()
    /** Happens while a picture arrives. */
    @Volatile var during: () -> Unit = {}
    @Volatile var online = false; @Volatile var open = true; @Volatile var user = ""
    /** What /api/limits says; empty: no answer. */
    @Volatile var limits = ""; @Volatile var limitsAsked = 0
    fun reset(who: String) { asked.clear(); pictures.clear(); answers.clear(); online = true; open = true; user = who; during = {}; limits = ""; limitsAsked = 0 }
    init { thread(isDaemon = true) { while (true) { val c = s.accept(); thread(isDaemon = true) { runCatching { c.use(::talk) } } } } }
    private fun talk(c: java.net.Socket) {
        if (!online) return
        val i = c.getInputStream()
        fun line() = buildString { while (true) { val b = i.read(); if (b < 0 || b == 10) break; if (b != 13) append(b.toChar()) } }
        val (method, path) = line().split(' '); val head = generateSequence { line().ifEmpty { null } }.associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }
        val body = i.readNBytes(head["content-length"]?.toInt() ?: 0); val about = path == "/api/limits"; if (!about) asked += Asked(method, path, head, body)
        fun say(status: Int, text: String = "") = c.getOutputStream().run { write("HTTP/1.1 $status X\r\nContent-Length: ${text.length}\r\nConnection: close\r\n\r\n$text".encodeToByteArray()); flush() }
        if (about) { limitsAsked++; assertNull("no sign-in goes there", head["authorization"]); return if (limits.isEmpty()) say(503) else say(200, limits) }
        if (method == "GET") return say(200, """{"usedBytes":1,"limitBytes":2,"pictures":${pictures.size},"open":$open}""")
        if (head["authorization"]?.startsWith("Bearer ey") != true) return say(401)
        if (method == "DELETE") { val id = path.substringAfterLast('/'); return if (path == "/api/images/$user/$id") { pictures.remove(id.substringBefore('.')); say(204) } else say(403) }
        if (path.endsWith("/report")) return say(204)
        val a = answers.poll(); if (a != null && a != 0) return say(a)
        val id = head.getValue("x-image-id"); check(Regex("[a-z0-9]{16}").matches(id)); pictures.putIfAbsent(id, body); during(); if (a == 0) return
        say(201, """{"url":"https://sinkme.app/img/$user/$id.jpg"}""")
    }
}

/** Screenshots, and posts with pictures, against the Firebase emulator and FakeImages. */
class PictureTest : UiTest() {
    private val h = "pic" + UUID.randomUUID().toString().take(6)
    private val images get() = TestApp.images
    private val accounts = Firebase("demo-accounts", "fake", emulator = true); private val own = Firebase("demo-own", "fake", emulator = true)
    private var clock = System.currentTimeMillis()
    private fun fresh() = Pictures(a.app, store, a.app.account, a.app.posts, a.app.http, images.url) { clock }
    private fun all(p: Firebase = accounts) = p.where(null, "posts", "user", h, Posts.FIELDS + "app").associate { it.id.removePrefix("$h-") to it.fields }
    private fun sync() = runBlocking { a.app.posts.sync().join() }
    private fun picture(w: Int = 640, h: Int = 480, color: Int = Color.rgb(40, 90, 160)) = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
        eraseColor(color); android.graphics.Canvas(this).run { val p = android.graphics.Paint().apply { this.color = Color.YELLOW }; drawCircle(w * .3f, h * .4f, h * .2f, p); p.color = Color.WHITE; p.textSize = h / 8f; drawText("PRESS START", w * .2f, h * .85f, p) }
    }
    private fun Bitmap.png(f: File): File { f.parentFile!!.mkdirs(); f.outputStream().use { compress(Bitmap.CompressFormat.PNG, 100, it) }; return f }
    private fun taken(name: String, color: Int = Color.rgb(40, 90, 160)) = picture(color = color).png(File(RetroFiles.screenshots(), name))
    private fun draft(id: String, words: String = "look", at: Long = 1767168900000, chosen: Boolean = true) = Own(id, Own.PLAY, "Chrono Trigger", "Super Nintendo", at, words = words, chosen = chosen)

    @Before fun begin() {
        assumeTrue(System.getenv("FIRESTORE_EMULATOR_HOST") != null)
        openSignUp(); RetroFiles.screenshots().deleteRecursively(); store.settings[NowPlaying.KEY] = "0"; store.settings[Posts.KEY] = "0"; images.reset(h)
        // Addresses of pictures show one from this computer.
        val shown = picture(color = Color.rgb(150, 50, 60)).png(File(a.cacheDir, "shown.png"))
        coil.Coil.setImageLoader(coil.ImageLoader.Builder(a).components { add(coil.map.Mapper<String, File> { s, _ -> shown.takeIf { s.startsWith("https://sinkme.app/img/") } }) }.build())
    }
    private fun signIn() {
        a.app.account.signIn { """{"sub":"$h","email":"$h@example.com","email_verified":true}""" }; ui.waitUntil(15_000) { a.app.account.state.value.run { !busy && me != null } }
        a.app.account.create(h); ui.waitUntil(15_000) { a.app.account.state.value.run { !busy && me?.complete == true } }
    }

    @Test fun aScreenshotIsPostedFromItsPanel() {
        load(); ui.runOnUiThread { a.nav.tab = 0 }; waitText("Press Select + RB"); shot("p130-no-screenshots")
        taken("snes/Chrono Trigger (USA)-270101-101112.png").setLastModified(1767168900000); taken("psx/Final Fantasy VII (USA) (Disc 1)-270101-101113.png", Color.rgb(20, 20, 60)).setLastModified(1767168800000); taken("arcade/mslug-270101-101114.png").setLastModified(1767168700000)
        a.app.shots.look(); waitText("3 pictures"); assertEquals(listOf("Chrono Trigger", "Final Fantasy VII", "Metal Slug - Super Vehicle-001"), a.app.shots.all.value.map { it.title }); shot("p131-tile")
        val i = ui.onAllNodesWithText("Screenshots").fetchSemanticsNodes().size; assertTrue(i > 0); ui.runOnUiThread { a.nav.open(ShotsPage) }; waitText("1 of 3"); waitText("Chrono Trigger"); shot("p132-screenshots")
        press(X); waitText("Sign in first"); ui.runOnUiThread { a.nav.ask = null }; signIn()
        press(A); waitText("Chrono Trigger"); shot("p133-large"); press(X); waitText("“Shared a screen shot from Simu in Chrono Trigger”"); shot("p134-post")
        // Other words, too long at first: nothing is cut off.
        press(down, A); ui.onNodeWithTag("text").assertTextContains("Shared a screen shot from Simu in Chrono Trigger"); ui.onNodeWithTag("text").performTextReplacement("x".repeat(1000)); press(KeyEvent.KEYCODE_BUTTON_START); waitText("too many"); assertTrue(a.nav.ask is Words); press(B); waitText("Post this screenshot?"); press(A); assertTrue("kept, and not sent", a.nav.ask is Words); waitText("too many")
        ui.onNodeWithTag("text").performTextReplacement("The best moment"); press(KeyEvent.KEYCODE_BUTTON_START); waitText("“The best moment”"); press(A)
        ui.waitUntil(15_000) { all().isNotEmpty() }; val (id, o) = all().entries.single(); val x = images.asked.single { it.method == "POST" }; val address = "https://sinkme.app/img/$h/${x.head["x-image-id"]}.jpg"
        assertEquals("The best moment\n$address", o.getString("text")); assertEquals("simu", o.getString("app")); assertFalse("neither a game nor a trophy", o.has("kind")); assertEquals("image/jpeg", x.head["content-type"]); assertTrue(x.body.size in 1000..500_000); assertEquals(640, BitmapFactory.decodeByteArray(x.body, 0, x.body.size).width)
        ui.waitUntil(10_000) { all(own).isNotEmpty() }; assertEquals("Sink reads it there", "play", all(own)[id]!!.getString("kind")); ui.waitUntil(10_000) { a.app.pictures.state.value.posted.isNotEmpty() }; ui.runOnUiThread { a.nav.back() }; waitText("Posted"); shot("p135-posted")
        // In the feed: words and picture, not the address. Deleted: the picture goes too, after the post.
        val t = a.app.social.feed(h).single(); assertEquals("The best moment", t.text); assertEquals(listOf(address), t.pictures)
        ui.runOnUiThread { a.nav.pages.clear(); a.nav.open(PersonPage(h)) }; waitText("The best moment"); Thread.sleep(300); shot("p136-feed-picture"); press(A); ui.waitForIdle(); waitText("The best moment"); Thread.sleep(300); shot("p137-post-page"); press(KeyEvent.KEYCODE_BUTTON_START); waitText("Delete this post"); shot("p138-post-menu"); press(down, A)
        ui.waitUntil(15_000) { images.pictures.isEmpty() }; assertTrue(all().isEmpty()); assertTrue(all(own).isEmpty()); ui.waitUntil(5_000) { a.nav.pages.last() == PersonPage(h) }
        // The file itself stays until it is deleted here.
        ui.runOnUiThread { a.nav.pages.clear(); a.nav.open(ShotsPage) }; waitText("1 of 3"); press(KeyEvent.KEYCODE_BUTTON_START); waitText("Screenshot button"); shot("p139-options"); press(down, A); waitText("Delete this screenshot?"); press(down, A); waitText("1 of 2"); assertFalse(File(RetroFiles.screenshots(), "snes/Chrono Trigger (USA)-270101-101112.png").exists())
    }

    @Test fun offlineThenKilledThenOnline() {
        signIn(); images.online = false; val jpeg = Small.jpeg(picture())
        fresh().run { add(draft("shot-a"), jpeg, "/x.png"); runBlocking { send() }; assertTrue(outcome("shot-a"), "offline" in outcome("shot-a")); assertNotNull(waits()) }
        // Later.plan: Android is asked to start Simu when there is internet.
        runBlocking { a.app.share().join() }; val job = a.getSystemService(android.app.job.JobScheduler::class.java).allPendingJobs.single(); assertEquals(android.app.job.JobInfo.NETWORK_TYPE_ANY, job.networkType)
        // Another start of Simu, and the answer to the first try gets lost: the same picture, not a second one.
        images.online = true; images.answers += 0; val p = fresh(); runBlocking { p.send(online = true) }; assertEquals(1, images.pictures.size); assertTrue(all().isEmpty()); runBlocking { p.send(online = true) }; sync()
        assertEquals(1, images.pictures.size); assertEquals(1, images.asked.filter { it.method == "POST" }.map { it.head["x-image-id"] }.distinct().size); assertArrayEquals(jpeg, images.pictures.values.single())
        val o = all().getValue("shot-a"); assertEquals("with the time it happened", 1767168900000, o.getLong("at")); assertTrue(o.getString("text").startsWith("look\nhttps://sinkme.app/img/$h/")); runBlocking { p.send(online = true) }; sync(); assertEquals(1, all().size); assertNull(p.waits()); assertTrue(File(a.app.filesDir, "pictures").list()!!.isEmpty())
        // Posted although sharing by itself is off: the person pressed the button. What Simu would share by itself waits.
        fresh().add(draft("earned-x", chosen = false), jpeg); runBlocking { p.send(online = true) }; assertEquals(1, images.pictures.size)
    }

    /** The account is deleted on the website while the first of two pictures goes up. */
    @Test fun deletedWhileAPictureGoesUp() {
        signIn(); a.app.account.pause = 0; val p = fresh(); val jpeg = Small.jpeg(picture()); for (n in listOf("shot-a", "shot-b")) p.add(draft(n, "words of $n"), jpeg)
        images.during = { accounts.merge(Session("", "", "owner"), "removed/$h", org.json.JSONObject().put("by", h), listOf("by"), listOf("ts")) }
        runBlocking { p.send(); a.app.share(online = true).join(); p.clean() }
        assertNull(a.app.account.state.value.me); assertEquals("the second isn't sent", 1, images.asked.size); assertTrue(all().isEmpty()); assertTrue(all(own).isEmpty())
        // Both are still here, untouched.
        val kept = org.json.JSONObject(File(a.app.filesDir, "pictures-$h.json").readText()).getJSONObject("drafts"); assertEquals("", kept.getJSONObject("shot-b").optString("stop")); assertEquals(1, File(a.app.filesDir, "pictures").list()!!.size)
        assertTrue(File(a.app.filesDir, "posts-$h.json").readText().contains("words of shot-a"))
    }

    @Test fun whatTheServerAnswers() {
        signIn(); val p = fresh(); val jpeg = Small.jpeg(picture()); fun d(id: String) = p.state.value.drafts[id]
        fun tries(id: String, vararg n: Int) { images.answers.clear(); images.asked.clear(); images.answers += n.toList(); p.add(draft(id, "words of $id"), jpeg); runBlocking { p.send() } }
        for (n in listOf(400, 415, 403, 507)) { tries("shot-$n", n); assertTrue("$n", d("shot-$n")!!.stop.isNotEmpty()); assertEquals("words of shot-$n", d("shot-$n")!!.own.words); clock += 48 * 3600_000L; runBlocking { p.send(online = true) }; assertEquals("$n isn't tried again", 1, images.asked.size) }
        assertFalse(p.open); images.open = true; clock += 2 * 3600_000L; p.ask(); assertTrue(p.open); images.open = false; p.ask(); assertTrue("asked once an hour", p.open)
        p.again("shot-507", "other words"); runBlocking { p.send() }; sync(); assertTrue(all().getValue("shot-507").getString("text").startsWith("other words\n"))
        tries("shot-401", 401); assertNull("a fresh sign-in, once", d("shot-401")); assertEquals(2, images.asked.size); tries("shot-401b", 401, 401); assertTrue(d("shot-401b")!!.stop.contains("sign-in")); assertEquals(2, images.asked.size)
        tries("shot-413", 413); assertNull(d("shot-413")); tries("shot-413b", 413, 413); assertTrue(d("shot-413b")!!.stop.contains("too big"))
        tries("shot-429", 429); assertEquals("", d("shot-429")!!.stop); assertTrue(d("shot-429")!!.next / (24 * 3600_000L) == clock / (24 * 3600_000L) + 1); runBlocking { p.send(online = true) }; assertEquals(1, images.asked.size); clock = d("shot-429")!!.next; runBlocking { p.send() }; assertNull(d("shot-429"))
        // Busy: later and later, and never given up.
        tries("shot-503", 503, 500, 503); val waits = ArrayList<Long>(); repeat(3) { waits += d("shot-503")!!.next - clock; clock = d("shot-503")!!.next; runBlocking { p.send() } }; assertEquals(listOf(1L, 2L, 4L), waits.map { it / 60_000 }); assertNull(d("shot-503"))
        // Not posted after all: the picture that may be there goes.
        p.cancel("shot-403"); runBlocking { p.clean() }; assertNull(d("shot-403")); assertEquals("DELETE", images.asked.last().method)
        // What was earned is worth a post without a picture too.
        store.settings[Posts.KEY] = "1"; images.answers += 507; p.add(draft("earned-y", "Earned “A” in X", chosen = false), jpeg); runBlocking { p.send() }; sync(); assertEquals("Earned “A” in X", all().getValue("earned-y").getString("text"))
    }

    @Test fun whatTheServerTakesRightNow() {
        signIn(); val p = fresh(); val jpeg = Small.jpeg(picture()); fun says(max: Int = 5_000_000, per: Int = 4, on: Boolean = true) { images.limits = """{"maxBytes":$max,"perPost":$per,"perPersonPerDay":30,"types":["image/jpeg","image/png"],"on":$on}"""; clock += 61_000 }
        fun sent(id: String): Draft? { p.add(draft(id, "words of $id"), jpeg); runBlocking { p.send() }; return p.state.value.drafts[id] }
        says(); assertNull(sent("shot-a")); assertNull(sent("shot-b")); assertEquals("once a minute", 1, images.limitsAsked); assertEquals(2, images.pictures.size)
        // Switched off on the website: nothing is sent, the words stay, and it can be tried again later.
        says(on = false); val off = sent("shot-off")!!; assertEquals("Pictures can't be added right now.", off.stop); assertEquals("words of shot-off", off.own.words); assertEquals(2, images.pictures.size); says(per = 0); assertTrue(sent("shot-none")!!.stop.isNotEmpty()); assertEquals(2, images.pictures.size)
        says(); p.again("shot-off"); runBlocking { p.send() }; assertNull(p.state.value.drafts["shot-off"]); assertEquals(3, images.pictures.size)
        // Too big by the new limit: made smaller first, and never sent when that isn't enough.
        val big = Small.jpeg(Bitmap.createBitmap(IntArray(2000 * 1000) { Color.rgb((it * 31) and 255, (it / 2000 * 17) and 255, (it * 7 / 13) and 255) }, 2000, 1000, Bitmap.Config.ARGB_8888)); val before = images.asked.size
        says(max = big.size - 1); p.add(draft("shot-big"), big); runBlocking { p.send() }; assertNull(p.state.value.drafts["shot-big"]); assertEquals("sent once", before + 1, images.asked.size); assertTrue(images.asked.last().body.size < big.size)
        says(max = 100); assertEquals("The picture is too big.", sent("shot-huge")!!.stop); assertEquals(before + 1, images.asked.size)
        // No answer: as before.
        images.limits = ""; clock += 61_000; assertNull(sent("shot-c"))
    }

    private fun won(n: Int, game: String = "Chrono Trigger", at: Long = 1767168900000 + n * 60_000, picture: Boolean = true): Win {
        val dir = RetroLink.won(a).apply { mkdirs() }; val f = File(dir, "$n-1.png"); if (picture) picture(color = Color.HSVToColor(floatArrayOf(n * 47f % 360, .7f, .5f))).png(f)
        return Win(n, listOf("Good Morning", "A Very Long Name for an Achievement That Can't Fit Anywhere", "Time Traveler", "Ayla's Friend")[n % 4] + " $n", game, if (picture) f.path else "", at).also { File(dir, Wins.LOG).appendText("${it.toJson()}\n") }
    }

    @Test fun whatWasEarnedIsOnePostWhenTheGameIsOver() {
        signIn(); store.settings[Posts.KEY] = "1"; images.online = false; fun share() = runBlocking { a.app.share(online = true).join() }
        // While it runs nothing is posted.
        RetroLink.running(a).writeText("Chrono Trigger"); (1..5).forEach { won(it) }; won(3); a.app.wins.collect(); assertTrue(a.app.pictures.state.value.drafts.isEmpty()); RetroLink.running(a).delete()
        // Pictures only after the person said yes.
        share(); waitText("Add screenshots to your achievements?"); shot("p140-ask-pictures"); assertTrue(a.app.pictures.state.value.drafts.isEmpty()); press(A); ui.waitUntil(10_000) { a.app.pictures.state.value.drafts.isNotEmpty() }; assertTrue(all().isEmpty()); assertTrue(RetroLink.won(a).list()!!.isEmpty())
        ui.waitUntil(10_000) { a.app.pictures.state.value.drafts.values.single().offline }; images.online = true; share(); ui.waitUntil(10_000) { all().size == 1 }
        val (id, o) = all().entries.single(); assertTrue(id.startsWith("earned-")); assertEquals("achievements", o.getString("kind")); assertEquals("of the last one", 1767168900000 + 5 * 60_000, o.getLong("at")); assertEquals(1, images.pictures.size)
        assertTrue(o.getString("text").startsWith("Earned 5 achievements in Chrono Trigger: A Very Long Name")); assertEquals(1, splitPost(o.getString("text")).second.size); File("build/screens/p141-grid-5.jpg").writeBytes(images.pictures.values.single())
        // Two games in one sitting, one without a picture; and no pictures wanted.
        won(6); won(7, "Super Metroid", picture = false); share(); assertEquals(3, all().size); assertEquals(2, images.pictures.size)
        a.app.wins.choose(false); won(8); share(); assertEquals(4, all().size); assertEquals(2, images.pictures.size); assertTrue(all().values.any { it.getString("text") == "Earned “Good Morning 8” in Chrono Trigger" })
        // Sharing off: nothing, and nothing is kept.
        store.settings[Posts.KEY] = "0"; won(9); share(); store.settings[Posts.KEY] = "1"; share(); assertEquals(4, all().size)
    }

    @Test fun theGridOfPictures() {
        for (n in listOf(1, 2, 3, 7, 16, 20)) { RetroLink.won(a).deleteRecursively(); val g = Wins.grid((1..n).map { won(it) })!!; assertTrue("$n: ${g.width} x ${g.height}", g.width <= 2048 && g.height <= 2048 && g.width > 900); val b = Small.jpeg(g); assertTrue("$n: ${b.size}", b.size <= 500_000); File("build/screens/p142-grid-$n.jpg").writeBytes(b) }
        assertNull(Wins.grid(listOf(Win(1, "x", "y", "")))); RetroLink.won(a).deleteRecursively()
        val tall = (1..6).map { won(it).also { w -> picture(480, 854).png(File(w.picture)) } }; Wins.grid(tall)!!.let { assertTrue(it.width <= 2048 && it.height <= 2048) }
    }

    @Test fun picturesAreMadeSafe() {
        val f = File(a.cacheDir, "photo.jpg")
        // A photo on its side, with the place it was taken at, 5,000 pixels wide.
        val raw = ByteArrayOutputStream().also { picture(5000, 3000).compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        val tiff = java.nio.ByteBuffer.allocate(200).apply {
            put("MM".encodeToByteArray()).putShort(42).putInt(8).putShort(2); putShort(0x112).putShort(3).putInt(1).putShort(6).putShort(0); putShort(0x8825.toShort()).putShort(4).putInt(1).putInt(38); putInt(0)
            putShort(1).putShort(1).putShort(2).putInt(2).put("N\u0000\u0000\u0000".encodeToByteArray()).putInt(0); put("GPS 52.5200".encodeToByteArray())
        }.let { it.array().copyOf(it.position()) }
        val app1 = "Exif\u0000\u0000".encodeToByteArray() + tiff; f.writeBytes(raw.copyOf(2) + byteArrayOf(-1, 0xE1.toByte(), ((app1.size + 2) shr 8).toByte(), (app1.size + 2).toByte()) + app1 + raw.drop(2).toByteArray())
        val b = Small.read(f)!!; assertTrue("upright: ${b.width} x ${b.height}", b.height > b.width); val out = Small.jpeg(b); val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeByteArray(out, 0, out.size, o)
        assertTrue(maxOf(o.outWidth, o.outHeight) in 1000..2048); val text = String(out, Charsets.ISO_8859_1); assertFalse("GPS" in text); assertFalse("Exif" in text); assertNull(Small.read(File(a.cacheDir, "nothing.png")))
    }

    @Test fun picturesInTheFeed() {
        val ok = "https://sinkme.app/img/ann/abcdefgh12345678"; val now = System.currentTimeMillis()
        assertEquals("Hi\nhttps://evil.example/a.png\nsee $ok.jpg" to listOf("$ok.jpg", "$ok.webp"), splitPost("Hi\n$ok.jpg\nhttps://evil.example/a.png\n $ok.webp \nsee $ok.jpg"))
        for (bad in listOf("http://sinkme.app/img/ann/abcdefgh12345678.jpg", "https://sinkme.app.evil.example/img/ann/abcdefgh12345678.jpg", "https://sinkme.app/img/Ann/abcdefgh12345678.jpg", "https://sinkme.app/img/ann/short.jpg", "$ok.gif", "$ok.jpg?x=1", "https://sinkme.app/img/../abcdefgh12345678.jpg")) assertEquals(bad, emptyList<String>(), splitPost(bad).second)
        assertEquals("four at most", 4, splitPost((1..6).joinToString("\n") { "https://sinkme.app/img/ann/abcdefgh1234567$it.jpg" }).second.size)
        // Posts of a friend, seen while scrolling: one with a picture, one that is nothing but pictures, one from before.
        signIn(); val ann = "ann$h"; fun has(path: String, o: JSONObject) = accounts.merge(Session("", "", "owner"), path, o, o.keys().asSequence().toList(), listOf("ts"))
        fun post(n: String, text: String, min: Int) = has("posts/$ann-$n", JSONObject().put("user", ann).put("text", text).put("at", now - min * 60_000L).put("app", "simu"))
        has("profiles/$ann", JSONObject().put("user", ann).put("name", "Ann").put("photo", "").put("banner", "").put("bio", "")); val x = "https://sinkme.app/img/$ann/"
        post("1", "My new high score\n${x}abcdefgh12345671.jpg", 1); post("2", "${x}abcdefgh12345672.jpg\n${x}abcdefgh12345673.webp", 5); post("3", "Just words", 9); post("4", "Look\nhttps://evil.example/a.png", 12)
        has("profiles/$h", JSONObject().put("friends", JSONArray().put(ann)).put("friendsAt", 5L)); a.app.social.open(true); ui.waitUntil(10_000) { a.app.social.state.value.run { !busy && friends?.size == 1 } }
        ui.runOnUiThread { a.nav.pages.clear(); a.nav.open(FeedPage) }; waitText("My new high score"); Thread.sleep(300); shot("p143-feed"); ui.onAllNodesWithTag("shots", true).onFirst().assertIsDisplayed(); press(down); waitText("A picture"); Thread.sleep(300); shot("p144-feed-two"); press(down); waitText("Just words"); ui.onNodeWithText("Just words").assertIsDisplayed(); press(down); waitText("evil.example"); shot("p145-feed-words")
        // Reported: gone here at once, and the server is told.
        press(up, up, A); waitText("1 of 2"); press(right); waitText("2 of 2"); shot("p146-two"); press(KeyEvent.KEYCODE_BUTTON_START); waitText("Report this picture"); ui.onNodeWithText("Delete this post").assertDoesNotExist(); press(down, A); waitText("What is wrong with it?"); shot("p147-report"); press(A)
        ui.waitUntil(10_000) { images.asked.any { it.path.endsWith("/report") } }; val r = JSONObject(images.asked.first { it.path.endsWith("/report") }.body.decodeToString()); assertEquals("${x}abcdefgh12345673.webp", r.getString("url")); assertEquals("Nudity or sex", r.getString("reason")); ui.waitForIdle(); ui.onNodeWithText("2 of 2").assertDoesNotExist(); assertEquals(setOf("${x}abcdefgh12345673.webp"), a.app.pictures.hidden())
    }

    @Test fun deletingWithoutInternet() {
        signIn(); val p = a.app.pictures; p.add(draft("shot-z"), Small.jpeg(picture())); runBlocking { a.app.share().join() }; assertEquals(1, images.pictures.size); val t = a.app.social.feed(h).single(); val theirs = "https://sinkme.app/img/someone/abcdefgh12345678.jpg"
        // Only the own one, and only once everyone knows that the post is gone.
        p.drop(t.id, t.pictures + theirs); assertEquals(t.pictures.toSet(), p.state.value.gone.keys); runBlocking { p.clean() }; assertEquals("the post is still there", 1, images.pictures.size)
        images.online = false; runBlocking { a.app.posts.delete(t.id).join(); a.app.share().join() }; assertEquals(1, images.pictures.size); assertEquals(1, p.state.value.gone.size); assertNotNull(p.waits())
        images.online = true; runBlocking { a.app.share().join() }; assertTrue(images.pictures.isEmpty()); assertTrue(p.state.value.gone.isEmpty()); assertTrue(images.asked.filter { it.method == "DELETE" }.none { "someone" in it.path })
    }

    @Test fun theScreenshotButton() {
        assertEquals(setOf(2, 11), ShotButtons.of("")); assertEquals((1 shl 2) or (1 shl 11), ShotButtons.mask("")); assertEquals(0, ShotButtons.mask("off")); assertEquals(1 shl 15, ShotButtons.mask("15")); assertEquals("off", ShotButtons.text(emptySet())); assertEquals(setOf(2, 14), ShotButtons.of(ShotButtons.text(setOf(14, 2))))
        for (b in listOf(setOf(2), setOf(16), setOf(2, 20))) assertNotNull("$b", ShotButtons.problem(b)); for (b in listOf(emptySet(), setOf(15), setOf(2, 11))) assertNull(ShotButtons.problem(b))
        ui.runOnUiThread { a.nav.open(ListPage("display")) }; see("Screenshot button"); shot("p148-display"); ui.onNodeWithText("Screenshot button").performClick(); waitText("Two buttons together"); shot("p149-button"); ui.onAllNodesWithText("Off").onLast().performClick(); ui.waitUntil(5_000) { store.settings[ShotButtons.KEY] == "off" }
        // RetroArch gets a folder for each console.
        cores("snes9x"); load(); a.app.emulators.intent(store.library.value.byId["snes/Chrono Trigger (USA).sfc"]!!).getOrThrow(); val dir = RetroFiles.read(a.app.emulators.retro.config.readLines(), "screenshot_directory"); assertEquals(File(RetroFiles.screenshots(), "snes").path, dir); assertTrue(File(dir).isDirectory)
        val p = RetroPage.of("""{"alive":0,"game":1,"won":[{"id":7,"title":"A \"B\"","game":"X","file":"/f.png"}],"shots":2,"shot":"/s.png"}"""); assertEquals(listOf(Win(7, "A \"B\"", "X", "/f.png")), p.won); assertEquals(2 to "/s.png", p.shots to p.shot); assertTrue(RetroPage.of("{}").won.isEmpty())
    }
}
