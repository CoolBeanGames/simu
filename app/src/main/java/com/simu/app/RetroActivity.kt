package com.simu.app

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Color.TRANSPARENT
import android.graphics.drawable.ColorDrawable
import android.net.ConnectivityManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.WindowManager.LayoutParams
import androidx.activity.ComponentDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.retroarch.browser.retroactivity.RetroActivityCamera
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date
import kotlin.system.exitProcess

/**
 * RetroArch, in a process of its own: it can only start once per process, and when a core crashes, Simu goes on.
 * The game fills the window. Simu's menu is a second window over it that takes touches but not the focus, so the gamepad stays with RetroArch.
 */
class RetroActivity : RetroActivityCamera() {
    private val settings by lazy { Settings(File(filesDir, "settings.json")) }
    private val sounds by lazy { Sounds(this, settings) }
    private val page = mutableStateOf(RetroPage())
    private var menu: MenuWindow? = null
    /** What buttons do while Select is held: as they were when the game started, since simu.c listens for those. */
    private val keys by lazy { HotKey.of(settings) }
    private val names = mutableStateOf(RetroPad.PLAIN)
    private var bar: KeyWindow? = null
    private var padSeen = ""
    /** A diamond trophy that is being celebrated: its game. */
    private val diamond = mutableStateOf<String?>(null)
    private var watch: Job? = null
    /** A screenshot that was just taken; blank when that didn't work. */
    private val shot = mutableStateOf<String?>(null)
    private var shown: Job? = null
    private var seen = 0

    override fun onCreate(saved: Bundle?) {
        RetroLink.running(this).writeText(intent.getStringExtra(RetroLink.TITLE).orEmpty())
        achievements()
        intent.getStringArrayExtra(RetroLink.BUTTONS)?.let { f -> runCatching { for (i in 0..1) Retro.remap(i, f[i].encodeToByteArray()) } }
        runCatching {
            fun mask(k: HotKey) = ShotButtons.mask(ShotButtons.text(keys.getValue(k)))
            Retro.shot(mask(HotKey.SHOT))
            Retro.rec(mask(HotKey.REC))
            Retro.keys(mask(HotKey.MENU), mask(HotKey.STATES))
            // Pictures only for who posts what they earn, and didn't say no to pictures.
            if (settings.on(Posts.KEY) && settings.on(Wins.PICTURES, true)) Retro.won(RetroLink.won(this).apply { mkdirs() }.path.encodeToByteArray())
        }
        // Without them it must not start: the game would save somewhere else than it seems.
        intent.getStringArrayExtra(RetroLink.CARDS)?.map { it.encodeToByteArray() }?.let { (one, folder, key, value) -> Retro.cards(one, folder, key, value) }
        super.onCreate(saved)
        window.addFlags(LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= 28) window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
        intent.getStringExtra(RetroLink.WAY)?.takeIf { it.isNotEmpty() }?.let { Retro.send(Retro.OPEN, 0, it.encodeToByteArray()) }
        sounds
    }

    /** RetroArch asks Simu for its achievements, in this process: Simu's own may end while a game runs. Has to be done before RetroArch reads its settings. */
    private fun achievements() {
        runCatching { Retro.agent(RaOffline.agent().substringBefore(' ').encodeToByteArray()) }
        val f = File(intent.getStringExtra("CONFIGFILE") ?: return)
        val host = runCatching {
            val net = getSystemService(ConnectivityManager::class.java)
            RaServer(RaOffline(File(noBackupFilesDir, RaOffline.FOLDER), Http(6_000, 20_000), { net.activeNetwork != null })).host
        }.onFailure { Log.w("RetroActivity", it) }.getOrDefault("")
        runCatching { val t = File(f.path + ".ra"); t.writeText(RetroFiles.merge(f.readLines(), mapOf("cheevos_custom_host" to host)).joinToString("\n", postfix = "\n")); t.replace(f) }.onFailure { Log.w("RetroActivity", it) }
    }

