package com.simu.app

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.security.SecureRandom
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** What this device remembers about the account. Private storage only: key lets anyone act as the user. */
data class Identity(
    val google: Session,
    /** Empty until the person has a user name. */
    val handle: String = "",
    val key: String = "",
    /** The anonymous sign-in to the app's own project. */
    val own: Session? = null,
    val name: String = "",
    val photo: String = "",
    val bio: String = "",
    /** XP from the person's other Sink apps. */
    val elsewhere: Int = 0,
) {
    val complete get() = handle.isNotEmpty() && own != null

    fun toJson(): String {
        fun s(x: Session) = JSONObject().put("uid", x.uid).put("refresh", x.refresh).put("email", x.email)
        return JSONObject().put("google", s(google)).put("handle", handle).put("key", key).also { o -> own?.let { o.put("own", s(it)) } }
            .put("name", name).put("photo", photo).put("bio", bio).put("elsewhere", elsewhere).toString()
    }

    companion object {
        fun fromJson(text: String): Identity {
            fun s(o: JSONObject) = Session(o.getString("uid"), o.getString("refresh"), email = o.optString("email"))
            val o = JSONObject(text)
            return Identity(s(o.getJSONObject("google")), o.getString("handle"), o.getString("key"), o.optJSONObject("own")?.let(::s), o.optString("name"), o.optString("photo"), o.optString("bio"), o.optInt("elsewhere"))
        }
    }
}

class NameTaken : Exception()

/** There is no room for new accounts right now. */
class Full : Exception()

/** The app's own project already has this name with another key, or 20 sign-ins for it. */
class NameRefused : Exception()

/** This account was deleted, by the person or by staff. Nothing may be written for it any more. */
class Removed(val by: String, val self: Boolean) : Exception()

/** Signed out while something was being sent: the rest stays on the device. */
class SignedOut : java.io.IOException("signed out")

/**
 * The shared Sink account (project sink-accounts) and this app's own project, by the rules every Sink app follows:
 * one user name with a secret key; each project lets a sign-in act as the name once it has shown the key.
 * Calls block. save is given every new state before the next step depends on it, so a crash can't lose a key.
 */
class SinkAccount(private val accounts: Firebase, private val own: Firebase, private val trophies: Map<String, Int>, private val save: (Identity) -> Unit) {
    private fun keep(i: Identity) = i.also(save)

    /** Without a handle in the result, the person is new and has to choose one: [create]. */
    fun signIn(googleToken: String): Identity {
        val me = Identity(accounts.signInWithGoogle(googleToken))
        return existing(me) ?: keep(me)
    }

    private fun existing(me: Identity): Identity? = accounts.get(me.google, "accounts/${me.google.uid}")?.fields
        ?.let { me.copy(handle = it.getString("user"), key = it.getString("token")) }?.let { i ->
            removed(i.handle)?.let { throw it }      // joining would write for them again
            try { enter(i) } catch (e: CloudError) {
                // A name that was never theirs, left behind by a sign-up that was refused: they are new.
                if (e.status == 403 && accounts.get(null, "profiles/${i.handle}") == null) null else throw e
            }
        }?.also { if (accounts.get(null, "profiles/${it.handle}", listOf("user")) == null) profile(it.google, it.handle) }      // a sign-up that stopped right after the name

    /** That the account with this name was deleted, or null. Only what was really read counts: no internet or an error is never a deletion. Reads only; Simu deletes no account. */
    fun removed(handle: String): Removed? = try {
        accounts.get(null, "removed/$handle")?.takeIf { it.id == handle }?.fields?.optString("by")?.let { Removed(it, it == handle) }
    } catch (e: Exception) {
        Log.w("Account", "couldn't look for a deletion: ${e.javaClass.simpleName}")
        null
    }

    /** Whether this person can make an account now. The document never exists; the rules say no when there is no room. Any other answer is none, and is thrown. */
    fun room(me: Identity): Boolean = try { accounts.get(accounts.fresh(me.google), "signup/open"); true } catch (e: CloudError) { if (e.status == 403) false else throw e }

