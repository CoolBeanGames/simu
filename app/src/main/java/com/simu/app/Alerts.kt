package com.simu.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import com.google.android.gms.tasks.Tasks
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/** Alerts about people and hints for the other Sink apps, as agreed with them (agreement-live-updates.md, sections 2 and 4). sinkme.app sends the alerts, through Google's message service. */

/** want: its name on the server. */
enum class Alert(val want: String, val title: String) {
    COMMENTS("comments", "Comments and replies"), MENTIONS("mentions", "When someone mentions you"), LIKES("likes", "Likes"), FOLLOWS("follows", "New followers"), POSTS("posts", "Posts of people you follow")
}

/** One alert as it arrives. url: where the browser shows it. */
data class AlertMessage(val id: String, val kind: Alert, val by: String, val title: String, val text: String, val url: String, /** The thread it is about; empty for a follow. */ val on: String = "") {
    companion object {
        private val HANDLE = Regex("[a-z0-9_]{1,40}")
        /** Null: not for this person, or nothing this version understands. */
        fun of(d: Map<String, String>, me: String): AlertMessage? {
            fun s(k: String) = d[k].orEmpty()
            val kind = Alert.entries.firstOrNull { it.want == s("kind") } ?: return null
            val by = s("by")
            if (s("v") != "1" || me.isEmpty() || s("to") != me || by == me || !HANDLE.matches(by) || s("id").length !in 3..400 || s("what").isBlank()) return null
            return AlertMessage(s("id"), kind, by, s("name").take(60).ifBlank { "@$by" } + " " + s("what").take(80), s("text").take(300), s("url").takeIf { it.startsWith("https://sinkme.app/") } ?: "https://sinkme.app/", s("on").take(400))
        }
        fun person(s: String?) = s?.takeIf(HANDLE::matches)
    }
}

/** Only one Sink app on a phone alerts about people: the first of these that does. */
private val ORDER = listOf("sinkme" to "app.sinkme.mobile", "sink" to "com.sink.mobile", "pod" to "com.sink.pod")
/** on: the apps where this person has alerts, and when that was last confirmed. marked: installed here, and made for them. */
fun alertsIn(on: Map<String, Long>, now: Long, marked: (String) -> Boolean): String? = ORDER.firstOrNull { (id, pkg) -> now - (on[id] ?: 0L) <= 8 * 24 * 3600_000L && marked(pkg) }?.first

/** Google's messages to this device. Both calls may take a moment, and throw without internet. */
interface Courier {
    /** This build can have them at all. */
    val there: Boolean
    fun address(): String
    /** What is sent to the address never arrives any more. */
    fun forget()
}

/**
 * The Firebase project "Sink Alerts", which is empty and only for this. These are public names, no secrets; the Website agent writes them to SinkMe/live/alerts-public.json once the owner has made the project.
 * **Off while one is missing:** nothing is asked of Google and no device is registered. To switch it on, fill them in and turn on the mark "app.sinkme.push" in the manifest, in the same version.
 */
object Push : Courier {
    private const val PROJECT = ""
    private const val SENDER = ""
    private const val KEY = ""
    private const val APP = ""
    override val there get() = listOf(PROJECT, SENDER, KEY, APP).none { it.isEmpty() }
    /** It has to be the default one: only that hears of a new address. In Simu's main process only. */
    fun begin(ctx: Context) {
        if (there && FirebaseApp.getApps(ctx).none { it.name == FirebaseApp.DEFAULT_APP_NAME }) FirebaseApp.initializeApp(ctx, FirebaseOptions.Builder().setProjectId(PROJECT).setGcmSenderId(SENDER).setApiKey(KEY).setApplicationId(APP).build())
    }
    override fun address(): String = Tasks.await(FirebaseMessaging.getInstance().token, 30, TimeUnit.SECONDS)
    override fun forget() { Tasks.await(FirebaseMessaging.getInstance().deleteToken(), 30, TimeUnit.SECONDS) }
}

class PushService : FirebaseMessagingService() {
    private val alerts get() = (application as App).alerts
    override fun onNewToken(token: String) { alerts.sync() }
    /** Google keeps the device awake for this only for a few seconds. */
    override fun onMessageReceived(message: RemoteMessage) { alerts.arrived(message.data) }
}

