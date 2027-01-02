package com.simu.app

import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.DateFormat
import java.util.Date

/**
 * What people listen to in Sink and Pod-Sink. An hour of it is one post, as agreed with the other Sink apps (agreement-listens.md; the website's lib/listens.ts).
 * Nothing of it is stored: every app makes the same posts, with the same keys, from what Sink shares. So these rules may only change together with the others.
 */

/** A song or an episode. artist is the show of an episode. group: of what was played offline, when the phone was back online; otherwise 0. art: Apple's address of the cover, when Sink knew it. */
data class Listen(val title: String, val artist: String, val album: String, val podcast: Boolean, val at: Long, val app: String, val liked: Boolean = false, val group: Long = 0, val art: String = "") {
    val from get() = if (artist.isEmpty()) "" else if (podcast) " from $artist" else " by $artist"
    companion object { fun of(o: JSONObject, app: String) = Listen(o.optString("title"), o.optString("artist"), o.optString("album"), o.optBoolean("podcast"), o.optLong("at"), app, o.optBoolean("liked"), o.optLong("g"), artOf(o.optString("art"))).takeIf { it.title.isNotBlank() } }
}

private val APPLE = Regex("https://(?:[a-z0-9-]+\\.)*mzstatic\\.com/.*")
/** Apple's public covers only: another server would see everyone who looks. */
fun artOf(s: String) = if (s.length <= 300 && APPLE.matches(s)) s else ""

/** What plays now. As in Sink itself: a phone that died in the middle of a song stops counting after 45 minutes. */
fun listensNow(o: JSONObject?, app: String, now: Long): Listen? = o?.takeIf { it.optBoolean("playing") }?.optJSONObject("now")?.let { Listen.of(it, app) }?.takeIf { now - it.at < 45 * 60_000 }
/** What was played last, of both lists. */
fun plays(o: JSONObject?, app: String): List<Listen> = listOf("recent", "more").flatMap { o?.optJSONArray(it)?.let { a -> (0 until a.length()).mapNotNull(a::optJSONObject) }.orEmpty() }.mapNotNull { Listen.of(it, app) }.filter { it.at > 0 }.distinctBy { it.at to it.title }

/** One post. id: its hour, or the moment the phone was back online. at: its place in the feed. listens: newest first, never empty. */
data class Heard(val id: Long, val at: Long, val listens: List<Listen>, /** It still goes on. */ val now: Boolean = false) { fun key(user: String) = "listen:$user-$id" }

private const val HOUR = 3600_000L
private fun hourOf(at: Long) = at - at % HOUR
/** Newest post first. live: what plays now, which belongs to the newest one unless listening began again after a pause. */
fun groupListens(plays: List<Listen>, live: Listen? = null): List<Heard> = plays.groupBy { if (it.group > 0) it.group else hourOf(it.at) }
    .map { (id, all) -> all.sortedByDescending { it.at }.let { l -> Heard(id, if (l[0].group > 0) l[0].group else l[0].at, l) } }.sortedByDescending { it.at }
    .mapIndexed { i, h -> if (i == 0 && live != null && live.at - h.listens[0].at < HOUR) h.copy(now = true) else h }

private fun low(s: String) = s.trim().lowercase()
private val MANY = Regex(",|&|;| feat\\.? | ft\\.? | x ", RegexOption.IGNORE_CASE)
private fun first(artist: String) = low(artist.split(MANY, 2)[0])
enum class CoverOf { ALBUM, SONG, SHOW }
/** One cover: an album, a song without one, or a podcast. */
data class AlbumCover(val of: CoverOf, val title: String, val artist: String, val song: Listen, val art: String = "")
/** Each album once, newest first. An album with many artists is one as long as its songs follow each other. */
fun coversOf(listens: List<Listen>): List<AlbumCover> {
    val out = ArrayList<AlbumCover>(); var last = -1
    for (l in listens) {
        val of = if (l.podcast) CoverOf.SHOW else if (l.album.isNotBlank()) CoverOf.ALBUM else CoverOf.SONG
        val title = when (of) { CoverOf.SHOW -> l.artist.ifEmpty { l.title }; CoverOf.ALBUM -> l.album.trim(); CoverOf.SONG -> l.title }
        var i = out.indices.firstOrNull { n -> out[n].let { it.of == of && low(it.title) == low(title) && (of == CoverOf.SHOW || first(it.artist) == first(l.artist) || of == CoverOf.ALBUM && n == last) } } ?: -1
        if (i < 0) { out += AlbumCover(of, title, l.artist, l); i = out.lastIndex }
        if (out[i].art.isEmpty() && l.art.isNotEmpty()) out[i] = out[i].copy(art = l.art)
        last = i
    }
    return out
}
/** "14 songs from 5 albums"; the title itself when it's only one. */
fun listenTitle(listens: List<Listen>): String {
    val all = listens.distinctBy { low(it.title) + "|" + low(it.artist) }; if (all.size == 1) return listens[0].title
    val music = all.count { !it.podcast }; val pods = all.size - music
    val covers = coversOf(listens); val albums = covers.filter { it.of == CoverOf.ALBUM }; val shows = covers.filter { it.of == CoverOf.SHOW }
    val a = if (music == 0) "" else plural(music, "song") + if (covers.any { it.of == CoverOf.SONG }) "" else if (albums.size == 1) " from ${albums[0].title}" else " from ${albums.size} albums"
    val b = if (pods == 0) "" else if (music > 0 || shows.size > 1) plural(pods, "podcast episode") else "$pods episodes of ${shows[0].title}"
    return listOf(a, b).filter { it.isNotEmpty() }.joinToString(" and ")
}
/** Who it was by: three at most, the most played first. */
fun byWhom(listens: List<Listen>): String = listens.filter { it.artist.isNotEmpty() }.groupingBy { it.artist }.eachCount().entries.sortedByDescending { it.value }.map { it.key }.let { it.take(3).joinToString(", ") + if (it.size > 3) " and ${it.size - 3} more" else "" }

