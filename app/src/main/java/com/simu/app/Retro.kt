package com.simu.app

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.Environment
import android.provider.Settings.Secure
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipInputStream

/** The way into RetroArch's native code (native/retroarch/simu.c). Only works in the process it runs in. */
object Retro {
    /** The page of its menu, when it is a newer one than seen: the number, a line break, JSON. */
    external fun page(seen: Int): ByteArray?
    external fun send(what: Int, arg: Int, text: ByteArray?)
    /** A window of Simu has the keyboard: not a reason for RetroArch to stop. */
    external fun hold(on: Boolean)
    /** Its name at RetroAchievements; before it starts. */
    external fun agent(name: ByteArray)
    /** Simu's button setup for the game (0) or its console (1); before it starts. */
    external fun remap(which: Int, path: ByteArray)
    /** The buttons that take a screenshot (ShotButtons.mask); before it starts. */
    external fun shot(mask: Int)
    /** Where a picture of every achievement goes; before it starts. Without it none are taken. */
    external fun won(dir: ByteArray)
    /** The buttons that start and stop a recording; before it starts. */
    external fun rec(mask: Int)
    /** Those that open and close the quick menu, and that open the save states; before it starts. */
    external fun keys(menu: Int, states: Int)
    /** For Recorder, on its thread: waits for 1 a picture, 2 sound, 3 both; -1 when it is over. */
    external fun recWait(number: Int, ms: Int): Int
    external fun recSize(): IntArray
    external fun recSound(to: java.nio.ByteBuffer, room: Int): Int
    external fun recPicture(y: java.nio.ByteBuffer, u: java.nio.ByteBuffer, v: java.nio.ByteBuffer, w: Int, h: Int, line: Int, colorLine: Int, colorStep: Int): Long
    external fun recStop(number: Int)
    /** Memory cards (Cards.Slots); before it starts, blank for what stays as it is: the file of the save, the folder the core gets for saves, and one core setting with its value. */
    external fun cards(save: ByteArray, folder: ByteArray, key: ByteArray, value: ByteArray)

    const val ACTION = 0; const val SELECT = 1; const val TEXT = 2; const val CANCEL_TEXT = 3; const val TOGGLE = 4; const val OPEN = 5; const val QUIT = 6

    /** Steps in RetroArch's menu, with its own numbers (enum menu_action). */
    const val UP = 1; const val DOWN = 2; const val LEFT = 3; const val RIGHT = 4; const val OK = 5; const val SEARCH = 6; const val SCAN = 7; const val CANCEL = 8; const val INFO = 9; const val RESET = 11; const val PAGE_DOWN = 12; const val PAGE_UP = 13
}

/** What Simu and RetroActivity tell each other. Not part of RetroActivity: touching that class loads all of RetroArch. */
object RetroLink {
    const val TITLE = "simu.title"
    const val WAY = "simu.way"
    /** Files: the button setup of the game and that of its console, there or not, and where the core's names of the buttons go. */
    const val BUTTONS = "simu.buttons"
    const val CARDS = "simu.cards"
    /** For a recording: the folder of all videos, the console, the name of the game's file. */
    const val VIDEO = "simu.video"
    const val CLOSE = "com.simu.app.CLOSE"

    /** There while RetroArch is open, with the name of the game in it; blank for its settings. */
    fun running(ctx: Context) = File(ctx.filesDir, "retroarch.running")
    /** The games whose diamond trophy was celebrated in RetroArch already: their numbers at RetroAchievements, one in each line. */
    fun diamonds(ctx: Context) = File(ctx.filesDir, "diamonds.shown")
    /** What was earned in RetroArch and isn't posted yet: a line for each in the file Wins.LOG, and the pictures. */
    fun won(ctx: Context) = File(ctx.filesDir, "won")
}

/** One line of RetroArch's menu. label is its name inside RetroArch, the same in every language. */
data class RetroRow(val title: String, val detail: String, val value: String, val label: String, val checked: Boolean)

