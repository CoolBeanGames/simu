package com.simu.app

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Process
import android.provider.DocumentsContract
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class AndroidApp(val pkg: String, val activity: String, val label: String, val isGame: Boolean) : Entry {
    override val title get() = label
    override val id get() = "android/$pkg"
}

/** An emulator of its own, beside the RetroArch inside Simu. id is saved in people's settings: never change it. first: better than the cores, so it is the default where it's installed. */
class Standalone(val id: String, val title: String, val system: String, val site: String, val about: String, val pkgs: List<String>, val first: Boolean)

/** What launching came to: null worked, otherwise what to tell the person. */
class Emulators(private val ctx: Context, private val store: Store, val retro: RetroFiles, private val buttons: ButtonSetups) {
    private val pm = ctx.packageManager
    /** The cores RetroArch has here. Others are downloaded when a game first needs them. */
    val cores: StateFlow<Set<String>> get() = retro.cores
    private val _apps = MutableStateFlow<List<AndroidApp>>(emptyList())
    val apps: StateFlow<List<AndroidApp>> = _apps
    /** A game in another app is over: from when to when. What was earned there, Simu can only ask RetroAchievements. */
    var onOutside: (Long, Long) -> Unit = { _, _ -> }

    private fun installed(pkg: String) = runCatching { pm.getApplicationInfo(pkg, 0).enabled }.getOrDefault(false)
    /** The installed package, or null. */
    fun find(s: Standalone): String? = s.pkgs.firstOrNull(::installed)

    fun refresh() {
        retro.look()
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        _apps.value = pm.queryIntentActivities(i, 0).map { it.activityInfo }.filter { it.packageName != ctx.packageName }.distinctBy { it.packageName }.map { a ->
            @Suppress("DEPRECATION") val game = a.applicationInfo.category == ApplicationInfo.CATEGORY_GAME || a.applicationInfo.flags and ApplicationInfo.FLAG_IS_GAME != 0
            AndroidApp(a.packageName, a.name, a.loadLabel(pm).toString(), game)
        }.sortedBy { it.label.lowercase() }
    }

    fun icon(pkg: String): Drawable? = runCatching { pm.getApplicationIcon(pkg) }.getOrNull()

    /** The id of a standalone emulator or a core name: chosen for the game, else for the system, else the best one installed. */
    fun chosen(g: Game): String = store.settings["core:${g.id}"].ifEmpty { chosen(Systems[g.system]!!) }
    fun chosen(s: GameSystem): String = store.settings["core:${s.id}"].ifEmpty {
        ALONE.firstOrNull { it.system == s.id && it.first && find(it) != null }?.id ?: s.cores.firstOrNull { it in cores.value } ?: s.cores.first()
    }
    fun options(s: GameSystem) = ALONE.filter { it.system == s.id }.let { a -> a.filter { it.first }.map { it.id } + s.cores + a.filter { !it.first }.map { it.id } }

