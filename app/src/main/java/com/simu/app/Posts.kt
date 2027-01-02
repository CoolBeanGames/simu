package com.simu.app

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Something for the person's feed. id without the user name; it never changes, so sending it again changes the same post. items: ids and names of achievements. sent: this version is in Simu's own project. there: it is in Sink Accounts, and was read back from there. words: the whole text, when it is more than Simu's own sentence, such as the address of a picture. chosen: the person posted it with a press of a button, so it goes out whatever the settings say. */
data class Own(val id: String, val kind: String, val title: String, val detail: String, val at: Long, val seconds: Long = 0, val items: Map<String, String> = emptyMap(), val sent: Boolean = false, val there: Boolean = false, val words: String = "", val chosen: Boolean = false) {
    val text get() = if (chosen || words.isNotEmpty()) words else when (kind) {
        PLAY -> "Played $title ($detail) for " + (seconds / 60).let { if (it < 60) "$it min" else "${it / 60} h" + if (it % 60 > 0) " ${it % 60} min" else "" }
        TROPHY -> "Unlocked the trophy “$title” in Simu"
        else -> items.values.toList().let { n -> if (n.size == 1) "Earned “${n[0]}” in $title" else "Earned ${n.size} achievements in $title: ${n.take(5).joinToString(", ")}" + if (n.size > 5) " and ${n.size - 5} more" else "" }
    }.take(1000)
    fun toJson(): JSONObject = JSONObject().put("kind", kind).put("title", title).put("detail", detail).put("at", at).put("seconds", seconds).put("items", JSONObject(items)).put("sent", sent).put("there", there).put("words", words).put("chosen", chosen)
    /** As the feed has it. */
    fun post(who: String): JSONObject = JSONObject().put("user", who).put("text", text).put("at", at).put("kind", kind).put("title", title.take(200)).put("detail", detail.take(100))
    companion object {
        const val PLAY = "play"; const val EARNED = "achievements"; const val TROPHY = "trophy"
        fun of(id: String, o: JSONObject) = Own(id, o.getString("kind"), o.getString("title"), o.getString("detail"), o.getLong("at"), o.getLong("seconds"), o.getJSONObject("items").let { x -> x.keys().asSequence().associateWith(x::getString) }, o.getBoolean("sent"), o.optBoolean("there"), o.optString("words"), o.optBoolean("chosen"))
    }
}

/**
 * a is a later state of the same post as b: played longer, or more achievements after the same ones.
 * Never so when b isn't Simu's own sentence, because then the person changed it on the website.
 */
fun outgrew(a: JSONObject, b: JSONObject): Boolean {
    fun minutes(o: JSONObject): Long? {
        val title = o.optString("title")
        val start = Regex.escape("Played $title") + if (title.length < 200) Regex.escape(" (${o.optString("detail")})") else ".*"
        val m = Regex("$start for (?:(\\d+) h)?(?: ?(\\d+) min)?").matchEntire(o.optString("text")) ?: return null
        return (m.groupValues[1].toLongOrNull() ?: 0) * 60 + (m.groupValues[2].toLongOrNull() ?: 0)
    }
    fun earned(o: JSONObject): Pair<Int, String>? {
        val game = Regex.escape(o.optString("title"))
        Regex("Earned “(.*)” in $game").matchEntire(o.optString("text"))?.let { return 1 to it.groupValues[1] }
        return Regex("Earned (\\d+) achievements in $game: (.*?)(?: and \\d+ more)?").matchEntire(o.optString("text"))?.let { it.groupValues[1].toInt() to it.groupValues[2] }
    }
    if (a.optString("kind") != b.optString("kind")) return false
    return when (a.optString("kind")) {
        Own.PLAY -> (minutes(a) ?: return false) > (minutes(b) ?: return false)
        Own.EARNED -> { val x = earned(a) ?: return false; val y = earned(b) ?: return false; x.first > y.first && (x.second == y.second || x.second.startsWith(y.second + ", ")) }
        else -> false
    }
}

/**
 * Posts the games someone plays and what they earn to Sink Accounts, where the posts of every Sink app are, and to Simu's own project as long as Sink reads them there.
 * What is only in the own project, from before or from an older Simu on another device, is copied over. Nothing is ever taken away there, except what the person deletes here.
 * Only after the person said yes, and only what happens from then on. Everything is written down here first and sent when it can be.
 */
class Posts(private val ctx: Context, private val store: Store, private val account: AccountStore, private val own: Firebase, private val accounts: Firebase, /** Hears which table was written to. */ private val wrote: (String) -> Unit = {}, private val now: () -> Long = System::currentTimeMillis) {
    private val lock = Mutex()
    /** The rules said no. */
    val refused = MutableStateFlow(false)
    /** Something couldn't be moved for three days. */
    val late = MutableStateFlow(false)
    val on get() = store.settings.on(KEY)
    val asked get() = store.settings[KEY].isNotEmpty()
    private val me get() = account.state.value.me?.takeIf { it.complete }?.handle
    val signedIn get() = me != null

