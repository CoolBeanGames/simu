package com.simu.app

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

data class RaAchievement(val id: Int, val title: String, val what: String, val points: Int, val badge: String, val earned: String?, val hardcore: Boolean, val game: String = "", val waiting: Boolean = false)
data class RaGame(val id: Int, val title: String, val icon: String, val boxArt: String, val have: Int, val total: Int, val achievements: List<RaAchievement>, val ingame: String = "", val titleScreen: String = "",
    /** False when the file on this device isn't a version the site supports: nothing can be earned with it. */
    val fits: Boolean = true)
data class RaProgress(val id: Int, val title: String, val console: String, val icon: String, val have: Int, val total: Int, val award: String) {
    /** Everything in it is earned. */
    val complete get() = total > 0 && have >= total || award.startsWith("mastered") || award.startsWith("completed")
}
data class RaState(val user: String = "", val picture: String = "", val points: Int = 0, val softPoints: Int = 0, val games: List<RaProgress> = emptyList(), val recent: List<RaAchievement> = emptyList(), val busy: Boolean = false, val error: String? = null)

/** The game a file belongs to. fits: whether the site knows exactly this file; null when Simu couldn't find out. */
data class RaMatch(val id: Int, val fits: Boolean?)

/** What the pictures and lists show about a game without asking anyone. id is 0 when it has no achievements; here: its list is on this device. */
data class RaMark(val id: Int, val fits: Boolean, val have: Int, val total: Int, val here: Boolean, val complete: Boolean) {
    /** There is something to earn with this file. */
    val earns get() = id > 0 && fits
}

private class RaTitle(val id: Int, val title: String, val hashes: List<String>, val count: Int)

/** The person's RetroAchievements, read with their own web API key. Unlocking happens inside the emulators; Simu only shows it. */
class RetroAchievements(private val ctx: Context, private val store: Store, private val http: Http, private val sum: (Game) -> String?) {
    /** Hears about the person's games whenever they were read anew. */
    var onRead: (RaState) -> Unit = {}
    /** Goes up when a file should be looked at again. */
    val looked = MutableStateFlow(0)
    private val lock = Mutex()
    private val cache = File(ctx.filesDir, "ra").apply { mkdirs() }
    private val _state = MutableStateFlow(RaState(user = store.secrets["ra.user"]))
    val state: StateFlow<RaState> = _state
    /** The answers and unlocks RetroArch's process works with too. */
    val offline = RaOffline(File(ctx.noBackupFilesDir, RaOffline.FOLDER), http)
    /** Signed in for earning achievements, not only for looking at them. */
    val plays get() = store.secrets["ra.token"].isNotEmpty()
    val player get() = store.secrets["ra.player"].ifEmpty { store.secrets["ra.user"] }
    val signedIn get() = store.secrets["ra.user"].isNotEmpty() && store.secrets["ra.key"].isNotEmpty()

    /** By Game.id, for every game that was looked at. */
    val marks: StateFlow<Map<String, RaMark>> get() = _marks
    private val _marks = MutableStateFlow<Map<String, RaMark>>(emptyMap())

    init { RetroAchievements.badges = offline::badge; File(cache, "me.json").takeIf { signedIn && it.exists() }?.let { f -> runCatching { _state.value = parse(JSONObject(f.readText())) } } }

    private fun call(name: String, args: String, key: String = store.secrets["ra.key"]) = http.text("https://retroachievements.org/API/API_$name.php?y=${enc(key)}&$args")

    /** Null when it worked. */
    suspend fun signIn(user: String, key: String): String? {
        val name = try {
            JSONObject(call("GetUserProfile", "u=${enc(user.trim())}", key.trim())).getString("User")
        } catch (e: HttpError) {
            return if (e.status == 401 || e.status == 403) "RetroAchievements didn't accept this key." else if (e.status == 404) "There's no RetroAchievements user with this name." else "RetroAchievements has a problem right now. Try again later."
        } catch (_: IOException) {
            return "Couldn't reach RetroAchievements. Are you online?"
        } catch (_: Exception) {
            return "RetroAchievements didn't recognize this name and key."
        }
        store.secrets["ra.user"] = name
        store.secrets["ra.key"] = key.trim()
        refresh()
        return null
    }

