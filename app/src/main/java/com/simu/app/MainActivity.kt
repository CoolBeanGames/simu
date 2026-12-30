package com.simu.app

import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings.ACTION_HOME_SETTINGS
import android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION
import android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.android.gms.auth.api.identity.Identity
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Where the person is. Pages lie on top of the four tabs. */
sealed interface Page { val key: String }
data class SystemPage(val id: String) : Page { override val key get() = "system/$id" }
data class SearchPage(val text: String) : Page { override val key get() = "search/$text" }
data class GamePage(val game: Game) : Page { override val key get() = "game/${game.id}" }
data class RaPage(val id: Int) : Page { override val key get() = "ra/$id" }
data class CoverPage(val game: Game, val title: String) : Page { override val key get() = "cover/${game.id}/$title" }
data class FolderPage(val path: String, val done: (String) -> Unit) : Page { override val key get() = "folder/$path" }
/** A plain list, such as one group of settings. */
data class ListPage(val id: String) : Page { override val key get() = "list/$id" }

class Nav {
    var tab by mutableIntStateOf(0)
    val pages = mutableStateListOf<Page>()
    var ask by mutableStateOf<Ask?>(null)
    private val spots = HashMap<String, MutableIntState>()
    /** Remembers which entry of each page was selected. */
    fun spot(key: String) = spots.getOrPut(key) { mutableIntStateOf(0) }
    fun open(p: Page) { spots.remove(p.key); pages += p }
    fun back(): Boolean = pages.removeLastOrNull() != null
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
    /** Whether Simu may use files; checked again every time it comes back. */
    val files = mutableStateOf(false)

    /** The start video is on. */
    val boot = mutableStateOf(false)
    fun booted() {
        if (!boot.value) return
        boot.value = false
        app.music.waits = false
        app.music.update()
    }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        // Something saved means Android brings Simu back, for example after a game that needed the memory. That is no fresh start.
        boot.value = saved == null && app.boots
        app.music.waits = boot.value
        enableEdgeToEdge()
        turn()
        pads.heard = { if (it == Pad.A || it == Pad.START) app.sounds.play(Sound.SELECT) else if (it == Pad.B) app.sounds.play(Sound.BACK) }
        pads.moved = { app.sounds.play(Sound.CHANGE) }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (boot.value) booted() else if (!pads.send(Pad.B) && !isHome()) moveTaskToBack(true) }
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

    override fun onPause() { super.onPause(); app.music.hide() }
    override fun onStop() { super.onStop(); booted(); if (!isChangingConfigurations) app.left() }

    override fun onResume() {
        super.onResume()
        app.music.show()
        files.value = hasFiles(this)
        app.emulators.refresh()
        app.resumed()
    }

    override fun onWindowFocusChanged(focus: Boolean) {
        super.onWindowFocusChanged(focus)
        if (focus) WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    /** The home button while Simu is the home screen. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.hasCategory(Intent.CATEGORY_HOME)) { nav.ask = null; nav.pages.clear(); nav.tab = 0 }
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val p = padOf(e.keyCode, app.store.settings.on("swap")) ?: return super.dispatchKeyEvent(e)
        val moves = p in setOf(Pad.UP, Pad.DOWN, Pad.LEFT, Pad.RIGHT, Pad.L, Pad.R)
        if (boot.value) {
            // Not by a direction: a stick that drifts would do it.
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0 && !moves) booted()
            return true
        }
        if (e.action == KeyEvent.ACTION_DOWN) {
            if (e.repeatCount > 0 && !moves) return true
            return pads.send(p) || super.dispatchKeyEvent(e)
        }
        // The matching key-up must not click anything either, unless someone is typing.
        return if (nav.ask is Type) super.dispatchKeyEvent(e) else true
    }

    /** Landscape unless the person chose something else. */
    fun turn() {
        requestedOrientation = when (app.store.settings["turn"]) {
            "auto" -> ActivityInfo.SCREEN_ORIENTATION_FULL_USER
            "portrait" -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            else -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
    }

    fun askFiles() {
        if (Build.VERSION.SDK_INT >= 30) {
            runCatching { startActivity(Intent(ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))) }
                .recoverCatching { startActivity(Intent(ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
        } else oldFiles.launch(arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE, android.Manifest.permission.WRITE_EXTERNAL_STORAGE))
    }

    fun startFtp() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) notify.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        else FtpService.start(this)
    }

    fun connectDrive() = app.drive.turnOn(this, drivePermission)

    private val homeAlias get() = ComponentName(this, "com.simu.app.HomeAlias")
    fun isHome() = packageManager.getComponentEnabledSetting(homeAlias) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED &&
        packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName == packageName
    fun offersHome() = packageManager.getComponentEnabledSetting(homeAlias) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    fun offerHome(on: Boolean) {
        packageManager.setComponentEnabledSetting(homeAlias, if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
        if (on) runCatching { startActivity(Intent(ACTION_HOME_SETTINGS)) }
    }

    fun browse(url: String) { runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }.onFailure { app.store.say("Open $url in a browser") } }

    fun play(g: Game) { app.emulators.launch(this, g)?.let { why -> nav.ask = Choose("Couldn't start ${g.title}", why, Icons.Default.Warning, listOf(Item("OK") {}, Item("Emulator settings") { nav.open(ListPage("emulators")) })) } }
    fun play(a: AndroidApp) { app.emulators.launch(this, a)?.let { app.store.say(it) } }
}

@Composable fun Root(a: MainActivity) {
    if (a.boot.value) return BootVideo(a)
    val settings by a.app.store.settings.all.collectAsStateWithLifecycle()
    val look = LOOKS.firstOrNull { it.id == settings["look"] } ?: LOOKS[0]
    val nav = a.nav
    MaterialTheme {
        CompositionLocalProvider(LocalLook provides look) {
            Box(Modifier.fillMaxSize()) {
                Backdrop(look)
                val page = nav.pages.lastOrNull()
                key(page?.key) {
                    val show = remember { Animatable(0f) }
                    LaunchedEffect(Unit) { show.animateTo(1f, tween(220)) }
                    Box(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 20.dp, vertical = 8.dp).graphicsLayer { alpha = show.value; translationX = (1 - show.value) * 60 * density }) {
                        if (page == null) Dashboard(a) else PageView(a, page)
                    }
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
                val done by a.app.converter.done.collectAsStateWithLifecycle()
                LaunchedEffect(done, nav.ask) { done?.let { if (nav.ask == null) { a.app.converter.done.value = null; nav.ask = converted(a, it) } } }
                val notice by a.app.store.notice.collectAsStateWithLifecycle()
                notice?.let { t ->
                    LaunchedEffect(t) { delay(2500L + (t.title + t.text).length * 40); a.app.store.notice.compareAndSet(t, null) }
                }
                nav.ask?.let { q -> key(q) { AskOverlay(q) { if (nav.ask === q) nav.ask = null } } }
                notice?.let { NoticeView(it) }
            }
        }
    }
}
