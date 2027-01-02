package com.simu.app

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Environment
import android.util.AtomicFile
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.util.UUID

fun AtomicFile.save(text: String) {
    val out = startWrite()
    try { out.write(text.encodeToByteArray()); finishWrite(out) } catch (e: Exception) { failWrite(out); throw e }
}
/** Puts the finished file in place of the old one in one step. */
fun File.replace(to: File) { java.nio.file.Files.move(toPath(), to.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING) }
fun AtomicFile.text(): String? = runCatching { readFully().decodeToString() }.getOrNull()

/** Small text settings in one JSON file. */
class Settings(file: File) {
    private val file = AtomicFile(file)
    private val _all = MutableStateFlow(this.file.text()?.let { t -> runCatching { JSONObject(t).strings() }.getOrNull() }.orEmpty())
    val all: StateFlow<Map<String, String>> = _all
    operator fun get(key: String) = _all.value[key].orEmpty()
    /** Blank forgets it. */
    @Synchronized operator fun set(key: String, value: String) {
        _all.update { if (value.isEmpty()) it - key else it + (key to value) }
        try { file.save(JSONObject(_all.value).toString()) } catch (e: Exception) { Log.w("Settings", e) }
    }
    fun on(key: String, default: Boolean = false) = get(key).let { if (it.isEmpty()) default else it == "1" }
}

data class Library(val games: List<Game> = emptyList(), val scanning: Boolean = false, val error: String? = null) {
    val bySystem = games.groupBy { it.system }
    val byId by lazy { games.associateBy { it.id } }
}

/** A short message. With a title it is about a trophy. */
data class Notice(val text: String, val title: String = "")

/** The person's games, settings and history on this device. */
class Store(private val ctx: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val settings = Settings(File(ctx.filesDir, "settings.json"))
    /** Keys and passwords: never part of Android's backups. */
    val secrets = Settings(File(ctx.noBackupFilesDir, "secrets.json"))
    val device: String = secrets["device"].ifEmpty { UUID.randomUUID().toString().take(8).also { secrets["device"] = it } }

    private val libraryFile = AtomicFile(File(ctx.filesDir, "library.json"))
    private val _library = MutableStateFlow(Library(libraryFile.text()?.let { runCatching { Scanner.fromJson(it) }.getOrNull() }.orEmpty()))
    val library: StateFlow<Library> = _library

    private var statsFile = statsOf(settings["owner"])
    private val _stats = MutableStateFlow(read(statsFile))
    val stats: StateFlow<Stats> = _stats

    val elsewhere = MutableStateFlow(0)
    val profile: StateFlow<Profile> = combine(_stats, elsewhere, ::buildProfile).stateIn(scope, SharingStarted.Eagerly, buildProfile(_stats.value))
    fun ownXp() = buildProfile(_stats.value).xp

    /** Shown for a moment at the bottom of the screen. */
    val notice = MutableStateFlow<Notice?>(null)
    fun say(text: String) { notice.value = Notice(text) }

    private fun statsOf(owner: String) = AtomicFile(File(ctx.filesDir, if (owner.isEmpty()) "stats.json" else "stats-$owner.json"))
    private fun read(f: AtomicFile) = f.text()?.let { t -> runCatching { Stats.fromJson(t) }.onFailure { Log.w("Store", it) }.getOrNull() } ?: Stats()

    /** Hears about awards earned here just now; not about those that came with the history of another device. */
    var onAwards: (List<Award>) -> Unit = {}
    var onScan: (List<Game>) -> Unit = {}
    /** A game began or ended. */
    var onSession: () -> Unit = {}
    /** What was played, and for how many seconds. */
    var onPlayed: (String, Long) -> Unit = { _, _ -> }

    @Synchronized fun change(quiet: Boolean = false, op: (Stats) -> Stats) {
        val before = _stats.value
        val now = op(before)
        if (now == before) return
        _stats.value = now
        if (!quiet) {
            val had = buildProfile(before).awards.filter { it.earned }.map { it.id }.toSet()
            buildProfile(now).awards.filter { it.earned && it.id !in had }.let { if (it.isNotEmpty()) onAwards(it) }
        }
        try { statsFile.save(now.toJson()) } catch (e: Exception) { Log.w("Store", e) }
    }
    fun merge(o: Stats) = change(quiet = true) { it.merge(o) }

    /** History belongs to a person. The first account takes what was played before signing in; another account gets a file of its own. */
    @Synchronized fun takeOwner(handle: String) {
        val before = settings["owner"]
        if (before == handle) return
        val carry = if (before.isEmpty()) _stats.value else Stats()
        settings["owner"] = handle
        statsFile = statsOf(handle)
        _stats.value = read(statsFile).merge(carry)
        statsFile.save(_stats.value.toJson())
    }

    val root get() = settings["root"].takeIf { it.isNotEmpty() }?.let(::File)

    /** Folder name → system id, where the person decided differently than the name suggests. */
    fun assigned(): Map<String, String> = settings.all.value.filterKeys { it.startsWith(FOLDER) }.entries.associate { it.key.removePrefix(FOLDER) to it.value.trim() }

    private val turn = kotlinx.coroutines.sync.Mutex()
    /** A scan that hasn't begun, and what to do after it. */
    private var next: Pair<Job, MutableList<() -> Unit>>? = null

    /** Looks for games. While a scan is running, another one follows it: files may have changed behind the first one. */
    @Synchronized fun rescan(then: () -> Unit = {}): Job? {
        if (root == null) return null
        next?.let { (job, all) -> all += then; return job }
        val all = arrayListOf(then)
        _library.update { it.copy(scanning = true, error = null) }
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) { turn.withLock { begin(); scan(all) } }
        next = job to all
        job.start()
        return job
    }
    @Synchronized private fun begin() { next = null }

    private fun scan(then: List<() -> Unit>) {
        val root = root
        _library.update { it.copy(scanning = root != null, error = null) }
        if (root == null) return
        try {
            if (!root.canRead() || root.listFiles() == null) {
                // An SD card that is out must not empty the list.
                _library.update { it.copy(scanning = false, error = "Can't read ${root.path}. Is the SD card in, and may Simu use your files?") }
                return
            }
            Scanner.addFolders(root, assigned())
            val games = Scanner.scan(root, assigned())
            libraryFile.save(Scanner.toJson(games))
            _library.value = Library(games)
            runCatching { onScan(games) }.onFailure { Log.w("Store", it) }
            then.forEach { it() }
        } catch (e: Exception) {
            Log.w("Store", e)
            _library.update { it.copy(scanning = false, error = "Couldn't read the games folder.") }
        }
    }

    companion object { const val FOLDER = "folder:" }
}

