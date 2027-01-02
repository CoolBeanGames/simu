package com.simu.app

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.util.Log
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.SecureRandom

/** Only an address exactly like this is shown as a picture. Loading anything else would tell a stranger's server who is reading. */
private const val SHOWN = "https://sinkme.app/img/"
private val PICTURE = Regex(Regex.escape(SHOWN) + "([a-z0-9_]{1,40})/([a-z0-9]{16})\\.(?:jpg|png|webp)")
fun pictureOwner(url: String): String? = PICTURE.matchEntire(url)?.groupValues?.get(1)

/** The words of a post, and the pictures whose addresses stand on lines of their own. */
fun splitPost(text: String): Pair<String, List<String>> {
    val (pictures, words) = text.lines().partition { PICTURE.matches(it.trim()) }
    return words.joinToString("\n").trim() to pictures.map { it.trim() }.distinct().take(4)
}

/** Makes pictures small, and without anything in them but the picture: no place, no device. */
object Small {
    /** Turned the right way up. A big one is never whole in memory. */
    fun read(f: File, longest: Int = 2048): Bitmap? = runCatching {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        var n = 1
        while (maxOf(o.outWidth, o.outHeight) / (n * 2) >= longest) n *= 2
        val b = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = n }) ?: return null
        val m = Matrix()
        when (runCatching { ExifInterface(f.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) }.getOrDefault(1)) {
            2 -> m.postScale(-1f, 1f); 3 -> m.postRotate(180f); 4 -> m.postScale(1f, -1f)
            5 -> { m.postRotate(90f); m.postScale(-1f, 1f) }; 6 -> m.postRotate(90f); 7 -> { m.postRotate(270f); m.postScale(-1f, 1f) }; 8 -> m.postRotate(270f)
        }
        if (m.isIdentity) b else Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
    }.getOrNull()

    fun jpeg(b: Bitmap, longest: Int = 2048): ByteArray {
        var out = ByteArray(0)
        for ((side, quality) in listOf(longest to 82, longest to 70, longest * 3 / 4 to 72, longest / 2 to 70)) {
            val k = side.toFloat() / maxOf(b.width, b.height)
            val x = if (k >= 1) b else Bitmap.createScaledBitmap(b, maxOf(1, (b.width * k).toInt()), maxOf(1, (b.height * k).toInt()), true)
            out = ByteArrayOutputStream().also { x.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
            if (out.size <= 500_000) break
        }
        return out
    }
}

/**
 * A post that waits until its picture is online. picture: the picture's id, the same for every try. source: the screenshot it was made from.
 * stop: why it doesn't go on by itself. Otherwise it is tried again at next, or as soon as there is internet.
 */
data class Draft(val own: Own, val picture: String, val source: String = "", val stop: String = "", val next: Long = 0, val tries: Int = 0, val offline: Boolean = false) {
    fun toJson(): JSONObject = own.toJson().put("picture", picture).put("source", source).put("stop", stop).put("next", next).put("tries", tries).put("offline", offline)
    companion object { fun of(id: String, o: JSONObject) = Draft(Own.of(id, o), o.getString("picture"), o.optString("source"), o.optString("stop"), o.optLong("next"), o.optInt("tries"), o.optBoolean("offline")) }
}

/** posted: which post a screenshot went into. gone: pictures to delete once their post is ("" = never had one). reports: what the person reported, with the reason. */
data class Kept(val drafts: Map<String, Draft> = emptyMap(), val posted: Map<String, String> = emptyMap(), val gone: Map<String, String> = emptyMap(), val reports: Map<String, String> = emptyMap())

/**
 * Pictures in posts. They go to sinkme.app, which checks who sends them and how much room is left, and never anywhere else; a post only holds their address.
 * A post waits on the device until its picture is up, and then goes out once.
 */
class Pictures(private val ctx: Context, private val store: Store, private val account: AccountStore, private val posts: Posts, private val http: Http, private val server: String = SERVER, private val now: () -> Long = System::currentTimeMillis) {
    private val lock = Mutex()
    private val me get() = account.state.value.me?.takeIf { it.complete }?.handle
    private val dir = File(ctx.filesDir, "pictures")
    private fun picture(id: String) = File(dir, "$id.jpg")
    fun file(d: Draft) = picture(d.picture)
    private fun file(who: String) = File(ctx.filesDir, "pictures-$who.json")