    /** Always landscape, also when a setting of RetroArch says otherwise. */
    override fun setRequestedOrientation(o: Int) = super.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE)

    /** Simu wants it to stop, or the same game was chosen again. */
    override fun onNewIntent(i: Intent) {
        super.onNewIntent(i)
        if (i.action == RetroLink.CLOSE) Retro.send(Retro.QUIT, 0, null)
    }

    override fun onResume() {
        super.onResume()
        setSustainedPerformanceMode(sustainedPerformanceMode)
        lookAtPad()
        if (watch == null) watch = CoroutineScope(Dispatchers.Main).launch { follow() }
    }

    override fun onPause() { watch?.cancel(); watch = null; runCatching { look() }; bar(false); super.onPause() }

    override fun onWindowFocusChanged(focus: Boolean) {
        super.onWindowFocusChanged(focus)
        @Suppress("DEPRECATION")
        if (focus) window.decorView.systemUiVisibility = FULL
    }

    /** The names on the gamepad in the hand. There are some two hundred files about gamepads, so not on the main thread, and only for another one. */
    private fun lookAtPad() {
        val d = PadMap.gamepad(); val which = "${d?.vendorId} ${d?.productId} ${d?.name}"
        if (which == padSeen) return
        padSeen = which
        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                val config = runCatching { File(intent.getStringExtra("CONFIGFILE")!!).readLines() }.getOrDefault(emptyList())
                PadMap.of(if (d == null) emptyList() else PadMap.file(RetroFiles.gamepads(File(applicationInfo.dataDir)), d.vendorId, d.productId, d.name.orEmpty()), config).names
            }.onSuccess { names.value = it }.onFailure { Log.w("RetroActivity", it) }
        }
    }
    /** The bar at the bottom of the game. The game goes on behind it, and hears Select as always. */
    private fun bar(on: Boolean) {
        if (!on) { bar?.takeIf { it.isShowing }?.hide(); return }
        if (isFinishing) return
        lookAtPad()
        runCatching { (bar ?: KeyWindow(this) { KeyBar(keys, names.value, page.value.rec > 0) }.also { bar = it }).show() }.onFailure { Log.w("RetroActivity", it) }
    }

    private suspend fun follow() {
        while (true) {
            look()
            delay(if (page.value.alive) 16 else 60)
        }
    }
    private fun look() {
        Retro.page(seen)?.let { raw ->
            val text = raw.decodeToString()
            seen = text.substringBefore('\n').toInt()
            show(RetroPage.of(text.substringAfter('\n')))
        }
    }

    /** Written down at once: Simu posts it when the game is over, also when it ends badly. */
    private fun keep(new: List<Win>) {
        val now = System.currentTimeMillis()
        runCatching { RetroLink.won(this).run { mkdirs(); File(this, Wins.LOG).appendText(new.joinToString("") { "${it.copy(at = now).toJson()}\n" }) } }.onFailure { Log.w("RetroActivity", it) }
    }

    /** Videos: the one that is recorded now, and the sign for it. */
    private var recorder: Recorder? = null
    private var sign: android.widget.Chronometer? = null
    private var ending = false
    private fun record(number: Int) {
        val v = intent.getStringArrayExtra(RetroLink.VIDEO) ?: return Retro.recStop(number)
        val part = RecFile.part(File(v[0]), v[1], "${v[2]}-${java.text.SimpleDateFormat("yyMMdd-HHmmss", java.util.Locale.ROOT).format(Date())}")
        recorder = Recorder(this, number, part) { why -> recorded(part, why) }.also { it.start() }
        sounds.play(Sound.SELECT)
        sign(true)
    }
    /** On the recorder's thread. When the game is closing, Simu makes the video. */
    private fun recorded(part: File, why: String?) {
        val video = if (ending || !part.exists()) null else runCatching { RecFile.finish(part)?.also { Videos.scan(this, it) } }.onFailure { Log.w("RetroActivity", it) }.getOrNull()
        runOnUiThread { if (!ending) tell(why?.let { if (video != null) "$it The video is saved." else it } ?: if (video != null) "Video saved" else "The video couldn't be saved yet. Simu tries again when you close the game.", video?.let { RecFile.picture(it).path }.orEmpty()) }
    }
    /** A window of its own and as small as the sign: one over the whole game would make the game slower. */
    private fun sign(on: Boolean) {
        sign?.let { runCatching { it.stop(); windowManager.removeView(it) } }; sign = null
        if (!on) return
        val d = resources.displayMetrics.density
        sign = android.widget.Chronometer(this).apply {
            format = "\u25CF %s"; setTextColor(0xFFFF5A4D.toInt()); textSize = 13f; setPadding((8 * d).toInt(), (2 * d).toInt(), (8 * d).toInt(), (3 * d).toInt())
            background = android.graphics.drawable.GradientDrawable().apply { setColor(0x99000000.toInt()); cornerRadius = 20 * d }
            base = android.os.SystemClock.elapsedRealtime(); start()
            runCatching { windowManager.addView(this, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, LayoutParams.TYPE_APPLICATION, LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_NOT_TOUCHABLE or LayoutParams.FLAG_LAYOUT_IN_SCREEN, android.graphics.PixelFormat.TRANSLUCENT).apply { gravity = android.view.Gravity.TOP or android.view.Gravity.END; x = (10 * d).toInt(); y = (8 * d).toInt() }) }.onFailure { Log.w("RetroActivity", it) }
        }
    }
    /** What was recorded has to be in its file before this process ends. */
    private fun last() { ending = true; runCatching { if (page.value.rec > 0) Retro.recStop(page.value.rec); recorder?.join(3000) } }

    private var words = ""
    private fun tell(text: String, picture: String = "") { words = text; taken(picture, text) }

    private fun taken(file: String, text: String = "") {
        words = text
        shot.value = file
        if (file.isNotEmpty()) sounds.play(Sound.SELECT)
        shown?.cancel()
        shown = CoroutineScope(Dispatchers.Main).launch { delay(if (text.length > 30) 4500 else 2200); shot.value = null; if (!isFinishing) show(page.value) }
    }

    /** The controls page in Simu calls the buttons what the core calls them. */
    private fun names(pad: List<String>) {
        val f = File(intent.getStringArrayExtra(RetroLink.BUTTONS)?.getOrNull(2) ?: return)
        if (pad.any(String::isNotBlank)) runCatching { val t = pad.joinToString("\n") { it.replace('\n', ' ') }; if (!f.exists() || f.readText() != t) { f.parentFile!!.mkdirs(); f.writeText(t) } }
    }

    private fun show(p: RetroPage) {
        val old = page.value
        if (p.pad != old.pad) names(p.pad)
        page.value = p
        (p.held && !p.alive).let { if (it != (old.held && !old.alive)) bar(it) }
        if (p.diamond > old.diamond) {
            runCatching { RetroLink.diamonds(this).appendText("${p.diamondId}\n") }
            diamond.value = p.diamondTitle
            sounds.play(Sound.TROPHY)
        }
        if (p.won.size > old.won.size) keep(p.won.drop(old.won.size))
        if (p.shots > old.shots) taken(p.shot)
        if (p.rec != old.rec) { if (p.rec > 0) record(p.rec) else sign(false) }
        if (p.recFails > old.recFails) tell("This game can't be recorded")
        // Without a game there is always something of Simu to see, also while RetroArch starts.
        val on = p.alive || (!p.game && intent.getStringExtra("ROM") == null)
        if (on && old.alive && p.alive) when {
            p.depth > old.depth || p.message.isNotEmpty() && old.message.isEmpty() -> sounds.play(Sound.SELECT)
            p.depth < old.depth || p.message.isEmpty() && old.message.isNotEmpty() -> sounds.play(Sound.BACK)
            p.sel != old.sel -> sounds.play(Sound.CHANGE)
            p.rows.map { it.value } != old.rows.map { it.value } && p.size == old.size && p.from == old.from && p.rows.getOrNull(p.sel - p.from)?.value != old.rows.getOrNull(p.sel - p.from)?.value -> sounds.play(Sound.SELECT)
        } else if (p.game && p.alive != old.alive) sounds.play(if (p.alive) Sound.SELECT else Sound.BACK)
        if (on || diamond.value != null || shot.value != null) {
            val m = menu ?: MenuWindow(this).also { menu = it }
            if (!m.isShowing) m.show()
            m.typing(p.ask != null)
            m.touchable(on)
        } else menu?.takeIf { it.isShowing }?.let { it.typing(false); it.hide() }
    }

    /** RetroArch calls this, as Android's own way to catch the mouse for a game. */
    @Suppress("unused") fun inputGrabMouse(on: Boolean) = runOnUiThread { if (on) window.decorView.requestPointerCapture() else window.decorView.releasePointerCapture() }

    /** RetroArch has saved and is done. The process goes too: another game needs a new one. */
    override fun onRetroArchExit() = runOnUiThread { ending = true; sign(false); finish(); Thread { last(); Thread.sleep(200); exitProcess(0) }.start() }

    override fun finish() { RetroLink.running(this).delete(); super.finish() }

    override fun onDestroy() {
        menu?.dismiss()
        bar?.dismiss()
        RetroLink.running(this).delete()
        ending = true
        sign(false)
        super.onDestroy()      // waits until RetroArch has saved and ended
        last()
        exitProcess(0)
    }

    /** Simu's window over the game. */
    private inner class MenuWindow(ctx: Context) : ComponentDialog(ctx, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen) {
        private val pads = Pads()

        init {
            setCancelable(false)
            window!!.apply {
                setBackgroundDrawable(ColorDrawable(TRANSPARENT))
                setLayout(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
                addFlags(LayoutParams.FLAG_NOT_FOCUSABLE or LayoutParams.FLAG_LAYOUT_IN_SCREEN or LayoutParams.FLAG_HARDWARE_ACCELERATED)
                WindowCompat.setDecorFitsSystemWindows(this, false)
                if (Build.VERSION.SDK_INT >= 28) attributes = attributes.apply { layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
            }
            setContentView(ComposeView(ctx).apply { setContent { CompositionLocalProvider(LocalPads provides pads) {
                val p = page.value
                if (p.alive || !p.game) RetroMenu(p, settings)
                shot.value?.let { f -> Box(Modifier.fillMaxSize()) { ShotNote(f, words) } }
                diamond.value?.let { t -> DiamondShow(t) { diamond.value = null; show(page.value) } }
            } } })
        }

        private var touch = true
        /** While only a trophy is shown, touches go on to the game. */
        fun touchable(on: Boolean) {
            if (on == touch) return
            touch = on
            if (on) window!!.clearFlags(LayoutParams.FLAG_NOT_TOUCHABLE) else window!!.addFlags(LayoutParams.FLAG_NOT_TOUCHABLE)
        }

        private var types = false
        /** Only for typing does this window take the focus, and with it the buttons. */
        fun typing(on: Boolean) {
            if (on == types) return
            types = on
            Retro.hold(on)
            if (on) window!!.clearFlags(LayoutParams.FLAG_NOT_FOCUSABLE) else window!!.addFlags(LayoutParams.FLAG_NOT_FOCUSABLE)
        }

        override fun dispatchKeyEvent(e: KeyEvent): Boolean {
            val p = padOf(e.keyCode, settings.on("swap"))
            if (e.keyCode == KeyEvent.KEYCODE_BACK) { if (e.action == KeyEvent.ACTION_UP) pads.send(Pad.B); return true }
            return if (p != null && e.action == KeyEvent.ACTION_DOWN && pads.send(p)) true else super.dispatchKeyEvent(e)
        }
    }

    companion object {
        @Suppress("DEPRECATION")
        private const val FULL = android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE or android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or android.view.View.SYSTEM_UI_FLAG_FULLSCREEN or android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
    }
}

/** One of RetroArch's pages, the way Simu's own look. send is replaced in tests. */
@Composable fun RetroMenu(p: RetroPage, settings: Settings, send: (Int, Int, String?) -> Unit = { what, arg, text -> Retro.send(what, arg, text?.encodeToByteArray()) }) {
    val look = LOOKS.firstOrNull { it.id == settings["look"] } ?: LOOKS[0]
    fun act(a: Int) = send(Retro.ACTION, a, null)
    MaterialTheme { CompositionLocalProvider(LocalLook provides look) {
        Box(Modifier.fillMaxSize()) {
            // In a game the picture stays visible beside the menu, and a touch there goes back to it.
            if (p.game) Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Color.Black.copy(alpha = .8f), .62f to Color.Black.copy(alpha = .55f), 1f to Color.Black.copy(alpha = .15f)))
                .clickable(remember { MutableInteractionSource() }, null) { if (p.ask == null && p.message.isEmpty()) send(Retro.TOGGLE, 0, null) })
            else Backdrop(look)
            if (!p.alive || p.opening) Spinner(48.dp, Modifier.align(Alignment.Center))
            else Column(Modifier.fillMaxHeight().fillMaxWidth(if (p.game) .62f else 1f).safeDrawingPadding().padding(horizontal = 20.dp, vertical = 8.dp).clickable(remember { MutableInteractionSource() }, null) {}) {
                val light = if (p.game) Color.White else look.text
                T(p.title.ifEmpty { "RetroArch" }, 24.sp, light, FontWeight.Light, modifier = Modifier.padding(vertical = 6.dp))
                RetroList(p, Modifier.weight(1f).fillMaxWidth(), send)
                OnPad { b ->
                    when (b) {
                        Pad.A -> act(Retro.OK); Pad.B -> act(Retro.CANCEL); Pad.X -> act(Retro.SCAN); Pad.Y -> act(Retro.SEARCH); Pad.START -> act(Retro.RESET)
                        Pad.UP -> act(Retro.UP); Pad.DOWN -> act(Retro.DOWN); Pad.LEFT -> act(Retro.LEFT); Pad.RIGHT -> act(Retro.RIGHT); Pad.L -> act(Retro.PAGE_UP); Pad.R -> act(Retro.PAGE_DOWN); Pad.SELECT -> Unit
                    }
                    true
                }
                CompositionLocalProvider(LocalLook provides if (p.game) LOOKS.first { it.dark } else look) {
                    Hints(Pad.A to "Select", Pad.B to if (p.quick) "Resume" else "Back", Pad.Y to if (p.quick) "All of RetroArch" else "Search", Pad.START to "Default")
                }
            }
            if (p.alive && !p.opening && p.game && p.slot != null && p.ask == null && p.message.isEmpty()) StateView(p.states, p.slot, Modifier.align(Alignment.CenterEnd).fillMaxWidth(.38f))
            // Help, or a question such as "press a button".
            if (p.message.isNotEmpty()) {
                fun done() = act(Retro.OK)
                Popup(p.title.ifEmpty { "RetroArch" }, Icons.Default.SportsEsports, ::done, listOf(Pad.A to "OK")) {
                    OnPad { if (it == Pad.A || it == Pad.B) done(); true }
                    T(p.message, 14.sp, lines = 14, modifier = Modifier.padding(bottom = 8.dp))
                }
            }
            p.ask?.let { q ->
                // Closing comes just before the text does, so whether it was cancelled is known a moment later.
                val scope = rememberCoroutineScope()
                val text = remember(q) { arrayOfNulls<String>(1) }
                AskOverlay(remember(q) { Type(q.ifEmpty { "Type here" }, start = p.typed, secret = p.secret) { text[0] = it } }) {
                    scope.launch { withFrameNanos {}; text[0].let { if (it == null) send(Retro.CANCEL_TEXT, 0, null) else send(Retro.TEXT, 0, it) } }
                }
            }
            if (p.note.isNotEmpty() && p.alive) NoticeView(remember(p.note) { Notice(p.note) })
        }
    } }
}

