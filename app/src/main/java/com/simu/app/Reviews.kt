package com.simu.app

import android.content.Context
import android.util.Log
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

/** Reviews of games with one to five stars, as agreed with the other Sink apps (agreement-reviews.md): a review is a post of the kind "review", and belongs to a game by its title alone. */

private val TAGS = Regex("\\([^)]*\\)|\\[[^]]*]|~[^~]*~")
private val LAST_DISC = Regex("\\s*[-,:]\\s*(?:disc|disk|side)(?: (?:\\d+|[A-Za-z])|\\d+)$", RegexOption.IGNORE_CASE)
private val ARTICLE = Regex("^(.+?), (The|A|An|Le|La|Les|Der|Die|Das|El)\\b(.*)$")
private val MARK = Regex("\\p{M}+")
private val NO_WORD = Regex("[^\\p{L}\\p{Nd}]+")
private val PLAIN = Regex("[a-z0-9]{1,80}")
private val OWN_NUMERALS = Regex("^(?:the )?(?:mega ?man|rockman)")
/** Not I and X: "Mega Man X" isn't "Mega Man 10". */
private val ROMAN = mapOf("ii" to 2, "iii" to 3, "iv" to 4, "v" to 5, "vi" to 6, "vii" to 7, "viii" to 8, "ix" to 9, "xi" to 11, "xii" to 12, "xiii" to 13, "xiv" to 14, "xv" to 15, "xvi" to 16)

/** What a game is called in every review, whatever its region, revision, disc or console. Null: nothing is left of the title. This must never change: stored reviews would lose their game. */
fun reviewKey(title: String): String? {
    var t = title.replace('_', ' ').replace(Regex("[™®©]"), "").replace(TAGS, " ").trim().replace(LAST_DISC, "").replace(ARTICLE, "$2 $1$3")
    t = Normalizer.normalize(t, Normalizer.Form.NFKD).replace(MARK, "").lowercase(Locale.ROOT).replace("&", " and ").replace(Regex("['’]"), "")
    var words = t.split(NO_WORD).filter { it.isNotEmpty() }
    if (words.size > 1 && words[0] in setOf("the", "a", "an")) words = words.drop(1)
    if (words.isEmpty()) return null
    if (!OWN_NUMERALS.containsMatchIn(words.joinToString(" "))) words = words.mapIndexed { i, w -> if (i == 0) w else ROMAN[w]?.toString() ?: w }
    val key = words.joinToString("")
    return if (PLAIN.matches(key)) key else "x-" + MessageDigest.getInstance("SHA-256").digest(key.encodeToByteArray()).joinToString("") { "%02x".format(it) }.take(32)
}

fun stars(n: Int) = "★".repeat(n.coerceIn(0, 5)) + "☆".repeat((5 - n).coerceIn(0, 5))

/** One review as everyone sees it. detail: the console. */
data class Review(val id: String, val user: String, val name: String, val stars: Int, val words: String, val title: String, val detail: String, val at: Long)

/** The first line names stars and game for apps that don't know reviews. */
fun reviewText(stars: Int, title: String, words: String) = "${stars(stars)} $title" + if (words.isEmpty()) "" else "\n\n$words"
fun reviewWords(text: String) = text.substringAfter('\n', "").trim()

/** The person's own. id: of the post, without the user name; blank until it was first sent. sent: this version is in Sink Accounts, and was read back. */
data class MyReview(val game: String, val title: String, val detail: String, val stars: Int, val words: String, val at: Long, val id: String = "", val sent: Boolean = false) {
    fun toJson(): JSONObject = JSONObject().put("title", title).put("detail", detail).put("stars", stars).put("words", words).put("at", at).put("id", id).put("sent", sent)
    companion object { fun of(game: String, o: JSONObject) = MyReview(game, o.getString("title"), o.getString("detail"), o.getInt("stars"), o.getString("words"), o.getLong("at"), o.optString("id"), o.optBoolean("sent")) }
}

