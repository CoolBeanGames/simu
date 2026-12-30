package com.simu.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.CancellationException

/** Games on several discs, and the playlists (.m3u) that stand for them. */
object Discs {
    private val TAG = Regex("\\s*[(\\[]\\s*(?:disc|disk|cd)\\s*([0-9]+|[A-Z])(?:\\s*(?:of|/)\\s*\\d+)?\\s*[)\\]]", RegexOption.IGNORE_CASE)

    fun number(stem: String): String? = TAG.find(stem)?.groupValues?.get(1)?.uppercase()?.trimStart('0')?.ifEmpty { "0" }
    /** The name without its disc: "Final Fantasy VII (USA) (Disc 2)" → "Final Fantasy VII (USA)". */
    fun base(stem: String) = stem.replaceFirst(TAG, "").trim()

    /** All discs of this game in order, itself included. Each disc once: the copy most like g. */
    fun of(g: Game, games: List<Game>): List<Game> {
        if (number(g.stem) == null) return emptyList()
        val name = base(g.stem)
        return games.filter { it.system == g.system && it.file.extension.lowercase() != "m3u" && number(it.stem) != null && base(it.stem).equals(name, true) }
            .sortedBy { (if (it.file.parent == g.file.parent) 0 else 2) + if (it.file.extension.equals(g.file.extension, true)) 0 else 1 }
            .distinctBy { number(it.stem) }.sortedWith(compareBy({ number(it.stem)!!.toIntOrNull() ?: 0 }, { number(it.stem) }))
    }

    fun canList(g: Game) = "m3u" in Systems[g.system]!!.exts && number(g.stem) != null && g.file.extension.lowercase() != "m3u"

    /** Writes the playlist next to the discs, or in the system's folder when each disc has a folder of its own. The discs aren't touched. */
    fun write(discs: List<Game>): Game {
        val first = discs.first()
        val system = folder(first)
        val dir = discs.map { it.file.parentFile!! }.distinct().singleOrNull() ?: system
        val f = File(dir, "${base(first.stem)}.m3u")
        if (f.exists()) throw DiscError("“${f.name}” is already there.")
        val tmp = File(dir, ".${f.name}.part")
        try { tmp.writeText(discs.joinToString("") { it.file.relativeTo(dir).invariantSeparatorsPath + "\n" }); tmp.replace(f) } finally { tmp.delete() }
        return Game(first.system, f.path, f.relativeTo(system).invariantSeparatorsPath)
    }

    /**
     * Every file a game consists of: a playlist with its discs, a disc sheet with its tracks. Only what lies in the system's folder, whatever
     * a playlist names, and nothing that another game in the list needs too.
     */
    fun files(g: Game, games: List<Game>) = files(listOf(g), games)
    /** The same for several games that go together: what only they share goes too. */
    fun files(going: List<Game>, games: List<Game>): List<File> {
        fun all(f: File, seen: LinkedHashMap<String, File>) { if (seen.put(f.canonicalPath, f) == null) Scanner.parts(f).forEach { all(it, seen) } }
        fun of(x: Game) = LinkedHashMap<String, File>().also { all(x.file, it) }
        val mine = LinkedHashMap<String, File>()
        for (g in going) { val home = folder(g).canonicalPath + File.separator; mine += of(g).filter { (path, f) -> path.startsWith(home) && f.isFile } }
        val ids = going.mapTo(HashSet()) { it.id }; val systems = going.mapTo(HashSet()) { it.system }
        val others = games.filter { it.system in systems && it.id !in ids }.flatMapTo(HashSet()) { of(it).keys }
        return mine.filterKeys { it !in others }.values.toList()
    }

    /** The system's folder, which rel starts from. */
    fun folder(g: Game): File = (0..g.rel.count { it == '/' }).fold(g.file) { f, _ -> f.parentFile!! }
}

/** Something that takes a while. part: 0 to 1. */
data class Work(val title: String, val detail: String, val part: Float)

/** What a finished conversion left. files: the originals, still there. */
data class Converted(val count: Int, val saved: Long, val files: List<File>, val made: List<File>, val problems: List<String>, val stopped: Boolean)

fun size(bytes: Long) = if (bytes >= 1_000_000_000) "%.1f GB".format(bytes / 1e9) else "${maxOf(1, bytes / 1_000_000)} MB"

/** Converts games to CHD, one after the other, also while Simu isn't on screen. Originals are never deleted by this: the person decides afterwards. */
class Converter(private val app: App) {
    private val store get() = app.store
    val state = MutableStateFlow<Work?>(null)
    val done = MutableStateFlow<Converted?>(null)
    @Volatile private var stop = false

    private fun can(system: String, f: File) = "chd" in Systems[system]!!.exts && f.extension.lowercase() in Chd.SOURCES && f.extension.lowercase() in Systems[system]!!.exts && f.isFile

    /** The images behind some games: a playlist stands for its discs. */
    fun sources(games: List<Game>): List<Pair<Game, File>> = games.flatMap { g ->
        (if (g.file.extension.lowercase() == "m3u") Scanner.parts(g.file) else listOf(g.file)).filter { can(g.system, it) && !chd(it).exists() }.map { g to it }
    }.distinctBy { it.second.path }

    fun files(source: File) = (listOf(source) + Scanner.parts(source)).filter { it.isFile }.distinctBy { it.path }
    /** The names a disc sheet asks for that aren't there: then only the tiny sheet is left of the game. */
    fun missing(source: File): List<String> = if (!source.extension.equals("cue", true)) emptyList() else runCatching { Scanner.tracks(source).filter { !it.second.isFile }.map { it.first } }.getOrDefault(emptyList())
    private fun chd(f: File) = File(f.parentFile, "${f.nameWithoutExtension}.chd")

