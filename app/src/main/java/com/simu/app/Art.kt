package com.simu.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.util.Log
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/** A picture that could be a game's cover. url is an address or a file path. */
data class ArtChoice(val url: String, val source: String, val kind: String = "Box")

/** needs: the keys the person has to enter before it works. */
enum class ArtSource(val id: String, val title: String, val about: String, val needs: List<Pair<String, String>> = emptyList(), val site: String = "") {
    LOCAL("local", "Pictures on this device", "ES-DE and RetroArch thumbnails, or an images folder beside the games"),
    LIBRETRO("libretro", "Libretro Thumbnails", "Box art, title screens and snapshots. No account needed"),
    RA("ra", "RetroAchievements", "Box art for games with achievements. Uses your RetroAchievements sign-in"),
    SCREENSCRAPER("ss", "ScreenScraper", "Needs your account and a developer ID from ScreenScraper", listOf("ss.user" to "User name", "ss.password" to "Password", "ss.devid" to "Developer ID", "ss.devpassword" to "Developer password"), "https://www.screenscraper.fr"),
    STEAMGRID("sgdb", "SteamGridDB", "Fan-made covers. Needs a free API key", listOf("sgdb.key" to "API key"), "https://www.steamgriddb.com/profile/preferences/api"),
    TGDB("tgdb", "TheGamesDB", "Needs an API key", listOf("tgdb.key" to "API key"), "https://thegamesdb.net"),
    IGDB("igdb", "IGDB", "Needs a free Twitch developer app", listOf("igdb.id" to "Client ID", "igdb.secret" to "Client secret"), "https://dev.twitch.tv/console/apps"),
}

data class ArtProgress(val done: Int, val total: Int, val found: Int)

class ArtStore(private val ctx: Context, private val store: Store, private val ra: RetroAchievements, private val http: Http) {
    private val dir = File(ctx.filesDir, "art").apply { mkdirs() }
    /** Goes up whenever a cover changed, so screens look again. */
    val version = MutableStateFlow(0)
    private val _progress = MutableStateFlow<ArtProgress?>(null)
    val progress: StateFlow<ArtProgress?> = _progress
    private var stop = false

    private fun fileOf(id: String) = File(dir, MessageDigest.getInstance("SHA-1").digest(id.encodeToByteArray()).joinToString("") { "%02x".format(it) })
    fun cover(g: Game): File? = fileOf(g.id).takeIf { it.length() > 0 }

    fun on(s: ArtSource) = store.settings.on("art.${s.id}", true) && ready(s)
    fun ready(s: ArtSource) = if (s == ArtSource.RA) ra.signedIn else s.needs.all { store.secrets[it.first].isNotEmpty() }

    /** Looks once for every game without a cover; again = also those nothing was found for before. */
    fun fetchMissing(again: Boolean = false) {
        if (!again && !store.settings.on("art.auto", true)) return
        scrape(store.library.value.games.filter { g -> fileOf(g.id).let { !it.exists() || (again && it.length() == 0L) } })
    }

    /** The same for a popup. */
    val work = _progress.map { p -> p?.let { Work("Scraping covers", if (it.total == 0) "Getting ready" else "${it.done} of ${it.total} · ${it.found} found", it.done / maxOf(1f, it.total.toFloat())) } }.stateIn(store.scope, SharingStarted.Eagerly, null)

