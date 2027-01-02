package com.simu.app

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings.ACTION_HOME_SETTINGS
import android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION
import android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Warning
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.IntentCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.android.gms.auth.api.identity.Identity
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.File

/** Where the person is. Pages lie on top of the four tabs. */
sealed interface Page { val key: String }
data class SystemPage(val id: String) : Page { override val key get() = "system/$id" }
/** The games that would go. */
data class TagPage(val rule: TagRule) : Page { override val key get() = "tags" }
data class SearchPage(val text: String) : Page { override val key get() = "search/$text" }
data class GamePage(val game: Game) : Page { override val key get() = "game/${game.id}" }
data class PersonPage(val handle: String) : Page { override val key get() = "person/$handle" }
/** What all friends posted lately. */
data object FeedPage : Page { override val key get() = "feed" }
/** One post with pictures. who: the name of its author. */
data class PostPage(val post: Post, val who: String) : Page { override val key get() = "post/${post.id}" }
/** People found by the start of their name. */
data class PeoplePage(val text: String) : Page { override val key get() = "people/$text" }
/** The achievements of a game. id is 0 while it has to be looked up from game. */
data class RaPage(val id: Int, val game: Game? = null) : Page { override val key get() = "ra/${game?.id ?: id}" }
/** Choosing one of a game's pictures. rest: those that come after it when choosing all of them, otherwise null. */
data class ArtPage(val game: Entry, val kind: Kind, val title: String, val rest: List<Kind>? = null) : Page { override val key get() = "art/${kind.key}/${game.id}/$title" }
data class FolderPage(val path: String, val done: (String) -> Unit) : Page { override val key get() = "folder/$path" }
/** A plain list, such as one group of settings. */
data class ListPage(val id: String) : Page { override val key get() = "list/$id" }

/** Several entries of one page, chosen to do something with all of them. */
data class Picking(val page: String, val ids: Set<String>)

class Nav {
    var tab by mutableIntStateOf(0)
    val pages = mutableStateListOf<Page>()
    var ask by mutableStateOf<Ask?>(null)
    /** The game in front: its screenshot is the background, and its song plays. */
    var over by mutableStateOf<Entry?>(null)
    private val spots = HashMap<String, MutableIntState>()
    /** Remembers which entry of each page was selected. */
    fun spot(key: String) = spots.getOrPut(key) { mutableIntStateOf(0) }
    /** The favorites are open at the side. */
    var side by mutableStateOf(false)
    fun open(p: Page) { side = false; spots.remove(p.key); if (picking?.page == p.key) picking = null; pages += p }
    fun back(): Boolean = pages.removeLastOrNull()?.also { if (picking?.page == it.key) picking = null } != null

    /** What is chosen in "Delete games by tag". */
    var tags by mutableStateOf(TagRule())

    /** Bulk select, while it is on. */
    var picking by mutableStateOf<Picking?>(null)
    /** The marked ids of a page, or null when bulk select is off there. */
    fun picked(p: Page): Set<String>? = picking?.takeIf { it.page == p.key }?.ids
    fun pick(p: Page, ids: Set<String>) { picking = Picking(p.key, ids) }
}

class MainActivity : ComponentActivity() {
    val app get() = application as App
    val nav = Nav()
    private val pads = Pads()

