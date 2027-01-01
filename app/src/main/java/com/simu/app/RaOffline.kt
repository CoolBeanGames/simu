package com.simu.app

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.concurrent.thread

/** An answer as RetroAchievements gives it. */
class RaReply(val status: Int, val body: ByteArray, val type: String = "application/json") {
    constructor(status: Int, o: JSONObject) : this(status, o.toString().encodeToByteArray())
    val json: JSONObject? by lazy { runCatching { JSONObject(body.decodeToString()) }.getOrNull() }
    val good get() = status == 200 && json?.optBoolean("Success") == true
}

/** An achievement earned while RetroAchievements couldn't be reached. */
data class RaLate(val user: String, val id: Int, val hard: Boolean, val hash: String, val at: Long, val agent: String, val game: Int)

/**
 * Stands between the emulators and RetroAchievements. Online it passes everything on and keeps what comes back; offline it answers from that.
 * An unlock is written down before it is sent, so none is lost. The process of RetroArch and Simu's own share the files: everything is replaced
 * as a whole, and sending an unlock twice does no harm.
 * The lists belong to RetroAchievements' community: they stay in this app on this device, for the person whose account got them.
 */
class RaOffline(private val dir: File, private val http: Http, private val online: () -> Boolean = { true }, private val now: () -> Long = System::currentTimeMillis) {
    private val late = File(dir, "late")
    private val badges = File(dir, "badge")
    private val login = File(dir, "login.json")
    private val index = File(dir, "hashes.txt")
    private fun set(id: Int) = File(dir, "set-$id.gz")
    private fun session(id: Int) = File(dir, "session-$id.json")
    fun badge(name: String) = File(badges, "$name.png")

    // ---- Files

    private fun File.put(b: ByteArray) {
        parentFile!!.mkdirs()
        val tmp = File.createTempFile("new", ".tmp", parentFile)
        try { tmp.writeBytes(b); tmp.replace(this) } finally { tmp.delete() }
    }
    private fun File.json() = runCatching { JSONObject(readText()) }.getOrNull()

