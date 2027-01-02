package com.simu.app

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.util.Log
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SaveAs
import androidx.compose.material.icons.filled.Warning
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The backups of saves and of save states, and when they are written. */
class Backups(private val app: App, private val cards: Cards, val places: SavePlaces, private val busy: () -> Boolean) {
    private val home = SaveBackup.home()
    val saves = SaveBackup(app, app.store.settings, SaveBackup.SAVES, SaveHistory(java.io.File(home, "saves"), 8, places::saves, places::place, places::full), busy, app::backupPlace)
    val states = SaveBackup(app, app.store.settings, SaveBackup.STATES, SaveHistory(java.io.File(home, "states"), 2, places::states, places::place), busy, app::backupPlace)
    val both = listOf(saves, states)
    private val lock = Any()

    /** What has to be done now: after a game, when Simu starts, and from time to time while a game runs. Answers whether it has to be tried again. */
    fun run(): Boolean = synchronized(lock) {
        val playing = busy(); val dear = app.net.metered
        if (!saves.on && !states.on && both.all { it.others.value.isEmpty() }) return false
        // During a game and on mobile data the new version is only kept on the device: that is what saves the day when a game spoils its save.
        if (playing && dear) { if (saves.on) saves.history.keep(hurry = true); return true }
        var good = true
        if (saves.on) { if (!playing) adopt(); good = saves.run(hurry = playing) || saves.state.value.lost }
        if (!playing) {
            // States are big: only where data costs nothing.
            if (states.on) { if (dear) { states.history.keep(); good = false } else good = (states.run() || states.state.value.lost) && good }
            saves.look(pause = if (dear) 30 * 60_000 else 5 * 60_000); if (!dear) states.look()
        }
        playing || !good
    }

    /** The older copies of memory cards from before this backup come along, once. */
    private fun adopt() {
        if (app.store.settings.on(CARDS_IN)) return
        saves.history.keep()
        for (s in Cards.SYSTEMS) for (shelf in java.io.File(cards.older, s).listFiles().orEmpty()) {
            val rel = shelf.name.replace('~', '/')
            val key = "${if (s == "psx") SavePlaces.SAVES else SavePlaces.CARDS}/$rel"
            for (c in shelf.listFiles().orEmpty().filter { it.name.endsWith(".gz") && !it.name.startsWith(".") }.sortedByDescending { it.name })
                runCatching { saves.history.add(key, rel.substringAfterLast('/').substringBeforeLast('.'), s, c.lastModified()) { java.util.zip.GZIPInputStream(c.inputStream()) } }.onFailure { Log.w("Backups", it) }
        }
        app.store.settings[CARDS_IN] = "1"
    }
    private companion object { const val CARDS_IN = "backup.cards.in" }
}

/** Android wakes this while a game runs, or later when something couldn't be written. It holds the process up, which otherwise sleeps behind the game. */
class BackupJob : JobService() {
    private var work: Job? = null
    override fun onStartJob(p: JobParameters): Boolean {
        val app = application as App
        work = app.store.scope.launch { val again = runCatching { hasFiles(app) && app.backups.run() }.getOrDefault(true); jobFinished(p, false); if (again) plan(app) }
        return true
    }
    override fun onStopJob(p: JobParameters): Boolean { work?.cancel(); return true }
    companion object {
        private const val ID = 8
        fun plan(ctx: Context) { runCatching {
            ctx.getSystemService(JobScheduler::class.java).schedule(JobInfo.Builder(ID, ComponentName(ctx, BackupJob::class.java)).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setRequiresBatteryNotLow(true).setMinimumLatency(15 * 60_000).build())
        }.onFailure { Log.w("BackupJob", it) } }
        fun stop(ctx: Context) { runCatching { ctx.getSystemService(JobScheduler::class.java).cancel(ID) } }
    }
}