    private val drivePermission = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        val ok = runCatching { Identity.getAuthorizationClient(this).getAuthorizationResultFromIntent(r.data).accessToken != null }.getOrDefault(false)
        if (ok) app.drive.granted() else app.drive.refused()
    }
    private val oldFiles = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { files.value = hasFiles(this) }
    private val notify = registerForActivityResult(ActivityResultContracts.RequestPermission()) { FtpService.start(this) }
    private val bluetooth = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> app.batteries.again(); if (!ok) app.store.say("Allow “Nearby devices” for Simu in Android's settings to see it.") }
    fun askBluetooth() { if (Build.VERSION.SDK_INT >= 31) bluetooth.launch(android.Manifest.permission.BLUETOOTH_CONNECT) }
    /** Whether Simu may use files; checked again every time it comes back. */
    val files = mutableStateOf(false)

    /** The start video is on. */
    val boot = mutableStateOf(false)
    /** It is over, and the dashboard comes up from black. */
    private val dark = mutableStateOf(false)
    @Composable fun Dawn() { if (dark.value) FromBlack { dark.value = false } }
    /** The person doesn't want to see the rest: it fades, and then it is over. */
    val skipped = mutableStateOf(false)
    fun skip() { if (boot.value) skipped.value = true }
    fun booted() {
        if (!boot.value) return
        skipped.value = false
        boot.value = false
        dark.value = true
        app.music.waits = false
        app.music.update()
    }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        // Something saved means Android brings Simu back, for example after a game that needed the memory. That is no fresh start.
        boot.value = saved == null && app.boots && intent?.action != Intent.ACTION_SEND
        if (saved == null) { shared(intent); alerted(intent) }
        app.music.waits = boot.value
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        enableEdgeToEdge()
        pads.heard = { if (it == Pad.A || it == Pad.START) app.sounds.play(Sound.SELECT) else if (it == Pad.B) app.sounds.play(Sound.BACK) }
        pads.moved = { app.sounds.play(Sound.CHANGE) }
        pads.select = { if (nav.ask != null) false else { nav.side = false; if (nav.pages.isEmpty() && nav.tab == FRIENDS) findPeople(this) else search(nav); app.sounds.play(Sound.SELECT); true } }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (boot.value) skip() else if (!pads.send(Pad.B)) leave() }
        })
        setContent { CompositionLocalProvider(LocalPads provides pads) { Root(this) } }
    }

    private val songPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) app.store.scope.launch {
            val ok = app.music.choose(uri)
            runOnUiThread { if (ok) app.music.update(again = true) else app.store.say("Android can't play that file.") }
        }
    }
    fun pickSong() { runCatching { songPicker.launch(arrayOf("audio/*")) }.onFailure { app.store.say("This device has no file picker.") } }

    /** One picker for each kind of file; then is what to do with the choice. */
    private var then: (Uri) -> Unit = {}
    private val filePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) then(uri) }
    private fun pick(type: String, op: (Uri) -> Unit) { then = { uri -> app.store.scope.launch { op(uri) } }; runCatching { filePicker.launch(arrayOf(type)) }.onFailure { app.store.say("This device has no file picker.") } }

    fun pickSong(e: Entry) = pick("audio/*") { uri ->
        app.store.say(if (!app.songs.choose(e, uri)) "Android can't play that file." else if (app.store.settings.on("music", true)) "Song set for ${e.title}" else "Song set. Turn on Music in Display and controls to hear it.")
    }
    private val backupPlace = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri -> if (uri != null) app.store.scope.launch { app.cardBackup.choose(uri) } }
    fun makeBackup() { runCatching { backupPlace.launch(CardBackup.TITLE) }.onFailure { app.store.say("This device has no file picker.") } }
    private val savesPlace = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        // Written down, because Simu may be closed while the picker is open.
        val (kind, n, both) = app.store.settings["backup.picking"].split(' ').takeIf { it.size == 3 } ?: return@registerForActivityResult
        app.store.settings["backup.picking"] = ""
        val x = app.backups.both.first { it.kind == kind }
        if (uri != null) app.store.scope.launch {
            val why = x.choose(n.toInt(), uri)
            ui { if (why != null) nav.ask = Choose("Not this file", why, Icons.Default.Warning, listOf(Item("Choose again") { makeBackup(x, n.toInt(), both == "1") }, Item("Cancel") {})) else if (both == "1") makeBackup(x, 2, false) else app.store.scope.launch { x.run(always = true) } }
        } else if (x.on) app.store.scope.launch { x.run(always = true) }
    }
    /** both: the second file is asked for right after the first. */
    fun makeBackup(x: SaveBackup, n: Int, both: Boolean) {
        app.store.settings["backup.picking"] = "${x.kind} $n ${if (both) 1 else 0}"
        runCatching { savesPlace.launch(SaveBackup.title(x.kind, n)) }.onFailure { app.store.say("This device has no file picker.") }
    }
    private val savesThere = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> if (uris.isNotEmpty()) app.store.scope.launch {
        val n = app.backups.both.sumOf { it.link(uris) }
        // The file of 0.25.0 only had memory cards.
        val cards = if (n > 0) null else uris.firstNotNullOfOrNull { u -> runCatching { app.cardBackup.bring(contentResolver.openInputStream(u)!!) }.getOrNull() }
        ui { if (n > 0) nav.open(ListPage("saves")) else nav.ask = Choose("Backup", when (cards) { null -> "Simu couldn't read a backup in that. Is the whole file there, and are you online?"; 0 -> "Every memory card in it is here already."; else -> "${plural(cards, "memory card")} came back." }, Icons.Default.Warning, listOf(Item("OK") {})) }
    } }
    fun openBackups() { runCatching { savesThere.launch(arrayOf("application/zip", "application/octet-stream", "application/x-zip-compressed")) }.onFailure { app.store.say("This device has no file picker.") } }

    /** Any file: its name, and how to read it. */
    fun pickFile(use: (String, () -> java.io.InputStream) -> Unit) = pick("*/*") { uri ->
        val name = runCatching { contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null } }.getOrNull() ?: uri.lastPathSegment.orEmpty()
        use(name) { contentResolver.openInputStream(uri)!! }
    }
    /** use answers false when it isn't a picture. */
    fun pickPicture(use: (ByteArray) -> Boolean) = pick("image/*") { uri ->
        app.store.say(if (runCatching { use(contentResolver.openInputStream(uri)!!.use { it.readBytes() }) }.getOrDefault(false)) "Picture changed" else "That picture couldn't be loaded.")
    }

    override fun onPause() { super.onPause(); app.music.hide(); app.batteries.stop() }
    override fun onStop() { super.onStop(); app.drafts.save(); booted(); if (!isChangingConfigurations) app.left() }

    override fun onResume() {
        super.onResume()
        app.music.show()
        app.batteries.start()
        files.value = hasFiles(this)
        app.emulators.refresh()
        app.resumed()
        still()
        offerReview(this)
    }

    /** Home was pressed during a game, and now Simu is opened again: the game waits behind it. */
    private fun still() {
        val game = app.emulators.running() ?: return
        if (nav.ask != null) return
        val name = game.ifEmpty { "RetroArch" }
        nav.ask = Choose("$name is still open", items = listOf(
            Item("Resume") { app.emulators.back(this) },
            Item("Close it", if (game.isEmpty()) "" else "What the game saved itself is kept") { app.emulators.back(this, close = true) },
        ))
    }

    override fun onWindowFocusChanged(focus: Boolean) {
        super.onWindowFocusChanged(focus)
        if (focus) WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    /** A picture that another app, such as the browser, shares with Simu. Any app can send one, so it only goes where the person just asked for one. */
    private fun shared(i: Intent?) {
        if (i?.action != Intent.ACTION_SEND) return
        val uri = IntentCompat.getParcelableExtra(i, Intent.EXTRA_STREAM, Uri::class.java)?.takeIf { it.scheme == "content" }
        app.store.scope.launch {
            val ok = app.art.shared { contentResolver.openInputStream(uri!!)!!.use { it.readBytes() } }
            if (ok == true) runOnUiThread { val p = nav.pages.lastOrNull(); if (p is ArtPage) { nav.back(); p.rest?.firstOrNull()?.let { nav.open(p.copy(kind = it, rest = p.rest.drop(1))) } } }
            app.store.say(when (ok) { true -> "Picture set"; false -> "That picture couldn't be loaded. Try to share the image itself, not the page."; null -> "First choose what the picture is for: open Choose artwork, then Google." })
        }
    }

    /** From an alert: someone follows the person. */
    private fun alerted(i: Intent?) { AlertMessage.person(i?.getStringExtra(Alerts.PERSON))?.let { h -> i?.removeExtra(Alerts.PERSON); nav.open(PersonPage(h)) } }

    /** The home button while Simu is the home screen. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        shared(intent)
        alerted(intent)
        if (intent.hasCategory(Intent.CATEGORY_HOME)) { nav.ask = null; nav.side = false; nav.pages.clear(); nav.tab = 0 }
    }

    /** The gamepad that was used last, for the pages about controls. */
    val pad = MutableStateFlow(PadMap.of(emptyList(), emptyList()))
    private var padSeen: String? = null
    private val ear = PadEar()
    fun lookAtPad(d: InputDevice? = PadMap.gamepad()) {
        val which = "${d?.vendorId} ${d?.productId} ${d?.name}"
        if (which == padSeen) return
        padSeen = which
        app.store.scope.launch { pad.value = PadMap.load(app.emulators.retro, d) }
    }
    private fun hear(l: Press, id: Int) { nav.ask = null; app.sounds.play(Sound.SELECT); l.heard(id) }

    private fun listen(l: Press, e: KeyEvent): Boolean {
        val fromPad = e.isFromSource(InputDevice.SOURCE_GAMEPAD) || e.isFromSource(InputDevice.SOURCE_JOYSTICK)
        if ((e.keyCode == KeyEvent.KEYCODE_BACK && !fromPad) || e.keyCode == KeyEvent.KEYCODE_ESCAPE) { if (e.action == KeyEvent.ACTION_UP) nav.ask = null; return true }
        val id = pad.value.key(e.keyCode) ?: return if (fromPad || KeyEvent.isGamepadButton(e.keyCode)) true else super.dispatchKeyEvent(e)
        if (e.action == KeyEvent.ACTION_DOWN) { if (e.repeatCount == 0 && ear.down(id)) hear(l, id) } else ear.up(id)
        return true
    }

    override fun dispatchGenericMotionEvent(e: MotionEvent): Boolean {
        if (!e.isFromSource(InputDevice.SOURCE_JOYSTICK) || e.action != MotionEvent.ACTION_MOVE) return super.dispatchGenericMotionEvent(e)
        val new = ear.moved(pad.value.held(e::getAxisValue))
        val l = nav.ask as? Press ?: return super.dispatchGenericMotionEvent(e)
        if (new != null) hear(l, new)
        return true      // or Android makes arrow keys of it
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        (nav.ask as? Press)?.let { return listen(it, e) }
        pad.value.key(e.keyCode)?.let { if (e.action == KeyEvent.ACTION_DOWN) ear.down(it) else ear.up(it) }
        // Writing with a real keyboard: these belong to the text, and Ctrl and Enter send it.
        if (nav.ask is Words && e.keyCode in listOf(KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_PAGE_DOWN))
            return if (e.isCtrlPressed) { if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) pads.send(Pad.START); true } else super.dispatchKeyEvent(e)
        val p = padOf(e.keyCode, app.store.settings.on("swap")) ?: return super.dispatchKeyEvent(e)
        val moves = p in setOf(Pad.UP, Pad.DOWN, Pad.LEFT, Pad.RIGHT, Pad.L, Pad.R)
        if (boot.value) {
            // Not by a direction: a stick that drifts would do it.
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0 && !moves) skip()
            return true
        }
        if (e.action == KeyEvent.ACTION_DOWN) {
            if (e.repeatCount > 0 && !moves) return true
            if (pads.send(p)) return true
            if (p == Pad.B && nav.ask == null && nav.pages.isEmpty()) { leave(); return true }
            return super.dispatchKeyEvent(e)
        }
        // The matching key-up must not click anything either, unless someone is typing.
        return if (nav.ask is Type || nav.ask is Words) super.dispatchKeyEvent(e) else true
    }

    fun askFiles() {
        if (Build.VERSION.SDK_INT >= 30) {
            runCatching { startActivity(Intent(ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))) }
                .recoverCatching { startActivity(Intent(ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
        } else oldFiles.launch(arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE, android.Manifest.permission.WRITE_EXTERNAL_STORAGE))
    }

    fun askNotify() { if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) alertsAllowed.launch(android.Manifest.permission.POST_NOTIFICATIONS) }
    private val alertsAllowed = registerForActivityResult(ActivityResultContracts.RequestPermission()) { app.alerts.sync() }

    fun startFtp() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) notify.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        else FtpService.start(this)
    }

    fun connectDrive() = app.drive.turnOn(this, drivePermission)

    private val homeAlias get() = ComponentName(this, "com.simu.app.HomeAlias")
    fun isHome() = packageManager.getComponentEnabledSetting(homeAlias) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED &&
        packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName == packageName
    /** To Android's home screen. Simu stays open behind it, as it was. Nowhere to go when Simu itself is the home screen. */
    private fun leave() {
        if (isHome()) return
        app.sounds.play(Sound.BACK)
        runCatching { startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure { moveTaskToBack(true) }
    }
    fun offersHome() = packageManager.getComponentEnabledSetting(homeAlias) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    fun offerHome(on: Boolean) {
        packageManager.setComponentEnabledSetting(homeAlias, if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
        if (on) runCatching { startActivity(Intent(ACTION_HOME_SETTINGS)) }
    }

    fun browse(url: String) { runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }.onFailure { app.store.say("Open $url in a browser") } }

    fun play(g: Game) {
        val nether = Emulators.NETHERSX2
        val pkg = app.emulators.find(nether)
        if (pkg == null || app.emulators.chosen(g) != nether.id || app.store.settings.on("nether.told")) return start(g)
        nav.ask = Choose("Once, before the first game", netherHelp(Emulators.folder(g)), Icons.Default.Warning, listOf(Item("Open NetherSX2") { app.emulators.open(this, pkg) }, Item("Done, play ${g.title}") { app.store.settings["nether.told"] = "1"; start(g) }))
    }
    private fun start(g: Game) {
        if (app.emulators.running() != null) return still()
        if (app.emulators.leaving()) { app.store.scope.launch { app.emulators.gone(); runOnUiThread { ready(g) } }; return }
        ready(g)
    }
    private fun ready(g: Game) = withBios(this, g) { fetched(g) }
    private fun fetched(g: Game) {
        val core = app.emulators.missing(g) ?: return saves(g)
        getCore(core, g.system) { saves(g) }
    }
    fun getCore(core: String, system: String, then: () -> Unit) {
        val retro = app.emulators.retro
        if (retro.abi == null) { nav.ask = Choose("RetroArch can't run here", "It needs a 64-bit device.", Icons.Default.Warning, listOf(Item("OK") {})); return }
        val wait = Progress("Getting the core for this game", Icons.Default.Download, retro.work) { retro.stop() }
        retro.fetch(core) { why -> runOnUiThread {
            if (nav.ask === wait) nav.ask = null
            if (why != null) nav.ask = Choose("No core yet", why, Icons.Default.Warning, listOf(Item("OK") {}, Item("Choose another emulator") { nav.open(ListPage("core:$system")) }))
            else if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) then()
        } }
        nav.ask = wait
    }
    /** Before the first PSP game: what was played in the PPSSPP app goes on here. */
    private fun saves(g: Game) { if (app.emulators.chosen(g) != RetroFiles.PSP || app.store.settings.on(PspSaves.DONE)) started(g) else bringSaves(this, null, g) { started(g) } }
    /** The memory cards are put in before a PS1 or PS2 game, and copied. */
    private fun started(g: Game) = if (Emulators.ALONE.any { it.id == app.emulators.chosen(g) && it.id != Emulators.PPSSPP.id }) withCards(g) else newerSaves(this, g) { withCards(g) }
    private fun withCards(g: Game) {
        val with = app.emulators.chosen(g)
        if (g.system !in Cards.SYSTEMS || Emulators.ALONE.any { it.id == with }) return go(g, null)
        app.store.scope.launch {
            val slots = runCatching { app.cards.put(with, g.system) }
            runOnUiThread { slots.fold({ go(g, it) }) { e -> nav.ask = Choose("Couldn't start ${g.title}", e.message ?: "The memory cards couldn't be copied.", Icons.Default.Warning, listOf(Item("OK") {}, Item("Memory cards") { nav.open(ListPage("cards")) })) } }
        }
    }
    private fun go(g: Game, cards: Cards.Slots?) {
        app.store.scope.launch { app.ra.prepare(g) }
        app.emulators.launch(this, g, cards)?.let { why -> nav.ask = Choose("Couldn't start ${g.title}", why, Icons.Default.Warning, listOf(Item("OK") {}, Item("Choose another emulator") { nav.open(ListPage("core:${g.system}")) })) }
    }
    private val leaving = ArrayDeque<AndroidApp>()
    private val uninstalled = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { uninstallNext() }
    private fun uninstallNext() { val x = leaving.removeFirstOrNull() ?: return; runCatching { uninstalled.launch(Intent(Intent.ACTION_DELETE, Uri.parse("package:${x.pkg}"))) } }
    /** Android asks about each app, one after the other. */
    fun uninstall(list: List<AndroidApp>) { leaving.clear(); leaving += list; uninstallNext() }
    fun uninstall(x: AndroidApp) { runCatching { startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${x.pkg}"))) } }
    fun play(a: AndroidApp) { app.emulators.launch(this, a)?.let { app.store.say(it) } }
}

fun netherHelp(folder: String) = "NetherSX2 only opens games from folders you gave it. Add this one to its game folders:\n$folder\nChoose exactly this folder, not the one above it."

/** What a page says about the game in front. */
@Composable fun Over(nav: Nav, e: Entry?) = DisposableEffect(e?.id) { nav.over = e; onDispose { nav.over = null } }

/** The screenshot of the game in front, a moment after the selection rests there; and its song a little later. */
@Composable private fun Behind(a: MainActivity, look: Look, covers: (Boolean) -> Unit) {
    val v by a.app.art.version.collectAsStateWithLifecycle()
    val songs by a.app.songs.version.collectAsStateWithLifecycle()
    val over = a.nav.over
    // With its date: a new picture has the same name.
    var shown by remember { mutableStateOf<Pair<File, Long>?>(null) }
    LaunchedEffect(over?.id, v) { delay(150); shown = over?.let { a.app.art.art(it, Kind.SCREEN) }?.let { it to it.lastModified() } }
    LaunchedEffect(shown != null) { if (shown != null) delay(400); covers(shown != null) }
    LaunchedEffect(over?.id, songs) { delay(500); a.app.music.visit(over?.let(a.app.songs::of)) }
    Crossfade(shown, animationSpec = tween(350), label = "behind") { s -> if (s != null) Box(Modifier.fillMaxSize().testTag("behind")) { Picture(s.first, Modifier.fillMaxSize()); Scrim(look) } }
}

@Composable fun Root(a: MainActivity) {
    if (a.boot.value) return BootVideo(a)
    val settings by a.app.store.settings.all.collectAsStateWithLifecycle()
    val look = LOOKS.firstOrNull { it.id == settings["look"] } ?: LOOKS[0]
    val nav = a.nav
    MaterialTheme {
        CompositionLocalProvider(LocalLook provides look) {
            Box(Modifier.fillMaxSize()) {
                // Nobody sees it flow behind a screenshot. Who turned animations off in Android doesn't want it at all.
                var covered by remember { mutableStateOf(false) }
                Backdrop(look, settings["flow"] != "0" && !covered && android.animation.ValueAnimator.areAnimatorsEnabled())
                Behind(a, look) { covered = it }
                val page = nav.pages.lastOrNull()
                key(page?.key) {
                    val show = remember { Animatable(0f) }
                    LaunchedEffect(Unit) { show.animateTo(1f, tween(220)) }
                    Box(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 20.dp, vertical = 8.dp).graphicsLayer { alpha = show.value; translationX = (1 - show.value) * 60 * density }) {
                        if (page == null) Dashboard(a) else PageView(a, page)
                    }
                }
                PowerView(a.app.batteries, a.app.net, Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(end = 22.dp, top = 4.dp))
                val power by a.app.batteries.state.collectAsStateWithLifecycle()
                LaunchedEffect(power.locked, nav.ask) {
                    if (!power.locked || nav.ask != null || settings["bluetooth.asked"] == "1") return@LaunchedEffect
                    a.app.store.settings["bluetooth.asked"] = "1"
                    nav.ask = Choose("Show the battery of your headphones?", "Android calls this access to nearby devices. Simu only uses it to read the battery level.", items = listOf(Item("Allow") { a.askBluetooth() }, Item("Not now") {}))
                }
                val update by a.app.updater.state.collectAsStateWithLifecycle()
                LaunchedEffect(update.ready) {
                    val v = update.ready ?: return@LaunchedEffect
                    if (settings["update.heard"] != v) { a.app.store.settings["update.heard"] = v; a.app.sounds.play(Sound.UPDATE) }
                    // Where Android allows it, the update goes in by itself when Simu is left. Otherwise ask, once per version.
                    if (settings["update.auto"] == "0" || settings["update.asked"] == v || a.app.updater.canInstallQuietly() || nav.ask != null) return@LaunchedEffect
                    a.app.store.settings["update.asked"] = v
                    nav.ask = Choose("Simu $v is ready", "Android asks you to confirm this first update. Later ones go in by themselves when you leave Simu.", items = listOf(Item("Update now") { a.app.updater.install() }, Item("Later") {}))
                }
                val left = settings[AccountStore.LEFT].orEmpty()
                LaunchedEffect(left) { if (left.isNotEmpty()) { a.app.store.say(left); a.app.store.settings[AccountStore.LEFT] = "" } }
                val asks by a.app.wins.asks.collectAsStateWithLifecycle()
                LaunchedEffect(asks, nav.ask) { if (asks && nav.ask == null) { a.app.wins.asks.value = false; nav.ask = askForPictures(a) } }
                val done by a.app.converter.done.collectAsStateWithLifecycle()
                LaunchedEffect(done, nav.ask) { done?.let { if (nav.ask == null) { a.app.converter.done.value = null; nav.ask = converted(a, it) } } }
                val notices by a.app.store.notice.collectAsStateWithLifecycle()
                val won by a.app.diamonds.show.collectAsStateWithLifecycle()
                val diamond = won.firstOrNull().takeIf { nav.ask == null }
                // A message waits until the diamond is gone.
                val notice = notices.takeIf { diamond == null }
                notice?.let { t ->
                    LaunchedEffect(t) { delay(2500L + (t.title + t.text).length * 40); a.app.store.notice.compareAndSet(t, null) }
                }
                Side(a)
                nav.ask?.let { q -> key(q) { AskOverlay(q) { if (nav.ask === q) nav.ask = null } } }
                notice?.let { NoticeView(it) }
                diamond?.let { d -> key(d) { LaunchedEffect(Unit) { a.app.sounds.play(Sound.TROPHY) }; DiamondShow(d.title, touch = true) { a.app.diamonds.seen(d) } } }
                a.Dawn()
            }
        }
    }
}