/** The reviews the person writes: kept on this device first, and sent when that's possible. Nothing is written without them. Deleting goes the way of every post. */
class Reviews(private val ctx: Context, private val store: Store, private val account: AccountStore, private val social: Social, private val posts: Posts, private val accounts: Firebase, private val name: (Entry) -> String?, private val wrote: (String) -> Unit = {}, private val now: () -> Long = System::currentTimeMillis) {
    private val lock = Mutex()
    /** Goes up with every change of an own review. */
    val version = MutableStateFlow(0)
    /** Sink Accounts doesn't take them: the person is banned, or something is wrong there. */
    val refused = MutableStateFlow(false)
    /** A game that was played for a while, until someone asked about it. */
    @Volatile var after: Entry? = null
    private val me get() = account.state.value.me?.takeIf { it.complete }?.handle

    /** The title everyone sees, or null when Simu only knows a file name that says nothing. */
    fun title(e: Entry): String? = name(e)?.trim()?.take(200)?.ifEmpty { null }
    fun key(e: Entry): String? = title(e)?.let(::reviewKey)
    private fun console(e: Entry) = (e as? Game)?.let { Systems[it.system]?.name } ?: "Android"

    private fun file(who: String) = File(ctx.filesDir, "reviews-$who.json")
    @Synchronized private fun read(who: String): Map<String, MyReview> = file(who).let { f -> if (!f.exists()) emptyMap() else runCatching { JSONObject(f.readText()).let { o -> o.keys().asSequence().associateWith { MyReview.of(it, o.getJSONObject(it)) } } }.getOrElse { f.copyTo(File(f.path + ".bad"), overwrite = true); emptyMap() } }
    @Synchronized private fun change(who: String, op: (Map<String, MyReview>) -> Map<String, MyReview>) {
        val old = read(who); val new = op(old); if (new == old) return
        val tmp = File(ctx.filesDir, "reviews.tmp"); tmp.writeText(JSONObject().also { o -> new.forEach { (k, r) -> o.put(k, r.toJson()) } }.toString()); tmp.replace(file(who))
        version.value++
    }

    fun mine(key: String): MyReview? = me?.let { who -> read(who)[key]?.takeIf { it.id.isEmpty() || !posts.isGone(it.id) } }

    fun write(e: Entry, stars: Int, words: String): Job? {
        val who = me ?: return null; val key = key(e) ?: return null
        val old = mine(key)
        change(who) { it + (key to MyReview(key, title(e)!!, console(e), stars.coerceIn(1, 5), words.trim().take(WORDS), old?.at ?: now(), old?.id.orEmpty())) }
        return sync()
    }

    fun delete(key: String): Job? {
        val who = me ?: return null; val r = mine(key) ?: return null
        change(who) { it - key }
        return if (r.id.isEmpty()) null else posts.delete("$who-${r.id}")
    }

    /** Said yes once to everyone reading the reviews. Who wrote one before this was asked had said so for each. */
    val agreed get() = me?.let { who -> who in store.settings[YES].split(' ') || read(who).isNotEmpty() } == true
    fun agree() { me?.let { store.settings[YES] = "${store.settings[YES]} $it".trim() } }

    fun due(): Long? = me?.takeIf { who -> !refused.value && read(who).values.any { !it.sent } }?.let { now() + 10 * 60_000 }

    fun sync(): Job = store.scope.launch {
        lock.withLock {
            val who = me ?: return@withLock
            val todo = read(who).values.filter { !it.sent }.sortedBy { it.at }
            if (todo.isEmpty()) return@withLock
            try { refused.value = !send(who, todo) } catch (e: Exception) { Log.w("Reviews", "not sent: ${e.javaClass.simpleName}"); if (e is CloudError && e.status == 403) refused.value = true }
        }
    }

