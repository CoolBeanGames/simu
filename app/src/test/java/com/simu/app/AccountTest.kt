package com.simu.app

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.util.UUID

/** Room for new accounts, as a developer sets it on sinkme.app. Other tests may be signing up at the same moment, so what is there stays. */
fun openSignUp(project: String = "demo-accounts", max: Int = 100_000) {
    val f = Firebase(project, "fake", emulator = true); val root = Session("", "", "owner")
    try { f.merge(root, "signup/state", JSONObject().put("max", max).put("n", 0), listOf("max", "n"), expect = "") } catch (e: CloudError) { if (e.status !in listOf(400, 409, 412)) throw e }
}

/** Signing in and syncing against the Firebase emulator with the real rules. Skipped unless tools/firebase/test.py runs it. */
class AccountTest {
    private val accounts = Firebase("demo-accounts", "fake", emulator = true)
    private val own = Firebase("demo-own", "fake", emulator = true)
    private val id = UUID.randomUUID().toString().take(8)
    private var saved: Identity? = null
    private fun device() = SinkAccount(accounts, own) { saved = Identity.fromJson(it.toJson()) }

    /** What Google would hand over, in the emulator's format. */
    private fun google(who: String) = """{"sub":"$who$id","email":"$who$id@example.com","email_verified":true}"""
    private fun ticks(vararg k: String, at: Long = 5) = Stats(favs = k.associateWith { Fav(true, at) })
    private fun refused(op: () -> Unit) = assertEquals(403, assertThrows(CloudError::class.java) { op() }.status)

    @Before fun onlyOnTheEmulator() = assumeTrue(System.getenv("FIRESTORE_EMULATOR_HOST") != null).also { openSignUp() }

    @Test fun newPersonThenSecondDevice() {
        val a = device()
        val fresh = a.signIn(google("ann"))
        assertFalse(fresh.complete)
        val me = a.create(fresh, "ann$id")
        assertTrue(me.complete); assertEquals(me.key, saved!!.key)
        val profile = accounts.get(me.google, "profiles/ann$id")!!.fields
        assertEquals("ann$id", profile.getString("name")); assertTrue(profile.getLong("ts") > 0)
        assertEquals(ticks("x"), a.syncStats(me) { ticks("x") })
        assertEquals(0, a.share(me, 700).elsewhere)

        // Another phone finds the account without being asked for a name, and both sets of ticks survive.
        val b = device()
        val second = b.signIn(google("ann"))
        assertEquals("ann$id", second.handle); assertEquals(me.key, second.key); assertNotEquals(me.own!!.uid, second.own!!.uid)
        assertEquals(ticks("x", "y"), b.syncStats(second) { ticks("y") })
        assertEquals(ticks("x", "y"), a.syncStats(me) { ticks("x") })

        // A restart: only what was saved is left, and the tokens are renewed from it.
        val again = b.fresh(saved!!)
        assertTrue(again.google.token.isNotEmpty())
        assertEquals(ticks("x", "y"), b.syncStats(again) { Stats() })
    }

    @Test fun otherAppsCountOnceAndAreLeftAlone() {
        val a = device()
        val me = a.create(a.signIn(google("bob")), "bob$id")
        fun app(name: String, xp: Int, vararg won: String) = accounts.merge(
            me.google, "progress/bob$id",
            JSONObject().put("apps", JSONObject().put(name, JSONObject().put("xp", xp).put("unlocked", JSONObject(won.associateWith { 1L })))), listOf("apps.$name"),
        )
        app("sink", 500, "explorer", "genre:2:rock", "from_the_future"); app("pod", 40, "explorer"); app("gametracker", 90, "explorer")
        accounts.merge(me.google, "profiles/bob$id", JSONObject().put("bio", "hi").put("friendsAt", 9L), listOf("bio", "friendsAt"), times = listOf("ts"))
        val now = a.share(me, 700)
        assertEquals("games only", 90, now.elsewhere); assertEquals("hi", now.bio)
        val apps = accounts.get(me.google, "progress/bob$id")!!.fields.getJSONObject("apps")
        assertEquals(500, apps.getJSONObject("sink").getInt("xp")); assertEquals(3, apps.getJSONObject("sink").getJSONObject("unlocked").length())
        assertEquals(700, apps.getJSONObject(SinkAccount.APP_ID).getInt("xp")); assertTrue(apps.getJSONObject(SinkAccount.APP_ID).getLong("at") > 0)
        a.share(me, 0)
        // What is left after the music is taken out of the accounts, and what an older Simu kept on the device.
        accounts.delete(root, "progress/bob$id"); accounts.has("progress/bob$id", JSONObject().put("apps", JSONObject().put("gametracker", JSONObject()))); assertEquals(0, a.share(me, 700).elsewhere)
        accounts.delete(root, "progress/bob$id"); assertEquals(0, a.share(me, 0).elsewhere); assertEquals(0, Identity.fromJson(me.toJson().dropLast(1) + ""","elsewhere":640}""").elsewhere); assertEquals(90, Identity.fromJson(now.toJson()).elsewhere)
        assertEquals(0, accounts.get(me.google, "progress/bob$id")!!.fields.getJSONObject("apps").getJSONObject(SinkAccount.APP_ID).getInt("xp"))
        assertEquals("following is untouched", 9L, accounts.get(me.google, "profiles/bob$id")!!.fields.getLong("friendsAt"))
    }