fun moment(t: Long): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(t))
private fun slotName(slot: Int) = if (slot < 0) "Automatic state" else "Slot $slot"

/** What is in the slot the selection is about: the game at that moment, and when that was. */
@Composable private fun StateView(states: String, slot: Int, modifier: Modifier) {
    // Looked for again and again: a new state is written while the menu is open.
    val found by produceState<Pair<Int, SaveState?>?>(null, states, slot) {
        while (true) { value = withContext(Dispatchers.IO) { slot to SaveState.of(states, slot) }; delay(500) }
    }
    val s = found?.takeIf { it.first == slot } ?: return
    Column(modifier.safeDrawingPadding().padding(end = 20.dp).clickable(remember { MutableInteractionSource() }, null) {}, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().aspectRatio(4 / 3f).clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = .75f)).border(2.dp, Color.White.copy(alpha = .85f), RoundedCornerShape(6.dp)), Alignment.Center) {
            val x = s.second
            if (x?.picture != null) Picture(x.picture, Modifier.fillMaxSize().padding(2.dp).testTag("state"), fit = true)
            else T(if (x == null) "Empty" else "No picture", 14.sp, Color.White.copy(alpha = .7f))
        }
        T(slotName(slot), 16.sp, Color.White, FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
        s.second?.let { T(moment(it.at), 13.sp, Color.White.copy(alpha = .85f)) }
    }
}