    private val _state = MutableStateFlow(Kept())
    /** What is waiting or posted, for the person signed in. */
    val state: StateFlow<Kept> = _state
    fun look() { _state.value = me?.let(::read) ?: Kept() }

    private fun read(who: String): Kept = runCatching {
        val o = JSONObject(file(who).readText())
        fun texts(key: String) = o.optJSONObject(key)?.strings().orEmpty()
        Kept(o.optJSONObject("drafts")?.let { x -> x.keys().asSequence().associateWith { Draft.of(it, x.getJSONObject(it)) } }.orEmpty(), texts("posted"), texts("gone"), texts("reports"))
    }.getOrElse { file(who).run { if (exists()) copyTo(File("$path.bad"), overwrite = true) }; Kept() }
    @Synchronized private fun change(who: String, op: (Kept) -> Kept): Kept = op(read(who)).also { k ->
        val o = JSONObject().put("drafts", JSONObject().also { d -> k.drafts.forEach { (id, x) -> d.put(id, x.toJson()) } }).put("posted", JSONObject(k.posted)).put("gone", JSONObject(k.gone)).put("reports", JSONObject(k.reports))
        val tmp = File(ctx.filesDir, "pictures.tmp"); tmp.writeText(o.toString()); tmp.replace(file(who))
        if (who == me) _state.value = k
    }

    /** How long the words of a post with a picture may be. */
    val room get() = 1000 - 1 - (SHOWN.length + me.orEmpty().length + 21)

    /** The post goes out once its picture is online. */
    fun add(own: Own, jpeg: ByteArray, source: String = "") {
        val who = me ?: return
        val id = ByteArray(16).also(SecureRandom()::nextBytes).joinToString("") { LETTERS[(it.toInt() and 255) % LETTERS.length].toString() }
        dir.mkdirs()
        File(dir, "$id.part").run { writeBytes(jpeg); replace(picture(id)) }
        change(who) { it.copy(drafts = it.drafts + (own.id to Draft(own, id, source))) }
    }
    /** The person wants it tried again, maybe with other words. */
    fun again(id: String, words: String? = null) { me?.let { who -> change(who) { k -> k.drafts[id]?.let { d -> k.copy(drafts = k.drafts + (id to d.copy(own = if (words != null) d.own.copy(words = words) else d.own, stop = "", next = 0))) } ?: k } } }
    fun cancel(id: String) { me?.let { who -> change(who) { k -> k.drafts[id]?.let { d -> picture(d.picture).delete(); k.copy(drafts = k.drafts - id, gone = k.gone + (address(who, d.picture) to "")) } ?: k } } }
    /** A post was deleted: its pictures go too, once that is known everywhere. Only the person's own. */
    fun drop(post: String, urls: List<String>) { me?.let { who -> val mine = urls.filter { pictureOwner(it) == who }; if (mine.isNotEmpty()) change(who) { k -> k.copy(gone = k.gone + mine.associateWith { post.removePrefix("$who-") }, posted = k.posted.filterValues { it != post.removePrefix("$who-") }) } } }

    /** Hidden here at once, and told to those who look after Sink. */
    fun report(url: String, reason: String) {
        store.settings[HIDDEN] = (hidden() + url).joinToString(" ")
        me?.let { who -> change(who) { it.copy(reports = it.reports + (url to reason.take(200))) } }
    }
    fun hidden(): Set<String> = store.settings[HIDDEN].split(' ').filter(String::isNotEmpty).toSet()

    private fun address(who: String, id: String) = "$SHOWN$who/$id.jpg"

    /** False when the storage for everyone's pictures is full. Asked at most once an hour. */
    val open get() = store.settings.on(OPEN, true)
    fun ask() {
        if (now() - (store.settings[ASKED].toLongOrNull() ?: 0) < 3600_000) return
        runCatching { JSONObject(http.text(server)).getBoolean("open") }.onSuccess { full(!it) }
    }
    private fun full(yes: Boolean) { store.settings[OPEN] = if (yes) "0" else "1"; store.settings[ASKED] = now().toString() }

