package com.simu.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** The pictures a game can have. key is part of the file name: never change it. */
enum class Kind(val key: String, val title: String, val aspect: Float, val max: Int) {
    BOX("", "cover", .8f, 900),
    /** Behind the lists while the game is in front; also the "last played" panel when there is no square picture. */
    SCREEN("screen", "screenshot", 1.6f, 1600),
    LOGO("logo", "logo", 1.6f, 900),
    /** The "last played" panel, Android games, and small pictures in lists. */
    SQUARE("square", "square picture", 1f, 600),
}

/** A panel of the games tab, for choosing its picture: a system, "favorites" or "android". Its picture is stored as a SCREEN. */
data class Panel(val of: String, override val title: String) : Entry { override val id get() = "panel:$of" }

/** A picture to choose from. url is an address or a file path. */
data class ArtChoice(val url: String, val source: String, val kind: String = "Box")

/** needs: the keys the person has to enter before it works. */
enum class ArtSource(val id: String, val title: String, val about: String, val needs: List<Pair<String, String>> = emptyList(), val site: String = "") {
    LOCAL("local", "Pictures on this device", "ES-DE and RetroArch thumbnails, or an images folder beside the games"),
    LIBRETRO("libretro", "Libretro Thumbnails", "Box art, screenshots and logos. No account needed"),
    RA("ra", "RetroAchievements", "Box art, screenshots and icons for games with achievements. Uses your RetroAchievements sign-in"),
    PLAY("play", "Google Play", "Icons and screenshots for Android games. No account needed"),
    SCREENSCRAPER("ss", "ScreenScraper", "Needs your account and a developer ID from ScreenScraper", listOf("ss.user" to "User name", "ss.password" to "Password", "ss.devid" to "Developer ID", "ss.devpassword" to "Developer password"), "https://www.screenscraper.fr"),
    STEAMGRID("sgdb", "SteamGridDB", "Fan-made covers, backgrounds, logos and square pictures. Needs a free API key", listOf("sgdb.key" to "API key"), "https://www.steamgriddb.com/profile/preferences/api"),
    TGDB("tgdb", "TheGamesDB", "Needs an API key", listOf("tgdb.key" to "API key"), "https://thegamesdb.net"),
    IGDB("igdb", "IGDB", "Needs a free Twitch developer app", listOf("igdb.id" to "Client ID", "igdb.secret" to "Client secret"), "https://dev.twitch.tv/console/apps"),
}

/** What the sources had so far, for choosing by hand. failed: those that couldn't be asked. */
data class ArtSearch(val sources: Int, val answered: Int = 0, val found: List<ArtChoice> = emptyList(), val failed: List<String> = emptyList()) { val busy get() = answered < sources }

data class ArtProgress(val done: Int, val total: Int, val found: Int, val now: List<String> = emptyList())

class ArtStore(private val ctx: Context, private val store: Store, private val ra: RetroAchievements, private val http: Http, private val apps: () -> List<AndroidApp> = { emptyList() }) {
    private val dir = File(ctx.filesDir, "art").apply { mkdirs() }
    /** Goes up whenever a picture changed, so screens look again. */
    val version = MutableStateFlow(0)
    private val _progress = MutableStateFlow<ArtProgress?>(null)
    val progress: StateFlow<ArtProgress?> = _progress
    private var stop = false

    private fun fileOf(id: String, k: Kind) = File(dir, sha1(if (k == Kind.BOX) id else "$id\n${k.key}"))
    fun art(e: Entry, k: Kind): File? = fileOf(e.id, k).takeIf { it.length() > 0 }
    fun cover(e: Entry) = art(e, Kind.BOX)
    fun square(e: Entry) = art(e, Kind.SQUARE) ?: cover(e)
    /** Every game, on file or as an app. */
    fun everything(): List<Entry> = store.library.value.games + apps().filter { it.isGame }
    fun lacks(e: Entry) = Kind.entries.any { art(e, it) == null }