private fun MainActivity.off(op: () -> String?) { app.store.scope.launch { runCatching(op).getOrElse { it.message ?: "That didn't work." }?.let { why -> ui { nav.ask = Choose("That didn't work", why, Icons.Default.Warning, listOf(Item("OK") {})) } } } }
private fun consoleOf(id: String) = Systems[id]?.name ?: "Other saves"

@Composable fun BackupView(a: MainActivity, p: ListPage) {
    val app = a.app; val b = app.backups
    val settings by app.store.settings.all.collectAsStateWithLifecycle()
    val s by b.saves.state.collectAsStateWithLifecycle(); val t by b.states.state.collectAsStateWithLifecycle()
    val others by b.saves.others.collectAsStateWithLifecycle(); val others2 by b.states.others.collectAsStateWithLifecycle()
    val sizes by produceState<List<Pair<Int, Long>>?>(null, s, t) { value = withContext(Dispatchers.IO) { listOf(b.places.saves(), b.places.states()).map { l -> l.size to l.sumOf { x -> x.files.sumOf { it.second.length() } } } } }
    fun items(x: SaveBackup, st: SaveBackup.State, n: Int, title: String, text: String): List<Item> = listOf(
        Item(title, if (!x.on) "$text${sizes?.get(n)?.takeIf { it.first > 0 }?.let { "\nOn this device: ${plural(it.first, "save").let { w -> if (n == 1) w.replace("save", "state") else w }}, ${size(it.second)}" }.orEmpty()}" else if (st.busy) "Writing" else (st.problem?.let { "$it\n" }.orEmpty() + if (x.at > 0) "Written and checked ${moment(x.at)}" else "Not written yet"),
            if (!x.on) "Off" else if (st.problem != null) "!" else if (st.busy) "…" else "On") {
            a.nav.ask = Choose(title, if (!x.on) "Android asks twice where to put a file. Choose Google Drive, or any other place, and press Save both times. Simu then writes them in turns after every game, so that one of them is always whole."
                else (if (x.drive) "Google Drive sends the files on when you are online. Simu can't see when that is done: the Drive app shows it." else "These files aren't in Google Drive, so they are only as safe as the place they are in.") + if (x.count < 2) "\nOnly one file was chosen. With a second one a write that breaks off can't hurt." else "",
                Icons.Default.SaveAs, listOfNotNull(
                    if (x.on) Item("Write it now") { app.store.scope.launch { x.run(always = true) } } else null,
                    if (x.count == 1) Item("Choose the second file") { a.makeBackup(x, 2, false) } else null,
                    Item(if (x.on) "Choose other places" else "Choose the places", if (x.on) "The files of before stay where they are" else "") { a.makeBackup(x, 1, true) },
                    if (x.on) Item("Turn off", "The files stay where they are") { x.forget() } else null,
                    Item("Cancel") {}))
        })
    val waiting = remember(others, others2, s, t) { b.both.sumOf { it.offers().size } }
    Listing(a, p, "Backup of your saves", "All games that run in Simu", buildList {
        addAll(items(b.saves, s, 0, "Saves", "Of all consoles, also memory cards. Written by itself after every game"))
        addAll(items(b.states, t, 1, "Save states", "They are big, so they have files of their own and wait for Wi-Fi"))
        add(head("Bring back"))
        add(Item("Saves and their versions", "All of them, one console or one game, each with its date", if (waiting > 0) "$waiting new" else "") { a.nav.open(ListPage("saves")) })
        add(Item("Use a backup that is there already", "From another device, or from this one before Simu was installed anew. Choose both files (A and B) at once") { a.openBackups() })
        for (o in (others + others2).distinctBy { it.id }) add(Item(o.device, "Its saves as of ${moment(o.at)}. When it has a newer one, Simu offers it before the game starts") {
            a.nav.ask = Choose(o.device, "Simu only reads the files of this device.", Icons.Default.SaveAs, listOf(Item("Look for news") { app.store.scope.launch { b.both.forEach { it.look(true) } } }, Item("Forget it here", "Its files stay, and so do all saves") { app.store.scope.launch { b.both.forEach { x -> x.others.value.firstOrNull { it.id == o.id }?.let(x::unlink) } } }, Item("Cancel") {}))
        })
        add(head("Good to know"))
        add(Item("What is in it", "Saves of RetroArch's cores, PSP, GameCube, PS1 and PS2 memory cards, and of the PPSSPP app where Android lets Simu see them. Several versions of each: a damaged save never replaces the only good one"))
        add(Item("What can't be reached", "NetherSX2's memory cards and the saves of Android games are in folders that Android closes to other apps. NetherSX2 can send out its cards itself"))
        if (app.cardBackup.on && !b.saves.on) add(Item("Your backup of memory cards", "“${app.cardBackup.name}” is still written. Once you turn on Saves above, they take its place. The file stays and can still be brought back"))
    })
}