    /** False when the person is banned: what they wrote stays here. */
    private suspend fun send(who: String, todo: List<MyReview>): Boolean {
        val s = account.fresh() ?: return true
        val gone = accounts.get(s.google, "deleted/$who", listOf("posts"))?.fields?.optJSONArray("posts").strings().toHashSet()
        val staff = accounts.get(null, "moderated/$who", listOf("banned", "posts"))?.fields
        if (staff?.optBoolean("banned") == true) return false
        gone += staff?.optJSONArray("posts").strings()
        for (r in todo) {
            // Changed here after it was deleted elsewhere: deleted stays deleted.
            if (r.id.isNotEmpty() && r.id in gone) { change(who) { if (it[r.game] == r) it - r.game else it }; continue }
            // A deleted id stays hidden for good, so the next review of the same game gets another one.
            val id = r.id.ifEmpty { generateSequence(1) { it + 1 }.map { "review-${r.game}" + if (it > 1) "-$it" else "" }.first { it !in gone && !posts.isGone(it) } }
            val x = r.copy(id = id)
            change(who) { if (it[r.game] == r) it + (r.game to x) else it }
            val there = accounts.get(s.google, "posts/$who-$id", FIELDS)
            val at = there?.fields?.optLong("at")?.takeIf { it > 0 } ?: x.at
            val o = JSONObject().put("user", who).put("text", reviewText(x.stars, x.title, x.words)).put("at", at).put("kind", "review").put("title", x.title).put("detail", x.detail.take(100)).put("stars", x.stars).put("game", x.game).put("app", SinkAccount.APP_ID)
            account.look(); if (me != who) return true       // signed out or deleted meanwhile
            accounts.merge(s.google, "posts/$who-$id", o, o.keys().asSequence().toList(), listOf("ts"), expect = there?.updated ?: "")
            val back = accounts.get(s.google, "posts/$who-$id", FIELDS)?.fields ?: throw IOException("it isn't there")
            if (o.keys().asSequence().any { back.opt(it)?.toString() != o.get(it).toString() }) throw IOException("it isn't there as it was sent")
            change(who) { if (it[r.game] == x) it + (r.game to x.copy(at = at, sent = true)) else it }
            wrote("posts")
        }
        return true
    }

    /** What everyone wrote about a game, newest first, with the person's own as it is now. Throws when it can't be loaded. Not for the main thread. */
    fun all(key: String): List<Review> {
        val who = me
        val found = social.reviews(key).filter { it.user != who || !posts.isGone(it.id.removePrefix("$who-")) }
        if (who == null) return found
        // On another device it may have been written, changed or deleted since.
        val r = mine(key)
        if (r == null || r.sent) {
            val id = r?.id ?: found.firstOrNull { it.user == who }?.id?.removePrefix("$who-")
            if (id != null) runCatching { accounts.get(null, "posts/$who-$id", FIELDS) }.onSuccess { d -> change(who) { m -> if (m[key] != r && m[key]?.sent == false) m else if (d == null) m - key else d.fields.let { f -> m + (key to MyReview(key, f.optString("title"), f.optString("detail"), f.optInt("stars").coerceIn(1, 5), reviewWords(f.optString("text")), f.optLong("at"), id, true)) } } }
        }
        return found.filter { it.user != who }
    }

    /** With what the person wrote, unless nobody may see it. */
    fun with(key: String, others: List<Review>): List<Review> = (others + listOfNotNull(mine(key)?.takeIf { !refused.value }?.let { Review(it.id, me!!, account.state.value.me?.name.orEmpty(), it.stars, it.words, it.title, it.detail, it.at) })).sortedByDescending { it.at }

    /** After a game: once for each, at most one a day, and only when it was played for a while. */
    fun played(e: Entry, seconds: Long) {
        if (seconds < 20 * 60 || me == null || !store.settings.on(ASK, true) || e is AndroidApp && !e.isGame) return
        if ((store.stats.value.games[e.id]?.seconds ?: 0) < 3600 || now() - (store.settings[LAST].toLongOrNull() ?: 0L) < 24 * 3600_000) return
        val key = key(e) ?: return
        if (mine(key) == null && Posts.short(key) !in store.settings[ASKED].split(' ')) after = e
    }
    fun asked(e: Entry) { after = null; store.settings[LAST] = "${now()}"; key(e)?.let { store.settings[ASKED] = (store.settings[ASKED].split(' ').filter(String::isNotEmpty) + Posts.short(it)).distinct().takeLast(1000).joinToString(" ") } }

    companion object {
        const val WORDS = 750; const val ASK = "review.ask"; private const val YES = "review.yes"; private const val LAST = "review.last"; private const val ASKED = "review.asked"
        const val SERVER = "https://sinkme.app/api/reviews"
        val FIELDS = Posts.FIELDS + listOf("stars", "game", "app")
    }
}

// ---- On the screen ----

data class ReviewsPage(val of: Entry) : Page { override val key get() = "reviews/${of.id}" }