    /** What the server takes right now. Developers can change it at any time, so an answer counts for a minute. biggest: one picture, in bytes. */
    private class Limits(val on: Boolean = true, val biggest: Long = 5_000_000)
    private var limits = Limits(); private var limitsAt = 0L
    /** Without an answer the usual ones: the server decides anyway. */
    private fun limits(): Limits {
        if (now() - limitsAt in 0 until 60_000) return limits
        limits = Limits()
        runCatching { JSONObject(http.text(server.substringBeforeLast('/') + "/limits")) }.onSuccess { o ->
            limits = Limits(o.optBoolean("on", true) && o.optInt("perPost", 1) > 0 && o.optJSONArray("types")?.strings()?.contains("image/jpeg") != false, o.optLong("maxBytes", limits.biggest))
            limitsAt = now()
        }
        return limits
    }

    /** Sign-ins last an hour; one that was refused is renewed once. */
    private suspend fun <T> signed(op: (Map<String, String>) -> T): T {
        fun head(i: Identity) = mapOf("Authorization" to "Bearer ${i.google.token}")
        return try { op(head(account.fresh() ?: throw HttpError(401, ""))) } catch (e: HttpError) { if (e.status != 401) throw e; op(head(account.fresh(again = true) ?: throw e)) }
    }

    /** Sends the pictures that wait, and hands each post over when its picture is up. online: the internet has just come back. */
    suspend fun send(online: Boolean = false) = lock.withLock {
        val who = me ?: return@withLock
        for (id in read(who).drafts.keys) {
            val d = read(who).drafts[id] ?: continue
            if (d.stop.isEmpty() && (d.own.chosen || posts.on) && (d.next <= now() || online && d.offline)) one(who, d)
        }
    }

    private suspend fun one(who: String, d: Draft) {
        fun put(x: Draft) { change(who) { k -> if (d.own.id in k.drafts) k.copy(drafts = k.drafts + (d.own.id to x)) else k } }
        fun later(at: Long, offline: Boolean = false) = put(d.copy(next = at, tries = d.tries + 1, offline = offline))
        fun wait(offline: Boolean = false) = later(now() + minOf(60L, 1L shl minOf(d.tries, 6)) * 60_000, offline)
        /** The words of what was played and earned are worth posting alone. What someone wrote stays here, and they decide. */
        fun refused(why: String) { if (d.own.chosen) put(d.copy(stop = why, tries = d.tries + 1)) else done(who, d, null) }
        var small = false
        /** False when it was made smaller already, or can't be read. */
        fun shrink(f: File): Boolean {
            val b = Small.read(f).takeIf { !small } ?: return false
            small = true
            File(dir, "${d.picture}.part").run { writeBytes(Small.jpeg(b, 1024)); replace(f) }
            return true
        }
        while (true) {
            val f = picture(d.picture)
            if (!f.exists()) return refused("The picture isn't on this device any more.")
            val l = limits()
            if (!l.on) return refused("Pictures can't be added right now.")
            if (f.length() > l.biggest && !(shrink(f) && f.length() <= l.biggest)) return refused("The picture is too big.")
            try {
                val url = signed { h -> JSONObject(http.text(server, h + mapOf("Content-Type" to "image/jpeg", "X-Image-Id" to d.picture), "POST", f.readBytes())).getString("url") }
                if (url != address(who, d.picture)) { Log.w("Pictures", "unexpected address"); return wait() }
                return done(who, d, url)
            } catch (e: HttpError) {
                Log.w("Pictures", "picture: ${e.status}")
                when (e.status) {
                    413 -> if (!shrink(f)) return refused("The picture is too big.")
                    400, 415 -> return refused("The server doesn't accept this picture.")
                    403 -> return refused("Your account can't add pictures.")
                    507 -> { full(true); return refused("Pictures can't be added right now: the storage for them is full.") }
                    401 -> return if (me != who) Unit else if (d.own.chosen) put(d.copy(stop = "Your sign-in has run out. Sign out and in again in Settings, Connections, Sink account.", tries = d.tries + 1)) else wait()
                    // A new day begins at midnight, by the server's clock.
                    429 -> return later((now() / DAY + 1) * DAY + 5 * 60_000)
                    else -> return wait()
                }
            } catch (e: CloudError) {
                Log.w("Pictures", e); return wait()
            } catch (e: IOException) {
                return wait(offline = true)
            } catch (e: org.json.JSONException) {
                Log.w("Pictures", e); return wait()
            }
        }
    }