    fun intent(g: Game): Result<Intent> = runCatching {
        if (!g.file.exists()) error("This file isn't there any more. Rescan your games in Settings.")
        val with = chosen(g)
        if (with == NETHERSX2.id) {
            val pkg = find(NETHERSX2) ?: error("NetherSX2 isn't installed. Press Start on PlayStation 2 and open Emulator to get it.")
            // It knows no playlists or cue sheets: the first disc, or the track itself.
            var f = g.file
            while (f.extension.lowercase() in setOf("m3u", "cue")) f = Scanner.parts(f).firstOrNull { it.isFile } ?: error("The disc this file names is missing.")
            netherIntent(pkg, f.path, folder(g)) ?: error("NetherSX2 can only open games on this device's storage or its SD card.")
        } else if (with == PPSSPP.id) {
            val pkg = find(PPSSPP) ?: error("PPSSPP isn't installed. Get it from ppsspp.org or Google Play.")
            val uri = GameProvider.uri(ctx, g)
            Intent(Intent.ACTION_VIEW).setClassName(pkg, "org.ppsspp.ppsspp.PpssppActivity").setDataAndType(uri, "application/octet-stream").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } else {
            if (retro.abi == null) error("RetroArch needs a 64-bit device.")
            if (g.system == "gc" && isWii(g.file)) error("This is a Wii disc. Simu plays GameCube games only.")
            Ps2.problem(with)?.let { error(it) }
            val rom = if (with == Ps2.CORE) Ps2.disc(g.file, File(ctx.filesDir, "ps2")).path else g.path
            retro.intent(rom, with, g.title, system = g.system).putExtra(RetroLink.BUTTONS, arrayOf(buttons.file(g.id).path, buttons.file(buttons.console(g.system)).path, buttons.namesFile(with, g.system).path))
        }
    }.map { if (inside(it)) it else it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK) }

    private fun inside(i: Intent) = i.component?.packageName == ctx.packageName

    /** The core that has to be downloaded before this game can start, or whose own files are missing. */
    fun missing(g: Game): String? = chosen(g).takeIf { c -> ALONE.none { it.id == c } && (!retro.core(c).exists() || retro.lacksFiles(c)) }

    /** RetroArch is still open: the game in it, blank for its settings, or null. */
    fun running(): String? {
        val mark = RetroLink.running(ctx)
        if (!mark.exists()) return null
        if (alive()) return mark.readText()
        val name = mark.readText()
        mark.delete()
        store.say("${name.ifEmpty { "RetroArch" }} stopped unexpectedly. RetroArch/logs on this device says more; another core may work better.")
        return null
    }
    private fun alive() = ctx.getSystemService(ActivityManager::class.java).runningAppProcesses.orEmpty().any { it.processName.endsWith(PROCESS) }
    /** RetroArch has closed its window, but its process is still going away. It must not get the next game. */
    /** A game can still write its saves. */
    fun busy() = alive()
    fun leaving() = alive() && !RetroLink.running(ctx).exists()
    /** Waits for that. It has saved already, so one that hangs is ended. */
    suspend fun gone() {
        withTimeoutOrNull(3000) { while (leaving()) delay(50) } ?: ctx.getSystemService(ActivityManager::class.java).runningAppProcesses.orEmpty().filter { it.processName.endsWith(PROCESS) }.forEach { Process.killProcess(it.pid) }
    }
    fun back(from: Context, close: Boolean = false) {
        from.startActivity(Intent(ctx, RetroActivity::class.java).apply { if (close) action = RetroLink.CLOSE })
    }
    /** RetroArch without a game: way leads to a page of its settings, blank is its main menu. */
    fun openRetroArch(from: Context, way: String = "") {
        if (running() != null) return back(from)
        if (leaving()) { store.scope.launch(Dispatchers.Main) { gone(); openRetroArch(from, way) }; return }
        if (retro.abi == null) return store.say("RetroArch needs a 64-bit device.")
        runCatching { from.startActivity(retro.intent(null, null, "", way)) }.onFailure { store.say("RetroArch couldn't be opened.") }
    }

    fun launch(from: Context, g: Game, cards: Cards.Slots? = null): String? {
        val i = intent(g).getOrElse { return it.message }
        if (cards != null) i.putExtra(RetroLink.CARDS, cards.list)
        return start(from, i, g.id)
    }

    fun launch(from: Context, a: AndroidApp): String? =
        start(from, Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(ComponentName(a.pkg, a.activity)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED), a.id.takeIf { a.isGame })

    private fun start(from: Context, i: Intent, id: String?): String? = try {
        from.startActivity(i)
        if (id != null) {
            store.settings["session"] = "${System.currentTimeMillis()} $id"
            store.settings["session.outside"] = if (inside(i)) "" else "1"
            store.onSession()
            store.change { it.played(store.device, id, 0, System.currentTimeMillis(), started = true) }
        }
        null
    } catch (_: Exception) {
        "Android couldn't open it."
    }

    /** Counts the time since the last launch. An estimate: Android doesn't say when the game was closed, so one sitting counts for at most 4 hours. */
    fun ended(now: Long = System.currentTimeMillis()): Boolean {
        val s = store.settings["session"].ifEmpty { return false }
        store.settings["session"] = ""
        store.onSession()
        val seconds = ((now - (s.substringBefore(' ').toLongOrNull() ?: now)) / 1000).coerceIn(0, 4 * 3600)
        if (seconds >= 30) store.change { it.played(store.device, s.substringAfter(' '), seconds, now, started = false) }
        if (store.settings.on("session.outside")) { store.settings["session.outside"] = ""; s.substringBefore(' ').toLongOrNull()?.let { onOutside(it, now) } }
        store.onPlayed(s.substringAfter(' '), seconds)
        return true
    }

    fun open(from: Context, pkg: String) { runCatching { from.startActivity(pm.getLaunchIntentForPackage(pkg)!!) } }

    fun openInfo(from: Context, pkg: String) {
        runCatching { from.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    companion object {
        val PPSSPP = Standalone("ppsspp-app", "PPSSPP", "psp", "https://www.ppsspp.org/download/", "PSP games run in Simu itself. This app is only needed if you prefer it. Select to open ppsspp.org", listOf("org.ppsspp.ppssppgold", "org.ppsspp.ppsspp"), false)
        val NETHERSX2 = Standalone("nethersx2-app", "NetherSX2", "ps2", "https://github.com/Trixarian/NetherSX2-patch", "For PlayStation 2 games. Select to open its page on GitHub", listOf("xyz.aethersx2.android", "xyz.aethersx2.tturnip", "xyz.aethersx2.cturnip"), true)
        val ALONE = listOf(PPSSPP, NETHERSX2)

        /** The system's folder a game is in. */
        fun folder(g: Game) = g.path.removeSuffix("/" + g.rel)

        /**
         * NetherSX2 takes no paths, only the address Android's file picker would give it, and that only works inside a folder it was given itself.
         * The folder is part of the address, so it has to be exactly this one: not the folder above. Null outside of Android's storages.
         */
        fun netherIntent(pkg: String, path: String, folder: String): Intent? {
            fun doc(p: String) = Regex("^/storage/(emulated/0|[^/]+)(?:/(.*))?$").find(p)?.let { m -> "${if (m.groupValues[1] == "emulated/0") "primary" else m.groupValues[1]}:${m.groupValues[2]}" }
            val tree = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", doc(folder) ?: return null)
            val uri = DocumentsContract.buildDocumentUriUsingTree(tree, doc(path) ?: return null)
            return Intent(Intent.ACTION_MAIN).setClassName(pkg, "xyz.aethersx2.android.EmulationActivity").putExtra("bootPath", uri.toString())
        }

        /** The same core would start them, but the owner wants no Wii. By the marks in the disc's first bytes, in every wrapping Dolphin knows. */
        fun isWii(f: File): Boolean = runCatching {
            RandomAccessFile(f, "r").use { r ->
                fun at(p: Long): Int { r.seek(p); return r.readInt() }
                when (val m = at(0)) {
                    0x52565A01, 0x57494101 -> at(0x48) == 2      // RVZ, WIA: the kind of disc
                    0x01C00BB1 -> at(4) != 0                      // GCZ
                    else -> at((if (m == 0x4349534F) 0x8000L else 0L) + 0x18) == 0x5D1C9EA3      // CISO, or the disc itself
                }
            }
        }.getOrDefault(false)

        const val PROCESS = ":retroarch"
    }
}

private val NAMES = mapOf(Ps2.CORE to "ARMSX2", Ps2.LRPS2 to "LRPS2", "play" to "Play!")
fun coreName(id: String) = Emulators.ALONE.firstOrNull { it.id == id }?.let { "${it.title} (standalone)" } ?: NAMES[id] ?: id.replace('_', ' ')