    private fun saveSet(r: RaReply, hashes: Collection<String>): Int? {
        val id = r.json?.optInt("GameId")?.takeIf { it > 0 } ?: return null
        set(id).put(java.io.ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(r.body) } }.toByteArray())
        synchronized(index) {
            val known = games()
            val new = hashes.map { it.lowercase() }.filter { it.isNotEmpty() && known[it] != id }
            if (new.isNotEmpty()) index.appendText(new.joinToString("") { "$it $id\n" })
        }
        return id
    }
    private var read: Triple<Long, Long, Map<String, Int>>? = null
    /** Asked for every game of a library, so it is only read again when one of the processes has added something. */
    private fun games(): Map<String, Int> {
        val size = index.length(); val at = index.lastModified()
        read?.let { if (it.first == size && it.second == at) return it.third }
        return runCatching { index.readLines() }.getOrDefault(emptyList()).mapNotNull { l -> l.substringAfter(' ', "").toIntOrNull()?.let { l.substringBefore(' ') to it } }.toMap().also { read = Triple(size, at, it) }
    }
    private fun raw(id: Int): ByteArray? = runCatching { GZIPInputStream(set(id).inputStream()).use { it.readBytes() } }.getOrNull()

    fun has(id: Int) = set(id).exists()
    /** The site knows this file, but as a version the achievements don't work with. */
    fun refused(hash: String) = (games()[hash.lowercase()] ?: 0) >= UNFIT
    fun age(id: Int) = now() - set(id).lastModified()
    /** The games whose lists are here. */
    fun sets(): Set<Int> = dir.list().orEmpty().mapNotNullTo(HashSet()) { n -> n.removeSurrounding("set-", ".gz").takeIf { it != n }?.toIntOrNull() }
    fun count() = sets().size

    /** Another person's lists and unlocks aren't this one's. What waits to be sent stays: it names its owner. */
    @Synchronized fun forget() { dir.listFiles().orEmpty().filter { it.isFile }.forEach { it.delete() } }

    // ---- Unlocks

    private fun lateFile(l: RaLate) = File(late, "${sha1(l.user.lowercase())}-${l.id}-${if (l.hard) 1 else 0}.json")
    private fun keep(l: RaLate) = lateFile(l).let { f ->
        // The first time counts.
        if (!f.exists()) f.put(JSONObject().put("u", l.user).put("a", l.id).put("h", l.hard).put("m", l.hash).put("at", l.at).put("agent", l.agent).put("g", l.game).toString().encodeToByteArray())
    }
    /** What still has to be sent, oldest first. */
    fun waiting(user: String): List<RaLate> = late.listFiles().orEmpty().filter { it.name.endsWith(".json") }.mapNotNull { f -> f.json()?.let { RaLate(it.getString("u"), it.getInt("a"), it.getBoolean("h"), it.getString("m"), it.getLong("at"), it.getString("agent"), it.optInt("g")) } }
        .filter { it.user.equals(user, true) }.sortedBy { it.at }

    private enum class Sent { YES, REFUSED, SIGNED_OUT, NOT_NOW }
    private fun judge(r: RaReply?) = when {
        r == null -> Sent.NOT_NOW
        r.good || r.json?.optString("Error").orEmpty().startsWith("User already has") -> Sent.YES
        r.status == 401 || r.status == 403 -> Sent.SIGNED_OUT
        else -> Sent.REFUSED
    }

    /** Sends what waits. Null when nothing is left, otherwise why not. */
    fun send(user: String, token: String): String? {
        for (l in waiting(user)) {
            // RetroAchievements takes the real time of an unlock up to 14 days back.
            val since = ((now() - l.at) / 1000).coerceIn(0, 14L * 24 * 3600)
            val h = if (l.hard) "1" else "0"
            val sum = MessageDigest.getInstance("MD5").digest("${l.id}${l.user}$h${if (since > 0) "${l.id}$since" else ""}".encodeToByteArray()).joinToString("") { "%02x".format(it) }
            val r = remote("r=awardachievement&u=${enc(l.user)}&t=${enc(token)}&a=${l.id}&h=$h${if (l.hash.isEmpty()) "" else "&m=${enc(l.hash)}"}${if (since > 0) "&o=$since" else ""}&v=$sum", l.agent)
            when (judge(r)) {
                Sent.YES -> lateFile(l).delete()
                Sent.REFUSED -> { Log.w("RaOffline", "unlock ${l.id} refused: ${r!!.status}"); lateFile(l).delete() }
                Sent.SIGNED_OUT -> return "RetroAchievements wants you to sign in again."
                Sent.NOT_NOW -> return "Couldn't reach RetroAchievements."
            }
        }
        return null
    }

    private fun achievements(set: JSONObject) = set.optJSONArray("Sets")?.objects().orEmpty().map { it.optJSONArray("Achievements")?.objects().orEmpty() }

    private fun unlocked(id: Int, o: JSONObject = session(id).json() ?: JSONObject()): MutableMap<Int, Pair<Long, Boolean>> {
        val m = LinkedHashMap<Int, Pair<Long, Boolean>>()
        for ((k, hard) in listOf("Unlocks" to false, "HardcoreUnlocks" to true)) o.optJSONArray(k)?.objects().orEmpty().forEach { m[it.getInt("ID")] = it.optLong("When") to hard }
        return m
    }
    @Synchronized private fun saveUnlocked(id: Int, m: Map<Int, Pair<Long, Boolean>>) = session(id).put(sessionOf(m).toString().encodeToByteArray())
    private fun sessionOf(m: Map<Int, Pair<Long, Boolean>>): JSONObject {
        fun list(hard: Boolean) = JSONArray(m.filter { it.value.second == hard }.map { (k, v) -> JSONObject().put("ID", k).put("When", v.first) })
        return JSONObject().put("Success", true).put("HardcoreUnlocks", list(true)).put("Unlocks", list(false)).put("ServerNow", now() / 1000)
    }

    // ---- Asking

    /** Null when RetroAchievements can't be reached or has a problem of its own; a refusal is an answer. */
    private fun remote(post: String, agent: String): RaReply? {
        if (!online()) return null
        val r = try {
            RaReply(200, http.bytes(SERVER, mapOf("User-Agent" to agent, "Content-Type" to "application/x-www-form-urlencoded"), "POST", post.encodeToByteArray()))
        } catch (e: HttpError) {
            if (e.status >= 500 || e.status == 429 || e.status == 408) return null
            RaReply(e.status, e.body.encodeToByteArray())
        } catch (_: IOException) { return null }
        return r.takeIf { it.json != null }      // the sign-in page of a hotel's Wi-Fi is no answer
    }

    /** What an emulator asked, answered. agent is the emulator's name for itself. */
    fun answer(post: String, agent: String): RaReply {
        val q = post.split('&').associate { URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }
        val user = q["u"].orEmpty(); val token = q["t"].orEmpty()
        val game = q["g"]?.toIntOrNull() ?: 0
        return when (q["r"]) {
            "login2" -> {
                val r = remote(post, agent)
                if (r != null) { if (r.good) signedIn(r.json!!); r }
                else login.json()?.takeIf { token.isNotEmpty() && it.optString("Token") == token && it.optString("User").equals(user, true) }?.let { RaReply(200, it) } ?: away("RetroAchievements can't be reached.")
            }
            "achievementsets" -> remote(post, agent)?.also { r -> if (r.good) saveSet(r, listOf(q["m"].orEmpty())) }
                ?: (games()[q["m"].orEmpty().lowercase()] ?: game).takeIf { it > 0 }?.let(::raw)?.let { RaReply(200, it) } ?: away("The achievements of this game aren't on this device yet. Start it once with internet, or download them in Simu's settings.")
            "startsession" -> {
                // First what is still waiting, so that the answer knows about it.
                if (online() && waiting(user).isNotEmpty()) send(user, token)
                val r = remote(post, agent)
                if (r != null && !r.good) r else {
                    val m = if (r != null) unlocked(game, r.json!!) else unlocked(game)
                    val here = raw(game)?.let { b -> achievements(JSONObject(b.decodeToString())).flatten().map { it.getInt("ID") } }.orEmpty().toSet()
                    waiting(user).filter { it.game == game || it.id in here }.forEach { m.putIfAbsent(it.id, it.at / 1000 to it.hard) }
                    if (WARNING in here) m.putIfAbsent(WARNING, now() / 1000 to false)      // about emulators it doesn't know, for hardcore only
                    saveUnlocked(game, m)
                    RaReply(200, sessionOf(m))
                }
            }
            "awardachievement" -> award(q, post, agent)
            "ping" -> remote(post, agent) ?: RaReply(200, JSONObject().put("Success", true))
            else -> remote(post, agent) ?: away("RetroAchievements can't be reached.")
        }
    }

    private fun award(q: Map<String, String>, post: String, agent: String): RaReply {
        val id = q["a"]?.toIntOrNull() ?: return RaReply(422, JSONObject().put("Success", false).put("Error", "Which achievement?"))
        if (id == WARNING) return remote(post, agent) ?: RaReply(200, JSONObject().put("Success", true).put("AchievementID", id).put("AchievementsRemaining", 9999))
        val hash = q["m"].orEmpty(); val hard = q["h"] == "1"
        val at = now() - (q["o"]?.toLongOrNull() ?: 0).coerceAtLeast(0) * 1000
        val game = games()[hash.lowercase()] ?: 0
        val l = RaLate(q["u"].orEmpty(), id, hard, hash, at, agent, game)
        keep(l)
        val r = remote(post, agent)
        val how = judge(r)
        if (how == Sent.YES || how == Sent.REFUSED) lateFile(l).delete()
        val m = unlocked(game)
        if (how == Sent.YES || how == Sent.NOT_NOW) { if (m[id]?.second != true) m[id] = at / 1000 to hard; if (game > 0) saveUnlocked(game, m) }
        if (how != Sent.NOT_NOW) return r!!
        val set = raw(game)?.let { b -> achievements(JSONObject(b.decodeToString())) }.orEmpty().firstOrNull { s -> s.any { it.getInt("ID") == id } }.orEmpty().filter { it.optInt("Flags") == 3 && it.getInt("ID") != WARNING }
        val me = login.json() ?: JSONObject()
        val points = set.firstOrNull { it.getInt("ID") == id }?.optInt("Points") ?: 0
        // Never "none left" unless the list says so: the emulator would celebrate.
        val left = if (set.isEmpty()) 9999 else set.count { (m[it.getInt("ID")] ?: return@count true).let { u -> hard && !u.second } }
        return RaReply(200, JSONObject().put("Success", true).put("AchievementID", id).put("AchievementsRemaining", left)
            .put("Score", me.optInt("Score") + if (hard) points else 0).put("SoftcoreScore", me.optInt("SoftcoreScore") + if (hard) 0 else points))
    }

    private fun away(why: String) = RaReply(503, JSONObject().put("Success", false).put("Error", why))

    /** Remembers who signed in; somebody else's lists go. */
    private fun signedIn(o: JSONObject) {
        login.json()?.let { if (!it.optString("User").equals(o.optString("User"), true)) forget() }
        login.put(o.toString().encodeToByteArray())
    }

    /** A picture from RetroAchievements' media server, kept when it is a badge. */
    fun image(path: String): RaReply {
        val f = BADGE.matchEntire(path)?.let { badge(it.groupValues[1]) }
        if (f != null && f.exists()) return RaReply(200, f.readBytes(), "image/png")
        if (!online() || ".." in path || !PICTURE.matches(path)) return away("")
        val b = try { http.bytes(RetroAchievements.MEDIA + path) } catch (e: HttpError) { return RaReply(e.status, ByteArray(0), "image/png") } catch (_: IOException) { return away("") }
        if (f != null) f.put(b)
        return RaReply(200, b, "image/png")
    }

    // ---- For Simu itself

    /** Why it failed, or the answer: its Token is what emulators sign in with. The password is only sent, never kept. */
    fun signIn(user: String, password: String, agent: String): Pair<String?, JSONObject?> {
        val r = remote("r=login2&u=${enc(user)}&p=${enc(password)}", agent) ?: return "Couldn't reach RetroAchievements. Are you online?" to null
        if (!r.good || r.json!!.optString("Token").isEmpty()) return r.json?.optString("Error").orEmpty().ifEmpty { "RetroAchievements didn't accept this." } to null
        signedIn(r.json!!)
        return null to r.json
    }

    /** Gets the list of a game before it is played. hashes: every file RetroAchievements knows the game by. earned: also ask what the person has already. */
    fun fetch(user: String, token: String, agent: String, id: Int, hashes: List<String>, earned: Boolean): Boolean? {
        val who = "u=${enc(user)}&t=${enc(token)}"
        val r = remote("r=achievementsets&$who&" + (hashes.firstOrNull()?.let { "m=${enc(it)}" } ?: "g=$id"), agent) ?: return null
        if (r.status == 401 || r.status == 403) throw HttpError(401, "")
        if (!r.good) return false
        val game = saveSet(r, hashes) ?: return false
        if (earned) {
            fun ids(hard: Int) = remote("r=unlocks&$who&g=$game&h=$hard", agent)?.takeIf { it.good }?.json?.optJSONArray("UserUnlocks")?.let { a -> List(a.length()) { a.getInt(it) } }
            val all = ids(0) ?: return null; val hard = ids(1) ?: return null
            val old = unlocked(game); val at = now() / 1000
            saveUnlocked(game, (all + hard).distinct().associateWith { (old[it]?.first ?: at) to (it in hard) })
        }
        return true
    }

    /** The pictures of a game's achievements. */
    fun badges(id: Int) {
        val names = raw(id)?.let { achievements(JSONObject(it.decodeToString())).flatten() }.orEmpty().map { it.optString("BadgeName") }.filter { it.isNotEmpty() }.distinct()
        for (n in names) for (x in listOf(n, "${n}_lock")) if (!badge(x).exists() && image("/Badge/$x.png").status == 503) return
    }

    /** The achievements of a game from what is here. */
    fun game(id: Int, user: String): RaGame? {
        val o = raw(id)?.let { runCatching { JSONObject(it.decodeToString()) }.getOrNull() } ?: return null
        val have = unlocked(id)
        val list = achievements(o).firstOrNull().orEmpty().filter { it.optInt("Flags") == 3 && it.getInt("ID") != WARNING }.map {
            val u = have[it.getInt("ID")]
            RaAchievement(it.getInt("ID"), it.optString("Title"), it.optString("Description"), it.optInt("Points"), it.optString("BadgeName"), u?.let { java.time.Instant.ofEpochSecond(u.first).toString() }, u?.second == true)
        }
        return withLate(RaGame(id, o.optString("Title"), o.optString("ImageIconUrl").removePrefix(RetroAchievements.MEDIA), "", list.count { it.earned != null }, list.size, list), user)
    }

    /** Marks what was earned but isn't sent yet. */
    fun withLate(g: RaGame, user: String): RaGame {
        val w = waiting(user).associateBy { it.id }
        if (g.achievements.none { it.id in w }) return g
        val list = g.achievements.map { a -> w[a.id]?.let { a.copy(earned = a.earned ?: java.time.Instant.ofEpochMilli(it.at).toString(), waiting = true) } ?: a }
        return g.copy(have = list.count { it.earned != null }, achievements = list)
    }

    companion object {
        /** In noBackupFilesDir: the lists must not leave this device. Both processes know it. */
        const val FOLDER = "ra/offline"
        const val SERVER = "https://retroachievements.org/dorequest.php"
        /** The site adds this to a game's id for a version of it that isn't supported (RAWeb, VirtualGameIdService). */
        const val UNFIT = 1_000_000_000
        /** The "achievement" that warns about an emulator RetroAchievements doesn't know. */
        const val WARNING = 101000001
        private val BADGE = Regex("/Badge/([0-9]+(?:_lock)?)\\.png")
        private val PICTURE = Regex("/(Badge|Images|UserPic)/[\\w.-]+")
        fun agent(system: String = "") = "Simu/${BuildConfig.VERSION_NAME} (Android ${android.os.Build.VERSION.RELEASE})$system"
    }
}