/** What RetroArch's menu shows. rows are those around the selection; the first of them is number from of size. */
data class RetroPage(
    val alive: Boolean = false, val game: Boolean = false, val opening: Boolean = false, val title: String = "", val label: String = "", val quick: Boolean = false,
    val depth: Int = 0, val bottom: Int = 1, val size: Int = 0, val sel: Int = 0, val from: Int = 0, val rows: List<RetroRow> = emptyList(),
    val message: String = "", val ask: String? = null, val typed: String = "", val secret: Boolean = false, val note: String = "",
    /** The game's save states without the end of their names; the slot the selection is about, -1 for the automatic one; whether the page is the list of all slots. */
    val states: String = "", val slot: Int? = null, val slots: Boolean = false,
    /** What the core calls the buttons of its console, in the order of RetroPad. */
    val pad: List<String> = emptyList(),
    /** How many games were completed since RetroArch started, and the newest of them. */
    val diamond: Int = 0, val diamondId: Int = 0, val diamondTitle: String = "",
    /** The achievements earned since then. How many screenshots were taken, and the file of the newest; blank when it couldn't be saved. */
    val won: List<Win> = emptyList(), val shots: Int = 0, val shot: String = "",
    /** The number of the recording that runs, or 0; how often one couldn't start. */
    val rec: Int = 0, val recFails: Int = 0,
    /** Select is held during the game. */
    val held: Boolean = false,
) {
    companion object {
        fun of(json: String): RetroPage {
            val o = JSONObject(json)
            fun on(k: String) = o.optInt(k) == 1
            val rows = o.optJSONArray("rows")
            return RetroPage(
                on("alive"), on("game"), on("opening"), o.optString("title"), o.optString("label"), on("quick"), o.optInt("depth"), o.optInt("bottom", 1), o.optInt("size"), o.optInt("sel"), o.optInt("from"),
                List(rows?.length() ?: 0) { i -> rows!!.getJSONObject(i).let { RetroRow(it.optString("t"), it.optString("s"), it.optString("v"), it.optString("l"), it.optInt("c") == 1) } },
                o.optString("message"), if (o.has("ask")) o.optString("ask") else null, o.optString("typed"), on("secret"), o.optString("note"),
                o.optString("states"), if (o.has("slot")) o.getInt("slot") else null, on("slots"),
                o.optJSONArray("pad")?.let { p -> List(p.length()) { p.getString(it) } }.orEmpty(),
                o.optInt("diamond"), o.optInt("diamondId"), o.optString("diamondTitle"),
                o.optJSONArray("won")?.objects()?.map(Win::of).orEmpty(), o.optInt("shots"), o.optString("shot"), o.optInt("rec"), o.optInt("recFails"), on("held"),
            )
        }
    }
}

/** One of RetroArch's save states and the picture of the game at that moment, which RetroArch writes right after it. */
data class SaveState(val at: Long, val picture: File?) {
    companion object {
        fun file(states: String, slot: Int) = File(states + when { slot < 0 -> ".auto"; slot == 0 -> ""; else -> "$slot" })
        /** Null when the slot is empty. A picture older than its state is of an earlier one, from when pictures were still on. */
        fun of(states: String, slot: Int): SaveState? {
            val f = file(states, slot)
            if (!f.isFile) return null
            val p = File(f.path + ".png")
            return SaveState(f.lastModified(), p.takeIf { it.length() > 0 && it.lastModified() >= f.lastModified() - 60_000 })
        }
        /** When each slot was saved. One look at the folder, not one for each slot. */
        fun all(states: String): Map<Int, Long> {
            val f = File(states)
            return f.parentFile?.listFiles { x -> x.name.startsWith(f.name) }.orEmpty().mapNotNull { x ->
                val end = x.name.removePrefix(f.name)
                when { end.isEmpty() -> 0; end == ".auto" -> -1; end.length < 4 && end.all(Char::isDigit) -> end.toInt(); else -> null }?.let { it to x.lastModified() }
            }.toMap()
        }
    }
}

