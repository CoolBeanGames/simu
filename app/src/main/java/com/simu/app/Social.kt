package com.simu.app

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/** Someone with a Sink account, as everyone may see them. */
data class Person(val handle: String, val name: String = "", val photo: String = "", val bio: String = "", val level: Int = 0) {
    val title get() = name.ifEmpty { handle }
    val picture: Any? by lazy { com.simu.app.photo(photo) }
    fun toJson(): JSONObject = JSONObject().put("user", handle).put("name", name).put("photo", photo).put("bio", bio).put("level", level)
    companion object { fun of(handle: String, o: JSONObject?) = Person(handle, o?.optString("name").orEmpty(), o?.optString("photo").orEmpty(), o?.optString("bio").orEmpty(), o?.optInt("level") ?: 0) }
}

/** One entry of someone's feed, made in Simu. pictures: addresses on sinkme.app. */
data class Post(val id: String, val user: String, val text: String, val at: Long, val pictures: List<String> = emptyList(), /** The console of a review. */ val on: String = "")

/**
 * Simu shows only what was made in Simu: posts, pictures, reviews, and games played in it (the owner, January 2, 2027). Sink Accounts has the posts of every Sink app, and says for each where it was made.
 * Their names show it too, which is all that an alert has.
 */
private const val SIMU = SinkAccount.APP_ID
private val MADE_HERE = Regex("post:[a-z0-9_]+-(play|earned|trophy|diamond|shot|review)-.+")

/** null while it wasn't loaded yet. */
data class SocialState(val friends: List<Person>? = null, val playing: Map<String, Now> = emptyMap(), val busy: Boolean = false, val error: String? = null,
    /** The reason, when the signed-in person is banned. */
    val banned: String? = null)

/** Why someone's page is empty. */
data class Away(val title: String, val text: String)

