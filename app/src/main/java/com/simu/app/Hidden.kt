package com.simu.app

import android.util.Log
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Who and what isn't shown, as on sinkme.app: people who are banned, posts that staff deleted, and the people the signed-in person blocked.
 * From moderated/{user} in Sink Accounts, which everyone may read, and blocks/{user}, which only that person may. Simu only reads them.
 * Kept on the device, so it is the same without internet. The list of the blocked is private: never in a log, a message or anything that is sent.
 */
class Hidden(dir: File, private val accounts: Firebase, private val account: AccountStore, private val now: () -> Long) {
    private class Mod(val banned: Boolean, val reason: String, val posts: Set<String>)
    private val modsFile = File(dir, "moderated.json")
    private val blocksFile = File(dir, "blocks.json")
    @Volatile private var mods: Map<String, Mod> = emptyMap()
    @Volatile private var blocked: Set<String> = emptySet()
    /** Whose list that is. */
    @Volatile private var owner = ""
    /** Goes up when someone is hidden or comes back. */
    @Volatile var version = 0; private set
    private var raw = JSONObject()
    /** The newest change that was read, in the server's time; -1: never read. */
    private var newest = -1L
    private var modsAt = 0L
    private var blocksAt = 0L
    private val me get() = account.state.value.me?.takeIf { it.complete }?.handle.orEmpty()

    init {
        runCatching { JSONObject(modsFile.readText()).let { raw = it.getJSONObject("docs"); newest = it.getLong("newest") } }
        mods = parse(raw)
        runCatching { JSONObject(blocksFile.readText()).let { blocked = it.getJSONArray("items").strings().toSet(); owner = it.getString("owner") } }
    }

    fun banned(h: String) = mods[h]?.banned == true
    fun reason(h: String) = mods[h]?.reason.orEmpty()
    fun blocked(h: String) = owner.isNotEmpty() && owner == me && h in blocked
    fun hides(h: String) = banned(h) || blocked(h)
    /** Posts that staff deleted, by their whole id. They may still be in the old places. */
    fun posts(h: String): List<String> = mods[h]?.posts.orEmpty().map { "$h-$it" }

    /**
     * Looks for changes when the last look is older than two minutes, for the blocked ten. Not for the main thread.
     * Throws when nothing was ever read: then nobody can say who has to be hidden. Otherwise what was known last counts.
     */
    @Synchronized fun refresh(again: Boolean = false) {
        val t = now()
        if (again || t - modsAt > 2 * 60_000) look(newest >= 0) { readMods() }.also { modsAt = if (it) t else t - 90_000 }
        val h = me
        if (h.isEmpty()) return
        if (again || owner != h || t - blocksAt > 10 * 60_000) look(owner == h) { readBlocks(h) }.also { blocksAt = if (it) t else t - 10 * 60_000 + 30_000 }
    }
    private fun look(known: Boolean, read: () -> Unit): Boolean = try { read(); true } catch (e: Exception) { if (!known) throw e; Log.w("Hidden", "using the last list: ${e.javaClass.simpleName}"); false }

    private fun readMods() {
        // A little before the newest: a change can arrive later than one with a later time.
        var from = if (newest > 0) newest - 30_000 else 0
        var last = maxOf(newest, 0)
        val docs = JSONObject(raw.toString())
        while (true) {
            val page = accounts.changed(null, "moderated", "ts", from, PAGE, listOf("banned", "reason", "posts", "ts"))
            for (d in page) { docs.put(d.id, d.fields); last = maxOf(last, d.fields.optLong("ts")) }
            if (page.size < PAGE || last <= from) break
            from = last
        }
        if (last == newest && docs.toString() == raw.toString()) return
        val all = parse(docs)
        val changed = all.mapValues { it.value.banned to it.value.posts } != mods.mapValues { it.value.banned to it.value.posts }
        write(modsFile, JSONObject().put("newest", last).put("docs", docs))
        raw = docs; newest = last; mods = all
        if (changed) version++
    }
    private fun parse(docs: JSONObject) = docs.keys().asSequence().associateWith { h -> docs.getJSONObject(h).let { Mod(it.optBoolean("banned"), it.optString("reason"), it.optJSONArray("posts").strings().toSet()) } }

    private fun readBlocks(h: String) {
        val s = runBlocking { account.fresh() }?.takeIf { it.handle == h }?.google ?: return
        val items = accounts.get(s, "blocks/$h", listOf("items"))?.fields?.optJSONArray("items").strings().toSet()
        if (me != h) return
        if (owner == h && items == blocked) return
        write(blocksFile, JSONObject().put("owner", h).put("items", JSONArray(items)))
        blocked = items; owner = h
        version++
    }

    /** Signed out: the list goes from the device. */
    @Synchronized fun forget() { if (me.isNotEmpty()) return; blocksFile.delete(); owner = ""; blocked = emptySet(); blocksAt = 0 }

    private fun write(f: File, o: JSONObject) { val tmp = File(f.path + ".part"); tmp.writeText(o.toString()); tmp.replace(f) }

    private companion object { const val PAGE = 300 }
}