/** As an entry of a feed. */
fun Heard.post(user: String) = Post(key(user), user, (if (now) "Listening to " else "Listened to ") + listenTitle(listens), at, if (listens.all { it.app == "pod" }) "pod" else "sink", heard = this)
/** Below the title: artists, and how many songs the person liked. */
fun Heard.about(): String {
    val l = listens[0]; val one = listens.all { it.title == l.title && it.artist == l.artist }
    val liked = listens.filter { it.liked }.distinctBy { low(it.title) + "|" + low(it.artist) }.size
    return listOf(if (one && !l.podcast) listOf(l.artist, l.album).filter { it.isNotBlank() }.joinToString(" · ") else byWhom(listens), if (liked == 0) "" else if (one) "Liked" else "Liked ${plural(liked, "song")}").filter { it.isNotEmpty() }.joinToString("\n")
}

/**
 * Covers that Sink didn't send, from Apple's search, by album and artist as in every Sink app, so all find the same one.
 * Apple allows about 20 questions a minute: one at a time, with a pause between them. Answers are kept for a week, also "none".
 */
class ListenCovers(private val file: File, private val http: Http, private val gap: Long = 1500, private val now: () -> Long = System::currentTimeMillis) {
    private val known = LinkedHashMap<String, Pair<String, Long>>()
    private val line = Mutex()
    private var next = 0L
    @Volatile private var pause = 0L
    init { runCatching { JSONObject(file.readText()).let { o -> o.keys().forEach { k -> o.getJSONArray(k).let { known[k] = it.getString(0) to it.getLong(1) } } } } }

    private fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
    private fun same(a: String, b: String): Boolean { val x = norm(a); val y = norm(b); return x.isNotEmpty() && y.isNotEmpty() && (y in x || x in y) }
    private fun key(c: AlbumCover) = when (c.of) { CoverOf.ALBUM -> "a|${norm(c.artist)}|${norm(c.title)}"; CoverOf.SONG -> "s|${norm(c.artist)}|${norm(c.title)}"; CoverOf.SHOW -> "p|${norm(c.title)}" }
    private fun have(k: String) = synchronized(known) { known[k]?.takeIf { now() - it.second < 7 * 24 * HOUR }?.first }
    /** Without asking; null when it has to be looked for. */
    fun known(c: AlbumCover): String? = c.art.ifEmpty { have(key(c)) }

    /** The address, or blank. */
    suspend fun find(c: AlbumCover): String {
        known(c)?.let { return it }
        val k = key(c)
        return withContext(Dispatchers.IO) { line.withLock {
            have(k)?.let { return@withLock it }
            if (now() < pause) return@withLock ""
            delay((next - now()).coerceIn(0, gap))
            try {
                val url = artOf(ask(c)); next = now() + gap
                synchronized(known) { known.remove(k); known[k] = url to now(); while (known.size > 800) known.remove(known.keys.first()); val tmp = File(file.path + ".part"); tmp.writeText(JSONObject().also { o -> known.forEach { (x, v) -> o.put(x, JSONArray(listOf(v.first, v.second))) } }.toString()); tmp.replace(file) }
                url
            } catch (e: java.io.IOException) { Log.w("Covers", "not now: ${e.javaClass.simpleName}"); pause = now() + 60_000; "" } catch (e: org.json.JSONException) { pause = now() + 60_000; "" }
        } }
    }
    private fun ask(c: AlbumCover): String {
        fun search(q: String, term: String) = JSONObject(http.text("https://itunes.apple.com/search?$q&term=${enc(term.trim())}")).optJSONArray("results")?.objects().orEmpty()
        val hit = when (c.of) {
            CoverOf.ALBUM -> search("entity=album&limit=10", "${c.artist} ${c.title}").filter { same(it.optString("collectionName"), c.title) }.let { all -> all.find { same(it.optString("artistName"), c.artist) } ?: all.find { norm(it.optString("collectionName")) == norm(c.title) } }
            CoverOf.SONG -> search("entity=song&limit=10", "${c.artist} ${c.title}").firstOrNull { same(it.optString("artistName"), c.artist) }
            CoverOf.SHOW -> search("media=podcast&limit=5", c.title).firstOrNull { same(it.optString("collectionName"), c.title) }
        }
        return hit?.optString("artworkUrl100").orEmpty().replace("100x100bb", "300x300bb")
    }
}