/** For a game's page and menu. */
fun reviewItem(a: MainActivity, e: Entry, all: List<Review> = emptyList()): Item? {
    val key = a.app.reviews.key(e) ?: return null
    val mine = a.app.reviews.mine(key)
    return Item("Reviews", if (mine == null) "What people think of it, and your stars" else "Yours and everyone else's", if (all.isNotEmpty()) "★ ${average(all)} · ${all.size}" else mine?.let { stars(it.stars) }.orEmpty()) { a.nav.open(ReviewsPage(e)) }
}

/** Stars, then words, if any, and it's sent. The very first time a person says yes to everyone reading it. */
fun writeReview(a: MainActivity, e: Entry) {
    val r = a.app.reviews; val key = r.key(e) ?: return; val title = r.title(e)!!
    val me = a.app.account.state.value.me?.takeIf { a.app.posts.signedIn }?.handle
    if (me == null) { a.nav.ask = Choose("Sign in first", "Reviews are posted with your Sink account.", Icons.Default.AccountCircle, listOf(Item("Sign in with Sink") { a.nav.open(ListPage("account")) }, Item("Not now") {})); return }
    val old = r.mine(key); val before = old?.words.orEmpty()
    val drafts = a.app.drafts; val at = draftOf(me, key)
    fun send(n: Int, words: String) {
        r.write(e, n, words); drafts.drop(at); a.app.share()
        a.app.store.say(if (a.app.net.state.value == Link.NONE) "Saved. It's sent when you're online." else "Saved. It's being sent.")
    }
    fun stars(n: Int, words: String) {
        fun type(n: Int, words: String) {
            fun keep(t: String) { if (t == before) drafts.drop(at) else drafts.keep(at, t, n) }
            keep(words)
            a.nav.ask = Words("What do you think of $title?\nLeave it empty for stars only.", "Everyone can read it", words, Reviews.WORDS, stars = n, keep = ::keep, back = { stars(n, it) }) { t ->
                if (r.agreed) send(n, t)
                else a.nav.ask = Choose("Share your review?", "Everyone can read your reviews, in Simu and every other Sink app. Simu asks this only once.\n${stars(n)} $title" + if (t.isEmpty()) "" else "\n“$t”", Icons.Default.Star, listOf(
                    Item("Yes, send it") { r.agree(); send(n, t) }, Item("Go on writing") { type(n, t) }))
            }
        }
        a.nav.ask = Stars(title, n, if (words.isBlank()) "" else "Your words are kept") { type(it, words) }
    }
    val d = drafts[at]
    stars(d?.stars ?: old?.stars ?: 0, d?.text ?: before)
}
private fun draftOf(who: String, key: String) = "$who/review/$key"

/** When someone comes back from a game they have played for a while. */
fun offerReview(a: MainActivity) {
    val e = a.app.reviews.after ?: return
    if (a.nav.ask != null) return
    a.app.reviews.asked(e)
    a.nav.ask = Choose("How do you like it?", "You have played ${a.app.reviews.title(e)} for a while. Simu asks this only once for a game.", Icons.Default.Star, listOf(
        Item("Write a review", "1 to 5 stars, with words if you like") { writeReview(a, e) }, Item("Not now") {},
        Item("Never ask after a game", "You find reviews in a game's options") { a.app.store.settings[Reviews.ASK] = "0" },
    ))
}

/** For a game's page, where they are asked for when it's opened. Nothing while they can't be loaded. */
@Composable fun reviewsOf(a: MainActivity, e: Entry): List<Review> {
    val r = a.app.reviews
    val key = remember(e.id) { r.key(e) } ?: return emptyList()
    val v by r.version.collectAsStateWithLifecycle()
    val found by produceState<List<Review>?>(null, key) { value = withContext(Dispatchers.IO) { runCatching { r.all(key) }.getOrNull() } }
    return remember(found, v) { found?.let { r.with(key, it) }.orEmpty() }
}

private fun average(all: List<Review>) = "%.1f".format(all.map { it.stars }.average())