    /** Claims a new user name. The name, the account and the place belong to one step: all of it or nothing (agreement-signup.md, by the Website agent). */
    fun create(me: Identity, handle: String): Identity {
        var i = me.copy(google = accounts.fresh(me.google))
        existing(i)?.let { return it }      // made on another device meanwhile, or by an attempt that stopped later on
        if (!room(i)) throw Full()
        if (i.key.isEmpty()) i = i.copy(key = ByteArray(24).also(SecureRandom()::nextBytes).let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) })
        keep(i)
        val uid = i.google.uid
        val all = listOf(
            accounts.write("keys/$handle", JSONObject().put("key", i.key).put("uids", JSONArray().put(uid)), listOf("key", "uids"), expect = ""),
            accounts.write("accounts/$uid", JSONObject().put("user", handle).put("token", i.key).put("email", i.google.email), listOf("user", "token", "email")),
            accounts.write("seats/$uid", JSONObject().put("user", handle), listOf("user"), times = listOf("ts")),
            accounts.write("signup/state", JSONObject().put("last", handle), listOf("last"), times = listOf("ts"), more = "n"),
        )
        for (attempt in 1..4) try { accounts.commit(i.google, all); break } catch (e: CloudError) {
            // 409 is a name that is there, or someone else signing up at the same moment.
            if (e.status == 409 && attempt < 4 && accounts.get(null, "profiles/$handle") == null) { Thread.sleep(400L * attempt); continue }
            if (e.status != 403 && e.status != 409) throw e
            throw if (room(i)) NameTaken() else Full()
        }
        profile(i.google, handle)
        return enter(i.copy(handle = handle))
    }
    private fun profile(s: Session, handle: String) = accounts.merge(
        s, "profiles/$handle", JSONObject().put("user", handle).put("name", handle).put("photo", "").put("banner", "").put("bio", ""),
        listOf("user", "name", "photo", "banner", "bio"), times = listOf("ts"), expect = "",
    )

    private fun join(p: Firebase, s: Session, handle: String, key: String) =
        p.merge(s, "keys/$handle", JSONObject().put("key", key), listOf("key"), union = "uids" to listOf(s.uid))

    /** Joins the name in both projects. Safe to repeat. */
    private fun enter(me: Identity): Identity {
        join(accounts, me.google, me.handle, me.key)
        val s = me.own?.let(own::fresh) ?: own.signInAnonymously()
        try {
            join(own, s, me.handle, me.key)
        } catch (e: CloudError) {
            if (e.status == 403) throw NameRefused() else throw e
        }
        return keep(me.copy(own = s))
    }

    fun fresh(me: Identity): Identity {
        val i = me.copy(google = accounts.fresh(me.google), own = own.fresh(me.own!!))
        return if (i == me) me else keep(i)
    }

    /**
     * Merges local with the play history saved in the account and returns the result; local is asked again at every attempt.
     * Another device saving at the same moment makes the write fail, and it is redone on top of theirs.
     */
    fun syncStats(me: Identity, local: () -> Stats): Stats {
        val path = "private/${me.handle}/files/stats"
        for (attempt in 1..4) {
            val doc = own.get(me.own!!, path)
            val remote = doc?.let { Stats.fromJson(unzip(it.fields.getString("gz"))) }
            val all = local().merge(remote ?: Stats())
            if (all == remote) return all
            try {
                own.merge(me.own, path, JSONObject().put("gz", zip(all.toJson())), listOf("gz"), times = listOf("ts"), expect = doc?.updated ?: "")
                return all
            } catch (e: CloudError) {
                if (e.status !in listOf(400, 409, 412) || attempt == 4) throw e
            }
        }
        error("unreachable")
    }

    /**
     * Shares this app's XP, and reads the name, picture and the other apps' XP. Only call after [syncStats]: a new
     * phone would otherwise report 0. Awards are not Sink trophies (no other app could know what they are worth),
     * so their XP is part of xp and unlocked stays empty.
     */
    fun share(me: Identity, xp: Int): Identity {
        val apps = accounts.get(me.google, "progress/${me.handle}")?.fields?.optJSONObject("apps") ?: JSONObject()
        if (apps.optJSONObject(APP_ID)?.optInt("xp", -1) != xp) accounts.merge(
            me.google, "progress/${me.handle}",
            JSONObject().put("apps", JSONObject().put(APP_ID, JSONObject().put("xp", xp).put("unlocked", JSONObject()))),
            listOf("apps.$APP_ID.xp", "apps.$APP_ID.unlocked"), times = listOf("apps.$APP_ID.at"),
        )
        val others = apps.keys().asSequence().filter { it != APP_ID }.map { apps.getJSONObject(it) }.toList()
        val won = others.flatMap { o -> o.optJSONObject("unlocked")?.keys()?.asSequence()?.toList().orEmpty() }.toSet()
        val p = accounts.get(me.google, "profiles/${me.handle}")?.fields
        return keep(me.copy(
            elsewhere = others.sumOf { it.optInt("xp") } + won.sumOf(::trophyXp),
            name = p?.optString("name") ?: me.name, photo = p?.optString("photo") ?: me.photo, bio = p?.optString("bio") ?: me.bio,
        ))
    }

    /** "genre:2:rock" is made for the person; its worth depends on "genre:2". Unknown ones count 0, as in the other apps. */
    private fun trophyXp(id: String) = trophies[id] ?: trophies[id.split(':').take(2).joinToString(":")] ?: 0

    companion object {
        /** This app's entry in the shared level. Never change it. */
        const val APP_ID = "simu"
        val HANDLE = Regex("[a-z0-9_]{1,40}")
    }
}

/** Firestore holds at most 1 MB per document; a few thousand games are well below that like this. */
fun zip(s: String): String = Base64.getEncoder().encodeToString(ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(s.encodeToByteArray()) } }.toByteArray())
fun unzip(s: String): String = GZIPInputStream(Base64.getDecoder().decode(s).inputStream()).use { it.readBytes().decodeToString() }
