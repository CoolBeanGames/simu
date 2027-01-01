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

/** Something for the person's feed. id without the user name; it never changes, so sending it again changes the same post. items: ids and names of achievements. */
data class Own(val id: String, val kind: String, val title: String, val detail: String, val at: Long, val seconds: Long = 0, val items: Map<String, String> = emptyMap(), val sent: Boolean = false) {
    val text get() = when (kind) {
        PLAY -> "Played $title ($detail) for " + (seconds / 60).let { if (it < 60) "$it min" else "${it / 60} h" + if (it % 60 > 0) " ${it % 60} min" else "" }
        TROPHY -> "Unlocked the trophy “$title” in Simu"
        else -> items.values.toList().let { n -> if (n.size == 1) "Earned “${n[0]}” in $title" else "Earned ${n.size} achievements in $title: ${n.take(5).joinToString(", ")}" + if (n.size > 5) " and ${n.size - 5} more" else "" }
    }.take(1000)
    fun toJson(): JSONObject = JSONObject().put("kind", kind).put("title", title).put("detail", detail).put("at", at).put("seconds", seconds).put("items", JSONObject(items)).put("sent", sent)
    companion object {
        const val PLAY = "play"; const val EARNED = "achievements"; const val TROPHY = "trophy"
        fun of(id: String, o: JSONObject) = Own(id, o.getString("kind"), o.getString("title"), o.getString("detail"), o.getLong("at"), o.getLong("seconds"), o.getJSONObject("items").let { x -> x.keys().asSequence().associateWith(x::getString) }, o.getBoolean("sent"))
    }
}

/**
 * Posts the games someone plays and what they earn, to Simu's own project and in the shape of Sink's posts, so the other apps can show them.
 * Only after the person said yes, and only what happens from then on. Everything is written down here first and sent when it can be.
 */
class Posts(private val ctx: Context, private val store: Store, private val account: AccountStore, private val own: Firebase, private val now: () -> Long = System::currentTimeMillis) {
    private val lock = Mutex()
    /** The published rules don't know posts yet. */
    val refused = MutableStateFlow(false)
    val on get() = store.settings.on(KEY)
    val asked get() = store.settings[KEY].isNotEmpty()
    private val me get() = account.state.value.me?.takeIf { it.complete }?.handle

    /** gone: posts the person deleted, and whether that was sent. They never come back. */
    private class Kept(val posts: Map<String, Own>, val gone: Map<String, Boolean>)
    private fun file(who: String) = File(ctx.filesDir, "posts-$who.json")
    private fun read(who: String): Kept = runCatching {
        val o = JSONObject(file(who).readText())
        Kept(o.getJSONObject("posts").let { p -> p.keys().asSequence().associateWith { Own.of(it, p.getJSONObject(it)) } }, o.getJSONObject("gone").let { g -> g.keys().asSequence().associateWith(g::getBoolean) })
    }.getOrDefault(Kept(emptyMap(), emptyMap()))
    @Synchronized private fun change(who: String, op: (Kept) -> Kept): Kept = op(read(who)).also { k ->
        val old = now() - 90L * 24 * 3600_000      // well past the two months RetroAchievements tells about
        val o = JSONObject().put("posts", JSONObject().also { p -> k.posts.values.filter { !it.sent || it.at > old }.forEach { p.put(it.id, it.toJson()) } }).put("gone", JSONObject(k.gone.entries.toList().takeLast(300).associate { it.key to it.value }))
        val tmp = File(ctx.filesDir, "posts.tmp"); tmp.writeText(o.toString()); tmp.replace(file(who))
    }

    fun share(yes: Boolean): Job {
        if (yes && !on) store.settings[SINCE] = now().toString()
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
    /** From RetroAchievements' list of the last two months: one post for each game and day. */
    fun earned(all: List<RaAchievement>) {
        val since = store.settings[SINCE].toLongOrNull() ?: return
        all.mapNotNull { a -> a.earned?.let(::utc)?.takeIf { it >= since }?.let { a to it } }.groupBy { (a, at) -> "earned-${day(at)}-${short(a.game)}" }.forEach { (id, list) ->
            add(id) { old ->
                val items = old?.items.orEmpty() + list.sortedBy { it.second }.associate { (a, _) -> a.id.toString() to a.title }
                if (items == old?.items) old else Own("", Own.EARNED, list[0].first.game, "RetroAchievements", maxOf(old?.at ?: 0, list.maxOf { it.second }), items = items)
            }
        }
    }

    private fun add(id: String, op: (Own?) -> Own) {
        val who = me ?: return
        if (on) change(who) { k -> if (id in k.gone) k else k.posts[id].let { old -> val p = op(old); if (p === old) k else Kept(k.posts + (id to p.copy(id = id, sent = false)), k.gone) } }
    }

    /** id as in the feed, with the user name in front. */
    fun delete(id: String): Job {
        me?.let { who -> change(who) { k -> id.removePrefix("$who-").let { Kept(k.posts - it, k.gone + (it to false)) } } }
        return sync()
    }

    fun sync(): Job = store.scope.launch {
        lock.withLock {
            val who = me ?: return@withLock
            val k = read(who)
            val todo = if (on) k.posts.values.filter { !it.sent }.sortedBy { it.at } else emptyList()
            val gone = k.gone.filterValues { !it }.keys
            if (todo.isEmpty() && gone.isEmpty()) return@withLock
            try {
                val s = account.fresh()?.own ?: return@withLock
                for (id in gone) { own.delete(s, "posts/$who-$id"); change(who) { Kept(it.posts, it.gone + (id to true)) } }
                for (p in todo) {
                    val o = JSONObject().put("user", who).put("text", p.text).put("at", p.at).put("kind", p.kind).put("title", p.title.take(200)).put("detail", p.detail.take(100))
                    own.merge(s, "posts/$who-${p.id}", o, o.keys().asSequence().toList(), listOf("ts"))
                    change(who) { x -> if (x.posts[p.id] == p) Kept(x.posts + (p.id to p.copy(sent = true)), x.gone) else x }
                }
                // Sink keeps what it has read and only asks for news: this tells it what is gone.
                val o = JSONObject().put("user", who).put("name", account.state.value.me?.name.orEmpty().ifEmpty { who }.take(60)).put("level", store.profile.value.level).put("deletedPosts", JSONArray(read(who).gone.keys.toList()))
                own.merge(s, "users/$who", o, o.keys().asSequence().toList(), listOf("ts"))
                refused.value = false
            } catch (e: Exception) {
                Log.w("Posts", e)
                if (e is CloudError && e.status == 403) refused.value = true
            }
        }
    }

    companion object {
        const val KEY = "share.posts"; private const val SINCE = "share.posts.since"
        private fun day(t: Long) = SimpleDateFormat("yyyyMMdd", Locale.ROOT).format(Date(t))
        private fun short(s: String) = sha1(s).take(10)
        /** RetroAchievements writes "2026-12-31 08:15:00", in UTC. */
        fun utc(s: String): Long? = runCatching { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }.parse(s)!!.time }.getOrNull()
    }
}