@Composable fun ReviewsView(a: MainActivity, p: ReviewsPage) {
    val r = a.app.reviews
    val key = remember(p) { r.key(p.of) }
    val v by r.version.collectAsStateWithLifecycle()
    val me = a.app.account.state.collectAsStateWithLifecycle().value.me?.takeIf { it.complete }?.handle
    val refused by r.refused.collectAsStateWithLifecycle()
    val began = a.app.drafts.version.collectAsStateWithLifecycle().value.let { me != null && a.app.drafts[draftOf(me, key.orEmpty())] != null }
    var turn by remember { mutableIntStateOf(0) }
    val found by produceState<Result<List<Review>>?>(null, p, me, turn) { value = null; value = withContext(Dispatchers.IO) { runCatching { r.all(key!!) }.onFailure { Log.w("Reviews", "not loaded: ${it.javaClass.simpleName}") } } }
    val mine = remember(v, me) { key?.let(r::mine) }
    val all = remember(found, v, me, refused) { r.with(key.orEmpty(), found?.getOrNull().orEmpty()) }
    val known = found?.isSuccess == true
    fun whole(x: Review) { a.nav.ask = Choose("${stars(x.stars)}  ${if (x.user == me) "You" else x.name.ifEmpty { "@${x.user}" }}", x.words.ifEmpty { x.title }, Icons.Default.Star, listOfNotNull(Item("OK", "${x.detail} · ${day(x.at)}") {}, if (x.user != me) Item("Their page", "@${x.user}") { a.nav.open(PersonPage(x.user)) } else null)) }
    val items = buildList {
        add(if (mine == null) Item("Write a review", if (began) "What you typed is still there" else "1 to 5 stars, with words if you like") { writeReview(a, p.of) }
            else Item("Change your review", if (mine.sent) "Everyone can read it" else if (refused) "Sink Accounts doesn't take it right now. It stays on this device" else "It's sent when you're online", stars(mine.stars)) { writeReview(a, p.of) })
        if (mine != null) add(Item("Delete your review", "In every app") { a.nav.ask = Choose("Delete your review?", "", Icons.Default.Star, listOf(Item("Delete it") { a.app.store.scope.launch { r.delete(mine.game)?.join(); a.app.share() } }, Item("Keep it") {})) })
        when {
            found == null -> add(Item("Loading"))
            !known -> add(Item("Couldn't load the reviews", "Are you online? Select to try again") { turn++ })
            all.isEmpty() -> add(Item("No reviews yet"))
        }
        if (all.isNotEmpty()) { add(head("Reviews")); all.forEach { x -> add(Item("${stars(x.stars)}  ${if (x.user == me) "You" else x.name.ifEmpty { "@${x.user}" }}", listOf(x.words, "${x.detail} · ${ago(x.at)}").filter(String::isNotEmpty).joinToString("\n")) { whole(x) }) } }
    }
    Listing(a, p, r.title(p.of) ?: p.of.title, if (known && all.isNotEmpty()) "★ ${average(all)} · ${plural(all.size, "review")}" else "", items, "Refresh" to { turn++; Unit })
}

/** Left and right, or a tap. */
@Composable fun StarsAsk(ask: Stars, close: () -> Unit) {
    val look = LocalLook.current
    val pads = LocalPads.current
    var n by remember(ask) { mutableIntStateOf(ask.start) }
    fun done() { if (n > 0) { close(); ask.done(n) } }
    Popup("How many stars?", Icons.Default.Star, close, listOf(Pad.A to "Next", Pad.B to "Cancel")) {
        T(listOf(ask.title, ask.text).filter { it.isNotEmpty() }.joinToString(" · "), 14.sp, look.dim, lines = 2)
        OnPad { when (it) { Pad.LEFT -> { n = maxOf(1, n - 1); true }; Pad.RIGHT -> { n = minOf(5, n + 1); true }; Pad.A, Pad.START -> { done(); true }; Pad.B -> { close(); true }; else -> true } }
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally)) {
            for (i in 1..5) Icon(if (i <= n) Icons.Default.Star else Icons.Default.StarBorder, "$i", Modifier.size(52.dp).testTag("star$i").clickable { pads.heard(Pad.A); n = i }, if (i <= n) GOLD else look.dim)
        }
        T(listOf("Left and right choose", "Bad", "Not so good", "All right", "Good", "Great")[n], 14.sp)
        Menu(listOf(Item("Next") { done() }), remember(ask) { mutableIntStateOf(0) }, Modifier.weight(1f, false), true, pad = false)
    }
}