// ---- On the screen ----

/** The full list of one post. who: the name of the person. */
data class ListensPage(val post: Post, val who: String) : Page { override val key get() = post.id }

/** In a feed. name: blank on the person's own page. */
fun listenItem(a: MainActivity, t: Post, who: String, name: String): Item {
    val h = t.heard!!
    val meta = listOf(name, ago(t.at), if (t.from == "pod") "from Pod-Sink" else "").filter { it.isNotEmpty() }.joinToString(" · ")
    return Item(t.text, listOf(h.about(), meta).filter { it.isNotEmpty() }.joinToString("\n"), covers = coversOf(h.listens)) { a.nav.open(ListensPage(t, who)) }
}

/** One: whole. Two: side by side. Up to four: two by two. More: three by three, and from the tenth on how many there are. A cover that isn't found keeps its place. */
@Composable fun CoverGrid(all: List<AlbumCover>, size: Dp, modifier: Modifier = Modifier) {
    val across = if (all.size == 1) 1 else if (all.size <= 4) 2 else 3
    val shown = if (all.size > 9) all.take(8) else all
    val cells: List<AlbumCover?> = shown + if (all.size > 9) listOf(null) else emptyList()
    val one = (size - 3.dp * (across - 1)) / across
    Column(modifier.width(size).clip(RoundedCornerShape(6.dp)).testTag("covers"), Arrangement.spacedBy(3.dp)) {
        cells.chunked(across).forEach { row -> Row(Modifier.height(one), Arrangement.spacedBy(3.dp)) { row.forEach { c ->
            if (c == null) Box(Modifier.size(one).background(Color(0xFF3B4A5A)), Alignment.Center) { T("+${all.size - 8}", (one.value * .36f).sp, Color.White, FontWeight.SemiBold) } else CoverTile(c, one)
        } } }
    }
}
@Composable private fun CoverTile(c: AlbumCover, size: Dp) {
    val covers = (androidx.compose.ui.platform.LocalContext.current.applicationContext as App).covers
    val url by produceState(covers.known(c).orEmpty(), c) { if (value.isEmpty()) value = covers.find(c) }
    Box(Modifier.size(size).background(if (c.of == CoverOf.SHOW) Color(0xFF6B4E8E) else Color(0xFF515B66)), Alignment.Center) {
        Icon(if (c.of == CoverOf.SHOW) Icons.Default.Podcasts else Icons.Default.MusicNote, null, Modifier.size(size * .45f), Color.White.copy(alpha = .8f))
        if (url.isNotEmpty()) Picture(url, Modifier.fillMaxSize())
    }
}

@Composable fun ListensView(a: MainActivity, p: ListensPage) {
    val h = p.post.heard!!
    val covers = remember(p) { coversOf(h.listens) }
    val time = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
    val days = remember(p) { h.listens.map { day(it.at) }.distinct().size > 1 }
    val items = h.listens.map { l -> Item(l.title, listOf(l.artist, if (l.podcast) "" else l.album).filter { it.isNotBlank() }.joinToString(" · "), (if (l.liked) "♥  " else "") + (if (days) day(l.at) + ", " else "") + time.format(Date(l.at))) }
    fun menu() { a.nav.ask = Choose(p.who, p.post.text, Icons.Default.MusicNote, listOf(Item("Their page", "@${p.post.user}") { a.nav.open(PersonPage(p.post.user)) })) }
    Column(Modifier.fillMaxSize()) {
        Title(p.who, ago(p.post.at) + if (p.post.from == "pod") " · from Pod-Sink" else "")
        T(p.post.text, 18.sp, weight = FontWeight.Medium, lines = 2, modifier = Modifier.padding(bottom = 6.dp))
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val size = minOf(maxHeight, 230.dp)
            Row(Modifier.fillMaxSize(), Arrangement.spacedBy(18.dp)) {
                CoverGrid(covers, size)
                Menu(items, a.nav.spot(p.key), Modifier.weight(1f)) { if (it == Pad.B) a.nav.back() else if (it == Pad.START || it == Pad.X) menu(); true }
            }
        }
        Hints(Pad.B to "Back", Pad.START to "Options")
    }
}