    @Test fun takenNamesAndStrangersAreRefused() {
        val a = device()
        val me = a.create(a.signIn(google("cat")), "cat$id")
        a.syncStats(me) { ticks("x") }
        val b = device()
        val other = b.signIn(google("dan"))
        assertThrows(NameTaken::class.java) { b.create(other, "cat$id") }
        val dan = b.create(saved!!, "dan$id")
        refused { own.get(dan.own!!, "private/cat$id/files/stats") }
        refused { b.syncStats(dan.copy(handle = "cat$id")) { ticks("z") } }
        refused { b.share(dan.copy(handle = "cat$id"), 1) }

        // Someone else got the name in this app's project first.
        val squatter = own.signInAnonymously()
        own.merge(squatter, "keys/eve$id", JSONObject().put("key", "s".repeat(24)), listOf("key"), union = "uids" to listOf(squatter.uid))
        val c = device()
        assertThrows(NameRefused::class.java) { c.create(c.signIn(google("eve")), "eve$id") }
        assertThrows("never offers a second name", NameRefused::class.java) { c.create(saved!!, "eve2$id") }
    }

    private val root = Session("", "", "owner")
    private fun Firebase.has(path: String, fields: JSONObject) = merge(root, path, fields, fields.keys().asSequence().toList())

    @Test fun aStoppedSignUpCanBeFinished() {
        val a = device()
        val me = a.signIn(google("fay")); a.create(me, "fay$id")
        accounts.delete(root, "profiles/fay$id")      // the name and the place were taken, then the app died
        val again = device().signIn(google("fay")); assertTrue(again.complete); assertEquals("fay$id", again.handle); assertEquals("fay$id", accounts.get(null, "profiles/fay$id")!!.fields.getString("name"))
        // What an older app left behind: an account with a name that belongs to someone else, or to nobody here.
        val b = device(); val hal = b.signIn(google("hal")); accounts.has("keys/theirs$id", JSONObject().put("key", "t".repeat(32)).put("uids", org.json.JSONArray()))
        accounts.has("accounts/${hal.google.uid}", JSONObject().put("user", "theirs$id").put("token", "h".repeat(32)).put("email", ""))
        val fresh = b.signIn(google("hal")); assertFalse("they are new", fresh.complete); assertEquals("hal$id", b.create(fresh, "hal$id").handle); assertEquals("hal$id", accounts.get(root, "accounts/${hal.google.uid}")!!.fields.getString("user"))
    }

    /** Each in a database of its own, so that the other tests have room. */
    private fun place(max: Int): Firebase { val p = "demo-full${UUID.randomUUID().toString().take(8)}"; openSignUp(p, max); return Firebase(p, "fake", emulator = true) }
    private fun Firebase.count() = get(root, "signup/state")!!.fields.getInt("n")

    @Test fun whenItIsFullNothingIsWritten() {
        val few = place(2); fun app() = SinkAccount(few, own) { saved = it }
        val a = app(); val ida = a.signIn(google("ida")); assertTrue(a.room(ida)); a.create(ida, "ida$id"); assertEquals(1, few.count()); assertEquals("ida$id", few.get(root, "seats/${ida.google.uid}")!!.fields.getString("user"))
        // A name that is taken costs no place, and neither does one that sounds official.
        val b = app(); val jon = b.signIn(google("jon")); assertThrows(NameTaken::class.java) { b.create(jon, "ida$id") }; assertThrows(NameTaken::class.java) { b.create(jon, "sink_support") }; assertEquals(1, few.count()); assertNull(few.get(root, "accounts/${jon.google.uid}"))
        // Both saw room; the other one was faster.
        val c = app(); val kim = c.signIn(google("kim")); assertTrue(c.room(kim)); b.create(jon, "jon$id"); assertEquals(2, few.count())
        assertFalse(c.room(kim)); assertThrows(Full::class.java) { c.create(kim, "kim$id") }; for (p in listOf("keys/kim$id", "profiles/kim$id", "accounts/${kim.google.uid}", "seats/${kim.google.uid}")) assertNull(p, few.get(root, p)); assertEquals(2, few.count())
        // Those who have an account always get in.
        assertEquals("ida$id", app().signIn(google("ida")).handle); assertEquals(2, few.count())
        few.has("signup/state", JSONObject().put("max", 3)); assertTrue(c.room(kim)); assertTrue(c.create(kim, "kim$id").complete); assertEquals(3, few.count())
    }

    @Test fun theLastPlaceGoesToOne() {
        val one = place(1); val people = listOf("lea", "max").map { w -> SinkAccount(one, own) {}.let { it to it.signIn(google(w)) } }
        val ends = java.util.concurrent.ConcurrentLinkedQueue<String>()
        people.mapIndexed { n, (app, me) -> kotlin.concurrent.thread { ends += try { app.create(me, "last$n$id"); "in" } catch (e: Exception) { e.javaClass.simpleName } } }.forEach { it.join() }
        assertEquals(listOf("Full", "in"), ends.sorted()); assertEquals(1, one.count())
    }

    @Test fun noAnswerIsNeverFull() {
        val a = device(); val me = a.signIn(google("ned")); val dead = SinkAccount(Firebase("demo-accounts", "fake", emulator = true, port = 9), own) {}
        assertThrows(java.io.IOException::class.java) { dead.room(me) }
        // Before the number is set on the website everybody new hears that it's full.
        val none = Firebase("demo-none$id", "fake", emulator = true); assertFalse(SinkAccount(none, own) {}.room(me))
    }

    @Test fun simultaneousSavesLoseNothing() {
        val a = device()
        val me = a.create(a.signIn(google("gus")), "gus$id")
        a.syncStats(me) { ticks("start") }
        var once = true
        val all = a.syncStats(me) {
            if (once) { once = false; device().syncStats(me) { ticks("theirs") } }      // lands between our read and write
            ticks("ours")
        }
        assertEquals(ticks("start", "theirs", "ours"), all)
        assertEquals(all, a.syncStats(me) { Stats() })
    }
}