/** The emulators need a real path, so Simu has to be allowed to use one too. */
fun hasFiles(ctx: Context) = (ctx.applicationContext as App).filesAllowed()
private fun mayUseFiles(ctx: Context) = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
else ctx.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED

open class App : Application() {
    lateinit var store: Store
    lateinit var ra: RetroAchievements
    lateinit var diamonds: Diamonds
    lateinit var art: ArtStore
    lateinit var buttons: ButtonSetups
    lateinit var emulators: Emulators
    lateinit var drive: DriveSync
    lateinit var account: AccountStore
    lateinit var social: Social
    lateinit var playing: NowPlaying
    lateinit var posts: Posts
    lateinit var pictures: Pictures
    lateinit var shots: Screenshots
    lateinit var photos: PhotoCopies
    lateinit var videos: Videos
    lateinit var wins: Wins
    lateinit var updater: Updater
    lateinit var music: Music
    lateinit var sounds: Sounds
    lateinit var songs: Songs
    lateinit var batteries: Batteries
    lateinit var net: Online
    lateinit var converter: Converter
    lateinit var psp: PspSaves
    lateinit var cards: Cards
    lateinit var cardBackup: CardBackup
    lateinit var backups: Backups
    val accountsReady get() = BuildConfig.GOOGLE_CLIENT.isNotEmpty() && BuildConfig.OWN_KEY.isNotEmpty()