    /** The password goes to RetroAchievements once and is forgotten; what stays is the key it gives emulators. Null when it worked. */
    fun signInToPlay(user: String, password: String): String? {
        val (why, me) = offline.signIn(user.trim(), password, RaOffline.agent())
        if (me == null) return why
        store.secrets["ra.player"] = me.getString("User")
        store.secrets["ra.token"] = me.getString("Token")
        return null
    }
    fun stopPlaying() { stop(); store.secrets["ra.token"] = ""; offline.forget() }

    /** What was earned offline goes to RetroAchievements. Null when nothing is left. */
    suspend fun sendLate(): String? = lock.withLock { if (!plays || offline.waiting(player).isEmpty()) null else offline.send(player, store.secrets["ra.token"]).also { remark() } }

    private val _work = MutableStateFlow<Work?>(null)
    val work: StateFlow<Work?> = _work
    private var job: Job? = null
    fun stop() { job?.cancel() }
    /** The running download began by itself. It goes on another time when something ends it. */
    @Volatile var quiet = false; private set

    /** Gets the lists of these games, slowly on purpose: RetroAchievements is run by volunteers. again: also those that are here; pictures: the badges too. done hears what it came to. */
    @Synchronized fun download(games: List<Game>, again: Boolean = false, pictures: Boolean = false, done: (String) -> Unit) {
        if (_work.value != null) return
        quiet = false
        _work.value = Work("Looking which games have achievements", "", 0f)
        job = store.scope.launch {
            var got = 0; var had = 0; var failed = 0; var unfit = 0
            val end = try {
                val ids = LinkedHashMap<Int, Pair<String, List<String>>>()
                games.forEachIndexed { n, g ->
                    ensureActive()
                    _work.value = Work("Looking which games have achievements", g.title, n.toFloat() / games.size)
                    val m = match(g, bulk = true)
                    if (m?.fits == false) unfit++ else m?.id?.let { ids.getOrPut(it) { g.title to titles(Systems[g.system]!!.ra)?.firstOrNull { t -> t.id == it }?.hashes.orEmpty() } }
                }
                val begun = state.value.games.filter { it.have > 0 }.map { it.id }.toSet()
                var n = 0
                for ((id, x) in ids) {
                    n++
                    if (!again && offline.has(id) && offline.age(id) < FRESH) { had++; if (pictures) offline.badges(id); continue }
                    _work.value = Work("Downloading achievement lists", "$n of ${ids.size} · ${x.first}", n.toFloat() / ids.size)
                    var ok = offline.fetch(player, store.secrets["ra.token"], RaOffline.agent(), id, x.second, id in begun)
                    if (ok == null) { delay(PAUSE * 20); ok = offline.fetch(player, store.secrets["ra.token"], RaOffline.agent(), id, x.second, id in begun) }
                    when (ok) { null -> throw IOException("away"); true -> got++; false -> failed++ }
                    if (pictures) offline.badges(id)
                    delay(PAUSE)
                }
                val one = games.singleOrNull()
                if (one != null) { if (unfit > 0) "RetroAchievements doesn't support this version of “${one.title}”, so nothing can be earned with it." else if (ids.isEmpty()) "RetroAchievements has nothing for “${one.title}”, or its list couldn't be loaded." else if (failed > 0) "The list of “${one.title}” couldn't be read." else "The achievements of “${one.title}” work offline now." }
                else if (ids.isEmpty()) "None of these games are on RetroAchievements, or their list couldn't be loaded." else "${plural(got + had, "game")} ready for offline achievements." + (if (unfit > 0) " ${plural(unfit, "game")} ${if (unfit == 1) "is" else "are"} in a version that isn't supported." else "") + if (failed > 0) " ${plural(failed, "list")} couldn't be read." else ""
            } catch (e: CancellationException) {
                throw e
            } catch (e: HttpError) {
                if (e.status == 401) "RetroAchievements wants you to sign in again." else "RetroAchievements answered with an error. ${got + had} games are ready."
            } catch (_: Exception) {
                "The connection broke off. ${plural(got + had, "game")} ready; start it again to get the rest."
            } finally { _work.value = null; remark() }
            done(end)
        }
    }

    private val gaveUp = java.util.Collections.synchronizedSet(HashSet<Int>())