private val SaveBackup.Offer.text get() = when (how) { Ahead.MISSING -> "only on ${from.device}"; Ahead.BOTH -> "changed here and on ${from.device}"; else -> "newer on ${from.device}" }

/** All saves known here or on another device, by console. */
@Composable fun SavesView(a: MainActivity, p: ListPage) {
    val b = a.app.backups; var again by remember { mutableIntStateOf(0) }
    val others by b.saves.others.collectAsStateWithLifecycle(); val others2 by b.states.others.collectAsStateWithLifecycle()
    val all by produceState<List<Triple<SaveBackup, Line, SaveBackup.Offer?>>?>(null, others, others2, again, a.nav.pages.size) { value = withContext(Dispatchers.IO) { b.both.flatMap { x ->
        x.history.keep(hurry = true); val o = x.offers().associateBy { it.line.key }
        (x.others.value.flatMap { it.lines.values } + x.history.lines().values).associateBy { it.key }.values.map { Triple(x, it, o[it.key]) }
    } } }
    fun bring(title: String, some: List<Triple<SaveBackup, Line, SaveBackup.Offer?>>): Item? {
        val easy = some.filter { it.third.let { o -> o != null && o.how != Ahead.BOTH } }; val hard = some.count { it.third?.how == Ahead.BOTH }
        if (easy.isEmpty()) return null
        return Item(title, "${plural(easy.size, "save")} that ${if (easy.size == 1) "is" else "are"} missing or older here" + if (hard > 0) ". $hard changed on both devices: choose those one by one" else "") {
            a.nav.ask = Choose("Bring back ${plural(easy.size, "save")}?", "What is replaced is kept as an older version.", Icons.Default.SaveAs, listOf(Item("Cancel") {}, Item("Bring back") { a.off {
                val bad = easy.mapNotNull { (x, _, o) -> x.restore(o!!.from, o.line, o.line.now)?.let { w -> "${o.line.title}: $w" } }
                a.ui { again++ }
                if (bad.isEmpty()) { a.app.store.say("${plural(easy.size, "save")} brought back"); null } else "${easy.size - bad.size} of ${easy.size} came back.\n" + bad.take(5).joinToString("\n")
            } }))
        }
    }
    Listing(a, p, "Saves and their versions", "", all?.let { l -> buildList {
        if (l.isEmpty()) add(Item("No saves yet", "They show up here after the first game, or when you use a backup that is there already"))
        bring("Bring back everything", l)?.let(::add)
        for ((id, some) in l.groupBy { it.second.system }.toSortedMap(compareBy { consoleOf(it) })) {
            add(head(consoleOf(id)))
            if (l.any { it.second.system != id }) bring("Everything of ${consoleOf(id)}", some)?.let(::add)
            some.sortedWith(compareBy({ it.third == null }, { it.second.title.lowercase() })).forEach { (x, line, o) ->
                add(Item(line.title, listOfNotNull(if (x === b.states) "Save state ${line.key.substringAfterLast(".state")}".trim() else null, o?.text, x.history.lines()[line.key]?.let { "here ${moment(it.now.at)}" }).joinToString(" · "), if (o != null) "New" else "") { a.nav.open(ListPage("save:${line.key}")) })
            }
        }
    } } ?: listOf(Item("Looking at your saves")))
}