    /** Tests replace these. */
    open val http: Http = Http()
    open val boots = true
    open fun backupPlace(u: android.net.Uri): BackupPlace = CardBackup.Document(this, u)
    open fun filesAllowed() = mayUseFiles(this)
    open fun checksum(g: Game): String? = Checksums.ask(this, g.path, Systems[g.system]!!.ra)
    open fun download(url: String): InputStream = http.open(url)
    open fun projects() = Firebase(BuildConfig.ACCOUNTS_PROJECT, BuildConfig.ACCOUNTS_KEY) to Firebase(BuildConfig.OWN_PROJECT, BuildConfig.OWN_KEY)
    lateinit var reviews: Reviews; private set
    lateinit var alerts: Alerts
    val drafts by lazy { Drafts(File(noBackupFilesDir, "drafts.json"), store.scope) }
    val covers by lazy { ListenCovers(File(cacheDir, "covers.json"), http) }
    open fun courier(): Courier = Push.also { it.begin(this) }
    open fun site() = "https://sinkme.app"
    open fun pictureServer() = Pictures.SERVER
    /** Sink first: it also knows whose account was deleted. */
    open fun sinkApps() = listOf(SinkApp("sink", "Sink", Firebase("sink-40cb8", "")), SinkApp("pod", "Pod-Sink", Firebase("pod-sink", "")))

    /** RetroArch has a process of its own, and there Simu only draws its menu; another one works out checksums. Two of everything would write the same files. */
    private fun elsewhere() = runCatching { File("/proc/self/cmdline").readText().trimEnd('\u0000').let { it.endsWith(Emulators.PROCESS) || it.endsWith(Checksums.PROCESS) } }.getOrDefault(false)

    override fun onCreate() {
        super.onCreate()
        if (elsewhere()) return
        Genres.source = { assets.open("genres.txt.gz") }
        store = Store(this)
        ra = RetroAchievements(this, store, http, ::checksum)
        diamonds = Diamonds(this, store)
        ra.onRead = { diamonds.read(it); wins.told(it.recent) }
        art = ArtStore(this, store, ra, http) { emulators.apps.value }
        buttons = ButtonSetups(this)
        emulators = Emulators(this, store, RetroFiles(this, store, ::download), buttons)
        psp = PspSaves(this, store, emulators.retro)
        videos = Videos(this, store, RetroFiles.videos(), emulators::busy)
        cards = Cards(this, store, emulators.retro, emulators::busy)
        cardBackup = CardBackup(this, store, cards, ::backupPlace)
        drive = DriveSync(this, store, http)
        backups = Backups(this, cards, SavePlaces(store, emulators.retro, cards), emulators::busy)
        val (a, o) = projects()
        account = AccountStore(this, store, a, o)
        social = Social(this, account, a, sinkApps() + SinkApp("simu", "Simu", o), { http.text("${Reviews.SERVER}?game=$it") })
        alerts = Alerts(this, store, account, social, AlertServer(site(), http, Alerts.token(account)), courier())
        social.wrote = alerts::hint
        store.scope.launch { account.state.map { it.me?.takeIf { m -> m.complete }?.handle }.distinctUntilChanged().drop(1).collect { alerts.sync() } }
        fun entry(id: String): Entry? = store.library.value.byId[id] ?: emulators.apps.value.firstOrNull { it.id == id }
        playing = NowPlaying(store, account, a, ::entry, alerts::hint)
        posts = Posts(this, store, account, o, a, alerts::hint)
        reviews = Reviews(this, store, account, social, posts, a, { e -> if (e is Game && Systems[e.system]!!.isArcade) ArtStore.arcadeTitle(this, e.stem)?.let(::titleOf) else art.nameOf(e) }, alerts::hint)
        pictures = Pictures(this, store, account, posts, http, pictureServer())
        photos = PhotoCopies(this, store, RetroFiles.screenshots())
        shots = Screenshots(store, RetroFiles.screenshots(), RetroFiles.videos(), photos::deleted, art::nameOf)
        wins = Wins(this, store, posts, pictures)
        emulators.onOutside = wins::outside
        diamonds.onNew = posts::diamond
        store.onPlayed = { id, seconds -> entry(id)?.let { posts.played(it, seconds); reviews.played(it, seconds) }; posts.sync() }
        store.onSession = { playing.sync(); if (store.settings["session"].isNotEmpty() && backups.saves.on) BackupJob.plan(this) }
        updater = Updater(this, ::download)
        music = Music(this, store)
        songs = Songs(this)
        batteries = Batteries(this, store.scope)
        converter = Converter(this)
        sounds = Sounds(this, store.settings)
        store.onAwards = { got ->
            posts.won(got)
            posts.sync()
            sounds.play(Sound.TROPHY)
            store.notice.value = Notice(got.joinToString { it.title } + " · ${got.sumOf { it.xp }} XP", if (got.size == 1) "Trophy unlocked" else "Trophies unlocked")
        }
        store.onScan = { converted(it); lists() }
        net = Online(this) { updater.check(); playing.sync(); share(online = true); store.scope.launch { ra.sendLate() } }
        store.scope.launch { ra.remark() }
    }