    /**
     * After a scan: looks up new games and gets their lists, without a word. Everything that is done already costs next to nothing.
     * metered: a whole collection waits for Wi-Fi then. busy: a game is open, and it needs the device more.
     */
    @Synchronized fun auto(games: List<Game>, metered: Boolean, busy: () -> Boolean) {
        val list = games.filter { (Systems[it.system]?.ra ?: 0) > 0 }
        if (!signedIn || list.isEmpty() || _work.value != null) return
        quiet = true
        _work.value = Work("Looking which games have achievements", "", 0f)
        job = store.scope.launch {
            try {
                suspend fun turn() { while (busy()) delay(5000); ensureActive() }
                val ids = LinkedHashMap<Int, Pair<String, List<String>>>()
                var done = 0
                for ((system, all) in list.groupBy { it.system }) {
                    val titles = titles(Systems[system]!!.ra)
                    if (titles == null) { done += all.size; continue }
                    for (g in all) {
                        turn()
                        _work.value = Work("Looking which games have achievements", g.title, done.toFloat() / list.size)
                        match(g, bulk = true)?.takeIf { it.fits != false }?.let { m -> ids.getOrPut(m.id) { g.title to titles.firstOrNull { it.id == m.id }?.hashes.orEmpty() } }
                        if (++done % 50 == 0) remark()
                    }
                }
                remark()
                if (!plays) return@launch
                val here = offline.sets()
                val new = ids.filterKeys { it !in here && it !in gaveUp }
                if (new.size > FEW && metered) return@launch
                val begun = state.value.games.filter { it.have > 0 }.map { it.id }.toSet()
                var n = 0
                for ((id, x) in new) {
                    turn()
                    _work.value = Work("Downloading achievement lists", "${++n} of ${new.size} · ${x.first}", n.toFloat() / new.size)
                    when (offline.fetch(player, store.secrets["ra.token"], RaOffline.agent(), id, x.second, id in begun)) { null -> return@launch; false -> gaveUp += id; true -> Unit }
                    // Pictures are many small files: with all of a collection's, RetroAchievements would have to send thousands. The others come when a game is played or looked at.
                    if (new.size <= FEW) offline.badges(id)
                    if (n % 10 == 0) remark()
                    delay(PAUSE)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("RetroAchievements", "auto: ${e.javaClass.simpleName}")
            } finally { _work.value = null; quiet = false; remark() }
        }
    }

    /** A game begins: everything about its achievements comes along, also the pictures. */
    fun prepare(g: Game) { match(g)?.takeIf { it.fits != false }?.let { keep(it.id) } }

    /** Writes down what was found out, and tells the screens. */
    fun remark() {
        val found = HashMap<String, RaMark>()
        if (signedIn) {
            val games = state.value.games.associateBy { it.id }
            val late = offline.waiting(player).groupingBy { it.game }.eachCount()
            val here = offline.sets()
            synchronized(memos) {
                for (c in changed) runCatching { val f = memoFile(c); val tmp = File(f.path + ".tmp"); tmp.writeText(memo(c).toString()); tmp.replace(f) }
                changed.clear()
                for (c in Systems.all.map { it.ra }.filter { it > 0 }.distinct()) memo(c).let { m ->
                    for (k in m.keys()) {
                        val x = m.optJSONArray(k) ?: continue
                        val id = x.optInt(0); val p = games[id]
                        val total = p?.total?.takeIf { it > 0 } ?: x.optInt(5)
                        val have = ((p?.have ?: 0) + (late[id] ?: 0)).let { if (total > 0) minOf(it, total) else it }
                        found[k] = RaMark(id, x.optInt(1) != 0 && !(x.optInt(1) == 1 && offline.refused(x.optString(2))), have, total, id in here, p?.complete == true || total > 0 && have >= total)
                    }
                }
            }
        }
        _marks.value = found
    }

    /** What was found out about each file, by console: id, whether the site knows the file (1, 0, -1 for not known), its checksum, its stamp, the date of the site's list, number of achievements. */
    private val memos = HashMap<Int, JSONObject>()
    private val changed = HashSet<Int>()
    private fun memoFile(console: Int) = File(cache, "matches-$console.json")
    private fun memo(console: Int) = memos.getOrPut(console) { runCatching { JSONObject(memoFile(console).readText()) }.getOrDefault(JSONObject()) }

    /** For a game whose achievements are looked at: its list and pictures, so all of it is there offline. */
    fun keep(id: Int) {
        if (!plays) return
        runCatching {
            if (!offline.has(id) || offline.age(id) > FRESH) offline.fetch(player, store.secrets["ra.token"], RaOffline.agent(), id, synchronized(this) { loaded.values.flatten() }.firstOrNull { it.id == id }?.hashes.orEmpty(), state.value.games.any { it.id == id && it.have > 0 })
            offline.badges(id)
        }
        remark()
    }

    fun signOut() {
        stopPlaying()
        store.secrets["ra.user"] = ""; store.secrets["ra.key"] = ""
        File(cache, "me.json").delete()
        _state.value = RaState()
        remark()
        // The XP goes with the account it came from.
        store.change { it.copy(ra = RaTotals(at = System.currentTimeMillis())) }
    }

    suspend fun refresh() = lock.withLock {
        if (!signedIn) return@withLock
        _state.update { it.copy(busy = true, error = null) }
        try {
            val u = enc(store.secrets["ra.user"])
            val games = JSONArray()
            var from = 0
            while (true) {
                val r = JSONObject(call("GetUserCompletionProgress", "u=$u&c=500&o=$from"))
                val part = r.getJSONArray("Results")
                for (n in 0 until part.length()) games.put(part.getJSONObject(n))
                from += part.length()
                if (part.length() == 0 || from >= r.getInt("Total")) break
            }
            val all = JSONObject().put("profile", JSONObject(call("GetUserProfile", "u=$u"))).put("games", games)
                .put("recent", JSONArray(call("GetUserRecentAchievements", "u=$u&m=${60 * 24 * 60}")))
            val now = parse(all)
            File(cache, "me.json").writeText(all.toString())
            _state.value = now
            val unlocked = now.games.sumOf { it.have }
            val mastered = now.games.count { it.complete }
            store.change { s -> if (s.ra.user == now.user && s.ra.unlocked == unlocked && s.ra.mastered == mastered) s else s.copy(ra = RaTotals(now.user, unlocked, mastered, System.currentTimeMillis())) }
            remark()
            onRead(now)
        } catch (e: Exception) {
            Log.w("RetroAchievements", e.javaClass.simpleName + " " + e.message)
            _state.update { it.copy(busy = false, error = if (e is HttpError && e.status == 401) "Your RetroAchievements key doesn't work any more. Sign in again." else "Couldn't reach RetroAchievements. Showing what was saved last.") }
        }
    }

    private fun parse(o: JSONObject): RaState {
        val p = o.getJSONObject("profile")
        return RaState(
            p.getString("User"), p.optString("UserPic"), p.optInt("TotalPoints"), p.optInt("TotalSoftcorePoints"),
            o.getJSONArray("games").objects().map { RaProgress(it.getInt("GameID"), it.getString("Title"), it.optString("ConsoleName"), it.optString("ImageIcon"), it.optInt("NumAwarded"), it.optInt("MaxPossible"), if (it.isNull("HighestAwardKind")) "" else it.optString("HighestAwardKind")) },
            o.getJSONArray("recent").objects().map { RaAchievement(it.getInt("AchievementID"), it.getString("Title"), it.optString("Description"), it.optInt("Points"), it.optString("BadgeName"), it.optString("Date"), it.optInt("HardcoreMode") == 1, it.optString("GameTitle")) },
        )
    }

    /** Achievements of a game with the person's progress; saved, so it also works offline. */
    fun game(id: Int): RaGame? {
        val f = File(cache, "game-$id.json")
        val text = try {
            call("GetGameInfoAndUserProgress", "g=$id&u=${enc(store.secrets["ra.user"])}&a=1").also { JSONObject(it); f.writeText(it) }
        } catch (_: Exception) {
            f.takeIf { it.exists() }?.readText() ?: return offline.game(id, player)
        }
        return runCatching { offline.withLate(parseGame(JSONObject(text)), player) }.getOrNull()
    }

    /** The RetroAchievements id of a game in the library, or null. */
    fun find(g: Game): Int? = match(g)?.id

    /** The files of a game that can earn its achievements, by name. */
    fun supported(id: Int): List<String> {
        val f = File(cache, "files-$id.json")
        val text = try { call("GetGameHashes", "i=$id").also { JSONObject(it).getJSONArray("Results"); f.writeText(it) } } catch (_: Exception) { f.takeIf { it.exists() }?.readText() ?: return emptyList() }
        return runCatching { JSONObject(text).getJSONArray("Results").objects().map { it.optString("Name") }.filter { it.isNotEmpty() && it != "null" }.distinct() }.getOrDefault(emptyList())
    }

    /** Looks at a file again that didn't fit. */
    fun again(g: Game) { Systems[g.system]?.let { s -> synchronized(memos) { memo(s.ra).remove(g.id); changed += s.ra } } }

    /**
     * By checksum, as the emulators do it. Where the site doesn't know the file, its title still tells which game it is: that is for looking at,
     * because nothing can be earned with it. bulk: many are asked, and whoever asks calls remark() now and then.
     */
    fun match(g: Game, bulk: Boolean = false): RaMatch? {
        if (!signedIn) return null
        val console = Systems[g.system]?.ra?.takeIf { it > 0 } ?: return null
        val from = File(cache, "list-$console.json")
        val stamp = "${g.file.length()}-${g.file.lastModified()}"      // another version may take the same name
        val known = synchronized(memos) { memo(console).optJSONArray(g.id) }?.takeIf { it.getString(3) == stamp }
        fun told() = known?.takeIf { it.optLong(4) == from.lastModified() }?.let { k ->
            val id = k.getInt(0)
            (if (id > 0) RaMatch(id, when (k.getInt(1)) { 1 -> !offline.refused(k.getString(2)); 0 -> false; else -> null }) else null) to true
        }
        if (System.currentTimeMillis() - from.lastModified() < WEEK) told()?.let { return it.first }
        val list = titles(console) ?: return null
        told()?.let { return it.first }
        // raHash looks into archives, and arcade games go by their names. Everything else as RetroArch does it.
        // A new list from the site changes nothing about the file, and working its checksum out takes time.
        val hash = known?.takeIf { it.getInt(1) >= 0 }?.getString(2) ?: (if (Systems[g.system]!!.isArcade || g.file.extension.lowercase() in setOf("zip", "7z")) null else sum(g)) ?: runCatching { raHash(g) }.getOrNull()
        val exact = hash?.takeIf { it.isNotEmpty() }?.let { h -> list.firstOrNull { h in it.hashes } }?.id
        val id = exact ?: run {
            val name = matchKey(if (Systems[g.system]!!.isArcade) ArtStore.arcadeTitle(ctx, g.stem) ?: g.title else g.title)
            // Hacks and homebrew are listed as "~Hack~ ...": only a file that is named so may match them.
            list.filter { !it.title.startsWith("~") }.firstOrNull { t -> t.title.split(" | ").any { matchKey(it) == name } }?.id
        } ?: 0
        val fits = if (exact != null) !offline.refused(hash) else if (hash == null) null else false
        val kept = JSONArray().put(id).put(if (exact != null) 1 else if (hash == null) -1 else 0).put(hash.orEmpty()).put(stamp).put(from.lastModified()).put(list.firstOrNull { it.id == id }?.count ?: 0)
        synchronized(memos) { memo(console).put(g.id, kept); changed += console }
        if (!bulk) remark()
        return if (id > 0) RaMatch(id, fits) else null
    }

    private val loaded = HashMap<Int, List<RaTitle>>()

    @Synchronized private fun titles(console: Int): List<RaTitle>? = loaded[console] ?: run {
        val f = File(cache, "list-$console.json")
        if (System.currentTimeMillis() - f.lastModified() > WEEK) try {
            val t = call("GetGameList", "i=$console&h=1&f=1")
            JSONArray(t)
            f.writeText(t)
        } catch (e: Exception) {
            Log.w("RetroAchievements", "list: ${e.javaClass.simpleName}")
        }
        if (!f.exists()) null else runCatching {
            JSONArray(f.readText()).objects().map { o -> RaTitle(o.getInt("ID"), o.getString("Title"), o.optJSONArray("Hashes")?.let { a -> List(a.length()) { a.getString(it).lowercase() } }.orEmpty(), o.optInt("NumAchievements")) }
        }.getOrNull()?.also { loaded[console] = it }
    }

    companion object {
        const val MEDIA = "https://media.retroachievements.org"
        private const val WEEK = 7L * 24 * 3600 * 1000
        /** So many games at once get their pictures too, and don't wait for Wi-Fi. */
        private const val FEW = 20
        private const val FRESH = 14L * 24 * 3600 * 1000
        /** Between two lists. Tests don't wait. */
        @Volatile var PAUSE = 1000L
        /** Where pictures lie that are here already. */
        @Volatile var badges: (String) -> File? = { null }
        fun badge(a: RaAchievement): String { val n = a.badge + if (a.earned == null) "_lock" else ""; return badges(n)?.takeIf { it.exists() }?.let { "file://${it.path}" } ?: "$MEDIA/Badge/$n.png" }

        fun parseGame(o: JSONObject): RaGame {
            // An empty list comes as [] instead of {}.
            val a = o.optJSONObject("Achievements") ?: JSONObject()
            val list = a.keys().asSequence().map { a.getJSONObject(it) }.sortedBy { it.optInt("DisplayOrder") }.map {
                val hard = it.optString("DateEarnedHardcore").takeIf { d -> d.isNotEmpty() && d != "null" }
                RaAchievement(it.getInt("ID"), it.getString("Title"), it.optString("Description"), it.optInt("Points"), it.optString("BadgeName"), hard ?: it.optString("DateEarned").takeIf { d -> d.isNotEmpty() && d != "null" }, hard != null)
            }.toList()
            return RaGame(o.getInt("ID"), o.getString("Title"), o.optString("ImageIcon"), o.optString("ImageBoxArt"), list.count { it.earned != null }, list.size, list, o.optString("ImageIngame"), o.optString("ImageTitle"))
        }
    }
}

fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }

private const val HASH_LIMIT = 64L * 1024 * 1024

/** The checksum RetroAchievements knows a cartridge or arcade game by; null for disc games, which Checksums does. */
fun raHash(g: Game): String? {
    fun md5(b: ByteArray, from: Int = 0) = MessageDigest.getInstance("MD5").apply { update(b, from, b.size - from) }.digest().joinToString("") { "%02x".format(it) }
    val s = Systems[g.system] ?: return null
    if (s.isArcade) return md5(g.stem.lowercase().encodeToByteArray())
    if (g.system !in setOf("nes", "snes", "n64", "gb", "gbc", "gba", "vb", "pokemini", "sg1000", "sms", "genesis", "32x", "gg", "ngp", "pce", "wswan", "atari2600", "atari7800", "lynx", "coleco", "intv", "vectrex", "msx")) return null
    fun InputStream.limited(): ByteArray? = java.io.ByteArrayOutputStream().let { o ->
        val buf = ByteArray(65536)
        while (true) { val n = read(buf); if (n < 0) break; o.write(buf, 0, n); if (o.size() > HASH_LIMIT) return null }
        o.toByteArray()
    }
    val b = when (g.file.extension.lowercase()) {
        "7z" -> return null
        "zip" -> ZipInputStream(g.file.inputStream().buffered()).use { z ->
            var e = z.nextEntry
            while (e != null && (e.isDirectory || e.name.substringAfterLast('.').lowercase() !in s.exts)) e = z.nextEntry
            if (e == null) return null
            z.limited()
        }
        else -> if (g.file.length() > HASH_LIMIT) null else g.file.readBytes()
    } ?: return null
    fun starts(vararg x: Int) = b.size > x.size && x.indices.all { b[it] == x[it].toByte() }
    return when (g.system) {
        "nes" -> md5(b, if (starts(0x4E, 0x45, 0x53, 0x1A)) 16 else 0)
        "snes" -> md5(b, if (b.size % 0x2000 == 512) 512 else 0)
        "pce" -> md5(b, if (b.size % 0x20000 == 512) 512 else 0)
        "lynx" -> md5(b, if (starts(0x4C, 0x59, 0x4E, 0x58, 0)) 64 else 0)
        "atari7800" -> md5(b, if (b.size > 128 && String(b, 1, 9, Charsets.ISO_8859_1) == "ATARI7800") 128 else 0)
        "n64" -> {
            when (b[0]) {     // to big endian
                0x37.toByte() -> for (n in 0 until b.size - 1 step 2) { val t = b[n]; b[n] = b[n + 1]; b[n + 1] = t }
                0x40.toByte() -> for (n in 0 until b.size - 3 step 4) { val x = b[n]; val y = b[n + 1]; b[n] = b[n + 3]; b[n + 1] = b[n + 2]; b[n + 2] = y; b[n + 3] = x }
            }
            md5(b)
        }
        else -> md5(b)
    }
}