    /** The person's own picture for a panel of the games tab, such as a system. */
    fun panel(id: String): File? = art(Panel(id, ""), Kind.SCREEN)
    /** Wide enough to fill a panel. Icons and tall pictures are shown whole instead. */
    fun isWide(f: File) = BitmapFactory.Options().apply { inJustDecodeBounds = true; BitmapFactory.decodeFile(f.path, this) }.run { outWidth > outHeight * 1.05f }

    /** The picture that comes back from the browser through "Share": what it is for is remembered for an hour, also when Android closes Simu meanwhile. */
    fun expect(e: Entry, k: Kind) { store.settings["share.for"] = "${System.currentTimeMillis()} ${k.name} ${e.id}" }
    /** Null when nobody asked for a picture, false when it isn't one. */
    fun shared(data: () -> ByteArray): Boolean? {
        val (at, k, id) = store.settings["share.for"].split(' ', limit = 3).takeIf { it.size == 3 } ?: return null
        if (System.currentTimeMillis() - at.toLong() !in 0..3_600_000) return null
        val ok = runCatching { save(id, Kind.valueOf(k), data()) }.getOrDefault(false)
        if (ok) store.settings["share.for"] = ""
        return ok
    }

    fun on(s: ArtSource) = store.settings.on("art.${s.id}", true) && ready(s)
    fun ready(s: ArtSource) = if (s == ArtSource.RA) ra.signedIn else s.needs.all { store.secrets[it.first].isNotEmpty() }

    /** Looks once for every picture a game doesn't have yet. */
    fun fetchMissing() {
        if (!store.settings.on("art.auto", true)) return
        everything().filter { e -> Kind.entries.any { !fileOf(e.id, it).exists() } }.let { if (it.isNotEmpty()) scrape(it, Only.NEW) }
    }

    /** Which pictures to look for: those never asked for, all that are missing, or every one. */
    enum class Only { NEW, MISSING, ALL }

    /** The same for a popup. */
    val work = _progress.map { p -> p?.let { Work("Scraping artwork", if (it.total == 0) "Getting ready" else "${it.done} of ${it.total} · ${it.found} found" + it.now.lastOrNull()?.let { n -> " · $n" }.orEmpty(), it.done / maxOf(1f, it.total.toFloat())) } }.stateIn(store.scope, SharingStarted.Eagerly, null)

    /** Asks the sources for these games. then gets the number of games something was found for. False when a search is already running. */
    fun scrape(list: List<Entry>, only: Only, then: (Int) -> Unit = {}): Boolean {
        synchronized(this) { if (_progress.value != null) return false; _progress.value = ArtProgress(0, 0, 0) }
        stop = false
        store.scope.launch {
            var found = 0
            try {
                _progress.value = ArtProgress(0, list.size, 0)
                val four = Semaphore(4)
                coroutineScope {
                    list.map { e -> async { four.withPermit {
                        val name = nameOf(e)
                        if (!stop) _progress.update { it?.copy(now = it.now + name) }
                        val asked = Asked()
                        val got = Kind.entries.filter { k -> fileOf(e.id, k).let { when (only) { Only.NEW -> !it.exists(); Only.MISSING -> it.length() == 0L; Only.ALL -> true } } }.count { !stop && fetch(e, it, asked) }
                        _progress.update { it?.copy(now = it.now - name, done = it.done + 1, found = it.found + if (got > 0) 1 else 0) }
                    } } }.awaitAll()
                }
                found = _progress.value?.found ?: 0
            } finally {
                _progress.value = null
            }
            then(found)
        }
        return true
    }

    fun copy(from: Entry, to: Entry) { for (k in Kind.entries) art(from, k)?.copyTo(fileOf(to.id, k), overwrite = true); version.update { it + 1 } }

    fun cancel() { stop = true }