/** RaOffline as a server emulators can be pointed at. Only on this device, and only for who knows the address. */
class RaServer(private val offline: RaOffline) {
    private val secret = ByteArray(12).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
    private val socket = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
    val host = "http://127.0.0.1:${socket.localPort}/$secret"

    init { thread(isDaemon = true, name = "ra") { while (!socket.isClosed) { val s = try { socket.accept() } catch (_: IOException) { break }; thread(isDaemon = true) { runCatching { s.use(::talk) } } } } }
    fun close() = socket.close()

    private fun talk(s: Socket) {
        s.soTimeout = 10 * 60_000
        s.tcpNoDelay = true
        val i = s.getInputStream().buffered(); val o = s.getOutputStream().buffered()
        while (true) {
            val first = i.line() ?: return
            val head = HashMap<String, String>()
            while (true) { val l = i.line() ?: return; if (l.isEmpty()) break; head[l.substringBefore(':').trim().lowercase()] = l.substringAfter(':').trim() }
            val size = head["content-length"]?.toIntOrNull() ?: 0
            if (size !in 0..MOST) return
            val body = ByteArray(size)
            var at = 0
            while (at < size) { val n = i.read(body, at, size - at); if (n < 0) return; at += n }
            val target = first.split(' ').getOrNull(1).orEmpty().removePrefix("http://127.0.0.1:${socket.localPort}")
            val path = target.substringBefore('?')
            val r = when {
                !MessageDigest.isEqual(path.take(secret.length + 2).encodeToByteArray(), "/$secret/".encodeToByteArray()) -> RaReply(404, ByteArray(0))
                path.endsWith("/dorequest.php") -> try {
                    val a = offline.answer(if (size > 0) body.decodeToString() else target.substringAfter('?', ""), head["user-agent"] ?: RaOffline.agent())
                    // Pictures come through here too, so they are there offline.
                    RaReply(a.status, a.body.decodeToString().replace("https:\\/\\/media.retroachievements.org", host.replace("/", "\\/")).replace(RetroAchievements.MEDIA, host).encodeToByteArray())
                } catch (e: Exception) { Log.w("RaServer", e); RaReply(500, JSONObject().put("Success", false).put("Error", "Simu couldn't answer.")) }
                else -> offline.image(path.removePrefix("/$secret"))
            }
            o.write("HTTP/1.1 ${r.status} ${if (r.status == 200) "OK" else "Error"}\r\nContent-Type: ${r.type}\r\nContent-Length: ${r.body.size}\r\nConnection: ${if (head["connection"].equals("close", true)) "close" else "keep-alive"}\r\n\r\n".encodeToByteArray())
            o.write(r.body)
            o.flush()
            if (head["connection"].equals("close", true)) return
        }
    }

    private fun InputStream.line(): String? {
        val b = StringBuilder()
        while (true) { val c = read(); if (c < 0) return null; if (c == '\n'.code) return b.toString().trimEnd('\r'); b.append(c.toChar()); if (b.length > 16384) return null }
    }

    private companion object { const val MOST = 1 shl 20 }
}