/** /api/live and /api/alerts. token: of Sink Accounts (true: a new one), null when signed out. Answers are HTTP codes; throws IOException when nobody is there. */
class AlertServer(private val site: String, private val http: Http, private val token: (Boolean) -> String?) {
    private class Answer(val code: Int, val body: String)
    private fun call(method: String, path: String, token: String?, body: JSONObject?): Answer = try {
        Answer(200, http.text(site + path, (if (token != null) mapOf("Authorization" to "Bearer $token") else emptyMap()) + if (body != null) mapOf("Content-Type" to "application/json") else emptyMap(), method, body?.toString()?.encodeToByteArray()))
    } catch (e: HttpError) { Answer(e.status, "") }
    private fun signed(method: String, path: String, body: JSONObject?): Answer {
        fun go(fresh: Boolean) = call(method, path, token(fresh) ?: throw java.io.IOException("signed out"), body)
        return go(false).let { if (it.code == 401) go(true) else it }
    }
    /** "Look at these tables, something changed." Said once, whatever the answer: the server also looks by itself every two minutes. */
    fun look(tables: Collection<String>) { if (tables.isNotEmpty()) runCatching { call("POST", "/api/live", token(false) ?: return, JSONObject().put("look", JSONArray(tables.take(5)))) } }
    /** Can it send to Android already? */
    fun open() = call("GET", "/api/alerts", null, null).let { it.code == 200 && JSONObject(it.body).optBoolean("fcm") }
    fun apps(): Map<String, Long>? = runCatching { signed("GET", "/api/alerts", null).takeIf { it.code == 200 }?.let { a -> JSONObject(a.body).optJSONObject("apps")?.let { o -> o.keys().asSequence().associateWith(o::optLong) }.orEmpty() } }.getOrNull()
    fun register(address: String, want: List<String>) = signed("POST", "/api/alerts", JSONObject().put("app", "simu").put("fcm", address).put("want", JSONArray(want))).code
    /** Needs no sign-in, so it also works after signing out. */
    fun drop(address: String) = call("DELETE", "/api/alerts", null, JSONObject().put("address", address)).code
}

/**
 * This device's side of it. What still has to be taken back is written down first: alerts must never go on for someone who signed out here, also when there was no internet then.
 * Kept out of Android's own backup: on a new phone the address of the old one would be taken back.
 */