/** The versions of one save, of this device and of others. */
@Composable fun SaveView(a: MainActivity, p: ListPage) {
    val key = p.id.removePrefix("save:"); val b = a.app.backups; val x = if (key.startsWith("${SavePlaces.STATES}/")) b.states else b.saves
    var again by remember { mutableIntStateOf(0) }
    val others by x.others.collectAsStateWithLifecycle()
    val here = remember(again, others) { x.history.lines()[key] }
    val title = here?.title ?: others.firstNotNullOfOrNull { it.lines[key] }?.title ?: key
    fun version(from: SaveBackup.Other?, l: Line, v: Version): Item {
        val now = from == null && v == l.now && b.places.place(key)?.exists() == true
        return Item(moment(v.at), (if (v.full) "" else "Empty. ") + if (now) "The save of now" else "", size(v.size).let { if (v.size < 1_000_000) "${(v.size + 1023) / 1024} KB" else it }) {
            if (!now) a.nav.ask = Choose("Go on from this version?", "$title, ${moment(v.at)}${from?.let { ", from ${it.device}" }.orEmpty()}.\n" + (here?.let { "The one that is here now, ${moment(it.now.at)}, is kept as an older version." } ?: "There is none on this device."), Icons.Default.SaveAs,
                listOf(Item("Cancel") {}, Item("Use this version") { a.off { x.restore(from, l, v).also { if (it == null) { a.app.store.say("Done. The next game goes on from there"); a.ui { again++ } } } } }))
        }
    }
    Listing(a, p, title, consoleOf(here?.system ?: others.firstNotNullOfOrNull { it.lines[key] }?.system.orEmpty()), buildList {
        if (here != null) { add(head("This device")); here.versions.forEach { add(version(null, here, it)) } }
        for (o in others) o.lines[key]?.let { l -> add(head(o.device)); l.versions.forEach { add(version(o, l, it)) } }
    })
}

/** Before a game: another device went on with one of its saves. One question for each, and never a word when there is nothing new. */
fun newerSaves(a: MainActivity, g: Game, then: () -> Unit) {
    val x = a.app.backups.saves
    if (x.others.value.isEmpty()) return then()
    a.app.store.scope.launch {
        val found = runCatching { x.history.keep(); val o = x.offers(); val mine = a.app.backups.places.of(g, o.map { it.line }).map { it.key }.toSet(); o.filter { it.line.key in mine } }.onFailure { Log.w("Backups", it) }.getOrDefault(emptyList())
        a.ui { ask(a, g, x, found, then) }
    }
}
private fun ask(a: MainActivity, g: Game, x: SaveBackup, left: List<SaveBackup.Offer>, then: () -> Unit) {
    val o = left.firstOrNull() ?: return then()
    val here = x.history.lines()[o.line.key]
    fun next() = ask(a, g, x, left.drop(1), then)
    val both = o.how == Ahead.BOTH
    a.nav.ask = Choose(if (both) "Played on two devices" else if (here == null) "A save from ${o.from.device}" else "A newer save from ${o.from.device}", (if (o.line.title != g.stem) "${o.line.title}\n" else "") + "${o.from.device}: ${moment(o.line.now.at)}\nThis device: ${here?.let { moment(it.now.at) } ?: "no save"}\n" + (if (both) "Both went on since they were last the same. Which one do you want to play? " else "") + if (here != null) "The other one is kept as an older version." else "", Icons.Default.SaveAs, listOf(
        Item("Play the one from ${o.from.device}") { a.app.store.scope.launch { val why = x.restore(o.from, o.line, o.line.now); a.ui { if (why == null) next() else a.nav.ask = Choose("That didn't work", "$why\nThe save on this device is as it was.", Icons.Default.Warning, listOf(Item("Play anyway") { next() }, Item("Don't play now") {})) } } },
        Item(if (here == null) "Play without it" else "Play the one that is here") { a.app.store.scope.launch { x.decline(o.line); a.ui(::next) } },
        Item("Don't play now") {}))
}