    /** New games get their achievement lists by themselves, while no game runs. */
    fun lists() { if (store.settings.on("ra.auto", true)) ra.auto(store.library.value.games, net.metered) { store.settings["session"].isNotEmpty() } }

    /** A playlist or converted file takes the place of a game: its favorite mark, artwork, song and emulator go along. Play time stays with the old file. */
    fun inherit(from: Game, to: Game) {
        val now = System.currentTimeMillis()
        store.change(quiet = true) { s -> if (s.fav(from.id) && !s.fav(to.id)) s.toggleFav(from.id, now).toggleFav(to.id, now) else s }
        store.settings["core:${from.id}"].let { if (it.isNotEmpty()) store.settings["core:${to.id}"] = it }
        art.copy(from, to)
        songs.copy(from, to)
        buttons.copy(from.id, to.id)
    }

    /** Games that were converted to CHD somewhere else, such as on a PC: what belonged to the old file goes along, once. */
    private fun converted(games: List<Game>) {
        val seen = File(filesDir, "converted.txt")
        val known = runCatching { seen.readLines().toHashSet() }.getOrDefault(HashSet())
        val new = games.filter { it.file.extension.equals("chd", true) && it.id !in known }
        for (g in new) if (Kind.entries.none { art.art(g, it) != null }) {
            val from = Chd.SOURCES.map { x -> Game(g.system, g.path.dropLast(3) + x, g.rel.dropLast(3) + x) }
            from.firstOrNull { o -> store.stats.value.fav(o.id) || store.settings["core:${o.id}"].isNotEmpty() || songs.of(o) != null || buttons.has(o.id) || Kind.entries.any { art.art(o, it) != null } }?.let { inherit(it, g) }
        }
        if (new.isNotEmpty()) seen.appendText(new.joinToString("") { it.id + "\n" })
    }

    /** Sends what waits: first the pictures, then the posts, and last it deletes pictures whose posts are gone. Everything was written down before, with its own time. */
    fun share(online: Boolean = false): Job = store.scope.launch {
        // The last achievement's picture is written while RetroArch goes away.
        withTimeoutOrNull(3000) { while (emulators.leaving()) delay(100) }
        account.look()
        wins.collect()
        pictures.send(online)
        posts.sync().join()
        reviews.sync().join()
        alerts.sync().join()
        pictures.clean()
        waits()?.let { Later.plan(this@App, it) }
    }
    /** When something has to be tried again, or null. */
    fun waits(): Long? = listOfNotNull(pictures.waits(), posts.due(), reviews.due(), alerts.due()).minOrNull()

    private var refreshed = 0L

    /** Simu went off screen: the moment to put in an update without getting in anyone's way. Not while a game runs or files are moving. */
    fun left() {
        if (store.settings["session"].isEmpty() && emulators.running() == null && emulators.retro.work.value == null && (ra.work.value == null || ra.quiet) && converter.state.value == null && FtpService.address.value == null && !drive.state.value.busy && store.settings.on("update.auto", true)) updater.installQuietly()
    }

    /** Coming back to Simu, from a game or anything else. */
    fun resumed() {
        updater.check()
        if (emulators.running() != null) return      // its game goes on
        emulators.retro.adopt()
        val played = emulators.ended()
        store.scope.launch { if (hasFiles(this@App)) { photos.run(); cards.played(); videos.finish(); if (!backups.saves.on) cardBackup.run(); if (backups.run()) BackupJob.plan(this@App) else BackupJob.stop(this@App) } }
        val now = System.currentTimeMillis()
        if (!played && now - refreshed < 10 * 60_000) return
        refreshed = now
        // Android games need no folder.
        if (store.root == null) art.fetchMissing() else store.rescan { art.fetchMissing() }
        store.scope.launch {
            share().join()
            ra.sendLate()
            ra.refresh()
            account.sync()
            share().join()
            drive.sync()
        }
    }
}
