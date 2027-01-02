package com.simu.app

import android.util.Log
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/** What someone plays, from playing/{user name} in Sink Accounts. detail: the system. */
data class Now(val app: String, val title: String, val detail: String, val at: Long, val on: Boolean) {
    /** A device that was switched off in a game never says that it ended. Simu counts a sitting for at most 4 hours too. */
    fun live(now: Long = System.currentTimeMillis()) = on && now - at < 4 * 3600_000L
    companion object { fun of(o: JSONObject) = Now(o.optString("app"), o.optString("title"), o.optString("detail"), o.optLong("at"), o.optBoolean("on")) }
}

/**
 * Tells Sink Accounts what is played here, for everyone to see. Only after the person said yes.
 * What was sent last is remembered, so a game that ended without internet is put right at the next chance.
 */
class NowPlaying(private val store: Store, private val account: AccountStore, private val accounts: Firebase, private val find: (String) -> Entry?, /** Hears which table was written to. */ private val wrote: (String) -> Unit = {}) {
    private val lock = Mutex()
    /** The published rules don't know this yet. */
    val refused = MutableStateFlow(false)
    val on get() = store.settings.on(KEY)
    val asked get() = store.settings[KEY].isNotEmpty()

    fun share(yes: Boolean): Job { store.settings[KEY] = if (yes) "1" else "0"; return sync() }

    fun sync(): Job = store.scope.launch {
        lock.withLock {
            val me = account.state.value.me?.takeIf { it.complete }?.handle ?: return@withLock
            val session = store.settings["session"]
            val sent = store.settings[SENT]
            val mine = sent == me || sent.startsWith("$me ")
            val want = if (!on) "" else if (session.isNotEmpty()) "$me $session" else if (mine) me else ""
            if (want == sent || want.isEmpty() && !mine) return@withLock
            try {
                val s = account.fresh()?.google ?: return@withLock
                val path = "playing/$me"
                // Others look for changes, and a deleted one is none. So it's off first, and goes the next time.
                if (want.isEmpty() && sent.startsWith("$me ") && sent != "$me off") { accounts.merge(s, path, JSONObject().put("on", false), listOf("on"), listOf("ts")); store.settings[SENT] = "$me off"; refused.value = false; wrote("playing"); return@withLock }
                if (want.isEmpty()) accounts.delete(s, path)
                else if (want == me) accounts.merge(s, path, JSONObject().put("on", false), listOf("on"), listOf("ts"))
                else {
                    val e = find(session.substringAfter(' ')) ?: return@withLock
                    val o = JSONObject().put("user", me).put("app", SinkAccount.APP_ID).put("title", e.title.take(200)).put("detail", ((e as? Game)?.let { Systems[it.system]?.name } ?: "Android").take(100))
                        .put("at", session.substringBefore(' ').toLong()).put("on", true)
                    accounts.merge(s, path, o, o.keys().asSequence().toList(), listOf("ts"))
                }
                store.settings[SENT] = want
                if (want.isNotEmpty()) wrote("playing")
                refused.value = false
            } catch (e: Exception) {
                Log.w("NowPlaying", e)
                if (e is CloudError && e.status == 403) refused.value = true
            }
        }
    }

    companion object { const val KEY = "share.play"; const val SENT = "playing.sent" }
}