    /**
     * gone: posts the person deleted, and whether Simu's own project knows. They never come back. told: those Sink Accounts knows.
     * moved: what was found in the own project and is safe in Sink Accounts, with its version: an older Simu elsewhere can still change it.
     * no: what Sink Accounts refuses for good, because staff removed it or the person is banned. It isn't tried again until moderated/{user} says otherwise, and the old post stays where it is.
     */
    private data class Kept(val posts: Map<String, Own> = emptyMap(), val gone: Map<String, Boolean> = emptyMap(), val told: Set<String> = emptySet(), val moved: Map<String, String> = emptyMap(), val no: Set<String> = emptySet())
    private fun file(who: String) = File(ctx.filesDir, "posts-$who.json")
    private fun read(who: String): Kept = runCatching {
        val o = JSONObject(file(who).readText())
        fun <T> map(key: String, op: (JSONObject, String) -> T) = o.optJSONObject(key)?.let { x -> x.keys().asSequence().associateWith { op(x, it) } }.orEmpty()
        Kept(map("posts") { x, id -> Own.of(id, x.getJSONObject(id)) }, map("gone", JSONObject::getBoolean), o.optJSONArray("told").strings().toSet(), map("moved", JSONObject::getString), o.optJSONArray("no").strings().toSet())
    }.getOrElse { file(who).run { if (exists()) copyTo(File("$path.bad"), overwrite = true) }; Kept() }
    @Synchronized private fun change(who: String, op: (Kept) -> Kept): Kept = op(read(who)).also { k ->
        val old = now() - 90L * 24 * 3600_000      // well past the two months RetroAchievements tells about
        val o = JSONObject().put("posts", JSONObject().also { p -> k.posts.values.filter { !it.sent || !it.there || it.at > old }.forEach { p.put(it.id, it.toJson()) } })
            .put("gone", JSONObject(k.gone)).put("told", JSONArray(k.told.toList())).put("moved", JSONObject(k.moved)).put("no", JSONArray(k.no.toList()))
        val tmp = File(ctx.filesDir, "posts.tmp"); tmp.writeText(o.toString()); tmp.replace(file(who))
    }

    fun share(yes: Boolean): Job {
        store.settings[KEY] = if (yes) "1" else "0"
        return sync()
    }

    /** The same game on the same day is one post that grows. */
    fun played(e: Entry, seconds: Long) {
        if (seconds >= 5 * 60) add("play-${day(now())}-${short(e.id)}-${store.device}") { old -> Own("", Own.PLAY, e.title, (e as? Game)?.let { Systems[it.system]?.name } ?: "Android", now(), (old?.seconds ?: 0) + seconds) }
    }
    fun won(awards: List<Award>) = awards.forEach { a -> add("trophy-${a.id}") { old -> old ?: Own("", Own.TROPHY, a.title, "Simu", now()) } }
    /** Every achievement of a game. */
    fun diamond(id: Int, title: String) = add("diamond-$id") { old -> old ?: Own("", Own.TROPHY, "Diamond: $title", "Simu", now()) }
    /** A finished post: what was earned in one sitting, or a picture that is online now. */
    fun put(own: Own) { me?.let { put(it, own) } }
    fun put(who: String, own: Own) { change(who) { k -> if (own.id in k.gone) k else k.copy(posts = k.posts + (own.id to own.copy(sent = false, there = false))) } }
    /** Both places know that this post is deleted. id without the user name. */
    fun forgotten(id: String) = me?.let(::read)?.let { it.gone[id] == true && id in it.told } == true
    /** Deleted, here or elsewhere as far as this device knows. */
    fun isGone(id: String) = me?.let(::read)?.let { id in it.gone } == true
    fun arrived(id: String) = me?.let(::read)?.posts?.get(id)?.there == true
    /** When something has to be tried again, or null. What is refused waits for the next start. */
    fun due(): Long? = me?.let(::read)?.takeIf { k -> !refused.value && (k.posts.values.any { waits(it) && it.id !in k.no } || k.gone.any { !it.value || it.key !in k.told }) }?.let { now() + 10 * 60_000 }

    private fun add(id: String, op: (Own?) -> Own) {
        val who = me ?: return
        if (on) change(who) { k -> if (id in k.gone) k else k.posts[id].let { old -> val p = op(old); if (p === old) k else k.copy(posts = k.posts + (id to p.copy(id = id, sent = false, there = false))) } }
    }