    /** One source is asked once per game, not once per picture: some count every question. */
    private inner class Asked {
        private val texts = HashMap<String, Result<String>>()
        fun text(url: String, headers: Map<String, String> = emptyMap(), method: String = "GET", body: String? = null) =
            texts.getOrPut("$url\n$body") { runCatching { http.text(url, headers, method, body?.encodeToByteArray()) } }.getOrThrow()
        private var game: Pair<Game, RaGame?>? = null
        fun ra(g: Game): RaGame? = (game ?: (g to ra.find(g)?.let(ra::game)).also { game = it }).second
    }

    private fun fetch(e: Entry, k: Kind, asked: Asked): Boolean {
        var all = true
        // The icons of RetroAchievements are tiny: only when nobody has a better square.
        for (s in ArtSource.entries.filter(::on).sortedBy { k == Kind.SQUARE && it == ArtSource.RA }) {
            try {
                for (c in choices(e, s, k, first = true, asked = asked)) if (use(e, k, c)) return true
            } catch (x: HttpError) {
                if (x.status != 404) all = false
            } catch (x: Exception) {
                Log.w("Art", "${s.id}: ${x.javaClass.simpleName}")
                all = false
            }
        }
        // An empty file means every source was asked and none has it. After a failed connection it is tried again later.
        if (all && !fileOf(e.id, k).exists()) fileOf(e.id, k).createNewFile()
        return false
    }

    /** Saves a picture for a game. */
    fun use(e: Entry, k: Kind, c: ArtChoice) = save(e.id, k, if (c.url.startsWith("/")) File(c.url).readBytes() else http.bytes(c.url))
    fun use(e: Entry, k: Kind, data: ByteArray) = save(e.id, k, data)