/** The people someone follows. The list is part of their Sink account, so it is the same in every Sink app. */
class Social(ctx: Context, private val account: AccountStore, private val accounts: Firebase, private val sink: Firebase, /** Simu's own project, where its posts were before Sink Accounts had them. Only the person's own sign-in can move them, so both places are read. */ private val own: Firebase, private val web: (String) -> String = { throw IOException("no website") }, private val now: () -> Long = System::currentTimeMillis) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** Everyone may see all of this; kept so the tab isn't empty without internet. */
    private val file = File(ctx.noBackupFilesDir, "friends.json")
    private val _state = MutableStateFlow(SocialState())
    val state: StateFlow<SocialState> = _state
    private val me get() = account.state.value.me?.takeIf { it.complete }
    private var loaded = 0L
    private var looked = 0L
    private var owner = ""
    private val hidden = Hidden(ctx.noBackupFilesDir, accounts, account, now)
    /** What is hidden as of the last load. */
    private var version = -1

    init { scope.launch { account.state.collect { if (it.me == null) hidden.forget() } } }

    /** Shows what is known at once, and looks for news when that is older than half an hour. */
    @Synchronized fun open(again: Boolean = false) {
        val me = me ?: run { owner = ""; _state.value = SocialState(); return }
        if (owner != me.handle) {
            owner = me.handle
            loaded = 0
            looked = 0
            _state.value = SocialState(runCatching { JSONObject(file.readText()).takeIf { it.getString("owner") == me.handle }?.getJSONArray("friends")?.objects()?.map { Person.of(it.getString("user"), it) }?.filter { !hidden.hides(it.handle) } }.getOrNull(), banned = ban(me))
        }
        if (_state.value.busy) return
        if (again || now() - loaded > 30 * 60_000) work { load(me, again) }
        else if (now() - looked > 2 * 60_000) {
            looked = now()
            scope.launch {
                runCatching { hidden.refresh() }.onFailure { Log.w("Social", it) }
                if (hidden.version != version) work { load(me) } else look(me)      // someone is hidden now, or back
            }
        }
    }

    private fun ban(me: Identity) = if (hidden.banned(me.handle)) hidden.reason(me.handle) else null

    private fun work(op: () -> Unit): Job {
        _state.update { it.copy(busy = true, error = null) }
        return scope.launch {
            val error = try { op(); null } catch (e: Exception) {
                Log.w("Social", e)
                if (e is CloudError) "Sink can't be reached right now. Try again later." else if (e is IOException) "You're offline. Try again when you're connected." else "That didn't work. Try again in a moment."
            }
            _state.update { it.copy(busy = false, error = error) }
        }
    }

    private fun load(me: Identity, again: Boolean = false) {
        hidden.refresh(again)
        val seen = hidden.version
        // At once, also when the rest can't be loaded.
        _state.update { s -> s.copy(banned = ban(me), friends = s.friends?.filter { !hidden.hides(it.handle) }) }
        val people = people(follows(me.handle).first)
        if (this.me?.handle != me.handle) return
        loaded = now()
        version = seen
        keep(me, people)
        look(me)
    }

    /** What the friends play now. Those who do come first. */
    private fun look(me: Identity) {
        looked = now()
        val all = _state.value.friends.orEmpty().map { it.handle }
        val playing = playing(all)
        if (this.me?.handle == me.handle) _state.update { s -> s.copy(playing = playing ?: s.playing.filterValues { it.live(now()) }).run { copy(friends = order(friends.orEmpty(), this)) } }
    }
    private fun order(people: List<Person>, s: SocialState) = people.sortedWith(compareBy({ if (it.handle in s.playing) 0 else 1 }, { it.title.lowercase() }))
    /** Null when that can't be read, such as before the rules know it. */
    private fun playing(handles: List<String>): Map<String, Now>? = runCatching {
        handles.chunked(100).flatMap { some -> accounts.getAll(null, some.map { "playing/$it" }).values }.associate { it.id to Now.of(it.fields) }.filterValues { it.app == SIMU && it.live(now()) && it.title.isNotEmpty() }
    }.onFailure { Log.w("Social", it) }.getOrNull()
    fun playing(handle: String): Now? = if (hides(handle)) null else playing(listOf(handle))?.get(handle)
    private fun keep(me: Identity, people: List<Person>) {
        _state.update { it.copy(friends = order(people, it)) }
        file.writeText(JSONObject().put("owner", me.handle).put("friends", JSONArray(people.map { it.toJson() })).toString())
    }

    /** Who someone follows, and the version of the profile that says so. Before Sink Accounts kept it, it was in Sink's own project. */
    private fun follows(handle: String): Pair<List<String>, Doc?> {
        val doc = accounts.get(null, "profiles/$handle", listOf("friends", "friendsAt"))
        val list = doc?.fields?.optJSONArray("friends") ?: sink.get(null, "users/$handle", listOf("friends"))?.fields?.optJSONArray("friends")
        return (0 until (list?.length() ?: 0)).map { list!!.optString(it) }.filter(SinkAccount.HANDLE::matches).distinct() to doc
    }

    /** Hears which table was written to. */
    var wrote: (String) -> Unit = {}
    fun hides(h: String) = try { hidden.refresh(); hidden.hides(h) } catch (e: Exception) { Log.w("Social", e); true }

    /** When person() found nobody: what to say instead of "isn't in Sink any more". As on sinkme.app, only staff are told of a ban, and the banned themselves. */
    fun away(handle: String): Away? {
        val me = me?.handle ?: return null
        if (hidden.banned(handle)) {
            val why = hidden.reason(handle).ifEmpty { "No reason given" }
            if (handle == me) return Away("You're banned", why)
            if (!hidden.banned(me) && staff(me)) return Away("@$handle is banned", why)
        }
        return if (hidden.blocked(handle)) Away("You blocked @$handle", "You don't see what they post, and they can't comment on your posts. You can unblock them on sinkme.app") else null
    }
    private fun staff(h: String) = h == "haptic" || runCatching { accounts.get(null, "tags/$h", listOf("developer", "mod"))?.fields?.run { optBoolean("developer") || optBoolean("mod") } }.getOrNull() == true

    /** Without those whose account was deleted, and the hidden. */
    private fun people(handles: List<String>): List<Person> = handles.filter { !hidden.hides(it) }.chunked(100).flatMap { some ->
        val profiles = accounts.getAll(null, some.map { "profiles/$it" }, listOf("name", "photo", "bio"))
        val gone = removed(some)
        val levels = runCatching { sink.getAll(null, some.map { "users/$it" }, listOf("level", "name")) }.getOrDefault(emptyMap())
        some.filter { it !in gone && ("profiles/$it" in profiles || "users/$it" in levels) }.map { h ->
            val u = levels["users/$h"]?.fields
            Person.of(h, profiles["profiles/$h"]?.fields ?: u).copy(level = u?.optInt("level") ?: 0)
        }
    }

    private fun removed(handles: List<String>): Set<String> = listOf(sink, accounts).flatMap { p -> handles.map { "removed/$it" }.chunked(100).flatMap { p.getAll(null, it).values } }.map { it.id }.toSet()

    fun person(handle: String): Person? { hidden.refresh(); return if (hidden.hides(handle)) null else known(handle) }
    private fun known(handle: String): Person? = _state.value.friends?.firstOrNull { it.handle == handle } ?: people(listOf(handle)).firstOrNull()

    /** By the start of the user name or of the name. The database tells capitals apart, so the usual ways to write a name are all asked for. */
    fun search(text: String): List<Person> {
        val t = text.trim().removePrefix("@")
        if (t.isEmpty()) return emptyList()
        hidden.refresh()
        val names = listOf(t, t.lowercase(), t.lowercase().replaceFirstChar(Char::uppercase), t.lowercase().split(' ').joinToString(" ") { w -> w.replaceFirstChar(Char::uppercase) }, t.uppercase()).distinct()
        val found = accounts.startsWith(null, "profiles", "user", t.lowercase(), 20, listOf("user")) + names.flatMap { accounts.startsWith(null, "profiles", "name", it, 20, listOf("user")) }
        return people(found.map { it.fields.optString("user") }.filter(SinkAccount.HANDLE::matches).distinct().take(40))
    }

    fun follows(p: Person) = _state.value.friends?.any { it.handle == p.handle } == true

    /** Changes the newest list there is, never an older copy: another app may have changed it meanwhile. */
    fun follow(p: Person, on: Boolean, said: (String) -> Unit): Job = scope.launch {
        said(try {
            val me = account.fresh() ?: error("signed out")
            for (attempt in 1..4) {
                val (list, doc) = follows(me.handle)
                if ((p.handle in list) == on) break
                if (on && list.size >= 2000) error("too many")
                try {
                    accounts.merge(me.google, "profiles/${me.handle}", JSONObject().put("friends", JSONArray(if (on) list + p.handle else list - p.handle)).put("friendsAt", maxOf(now(), (doc?.fields?.optLong("friendsAt") ?: 0) + 1)), listOf("friends", "friendsAt"), listOf("ts"), expect = doc?.updated)
                    break
                } catch (e: CloudError) { if (e.status !in listOf(400, 409, 412) || attempt == 4) throw e }
            }
            keep(me, (_state.value.friends.orEmpty().filter { it.handle != p.handle } + if (on) listOf(p) else emptyList()))
            wrote("profiles")
            if (on) "You follow ${p.title}" else "You no longer follow ${p.title}"
        } catch (e: Exception) {
            Log.w("Social", e)
            if (e is CloudError && e.status == 403) "Sink Accounts doesn't take changes to this list yet." else "That didn't work. Are you online?"
        })
    }

    /** A post as it was read. The same id in both places is one post: the one in Sink Accounts, unless the other was played longer since. */
    private class Found(val id: String, val user: String, val o: JSONObject) {
        fun post() = splitPost(o.optString("text")).let { (words, pictures) -> Post(id, user, words, o.optLong("at"), pictures, if (o.optString("kind") == "review") o.optString("detail") else "") }
    }
    private fun found(d: Doc) = Found(d.id, d.fields.optString("user"), d.fields)
    private fun both(new: List<Found>, old: List<Found>): Collection<Found> {
        val all = new.associateByTo(LinkedHashMap()) { it.id }
        for (o in old) all[o.id].let { n -> if (n == null || outgrew(o.o, n.o)) all[o.id] = o }
        return all.values
    }
    private val inAccounts = Posts.FIELDS + "app"
    /** Those of Simu only. */
    private fun simus(docs: Collection<Doc>) = docs.filter { it.fields.optString("app") == SIMU }.map(::found)
    /** The apps announce there what is deleted, for whoever has read it before. What the person deleted in one app is still in the old place of another. */
    private fun deleted(d: Doc?, field: String): List<String> = d?.fields?.optJSONArray(field).strings().map { "${d!!.id}-$it" }
    private fun sorted(all: List<Post>) = all.filter { it.text.isNotBlank() || it.pictures.isNotEmpty() }.sortedByDescending { it.at }

    /** The latest posts of the friends and the person themselves. Everyone's newest are read and the others left out: the database can't pick by person and date at once. Simu's own project has only Simu's posts, so many from other apps don't push them out. */
    fun latest(): List<Post> {
        hidden.refresh()
        val who = _state.value.friends.orEmpty().map { it.handle }.toSet().plus(listOfNotNull(me?.handle)).filter { !hidden.hides(it) }.toSet()
        val newest = accounts.newest(null, "posts", "at", NEWEST, inAccounts)
        val new = simus(newest).filter { it.user in who }
        val gone = HashSet<String>()
        val old = runCatching {
            val posts = own.newest(null, "posts", "at", NEWEST, Posts.FIELDS).map(::found).filter { it.user in who }
            posts.map { it.user }.distinct().chunked(100).forEach { some -> own.getAll(null, some.map { "users/$it" }, listOf("deletedPosts")).values.forEach { gone += deleted(it, "deletedPosts") } }
            posts
        }.onFailure { Log.w("Social", it) }.getOrDefault(emptyList())
        // Older than what was read from Sink Accounts: it may be there too, and changed.
        val known = new.map { it.id }.toSet()
        val more = if (newest.size < NEWEST) emptyList() else old.map { it.id }.filter { it !in known }.chunked(100).flatMap { some -> simus(accounts.getAll(null, some.map { "posts/$it" }, inAccounts).values) }
        val all = both(new + more, old)
        val people = all.map { it.user }.distinct()
        people.chunked(100).forEach { some -> accounts.getAll(null, some.map { "deleted/$it" }, listOf("posts")).values.forEach { gone += deleted(it, "posts") } }
        people.forEach { gone += hidden.posts(it) }
        val out = removed(people)
        return sorted(all.filter { it.id !in gone && it.user !in out }.map { it.post() })
    }

    /** What someone posted in Simu, newest first. An old place that can't be reached is left out. */
    fun feed(handle: String): List<Post> {
        hidden.refresh()
        if (hidden.hides(handle) || handle in removed(listOf(handle))) return emptyList()
        val new = simus(accounts.where(null, "posts", "user", handle, inAccounts, 2000))
        val gone = deleted(accounts.get(null, "deleted/$handle", listOf("posts")), "posts").toHashSet().apply { addAll(hidden.posts(handle)) }
        val old = runCatching {
            gone += deleted(own.get(null, "users/$handle", listOf("deletedPosts")), "deletedPosts")
            own.where(null, "posts", "user", handle, Posts.FIELDS, 2000).map(::found)
        }.onFailure { Log.w("Social", it) }.getOrDefault(emptyList())
        return sorted(both(new, old).filter { it.id !in gone }.map { it.post() })
    }

    /** Whether this thread is about something made in Simu. A reply hangs on a comment, and that on another or on the post. False when that can't be found out. */
    fun ofSimu(thread: String): Boolean = runCatching {
        var on = thread
        for (i in 1..6) { if (!on.startsWith("cm:")) break; on = accounts.get(null, "comments/${on.drop(3)}", listOf("on"))?.fields?.optString("on").orEmpty() }
        MADE_HERE.matches(on)
    }.getOrDefault(false)

    /** What people wrote about a game. The website's answer is shared by everyone who looks; without it, the posts themselves. */
    fun reviews(key: String): List<Review> {
        hidden.refresh()
        val all = runCatching { JSONObject(web(key)).getJSONArray("reviews").objects().map { Review(it.getString("doc"), it.getString("user"), it.optString("name"), it.getInt("stars"), reviewWords(it.optString("text")), it.optString("title"), it.optString("detail"), it.getLong("at")) } }.getOrElse { e ->
            Log.w("Social", "reviews from the posts: ${e.javaClass.simpleName}")
            val docs = accounts.where(null, "posts", "game", key, Reviews.FIELDS, 300).filter { it.fields.optString("kind") == "review" && it.fields.optString("app") == SIMU }
            val people = docs.map { it.fields.optString("user") }.distinct()
            val gone = people.map { "deleted/$it" }.chunked(100).flatMap { accounts.getAll(null, it, listOf("posts")).values }.flatMap { deleted(it, "posts") }.toHashSet()
            val out = removed(people)
            val names = people.map { "profiles/$it" }.chunked(100).flatMap { accounts.getAll(null, it, listOf("name")).values }.associate { it.id to it.fields.optString("name") }
            docs.filter { it.id !in gone && it.fields.optString("user") !in out }.map { d -> d.fields.let { f -> Review(d.id, f.optString("user"), names[f.optString("user")].orEmpty(), f.optInt("stars"), reviewWords(f.optString("text")), f.optString("title"), f.optString("detail"), f.optLong("at")) } }
        }
        return all.filter { it.stars in 1..5 && !hidden.hides(it.user) && it.id !in hidden.posts(it.user) }.sortedByDescending { it.at }.distinctBy { it.user }
    }

    private companion object { const val NEWEST = 150 }
}

/** "5 min ago", "3 h ago", and after two days the date. */
fun ago(at: Long, now: Long = System.currentTimeMillis()): String {
    val m = ((now - at) / 60_000).coerceAtLeast(0)
    return if (m < 1) "just now" else if (m < 60) "$m min ago" else if (m < 48 * 60) "${m / 60} h ago" else day(at)
}
