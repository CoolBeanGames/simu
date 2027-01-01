package com.simu.app

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.util.UUID

/** Signing in and syncing against the Firebase emulator with the real rules. Skipped unless tools/firebase/test.py runs it. */
class AccountTest {
    private val accounts = Firebase("demo-accounts", "fake", emulator = true)
    private val own = Firebase("demo-own", "fake", emulator = true)
    private val id = UUID.randomUUID().toString().take(8)
    private var saved: Identity? = null
    private fun device() = SinkAccount(accounts, own, mapOf("explorer" to 50, "genre:2" to 150)) { saved = Identity.fromJson(it.toJson()) }

    /** What Google would hand over, in the emulator's format. */
    private fun google(who: String) = """{"sub":"$who$id","email":"$who$id@example.com","email_verified":true}"""
    private fun ticks(vararg k: String, at: Long = 5) = Stats(favs = k.associateWith { Fav(true, at) })
    private fun refused(op: () -> Unit) = assertEquals(403, assertThrows(CloudError::class.java) { op() }.status)

    @Before fun onlyOnTheEmulator() = assumeTrue(System.getenv("FIRESTORE_EMULATOR_HOST") != null)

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
        app("sink", 500, "explorer", "genre:2:rock", "from_the_future"); app("pod", 40, "explorer")
        accounts.merge(me.google, "profiles/bob$id", JSONObject().put("bio", "hi").put("friendsAt", 9L), listOf("bio", "friendsAt"), times = listOf("ts"))
        val now = a.share(me, 700)
        assertEquals(500 + 40 + 50 + 150, now.elsewhere); assertEquals("hi", now.bio)
        val apps = accounts.get(me.google, "progress/bob$id")!!.fields.getJSONObject("apps")
        assertEquals(500, apps.getJSONObject("sink").getInt("xp")); assertEquals(3, apps.getJSONObject("sink").getJSONObject("unlocked").length())
        assertEquals(700, apps.getJSONObject(SinkAccount.APP_ID).getInt("xp")); assertTrue(apps.getJSONObject(SinkAccount.APP_ID).getLong("at") > 0)
        a.share(me, 0)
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

    @Test fun aStoppedSignUpCanBeFinished() {
        val a = device()
        val me = a.signIn(google("fay"))
        val half = me.copy(key = "k".repeat(32))      // claimed the name, then the app died
        accounts.merge(me.google, "keys/fay$id", JSONObject().put("key", half.key), listOf("key"), union = "uids" to listOf(me.google.uid))
        assertTrue(a.create(half, "fay$id").complete)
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