    /** False when it isn't a picture. */
    private fun save(id: String, k: Kind, data: ByteArray): Boolean {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, size)
        if (size.outWidth <= 0) return false
        val big = maxOf(size.outWidth, size.outHeight)
        val out = if (big <= k.max) data else {
            val b = BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = Integer.highestOneBit(big / k.max).coerceAtLeast(1) }) ?: return false
            val f = k.max.toFloat() / maxOf(b.width, b.height)
            val small = if (f < 1) Bitmap.createScaledBitmap(b, (b.width * f).toInt().coerceAtLeast(1), (b.height * f).toInt().coerceAtLeast(1), true) else b
            @Suppress("DEPRECATION") val format = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
            java.io.ByteArrayOutputStream().also { small.compress(format, 88, it) }.toByteArray()
        }
        val to = fileOf(id, k)
        val tmp = File(dir, "${to.name}.${Thread.currentThread().id}.tmp")
        tmp.writeBytes(out)
        tmp.replace(to)
        version.update { it + 1 }
        return true
    }

    fun remove(e: Entry, k: Kind) { fileOf(e.id, k).writeBytes(ByteArray(0)); version.update { it + 1 } }

    /** Everything every source has for a game, for choosing by hand. title: search for something else than the file's name. */
    fun all(e: Entry, k: Kind, title: String = nameOf(e)): Flow<ArtSearch> = channelFlow {
        val sources = ArtSource.entries.filter(::on)
        val now = MutableStateFlow(ArtSearch(sources.size))
        send(now.value)
        for (s in sources) launch {
            val got = runCatching { choices(e, s, k, first = false, title) }.onFailure { Log.w("Art", "${s.id}: ${it.javaClass.simpleName}") }
            // A source that says "not found" did answer.
            val lost = got.exceptionOrNull().let { it != null && (it as? HttpError)?.status != 404 }
            send(now.updateAndGet { x -> x.copy(answered = x.answered + 1, found = (x.found + got.getOrDefault(emptyList())).distinctBy { it.url }, failed = if (lost) x.failed + s.title else x.failed) })
        }
    }.flowOn(Dispatchers.IO)

    fun nameOf(e: Entry) = ((e as? Game)?.takeIf { Systems[it.system]!!.isArcade }?.let { arcadeTitle(ctx, it.stem) })?.let(::titleOf) ?: e.title.replace(Regex("\\s*\\((?:disc|disk|side)[^)]*\\)", RegexOption.IGNORE_CASE), "")

    /** Pictures for a panel of the games tab. */
    private fun panelChoices(p: Panel, s: ArtSource, title: String): List<ArtChoice> {
        val sys = Systems[p.of]
        fun key(name: String) = store.secrets[name]
        return when (s) {
            // From its own games: what was played last comes first.
            ArtSource.LOCAL -> {
                val stats = store.stats.value
                val games = when (p.of) { "favorites" -> favorites(store.library.value.games, apps(), stats); "android" -> apps().filter { it.isGame }; else -> store.library.value.bySystem[p.of].orEmpty() }
                games.sortedByDescending { stats.games[it.id]?.last ?: 0 }.flatMap { g -> listOf(Kind.SCREEN, Kind.SQUARE, Kind.BOX).mapNotNull { k -> art(g, k)?.let { ArtChoice(it.path, g.title, k.title.replaceFirstChar { c -> c.uppercase() }) } }.take(1) }.take(12)
            }
            ArtSource.LIBRETRO -> listOf("systematic", "dot-art", "automatic", "monochrome").flatMap { look -> sys?.thumbs.orEmpty().take(1).map { ArtChoice("https://raw.githubusercontent.com/libretro/retroarch-assets/master/xmb/$look/png/${enc(it)}.png", "RetroArch", "Icon") } }
            ArtSource.TGDB -> {
                if (sys == null || sys.tgdb == 0) return emptyList()
                val d = JSONObject(http.text("https://api.thegamesdb.net/v1/Platforms/Images?apikey=${enc(key("tgdb.key"))}&platforms_id=${sys.tgdb}")).getJSONObject("data")
                val base = d.getJSONObject("base_url").getString("original")
                d.optJSONObject("images")?.optJSONArray(sys.tgdb.toString())?.objects().orEmpty().map { ArtChoice(base + it.getString("filename"), s.title, it.optString("type").replaceFirstChar { c -> c.uppercase() }) }.take(20)
            }
            ArtSource.IGDB -> {
                if (sys == null || sys.igdb == 0) return emptyList()
                JSONArray(http.text("https://api.igdb.com/v4/platforms", mapOf("Client-ID" to key("igdb.id"), "Authorization" to "Bearer ${twitch()}"), "POST", "fields name,platform_logo.image_id; where id = ${sys.igdb};".encodeToByteArray()))
                    .objects().mapNotNull { it.optJSONObject("platform_logo") }.map { ArtChoice("https://images.igdb.com/igdb/image/upload/t_720p/${it.getString("image_id")}.png", s.title, "Logo") }
            }
            ArtSource.SCREENSCRAPER -> {
                if (sys == null || sys.ss == 0) return emptyList()
                val all = JSONObject(http.text("https://api.screenscraper.fr/api2/systemesListe.php?devid=${enc(key("ss.devid"))}&devpassword=${enc(key("ss.devpassword"))}&softname=Simu&output=json&ssid=${enc(key("ss.user"))}&sspassword=${enc(key("ss.password"))}")).getJSONObject("response").getJSONArray("systemes").objects()
                all.firstOrNull { it.optInt("id") == sys.ss }?.optJSONArray("medias")?.objects().orEmpty().filter { it.optString("format").lowercase() in setOf("png", "jpg", "jpeg") }.map { ArtChoice(it.getString("url"), s.title, it.optString("type").replaceFirstChar { c -> c.uppercase() }) }.take(20)
            }
            ArtSource.STEAMGRID -> {
                val auth = mapOf("Authorization" to "Bearer ${key("sgdb.key")}")
                val api = "https://www.steamgriddb.com/api/v2"
                val hit = JSONObject(http.text("$api/search/autocomplete/${enc(title)}", auth)).getJSONArray("data").objects().firstOrNull() ?: return emptyList()
                listOf("heroes" to "Background", "grids" to "Fan art").flatMap { (path, kind) -> JSONObject(http.text("$api/$path/game/${hit.getInt("id")}", auth)).getJSONArray("data").objects().take(8).map { ArtChoice(it.getString("url"), s.title, "$kind for ${hit.getString("name")}") } }
            }
            ArtSource.RA, ArtSource.PLAY -> emptyList()
        }
    }

    /** first: only what is good enough to take without asking. An Android app has no system, and only the sources that go by title or package know it. */
    private fun choices(e: Entry, s: ArtSource, k: Kind, first: Boolean, title: String = nameOf(e), asked: Asked = Asked()): List<ArtChoice> {
        if (e is Panel) return panelChoices(e, s, title)
        val g = e as? Game
        val sys = g?.let { Systems[it.system]!! }
        fun key(name: String) = store.secrets[name]
        fun same(name: String) = matchKey(name) == matchKey(title)
        return when (s) {
            ArtSource.LOCAL -> if (g != null) local(g, sys!!, k) else emptyList()
            ArtSource.LIBRETRO -> {
                if (g == null) return emptyList()
                val file = if (sys!!.isArcade) arcadeTitle(ctx, g.stem) ?: g.stem else g.stem
                val box = "Named_Boxarts" to "Box"; val snap = "Named_Snaps" to "Screenshot"; val start = "Named_Titles" to "Title screen"
                val folders = when (k) {
                    Kind.BOX -> if (first) listOf(box) else listOf(box, start, snap)
                    Kind.SCREEN -> if (first) listOf(snap) else listOf(snap, start)
                    Kind.LOGO -> listOf("Named_Logos" to "Logo")
                    Kind.SQUARE -> emptyList()
                }
                sys.thumbs.flatMap { repo -> folders.flatMap { (folder, kind) ->
                    bestNames(index(repo, folder), if (title == nameOf(g)) file else title, if (first) 1 else 6).map { ArtChoice("$THUMBS/${enc(repo)}/$folder/${enc(it)}.png", s.title, kind) }
                } }
            }
            ArtSource.RA -> {
                val r = g?.let(asked::ra) ?: return emptyList()
                when (k) { Kind.BOX -> listOf(r.boxArt to "Box"); Kind.SCREEN -> listOf(r.ingame to "Screenshot", r.titleScreen to "Title screen"); Kind.SQUARE -> listOf(r.icon to "Icon"); Kind.LOGO -> emptyList() }
                    .filter { (x, _) -> x.isNotEmpty() && !x.endsWith("/000001.png") && !x.endsWith("/000002.png") }.map { (x, kind) -> ArtChoice(RetroAchievements.MEDIA + x, s.title, kind) }
            }
            ArtSource.PLAY -> {
                val pkg = (e as? AndroidApp)?.pkg ?: return emptyList()
                if (k == Kind.BOX || k == Kind.LOGO) return emptyList()
                playPictures(asked.text("https://play.google.com/store/apps/details?id=${enc(pkg)}&hl=en"), k).map { ArtChoice(it, s.title, if (k == Kind.SQUARE) "Icon" else "Screenshot") }
            }
            ArtSource.SCREENSCRAPER -> {
                if (g == null || sys!!.ss == 0) return emptyList()
                val kinds = when (k) {
                    Kind.BOX -> if (first) listOf("box-2D" to "Box") else listOf("box-2D" to "Box", "box-3D" to "3D box", "sstitle" to "Title screen", "ss" to "Screenshot")
                    Kind.SCREEN -> if (first) listOf("ss" to "Screenshot", "fanart" to "Fan art") else listOf("ss" to "Screenshot", "fanart" to "Fan art", "sstitle" to "Title screen")
                    Kind.LOGO -> listOf("wheel-hd" to "Logo", "wheel" to "Logo")
                    Kind.SQUARE -> return emptyList()
                }
                val r = JSONObject(asked.text("https://api.screenscraper.fr/api2/jeuInfos.php?devid=${enc(key("ss.devid"))}&devpassword=${enc(key("ss.devpassword"))}&softname=Simu&output=json&ssid=${enc(key("ss.user"))}&sspassword=${enc(key("ss.password"))}&systemeid=${sys.ss}&romtype=rom&romnom=${enc(g.file.name)}&romtaille=${g.file.length()}"))
                val m = r.getJSONObject("response").getJSONObject("jeu").getJSONArray("medias").objects()
                kinds.flatMap { (t, kind) -> m.filter { it.optString("type") == t }.sortedBy { listOf("us", "wor", "eu", "jp").indexOf(it.optString("region")).let { n -> if (n < 0) 9 else n } }.map { ArtChoice(it.getString("url"), s.title, kind) } }
            }
            ArtSource.STEAMGRID -> {
                val auth = mapOf("Authorization" to "Bearer ${key("sgdb.key")}")
                val api = "https://www.steamgriddb.com/api/v2"
                val hits = JSONObject(asked.text("$api/search/autocomplete/${enc(title)}", auth)).getJSONArray("data").objects()
                val hit = hits.firstOrNull { same(it.getString("name")) } ?: if (first) return emptyList() else hits.firstOrNull() ?: return emptyList()
                val (path, kind) = when (k) { Kind.BOX -> "grids" to "Fan art"; Kind.SCREEN -> "heroes" to "Background"; Kind.LOGO -> "logos" to "Logo"; Kind.SQUARE -> "grids" to "Square" }
                val shape = when (k) { Kind.BOX -> "?dimensions=600x900,342x482,660x930"; Kind.SQUARE -> "?dimensions=512x512,1024x1024"; else -> "" }
                JSONObject(asked.text("$api/$path/game/${hit.getInt("id")}$shape", auth)).getJSONArray("data").objects().take(12).map { ArtChoice(it.getString("url"), s.title, kind) }
            }
            ArtSource.TGDB -> {
                val platform = sys?.tgdb ?: 4916      // Android
                val r = JSONObject(asked.text("https://api.thegamesdb.net/v1.1/Games/ByGameName?apikey=${enc(key("tgdb.key"))}&name=${enc(title)}&include=boxart" + if (platform > 0) "&filter%5Bplatform%5D=$platform" else ""))
                val games = r.getJSONObject("data").getJSONArray("games").objects().filter { !first || same(it.getString("game_title")) }.take(8)
                if (k == Kind.BOX) {
                    val box = r.optJSONObject("include")?.optJSONObject("boxart") ?: return emptyList()
                    val base = box.getJSONObject("base_url").getString("original")
                    return games.flatMap { x -> box.getJSONObject("data").optJSONArray(x.getInt("id").toString())?.objects().orEmpty().filter { it.optString("side") == "front" }.map { ArtChoice(base + it.getString("filename"), s.title) } }.take(8)
                }
                if (k == Kind.SQUARE || games.isEmpty()) return emptyList()
                val d = JSONObject(asked.text("https://api.thegamesdb.net/v1/Games/Images?apikey=${enc(key("tgdb.key"))}&games_id=${games.joinToString("%2C") { it.getInt("id").toString() }}&filter%5Btype%5D=screenshot%2Cfanart%2Cclearlogo")).getJSONObject("data")
                val base = d.getJSONObject("base_url").getString("original")
                val pictures = d.optJSONObject("images") ?: return emptyList()
                val kinds = if (k == Kind.LOGO) listOf("clearlogo" to "Logo") else listOf("screenshot" to "Screenshot", "fanart" to "Fan art")
                kinds.flatMap { (t, kind) -> games.flatMap { pictures.optJSONArray(it.getInt("id").toString())?.objects().orEmpty() }.filter { it.optString("type") == t }.take(8).map { ArtChoice(base + it.getString("filename"), s.title, kind) } }
            }
            ArtSource.IGDB -> {
                if (k == Kind.LOGO || k == Kind.SQUARE) return emptyList()
                val q = title.replace("\\", "").replace("\"", "")
                val platform = sys?.igdb ?: 34      // Android
                val where = if (platform > 0) "where platforms = ($platform);" else ""
                val r = JSONArray(asked.text("https://api.igdb.com/v4/games", mapOf("Client-ID" to key("igdb.id"), "Authorization" to "Bearer ${twitch()}"), "POST", "search \"$q\"; fields name,cover.image_id,screenshots.image_id,artworks.image_id; $where limit 8;"))
                val games = r.objects().filter { !first || same(it.getString("name")) }
                fun link(o: JSONObject, size: String) = "https://images.igdb.com/igdb/image/upload/t_$size/${o.getString("image_id")}.jpg"
                if (k == Kind.BOX) games.mapNotNull { it.optJSONObject("cover") }.map { ArtChoice(link(it, "cover_big_2x"), s.title) }
                else listOf("screenshots" to "Screenshot", "artworks" to "Artwork").flatMap { (f, kind) -> games.flatMap { it.optJSONArray(f)?.objects().orEmpty() }.take(10).map { ArtChoice(link(it, "1080p"), s.title, kind) } }
            }
        }
    }

    private var twitchToken = "" to 0L
    @Synchronized private fun twitch(): String {
        if (twitchToken.second < System.currentTimeMillis()) {
            val o = JSONObject(http.text("https://id.twitch.tv/oauth2/token", mapOf("Content-Type" to "application/x-www-form-urlencoded"), "POST", "client_id=${enc(store.secrets["igdb.id"])}&client_secret=${enc(store.secrets["igdb.secret"])}&grant_type=client_credentials".encodeToByteArray()))
            twitchToken = o.getString("access_token") to System.currentTimeMillis() + (o.getLong("expires_in") - 60) * 1000
        }
        return twitchToken.first
    }

    private fun local(g: Game, sys: GameSystem, k: Kind): List<ArtChoice> {
        val here = File(g.path.removeSuffix("/" + g.rel))
        val shared = File("/storage/emulated/0")
        // Folders beside the games, folders of ES-DE and RetroArch, and endings of names. Only a cover may lie beside the game under just its name.
        val (own, esde, arch, ends) = when (k) {
            Kind.BOX -> listOf(listOf("images", "covers", "boxart", "media/covers", "media/images", "media/box2dfront", "artwork"), listOf("covers"), listOf("Named_Boxarts"), listOf("-image", "-boxart"))
            Kind.SCREEN -> listOf(listOf("screenshots", "snaps", "fanart", "media/screenshots", "media/fanart"), listOf("screenshots", "fanart", "titlescreens"), listOf("Named_Snaps", "Named_Titles"), listOf("-screenshot", "-snap", "-fanart"))
            Kind.LOGO -> listOf(listOf("logos", "marquees", "wheels", "media/marquees", "media/wheel"), listOf("marquees"), listOf("Named_Logos"), listOf("-logo", "-marquee", "-wheel"))
            Kind.SQUARE -> listOf(listOf("squares", "icons"), emptyList(), emptyList(), listOf("-square", "-icon"))
        }
        fun files(d: File, names: List<String>) = names.flatMap { n -> listOf("png", "jpg", "jpeg", "webp").map { File(d, "$n.$it") } }
        val plain = listOf(g.stem, thumbName(g.stem)).distinct()
        val named = ends.map { g.stem + it }
        val folders = own.map { File(here, it) } + esde.map { File(shared, "ES-DE/downloaded_media/${here.name}/$it") } + sys.thumbs.flatMap { t -> arch.map { File(shared, "RetroArch/thumbnails/$t/$it") } }
        return (folders.flatMap { files(it, plain + named) } + files(g.file.parentFile!!, (if (k == Kind.BOX) plain else emptyList()) + named) + (if (k == Kind.BOX) emptyList() else files(File(here, "images"), named)))
            .filter { it.isFile }.distinct().map { ArtChoice(it.path, ArtSource.LOCAL.title, k.title.replaceFirstChar { c -> c.uppercase() }) }
    }

    private val indexes = HashMap<String, List<String>>()

    /** The names of every picture in one thumbnail folder; kept for a month. */
    private fun index(repo: String, folder: String): List<String> = synchronized(indexes) {
        indexes.getOrPut("$repo/$folder") {
            val f = File(ctx.cacheDir, "thumbs-${plainName(repo)}-$folder.txt")
            if (System.currentTimeMillis() - f.lastModified() > 30L * 24 * 3600 * 1000) {
                val page = try { http.text("$THUMBS/${enc(repo)}/$folder/") } catch (e: HttpError) { if (e.status == 404) "" else throw e }
                f.writeText(parseIndex(page).joinToString("\n"))
            }
            f.readLines().filter { it.isNotEmpty() }
        }
    }

    companion object {
        /** What to type into an image search. */
        fun words(e: Entry, k: Kind, title: String) = listOf(title, if (e is Panel) (if (Systems[e.of] != null) "console" else "wallpaper") else (e as? Game)?.let { Systems[it.system]!!.name.substringBefore(" /") } ?: "Android game",
            if (e is Panel) "" else when (k) { Kind.BOX -> "box art"; Kind.SCREEN -> "screenshot"; Kind.LOGO -> "logo png"; Kind.SQUARE -> "icon" }).filter { it.isNotEmpty() }.joinToString(" ")

        /** Addresses in a Google Play page: the app's icon, or its screenshots in order. The part after "=" is the size. */
        fun playPictures(html: String, k: Kind): List<String> = if (k == Kind.SQUARE) Regex("<meta property=\"og:image\" content=\"(https://play-lh\\.googleusercontent\\.com/[^\"=]+)").findAll(html).map { it.groupValues[1] + "=s512" }.take(1).toList()
        else Regex("<img[^>]*?src=\"(https://play-lh\\.googleusercontent\\.com/[^\"=]+)[^>]*alt=\"Screenshot").findAll(html).map { it.groupValues[1] + "=w1600-h1600" }.distinct().take(12).toList()

        const val THUMBS = "https://thumbnails.libretro.com"
        fun parseIndex(html: String) = Regex("href=\"([^\"]+)\\.png\"").findAll(html).map { android.net.Uri.decode(it.groupValues[1]) }.toList()

        /** Libretro replaces what file names can't have. */
        fun thumbName(s: String) = s.replace(Regex("[&*/:`<>?\\\\|\"]"), "_")

        /** The exact name first, then the same title from the most fitting region. */
        fun bestNames(names: List<String>, file: String, max: Int): List<String> {
            val exact = thumbName(file)
            val key = matchKey(file.replace('_', ' '))
            if (key.isEmpty()) return emptyList()
            val region = Regex("\\(([^)]*)\\)").find(file)?.groupValues?.get(1).orEmpty()
            fun rank(n: String) = when {
                n == exact -> 0
                region.isNotEmpty() && "($region)" in n -> 1
                "USA" in n -> 2
                "World" in n -> 3
                "Europe" in n -> 4
                else -> 5
            } * 2 + if (Regex("\\((Beta|Proto|Demo|Sample)", RegexOption.IGNORE_CASE).containsMatchIn(n)) 7 else 0
            return names.filter { it == exact || matchKey(it.replace("_", " ")) == key }.sortedWith(compareBy({ rank(it) }, { it.length })).take(max)
        }

        private var arcade: Map<String, String>? = null
        @Synchronized fun arcadeTitle(ctx: Context, set: String): String? = (arcade ?: ctx.assets.open("arcade.tsv").bufferedReader().useLines { l -> l.associate { it.substringBefore('\t') to it.substringAfter('\t') } }.also { arcade = it })[set.lowercase()]
    }
}