/** RetroArch keeps the selection; the list follows it. Only the rows near it are known, so scrolling by hand takes the selection along. */
@Composable private fun RetroList(p: RetroPage, modifier: Modifier, send: (Int, Int, String?) -> Unit) {
    val sel = remember(p.label, p.depth) { mutableIntStateOf(p.sel) }
    LaunchedEffect(p.sel, p.size) { sel.intValue = p.sel }
    // The list of all slots tells what is in them.
    val saved by produceState<Map<Int, Long>?>(null, p.slots, p.states) { value = if (p.slots) withContext(Dispatchers.IO) { SaveState.all(p.states) } else null }
    val items = remember(p.rows, p.from, p.size, p.depth, saved) {
        List(p.size) { i ->
            val r = p.rows.getOrNull(i - p.from)
            Item(r?.title.orEmpty(), saved?.let { m -> m[i - 1]?.let(::moment) ?: "Empty" } ?: r?.detail.orEmpty(), r?.let { if (it.checked && it.value.isEmpty()) "✓" else it.value }.orEmpty()) { send(Retro.SELECT, i, null); send(Retro.ACTION, Retro.OK, null) }
        }
    }
    Menu(items, sel, modifier, seen = { first, last -> if (first < p.from || last >= p.from + p.rows.size) send(Retro.SELECT, (first + last) / 2, null) }, hold = { send(Retro.SELECT, it, null); send(Retro.ACTION, Retro.INFO, null) }, pad = false)
}