/** RetroArch's files: its cores, its settings and what it needs to start. Everything lies where RetroArch itself would put it. */
class RetroFiles(private val ctx: Context, private val store: Store, private val open: (String) -> InputStream) {
    private val home = File(ctx.applicationInfo.dataDir)
    private val coreDir = File(home, "cores")
    val abi: String? get() = Build.SUPPORTED_ABIS.firstOrNull { it == "arm64-v8a" || it == "x86_64" }
    val config get() = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "retroarch.cfg")
    fun core(name: String) = File(coreDir, "${name}_libretro_android.so")

    private val _cores = MutableStateFlow(installed())
    /** The cores that are here. RetroArch's own menu can add and remove them too, so look again after it was open. */
    val cores: StateFlow<Set<String>> = _cores
    private fun installed() = coreDir.list().orEmpty().filter { it.endsWith(END) }.map { it.removeSuffix(END) }.toSet()
    fun look() { _cores.value = installed() }

    private val _work = MutableStateFlow<Work?>(null)
    val work: StateFlow<Work?> = _work
    private var job: Job? = null
    fun stop() { job?.cancel() }

    fun system() = folder("system_directory", "system")
    fun saves() = folder("savefile_directory", "saves")
    fun states() = folder("savestate_directory", "states")
    /** Where it keeps the settings of its cores. */
    fun options() = folder("rgui_config_directory", "config")
    private fun folder(key: String, name: String) = File(read(runCatching { config.readLines() }.getOrDefault(emptyList()), key).takeIf { it.startsWith("/") } ?: @Suppress("DEPRECATION") "${Environment.getExternalStorageDirectory()}/RetroArch/$name")
    fun lacksFiles(core: String) = FILES[core]?.let { !File(system(), it.last).exists() } ?: false
    private fun unpack(zip: File, x: CoreFiles, step: (Int) -> Unit) {
        val to = File(system(), x.last.substringBefore('/'))
        var last: ByteArray? = null
        var n = 0
        ZipInputStream(zip.inputStream().buffered()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                val f = File(to.parentFile, e.name)
                if (e.isDirectory || !f.canonicalFile.toPath().startsWith(to.canonicalFile.toPath())) continue
                if (e.name == x.last) { last = z.readBytes(); continue }
                f.parentFile!!.mkdirs()
                f.outputStream().use { z.copyTo(it) }
                step(++n)
            }
        }
        File(to.parentFile, x.last).run { parentFile!!.mkdirs(); writeBytes(last ?: throw IOException("no ${x.last}")) }
    }

    /** Gets a core, and the files it wants, from RetroArch's own server. done hears null when it is there, otherwise what went wrong; nothing when it was stopped. */
    @Synchronized fun fetch(name: String, done: (String?) -> Unit) {
        if (_work.value != null) return done("Another core is still being downloaded.")
        val title = "Getting ${coreName(name)}"
        _work.value = Work(title, "Once, the first time a core is needed", 0f)
        job = store.scope.launch {
            val tmp = File(ctx.cacheDir, "$name.core")
            suspend fun load(from: InputStream, all: Long, what: String) = tmp.outputStream().use { out ->
                val b = ByteArray(1 shl 16)
                var sum = 0L
                while (true) {
                    val n = from.read(b)
                    if (n < 0) break
                    out.write(b, 0, n)
                    sum += n
                    currentCoroutineContext().ensureActive()
                    _work.value = Work(title, "$what${sum / 1_000_000} MB" + if (all > 0) " of ${all / 1_000_000} MB" else "", if (all > 0) sum.toFloat() / all else 0f)
                }
            }
            val why = try {
                if (!core(name).exists()) {
                    open("$SERVER/$abi/$name$END.zip").use { raw -> ZipInputStream(raw).use { z -> val e = generateSequence { z.nextEntry }.first { it.name.endsWith(END) }; load(z, e.size, "") } }
                    coreDir.mkdirs()
                    tmp.copyTo(File(coreDir, "$name.part"), overwrite = true).replace(core(name))      // the cache may lie on another storage
                }
                // Games run without these too, only not all of them well: no reason to stop here.
                val x = FILES[name]
                if (x != null && lacksFiles(name)) try {
                    open(x.zip).use { load(it, 0, "Its own files: ") }
                    val job = currentCoroutineContext()
                    unpack(tmp, x) { n -> if (n % 50 == 1) { job.ensureActive(); _work.value = Work(title, "Unpacking its own files: ${number(n)}", 1f) } }
                } catch (e: IOException) { Log.w("RetroFiles", e); store.say("The core's own files couldn't be downloaded. Some games may look wrong until they are here; Simu tries again next time.") }
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: HttpError) {
                if (e.status == 404) "RetroArch's server doesn't have the core “${coreName(name)}” for this device. Choose another one." else "RetroArch's server answered with an error (${e.status}). Try again later."
            } catch (e: Exception) {
                Log.w("RetroFiles", e)
                "The core “${coreName(name)}” couldn't be downloaded. It's needed once; after that games also start offline."
            } finally {
                tmp.delete(); File(coreDir, "$name.part").delete()
                look()
                _work.value = null
            }
            done(why)
        }
    }

    /** Unpacks what comes with Simu, once per version: names of cores, gamepads, touch controls. Files RetroArch downloaded since are replaced by its own updater later. */
    @Synchronized fun unpack() {
        val mark = File(home, "retroarch.unpacked")
        if (mark.exists() && mark.readText() == "${BuildConfig.VERSION_CODE}") return
        for (name in ctx.assets.list("retroarch").orEmpty()) {
            val dir = File(home, name.removeSuffix(".zip"))
            ZipInputStream(ctx.assets.open("retroarch/$name")).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    val f = File(dir, e.name)
                    if (e.isDirectory || !f.canonicalPath.startsWith(dir.canonicalPath + "/")) continue
                    f.parentFile!!.mkdirs()
                    f.outputStream().use { z.copyTo(it) }
                }
            }
        }
        mark.writeText("${BuildConfig.VERSION_CODE}")
    }

    /** Signed in or out in RetroArch's own menu since: Simu follows. */
    @Synchronized fun adopt() {
        val now = runCatching { config.readLines() }.getOrNull()?.let { l -> read(l, "cheevos_token") to read(l, "cheevos_username") } ?: return
        if (now.first == store.secrets["ra.given"]) return
        store.secrets["ra.token"] = now.first
        store.secrets["ra.player"] = now.second
        store.secrets["ra.given"] = now.first
    }

    /** RetroArch's files about gamepads: which key of which one is which button. */
    fun gamepads(): List<List<String>> { runCatching { unpack() }; return gamepads(home) }

    /** RetroArch's settings are the person's. Simu sets the first values, and always only what holds the two together. */
    @Synchronized fun configure(system: String = "") {
        adopt()
        val f = config
        val first = !f.exists()
        val audio = ctx.getSystemService(AudioManager::class.java)
        val set = LinkedHashMap<String, String>()
        set["menu_driver"] = "simu"
        // The same button says yes in Simu and in RetroArch's menu.
        set["menu_swap_ok_cancel_buttons"] = if (store.settings.on("swap")) "false" else "true"
        // A folder for each console, all of them shown in Simu. RetroArch forgets a folder that isn't there.
        val shots = File(screenshots(), system)
        if (shots.isDirectory || shots.mkdirs()) set["screenshot_directory"] = shots.path
        // RetroAchievements turns hardcore unlocks of emulators it hasn't approved into casual ones, and asks them not to offer it.
        set["cheevos_hardcore_mode_enable"] = "false"
        val token = store.secrets["ra.token"]
        if (token != store.secrets["ra.given"]) {
            set["cheevos_enable"] = "${token.isNotEmpty()}"
            set["cheevos_username"] = store.secrets["ra.player"]
            set["cheevos_token"] = token
            set["cheevos_password"] = ""
        }
        if (first) {
            set["menu_show_start_screen"] = "false"
            // One file, written anew each time: RetroArch/logs. The only thing that tells why a core didn't start.
            set["log_to_file"] = "true"
            set["log_verbosity"] = "true"
            set["libretro_directory"] = coreDir.path + "/"
            set["quit_on_close_content"] = "1"                  // closing a game comes back to Simu
            set["input_overlay_hide_when_gamepad_connected"] = "true"
            audio.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull()?.let { set["audio_out_rate"] = "$it" }
            audio.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)?.toIntOrNull()?.let { set["audio_block_frames"] = "$it" }
        }
        // Start and Select together were RetroArch's own way to its menu. Simu listens for that itself now (HotKey.MENU); both would open and close it at once. Another one that the person chose stays.
        if (first || read(f.readLines(), "input_menu_toggle_gamepad_combo") == "4") set["input_menu_toggle_gamepad_combo"] = "0"
        // Once, also for those who had RetroArch in Simu before: a picture with every save state. After that the switch in RetroArch's settings counts.
        val pictures = store.settings[SHOTS].isEmpty()
        if (pictures) set["savestate_thumbnail_enable"] = "true"
        val old = if (first) emptyList() else f.readLines()
        val text = merge(old, set)
        if (text != old) {
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            tmp.writeText(text.joinToString("\n", postfix = "\n"))
            tmp.replace(f)
        }
        if (pictures) store.settings[SHOTS] = "1"
        store.secrets["ra.given"] = token
    }

    /** Everything RetroArch wants to know when it starts. Without a game it opens its menu, at the page that way leads to. */
    fun intent(rom: String?, core: String?, title: String, way: String = "", system: String = ""): Intent {
        unpack()
        configure(system)
        @Suppress("DEPRECATION") val shared = Environment.getExternalStorageDirectory().absolutePath
        return Intent(ctx, RetroActivity::class.java)
            .putExtra("LIBRETRO", core?.let { this.core(it).path } ?: (coreDir.path + "/"))
            .putExtra("CONFIGFILE", config.path)
            .putExtra("IME", Secure.getString(ctx.contentResolver, Secure.DEFAULT_INPUT_METHOD).orEmpty())
            .putExtra("DATADIR", home.path)
            .putExtra("APK", ctx.applicationInfo.sourceDir)
            .putExtra("SDCARD", shared)
            .putExtra("EXTERNAL", (ctx.getExternalFilesDir(null) ?: ctx.filesDir).path)
            .putExtra(RetroLink.TITLE, title)
            .putExtra(RetroLink.WAY, way)
            .apply { if (rom != null) { putExtra("ROM", rom); putExtra(RetroLink.VIDEO, arrayOf(videos().path, system.ifEmpty { "other" }, File(rom).nameWithoutExtension)) } }
    }

    companion object {
        const val SERVER = "https://buildbot.libretro.com/nightly/android/latest"
        const val END = "_libretro_android.so"
        const val PSP = "ppsspp"
        /** On the shared storage: the pictures are the person's, and stay when Simu goes. */
        @Suppress("DEPRECATION") fun screenshots() = File(Environment.getExternalStorageDirectory(), "Simu/screenshots")
        @Suppress("DEPRECATION") fun videos() = File(Environment.getExternalStorageDirectory(), "Simu/videos")
        private const val SHOTS = "states.pictures"
        const val DOLPHIN = "dolphin"
        /** Files some cores want in RetroArch's system folder: fonts, and what they know about single games. last is unpacked at the end, so it tells that all are there. */
        class CoreFiles(val zip: String, val last: String)
        val FILES = mapOf(
            PSP to CoreFiles("https://buildbot.libretro.com/assets/system/PPSSPP.zip", "PPSSPP/compat.ini"),
            DOLPHIN to CoreFiles("https://buildbot.libretro.com/assets/system/Dolphin.zip", "dolphin-emu/Sys/codehandler.bin"),
        )

        fun gamepads(home: File): List<List<String>> = File(home, "autoconfig/android").listFiles().orEmpty().filter { it.extension == "cfg" }.mapNotNull { runCatching { it.readLines() }.getOrNull() }
        fun read(lines: List<String>, key: String) = lines.firstOrNull { it.substringBefore('=').trim() == key }?.substringAfter('=')?.trim()?.trim('"').orEmpty()

        /** Lines of a RetroArch config with some values changed; the order and everything else stays. */
        fun merge(old: List<String>, set: Map<String, String>): List<String> {
            val left = LinkedHashMap(set)
            return old.map { l -> val k = l.substringBefore('=').trim(); left.remove(k)?.let { "$k = \"$it\"" } ?: l } + left.map { (k, v) -> "$k = \"$v\"" }
        }
    }
}