    /** id as in the feed, with the user name in front. */
    fun delete(id: String): Job {
        me?.let { who -> change(who) { k -> id.removePrefix("$who-").let { k.copy(posts = k.posts - it, gone = k.gone + (it to false), told = k.told - it) } } }
        return sync()
    }

    private var looked = "" to 0L

    /** look: also at what is only in the own project. By itself that happens at the first sync, then at most once an hour: every look reads all of the person's posts. */
    fun sync(look: Boolean = false): Job = store.scope.launch {
        lock.withLock {
            val who = me ?: return@withLock
            val k = read(who)
            val all = look || looked.first != who || now() - looked.second > 3600_000
            if (!all && k.posts.values.none { waits(it) && it.id !in k.no } && k.gone.all { it.value && it.key in k.told }) return@withLock
            val said = HashSet<Int>()
            val done = try { send(who, all, said) } catch (e: Exception) {
                Log.w("Posts", e)
                if (e is CloudError) said += e.status else if (e is java.io.IOException) return@withLock      // offline
                false
            }
            refused.value = 403 in said
            if (done) { if (all) looked = who to now(); store.settings[LATE] = "" }
            else if (store.settings[LATE].isEmpty()) store.settings[LATE] = now().toString()
            late.value = store.settings[LATE].toLongOrNull()?.let { now() - it > 3 * 24 * 3600_000L } == true
        }
    }

    /** What was public once is moved even if nothing new may be sent. */
    private fun waits(p: Own) = if (p.sent) !p.there else on || p.chosen

    private class Staff(val banned: Boolean, val posts: Set<String>)
    /** What staff decided about someone, which everyone may read. Null when that couldn't be read. */
    private fun staff(who: String): Staff? = try {
        accounts.get(null, "moderated/$who", listOf("banned", "posts"))?.fields.let { Staff(it?.optBoolean("banned") == true, it?.optJSONArray("posts").strings().toSet()) }
    } catch (e: Exception) { Log.w("Posts", "moderated: ${e.javaClass.simpleName}"); null }