    private fun done(who: String, d: Draft, url: String?) {
        if (d.own.id !in read(who).drafts) {      // taken back meanwhile
            if (url != null) change(who) { it.copy(gone = it.gone + (url to "")) }
            return
        }
        val own = (read(who).drafts[d.own.id] ?: d).own
        posts.put(who, if (url == null) own else own.copy(words = listOf(own.text.take(room), url).filter { it.isNotBlank() }.joinToString("\n")))
        change(who) { k -> k.copy(drafts = k.drafts - own.id, posted = if (d.source.isNotEmpty()) k.posted + (d.source to own.id) else k.posted) }
        picture(d.picture).delete()
    }

    /** Deletes the pictures of deleted posts, and sends reports. */
    suspend fun clean() = lock.withLock {
        val who = me ?: return@withLock
        val k = read(who)
        for ((url, post) in k.gone) if (post.isEmpty() || posts.forgotten(post)) if (tell { signed { h -> http.bytes("$server/${url.removePrefix(SHOWN)}", h, "DELETE") } }) change(who) { it.copy(gone = it.gone - url) }
        for ((url, why) in k.reports) if (tell { signed { h -> http.bytes("$server/report", h + ("Content-Type" to "application/json"), "POST", JSONObject().put("url", url).put("reason", why).toString().encodeToByteArray()) } }) change(who) { it.copy(reports = it.reports - url) }
    }
    /** True when there is nothing more to do about it. */
    private suspend fun tell(op: suspend () -> Unit): Boolean = try { op(); true } catch (e: HttpError) { Log.w("Pictures", "delete or report: ${e.status}"); e.status in listOf(400, 403, 404) } catch (e: IOException) { false }

    /** When something has to be tried again, or null. */
    fun waits(): Long? = me?.let(::read)?.let { k -> (k.drafts.values.filter { it.stop.isEmpty() && (it.own.chosen || posts.on) }.map { it.next } + if (k.reports.isNotEmpty() || k.gone.any { (_, p) -> p.isEmpty() || posts.forgotten(p) }) listOf(now() + 10 * 60_000) else emptyList()).minOrNull() }

    /** What became of a post, for the person who just made it. */
    fun outcome(id: String): String {
        val d = me?.let(::read)?.drafts?.get(id) ?: return if (posts.arrived(id)) "Posted to your feed" else "Saved. It's posted as soon as Sink can be reached."
        return when { d.stop.isNotEmpty() -> "Not posted. ${d.stop} Your words are kept."; d.offline -> "You're offline. It's posted once you're connected, with the time of now."; d.next > now() + 2 * 3600_000 -> "You've reached today's picture limit. Simu posts it tomorrow."; else -> "That didn't work yet. Simu keeps trying." }
    }

    companion object {
        const val SERVER = "https://sinkme.app/api/images"
        private const val OPEN = "pictures.open"; private const val ASKED = "pictures.asked"; private const val HIDDEN = "pictures.hidden"
        private const val LETTERS = "abcdefghijklmnopqrstuvwxyz0123456789"; private const val DAY = 24 * 3600_000L
    }
}

/** Android starts this when there is internet again, also when Simu was closed meanwhile. */
class Later : JobService() {
    private var work: Job? = null
    override fun onStartJob(p: JobParameters): Boolean {
        val app = application as App
        work = app.store.scope.launch { app.share(online = true).join(); jobFinished(p, app.waits() != null) }
        return true
    }
    override fun onStopJob(p: JobParameters): Boolean { work?.cancel(); return true }

    companion object {
        private const val ID = 7
        /** at: not before. */
        fun plan(ctx: Context, at: Long) { runCatching {
            val all = ctx.getSystemService(JobScheduler::class.java)
            if (all.getPendingJob(ID) == null) all.schedule(JobInfo.Builder(ID, ComponentName(ctx, Later::class.java)).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setMinimumLatency((at - System.currentTimeMillis()).coerceAtLeast(60_000)).setBackoffCriteria(10 * 60_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL).build())
        }.onFailure { Log.w("Later", it) } }
    }
}