class Alerts(private val ctx: Context, private val store: Store, private val account: AccountStore, private val social: Social, private val server: AlertServer, private val courier: Courier,
             private val allowed: () -> Boolean = { NotificationManagerCompat.from(ctx).areNotificationsEnabled() }, private val marked: (String) -> Boolean = { marked(ctx, it) }, private val box: Settings = Settings(File(ctx.noBackupFilesDir, "alerts.json")), private val now: () -> Long = System::currentTimeMillis) {
    private val me get() = account.state.value.me?.takeIf { it.complete }?.handle.orEmpty()
    @Volatile private var notBefore = 0L
    val there get() = courier.there
    /** The Sink app on this phone that shows these already, or "". */
    val elsewhere = MutableStateFlow(box["elsewhere"])

    fun wants(k: Alert): Boolean = store.settings.on("alert.${k.want}", k != Alert.POSTS && elsewhere.value.isEmpty())
    fun want(k: Alert, on: Boolean): Job { store.settings["alert.${k.want}"] = if (on) "1" else "0"; notBefore = 0; return sync() }

    private val dropping get() = box["drop"].split('\n').filter { it.isNotEmpty() }
    private val waiting get() = box["forget"].isNotEmpty() || dropping.isNotEmpty()
    /** When something has to be tried again, or null. */
    fun due(): Long? = if (there && waiting) now() + 10 * 60_000 else null

    /** Cheap when nothing changed: at every start, back online, and after signing in or out. */
    fun sync(): Job = store.scope.launch { if (there) runCatching { run() }.onFailure { Log.w("Alerts", "later: ${it.javaClass.simpleName}") } }

    @Synchronized private fun run() {
        val who = me
        if (who.isNotEmpty()) server.apps()?.let { on -> alertsIn(on, now(), marked).orEmpty().let { box["elsewhere"] = it; elsewhere.value = it } }
        val kinds = if (who.isEmpty() || !allowed()) emptyList() else Alert.entries.filter(::wants).map { it.want }
        if (box["address"].isNotEmpty() && (kinds.isEmpty() || box["who"] != who)) leave()
        runCatching { takeBack() }.onFailure { Log.w("Alerts", "not taken back yet: ${it.javaClass.simpleName}") }
        // First the old address has to be dead, or the next account would get the same one.
        if (kinds.isNotEmpty() && box["forget"].isEmpty()) register(who, kinds)
    }
    private fun leave() {
        box["drop"] = (dropping + box["address"]).distinct().takeLast(10).joinToString("\n")
        box["forget"] = "1"
        for (k in listOf("address", "who", "want", "at")) box[k] = ""
    }
    private fun takeBack() {
        if (box["forget"].isNotEmpty()) { courier.forget(); box["forget"] = "" }
        for (a in dropping) if (server.drop(a) in 200..299) box["drop"] = (dropping - a).joinToString("\n")
    }
    private fun register(who: String, kinds: List<String>) {
        val had = box["address"]; val all = kinds.joinToString(" ")
        if (had.isNotEmpty() && box["want"] == all && now() - (box["at"].toLongOrNull() ?: 0L) in 0..7 * 24 * 3600_000L && courier.address() == had) return
        if (now() < notBefore) return
        notBefore = now() + 3600_000
        if (!server.open()) return
        val a = courier.address()
        // Written down before the server knows it: whoever signs out in between is still taken back.
        if (a != had) { if (had.isNotEmpty()) box["drop"] = (dropping + had).distinct().joinToString("\n"); box["address"] = a }
        box["who"] = who; box["at"] = ""
        val code = server.register(a, kinds)
        if (code in 200..299) { box["want"] = all; box["at"] = "${now()}"; notBefore = 0; takeBack() }
        else if (code == 429 || code >= 500) notBefore = now() + 10 * 60_000
    }

    /** An alert for this device. Shown once, never about someone who is hidden here, and only about what was made in Simu. Following is about people, so that stays. */
    fun arrived(data: Map<String, String>): AlertMessage? {
        val m = AlertMessage.of(data, me) ?: return null
        if (!wants(m.kind) || social.hides(m.by) || m.kind != Alert.FOLLOWS && !social.ofSimu(m.on)) return null
        synchronized(box) { val seen = box["seen"].split('\n'); if (m.id in seen) return null; box["seen"] = (seen + m.id).filter { it.isNotEmpty() }.takeLast(300).joinToString("\n") }
        show(m)
        return m
    }
    private fun show(m: AlertMessage) {
        val all = ctx.getSystemService(NotificationManager::class.java)
        all.createNotificationChannel(NotificationChannel("people", "People", NotificationManager.IMPORTANCE_DEFAULT))
        val to = if (m.kind == Alert.FOLLOWS) Intent(ctx, MainActivity::class.java).putExtra(PERSON, m.by) else Intent(Intent.ACTION_VIEW, Uri.parse(m.url))
        runCatching { all.notify(m.id, 20, Notification.Builder(ctx, "people").setSmallIcon(R.drawable.ic_fg).setContentTitle(m.title).setContentText(m.text).setStyle(Notification.BigTextStyle().bigText(m.text)).setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(ctx, m.id.hashCode(), to.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build()) }.onFailure { Log.w("Alerts", it) }
    }

    // ---- Hints: "something changed there", without text or names ----

    private val hints = LinkedHashSet<String>()
    private var hinting: Job? = null
    /** After a write to this table of Sink Accounts. Said once for everything within two seconds. */
    fun hint(table: String) = synchronized(hints) {
        hints += table
        if (hinting?.isActive != true) hinting = store.scope.launch { delay(2000); server.look(synchronized(hints) { hinting = null; hints.toList().also { hints.clear() } }) }
    }

    companion object {
        const val PERSON = "person"
        private fun marked(ctx: Context, pkg: String) = runCatching { ctx.packageManager.getApplicationInfo(pkg, PackageManager.GET_META_DATA).metaData?.get("app.sinkme.push")?.toString() == "1" }.getOrDefault(false)
        fun token(account: AccountStore): (Boolean) -> String? = { again -> runBlocking { account.fresh(again) }?.google?.token }
    }
}

fun alertItems(a: MainActivity): List<Item> = a.app.alerts.run {
    val other = when (elsewhere.value) { "sinkme" -> "SinkMe"; "sink" -> "Sink"; "pod" -> "Pod-Sink"; else -> null }
    listOfNotNull(other?.let { Item("$it can show these", "It alerts on this phone already. Turn on here what you also want from Simu") }) +
        Alert.entries.map { k -> toggle(k.title, "", wants(k)) { on -> if (on) a.askNotify(); want(k, on) } }
}