    fun start(games: List<Game>) {
        synchronized(this) { if (state.value != null) return; state.value = Work("Convert to CHD", "Getting ready", 0f) }
        stop = false
        runCatching { app.startForegroundService(Intent(app, WorkService::class.java)) }.onFailure { Log.w("Convert", it) }
        store.scope.launch {
            val made = ArrayList<File>(); val old = ArrayList<File>(); val problems = ArrayList<String>()
            try {
                val list = sources(games)
                val total = list.sumOf { (_, f) -> files(f).sumOf { it.length() } }.coerceAtLeast(1)
                var before = 0L
                list.forEachIndexed { n, (g, f) ->
                    if (stop) return@forEachIndexed
                    val size = files(f).sumOf { it.length() }
                    val tmp = File(f.parentFile, ".${f.nameWithoutExtension}.chd.part")
                    try {
                        tmp.delete()
                        if (f.parentFile!!.usableSpace.let { it in 1 until size + 50_000_000 }) throw DiscError("Not enough space for “${f.name}”: ${size(size)} has to be free.")
                        var shown = -1
                        Chd.convert(f, tmp, g.system, { p -> (p * 200).toInt().let { if (it != shown) { shown = it; state.value = Work("Convert to CHD", (if (list.size > 1) "${n + 1} of ${list.size} · " else "") + f.nameWithoutExtension + if (p > .5f) " · Checking" else "", (before + size * p) / total) } } }) { stop }
                        val out = chd(f)
                        if (out.exists()) throw DiscError("“${out.name}” is already there.")
                        if (!tmp.renameTo(out)) throw DiscError("“${out.name}” couldn't be saved.")
                        made += out; old += f
                        if (g.path == f.path) app.inherit(g, Game(g.system, out.path, out.relativeTo(Discs.folder(g)).invariantSeparatorsPath)) else relist(g.file, f, out)
                    } catch (_: CancellationException) {
                    } catch (e: Exception) {
                        Log.w("Convert", e)
                        problems += (e as? DiscError)?.message ?: "“${f.name}” couldn't be read or written."
                    } finally { tmp.delete() }
                    before += size
                }
                val gone = old.flatMap(::files).distinctBy { it.path }
                // A track that another sheet still needs stays out of the list of originals.
                val needed = gone.mapNotNull { it.parentFile }.distinct().flatMap { d -> d.listFiles().orEmpty().filter { s -> old.none { it.path == s.path } && s.extension.lowercase() in setOf("cue", "gdi", "ccd", "mds") }.flatMap(Scanner::parts) }.map { it.path.lowercase() }.toSet()
                val free = gone.filter { it.path.lowercase() !in needed }
                while (store.library.value.scanning) delay(100)
                store.rescan()?.join()
                done.value = Converted(made.size, gone.sumOf { it.length() } - made.sumOf { it.length() }, free, made, problems, stop)
            } catch (e: Exception) {
                Log.w("Convert", e)
                done.value = Converted(made.size, 0, emptyList(), made, problems + "The conversion ended early.", stop)
            } finally {
                state.value = null
            }
        }
    }

    fun cancel() { stop = true }

    /** Lets a playlist name the new file instead of the old one. */
    private fun relist(list: File, from: File, to: File) {
        val lines = list.readLines().map { l ->
            val name = l.trim().trimStart('\uFEFF')
            if (name.isEmpty() || name.startsWith("#") || File(list.parentFile, name.substringBefore('|').trim().replace('\\', '/')).normalize().path.lowercase() != from.normalize().path.lowercase()) l
            else to.relativeTo(list.parentFile!!).invariantSeparatorsPath + if ('|' in name) "|" + name.substringAfter('|') else ""
        }
        val tmp = File(list.parentFile, ".${list.name}.part")
        try { tmp.writeText(lines.joinToString("\n", postfix = "\n")); tmp.replace(list) } finally { tmp.delete() }
    }

    /** The person chose to delete the originals; every one of them has a checked CHD. */
    fun deleteOriginals(c: Converted) = store.scope.launch {
        if (c.made.any { it.length() == 0L }) { store.say("A converted file is missing, so the originals were kept."); return@launch }
        val left = c.files.count { !it.delete() }
        store.say(if (left == 0) "Originals deleted" else "${plural(left, "file")} couldn't be deleted.")
        store.rescan()
    }
}

/** Keeps Android from stopping a conversion when Simu isn't on screen. */
class WorkService : Service() {
    private val scope = CoroutineScope(Dispatchers.Main)
    private var wake: PowerManager.WakeLock? = null
    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        val work = (application as App).converter
        val m = getSystemService(NotificationManager::class.java)
        m.createNotificationChannel(NotificationChannel("work", "Converting games", NotificationManager.IMPORTANCE_LOW))
        fun note(w: Work?) = Notification.Builder(this, "work").setSmallIcon(R.drawable.ic_fg).setContentTitle("Converting to CHD").setContentText(w?.detail).setOngoing(true).setOnlyAlertOnce(true)
            .setProgress(100, ((w?.part ?: 0f) * 100).toInt(), false).setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)).build()
        startForeground(2, note(work.state.value))
        if (wake != null) return START_NOT_STICKY
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "simu:convert").apply { acquire(6 * 3_600_000L) }
        scope.launch {
            while (true) { val w = work.state.value ?: break; m.notify(2, note(w)); delay(1000) }
            stopSelf()
        }
        return START_NOT_STICKY
    }

    /** Android 15 ends this kind of service after 6 hours. */
    override fun onTimeout(startId: Int, fgsType: Int) { (application as App).converter.cancel(); stopSelf() }
    override fun onDestroy() { scope.cancel(); wake?.takeIf { it.isHeld }?.release(); wake = null }
}