    /** Asks the sources for these games, whether they have a cover or not. False when a search is already running. */
    fun scrape(games: List<Game>, then: (Int) -> Unit = {}): Boolean {
        synchronized(this) { if (_progress.value != null) return false; _progress.value = ArtProgress(0, 0, 0) }
        stop = false
        store.scope.launch {
            var found = 0
            try {
                _progress.value = ArtProgress(0, games.size, 0)
                val four = Semaphore(4)
                coroutineScope {
                    games.map { g -> async { four.withPermit {
                        if (stop) return@withPermit
                        val got = fetch(g)
                        _progress.update { it?.copy(done = it.done + 1, found = it.found + if (got) 1 else 0) }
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

    fun copy(from: Game, to: Game) { cover(from)?.let { it.copyTo(fileOf(to.id), overwrite = true); version.update { v -> v + 1 } } }

    fun cancel() { stop = true }

    private fun fetch(g: Game): Boolean {
        var asked = true
        for (s in ArtSource.entries.filter(::on)) {
            try {
                for (c in choices(g, s, first = true)) if (use(g, c)) return true
            } catch (e: HttpError) {
                if (e.status != 404) asked = false
            } catch (e: Exception) {
                Log.w("Art", "${s.id}: ${e.javaClass.simpleName}")
                asked = false
            }
        }
        // An empty file means every source was asked and none has it. After a failed connection it is tried again later.
        if (asked && !fileOf(g.id).exists()) fileOf(g.id).createNewFile()
        return false
    }

    /** Saves a picture as the game's cover. */
    fun use(g: Game, c: ArtChoice): Boolean {
        val data = if (c.url.startsWith("/")) File(c.url).readBytes() else http.bytes(c.url)
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, size)
        if (size.outWidth <= 0) return false
        val big = maxOf(size.outWidth, size.outHeight)
        val out = if (big <= MAX) data else {
            val b = BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = Integer.highestOneBit(big / MAX).coerceAtLeast(1) }) ?: return false
            val f = MAX.toFloat() / maxOf(b.width, b.height)
            val small = if (f < 1) Bitmap.createScaledBitmap(b, (b.width * f).toInt().coerceAtLeast(1), (b.height * f).toInt().coerceAtLeast(1), true) else b
            @Suppress("DEPRECATION") val format = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
            java.io.ByteArrayOutputStream().also { small.compress(format, 88, it) }.toByteArray()
        }
        val tmp = File(dir, "${fileOf(g.id).name}.${Thread.currentThread().id}.tmp")
        tmp.writeBytes(out)
        tmp.replace(fileOf(g.id))
        version.update { it + 1 }
        return true
    }

    fun remove(g: Game) { fileOf(g.id).writeBytes(ByteArray(0)); version.update { it + 1 } }

    /** Everything every source has for a game, for choosing by hand. title: search for something else than the file's name. */
    suspend fun all(g: Game, title: String = nameOf(g)): List<ArtChoice> = coroutineScope {
        ArtSource.entries.filter(::on).map { s -> async { runCatching { choices(g, s, first = false, title) }.onFailure { Log.w("Art", "${s.id}: ${it.javaClass.simpleName}") }.getOrDefault(emptyList()) } }.awaitAll().flatten()
    }

    fun nameOf(g: Game) = (if (Systems[g.system]!!.isArcade) arcadeTitle(ctx, g.stem) else null)?.let(::titleOf) ?: g.title.replace(Regex("\\s*\\((?:disc|disk|side)[^)]*\\)", RegexOption.IGNORE_CASE), "")

    private fun choices(g: Game, s: ArtSource, first: Boolean, title: String = nameOf(g)): List<ArtChoice> {
        val sys = Systems[g.system]!!
        fun key(k: String) = store.secrets[k]
        return when (s) {
            ArtSource.LOCAL -> local(g, sys)
            ArtSource.LIBRETRO -> {
                val file = if (sys.isArcade) arcadeTitle(ctx, g.stem) ?: g.stem else g.stem
                val same = title == nameOf(g)
                sys.thumbs.flatMap { repo ->
                    (if (first) listOf("Named_Boxarts" to "Box") else listOf("Named_Boxarts" to "Box", "Named_Titles" to "Title screen", "Named_Snaps" to "Snapshot")).flatMap { (folder, kind) ->
                        bestNames(index(repo, folder), if (same) file else title, if (first) 1 else 6).map { ArtChoice("$THUMBS/${enc(repo)}/$folder/${enc(it)}.png", s.title, kind) }
                    }
                }
            }
            ArtSource.RA -> ra.find(g)?.let(ra::game)?.boxArt?.takeIf { it.isNotEmpty() && !it.endsWith("/000002.png") }?.let { listOf(ArtChoice(RetroAchievements.MEDIA + it, s.title)) }.orEmpty()
            ArtSource.SCREENSCRAPER -> {
                if (sys.ss == 0) return emptyList()
                val r = JSONObject(http.text("https://api.screenscraper.fr/api2/jeuInfos.php?devid=${enc(key("ss.devid"))}&devpassword=${enc(key("ss.devpassword"))}&softname=Simu&output=json&ssid=${enc(key("ss.user"))}&sspassword=${enc(key("ss.password"))}&systemeid=${sys.ss}&romtype=rom&romnom=${enc(g.file.name)}&romtaille=${g.file.length()}"))
                val m = r.getJSONObject("response").getJSONObject("jeu").getJSONArray("medias").objects()
                val kinds = if (first) listOf("box-2D" to "Box") else listOf("box-2D" to "Box", "box-3D" to "3D box", "sstitle" to "Title screen", "ss" to "Snapshot")
                kinds.flatMap { (t, k) -> m.filter { it.optString("type") == t }.sortedBy { listOf("us", "wor", "eu", "jp").indexOf(it.optString("region")).let { n -> if (n < 0) 9 else n } }.map { ArtChoice(it.getString("url"), s.title, k) } }
            }
            ArtSource.STEAMGRID -> {
                val auth = mapOf("Authorization" to "Bearer ${key("sgdb.key")}")
                val api = "https://www.steamgriddb.com/api/v2"
                val hits = JSONObject(http.text("$api/search/autocomplete/${enc(title)}", auth)).getJSONArray("data").objects()
                val hit = hits.firstOrNull { matchKey(it.getString("name")) == matchKey(title) } ?: if (first) return emptyList() else hits.firstOrNull() ?: return emptyList()
                JSONObject(http.text("$api/grids/game/${hit.getInt("id")}?dimensions=600x900,342x482,660x930", auth)).getJSONArray("data").objects().take(12).map { ArtChoice(it.getString("url"), s.title, "Fan art") }
            }
            ArtSource.TGDB -> {
                val r = JSONObject(http.text("https://api.thegamesdb.net/v1.1/Games/ByGameName?apikey=${enc(key("tgdb.key"))}&name=${enc(title)}&include=boxart" + if (sys.tgdb > 0) "&filter%5Bplatform%5D=${sys.tgdb}" else ""))
                val games = r.getJSONObject("data").getJSONArray("games").objects().filter { !first || matchKey(it.getString("game_title")) == matchKey(title) }
                val box = r.optJSONObject("include")?.optJSONObject("boxart") ?: return emptyList()
                val base = box.getJSONObject("base_url").getString("original")
                games.flatMap { x -> box.getJSONObject("data").optJSONArray(x.getInt("id").toString())?.objects().orEmpty().filter { it.optString("side") == "front" }.map { ArtChoice(base + it.getString("filename"), s.title) } }.take(8)
            }
            ArtSource.IGDB -> {
                val q = title.replace("\\", "").replace("\"", "")
                val where = if (sys.igdb > 0) "where platforms = (${sys.igdb});" else ""
                val r = JSONArray(http.text("https://api.igdb.com/v4/games", mapOf("Client-ID" to key("igdb.id"), "Authorization" to "Bearer ${twitch()}"), "POST", "search \"$q\"; fields name,cover.image_id; $where limit 8;".encodeToByteArray()))
                r.objects().filter { it.has("cover") && (!first || matchKey(it.getString("name")) == matchKey(title)) }.map { ArtChoice("https://images.igdb.com/igdb/image/upload/t_cover_big_2x/${it.getJSONObject("cover").getString("image_id")}.jpg", s.title) }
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

    private fun local(g: Game, sys: GameSystem): List<ArtChoice> {
        val here = File(g.path.removeSuffix("/" + g.rel))
        val shared = File("/storage/emulated/0")
        val folders = listOf("images", "covers", "boxart", "media/covers", "media/images", "media/box2dfront", "artwork").map { File(here, it) } +
            listOf(File(shared, "ES-DE/downloaded_media/${here.name}/covers")) + sys.thumbs.map { File(shared, "RetroArch/thumbnails/$it/Named_Boxarts") } + g.file.parentFile!!
        return folders.flatMap { d -> listOf(g.stem, thumbName(g.stem), "${g.stem}-image", "${g.stem}-boxart").distinct().flatMap { n -> listOf("png", "jpg", "jpeg", "webp").map { File(d, "$n.$it") } } }
            .filter { it.isFile }.distinct().map { ArtChoice(it.path, ArtSource.LOCAL.title) }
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
        private const val MAX = 900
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