    /** True when everything arrived that may. What didn't is tried again at the next sync. */
    private suspend fun send(who: String, look: Boolean, said: MutableSet<Int>): Boolean {
        val s = account.fresh() ?: return true
        val mine = s.own!!
        var good = true
        fun tried(what: String, op: () -> Unit) = try { op() } catch (e: CloudError) { Log.w("Posts", "$what: $e"); said += e.status; good = false }
        fun path(id: String) = "posts/$who-$id"
        /** Before every write: the person may have signed out or deleted their account meanwhile. */
        suspend fun still() { account.look(); if (me != who) throw SignedOut() }

        // First what is deleted, anywhere: none of it may come back.
        val user = own.get(mine, "users/$who", listOf("deletedPosts"))
        val before = user?.fields?.optJSONArray("deletedPosts").strings()
        fun known() = accounts.get(s.google, "deleted/$who", listOf("posts"))?.fields?.optJSONArray("posts").strings().toSet()
        val there = known()
        val new = (before + read(who).gone.keys).filter { it !in there && ID.matches(it) }.distinct()
        for (some in new.chunked(10)) { still(); accounts.merge(s.google, "deleted/$who", JSONObject().put("user", who), listOf("user"), listOf("ts"), "posts" to some, without = some.map(::path)) }
        val gone = if (new.isEmpty()) there else known()
        check(gone.containsAll(new)) { "deletions didn't arrive" }
        if (new.isNotEmpty()) this.wrote("deleted")
        val k = change(who) { x -> x.copy(posts = x.posts - gone, gone = x.gone + x.posts.keys.filter { it in gone }.associateWith { true }, told = x.gone.keys.filter { it in gone }.toSet() + x.posts.keys.filter { it in gone }) }

        // Then every post that isn't in Sink Accounts yet, from this device and from the own project.
        var staff = if (k.no.isEmpty()) null else staff(who)
        fun held(id: String) = staff?.let { it.banned || id in it.posts } ?: (id in k.no)
        val no = k.no.filter { it !in gone && held(it) }.toHashSet()
        val all = look || k.no.any { !held(it) }      // a ban was lifted: what waited for that may only be in the own project
        val local = k.posts.values.filter(::waits).sortedBy { it.at }
        val old = HashMap<String, Doc>()
        if (all) own.where(mine, "posts", "user", who, FIELDS, 10_000).forEach { old[it.id.removePrefix("$who-")] = it }
        else local.map { path(it.id) }.chunked(100).forEach { some -> own.getAll(mine, some, FIELDS).values.forEach { old[it.id.removePrefix("$who-")] = it } }
        val todo = local.filter { !it.there }.associateBy { it.id }
        val ids = todo.keys + old.filter { (id, d) -> id !in gone && id !in k.gone && k.moved[id] != d.updated }.keys
        fun theirs(some: Collection<String>) = some.map(::path).chunked(100).flatMap { accounts.getAll(s.google, it, FIELDS + "app").values }.associateBy { it.id.removePrefix("$who-") }
        val has = theirs(ids)
        val wrote = LinkedHashMap<String, JSONObject>()
        val fine = ids.toHashSet()
        for (id in ids) {
            val a = todo[id]?.post(who)
            val b = old[id]?.fields?.let { f -> JSONObject().also { o -> FIELDS.forEach { if (f.has(it)) o.put(it, f.get(it)) } } }
            val best = (if (a == null || b != null && outgrew(b, a)) b else a)!!.put("app", SinkAccount.APP_ID)
            // What someone wrote is no game and no trophy. Simu's own project wants a kind, here there need not be one.
            if (id.startsWith("shot-")) best.remove("kind")
            val now = has[id]
            // Already there: moved before, or changed on the website since. Only a post that went on growing is written again.
            if (now == null || outgrew(best, now.fields)) {
                fine -= id
                if (held(id)) { no += id; continue }
                still()
                try { accounts.merge(s.google, path(id), best, best.keys().asSequence().toList(), listOf("ts"), expect = now?.updated ?: ""); wrote[id] = best }
                catch (e: CloudError) {
                    Log.w("Posts", "$id: $e")
                    if (e.status == 403 && staff == null) staff = staff(who)
                    if (e.status == 403 && held(id)) no += id else { said += e.status; good = false }
                }
            }
        }
        val back = theirs(wrote.keys)
        for ((id, o) in wrote) if (back[id]?.fields?.let { f -> o.keys().asSequence().all { f.opt(it)?.toString() == o.get(it).toString() } } == true) fine += id else { Log.w("Posts", "$id isn't there as it was sent"); good = false }
        change(who) { x -> x.copy(posts = x.posts.mapValues { (id, p) -> if (id in fine && todo[id] == p) p.copy(there = true) else p }, moved = x.moved + old.filterKeys { it in fine }.mapValues { it.value.updated }, no = no) }
        if (wrote.keys.any { it in todo }) this.wrote("posts")       // not for old posts that are only moved
        if (staff?.banned == true && no.isNotEmpty()) said += 403
        if (all) Log.i("Posts", "own project: ${old.size}, moved now: ${wrote.keys.count { it in fine }}, deleted: ${gone.size}")

        // Sink still reads Simu's posts from the own project.
        var sent = false
        for (p in local.filter { !it.sent && it.id !in no }) { still(); tried(p.id) {
            val o = p.post(who)
            if (old[p.id]?.let { outgrew(it.fields, o) } != true) own.merge(mine, path(p.id), o, o.keys().asSequence().toList(), listOf("ts"))
            sent = true
            change(who) { x -> x.posts[p.id]?.takeIf { it.copy(there = p.there) == p }?.let { x.copy(posts = x.posts + (p.id to it.copy(sent = true))) } ?: x }
        } }
        for (id in k.gone.filterValues { !it }.keys) { still(); tried(id) { own.delete(mine, path(id)); change(who) { x -> x.copy(gone = x.gone + (id to true)) } } }
        // It keeps what it has read and only asks for news: this tells it what is gone, also what was deleted on another device or the website.
        val list = (before + k.gone.keys + gone.filter(SIMU::containsMatchIn)).distinct().takeLast(300)
        if (sent || list != before && (user != null || k.gone.isNotEmpty())) { still(); tried("users") {
            val o = JSONObject().put("user", who).put("name", account.state.value.me?.name.orEmpty().ifEmpty { who }.take(60)).put("level", store.profile.value.level).put("deletedPosts", JSONArray(list))
            own.merge(mine, "users/$who", o, o.keys().asSequence().toList(), listOf("ts"))
        } }
        return good
    }

    companion object {
        const val KEY = "share.posts"; private const val LATE = "posts.late"
        val FIELDS = listOf("user", "text", "at", "kind", "title", "detail")
        private val ID = Regex("[A-Za-z0-9_-]{1,100}")
        private val SIMU = Regex("^(play|earned|trophy|diamond|shot)-")
        fun day(t: Long) = SimpleDateFormat("yyyyMMdd", Locale.ROOT).format(Date(t))
        fun short(s: String) = sha1(s).take(10)
        /** RetroAchievements writes "2026-12-31 08:15:00", in UTC. */
        fun utc(s: String): Long? = runCatching { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }.parse(s)!!.time }.getOrNull()
    }
}

fun JSONArray?.strings(): List<String> = (0 until (this?.length() ?: 0)).map { this!!.optString(it) }
