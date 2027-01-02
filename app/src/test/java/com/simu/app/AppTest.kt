package com.simu.app

import kotlinx.coroutines.launch
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.KeyEvent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Compress
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files

/** The app without the real network. */
open class TestApp : App() {
    override val boots = false
    override val http = object : Http() {
        override fun open(url: String): InputStream = web(url)
        override fun bytes(url: String, headers: Map<String, String>, method: String, body: ByteArray?): ByteArray = if (url.startsWith("http://127.0.0.1")) super.bytes(url, headers, method, body) else fake?.takeIf { url == RaOffline.SERVER || url.startsWith(RetroAchievements.MEDIA) }?.bytes(url, headers, method, body) ?: web(url).readBytes()
    }
    override fun filesAllowed() = true
    override fun pictureServer() = images.url
    /** What RetroArch's code would say, by title. */
    override fun checksum(g: Game) = sums[g.title]
    override fun projects() = Firebase("demo-accounts", "fake", emulator = true) to Firebase("demo-own", "fake", emulator = true)
    override fun sinkApps() = listOf("sink" to "Sink", "pod" to "Pod-Sink").map { (id, t) -> SinkApp(id, t, Firebase("demo-$id", "", emulator = true)) }
    companion object { val images by lazy(::FakeImages); val sums = java.util.concurrent.ConcurrentHashMap<String, String>(); @Volatile var web: (String) -> InputStream = { throw IOException("offline") }; @Volatile var fake: Http? = null }
}

/** Drives the real app on the JVM with gamepad keys. Screens are saved to app/build/screens. Two classes, so they run side by side. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TestApp::class, sdk = [34], qualifiers = "w800dp-h360dp-land-xhdpi")
abstract class UiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    protected val a get() = ui.activity
    protected val store get() = a.app.store
    protected val root: File = Files.createTempDirectory("roms").toFile()

    @Before fun files() {
        a.files.value = true
        org.robolectric.util.ReflectionHelpers.setStaticField(android.os.Build::class.java, "SUPPORTED_ABIS", arrayOf("arm64-v8a", "armeabi-v7a"))
        for (n in listOf("snes/Super Metroid (USA).sfc", "snes/Chrono Trigger (USA).sfc", "snes/Legend of Zelda, The - A Link to the Past (USA).sfc", "snes/EarthBound (USA).sfc", "snes/Donkey Kong Country (USA).sfc", "snes/F-Zero (USA).sfc",
            "psx/Final Fantasy VII (USA) (Disc 1).chd", "psx/Final Fantasy VII (USA) (Disc 2).chd", "psx/Crash Bandicoot (USA).chd", "psp/Lumines (USA).iso", "gba/Metroid Fusion (USA).gba", "arcade/mslug.zip", "genesis/Sonic The Hedgehog (USA).md", "n64/Super Mario 64 (USA).z64"))
            File(root, n).run { parentFile!!.mkdirs(); writeText(n) }
        File(root, "psx/Final Fantasy VII (USA).m3u").writeText("Final Fantasy VII (USA) (Disc 1).chd\nFinal Fantasy VII (USA) (Disc 2).chd")
    }
    /** A scan that still reads the folder would fail in the middle of the next test. */
    @After fun clean() { val end = System.currentTimeMillis() + 5_000; while (store.library.value.scanning && System.currentTimeMillis() < end) Thread.sleep(10); root.deleteRecursively(); TestApp.web = { throw IOException("offline") }; TestApp.sums.clear() }

    protected fun press(vararg keys: Int) = keys.forEach { k ->
        ui.runOnUiThread { a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, k)); a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, k)) }
        ui.waitForIdle()
    }
    protected val A = KeyEvent.KEYCODE_BUTTON_A; protected val B = KeyEvent.KEYCODE_BUTTON_B; protected val X = KeyEvent.KEYCODE_BUTTON_X; protected val Y = KeyEvent.KEYCODE_BUTTON_Y
    protected val up = KeyEvent.KEYCODE_DPAD_UP; protected val down = KeyEvent.KEYCODE_DPAD_DOWN; protected val right = KeyEvent.KEYCODE_DPAD_RIGHT

    /** Lets a fade of the music finish. */
    protected fun faded() { ui.waitForIdle(); shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(1500)) }

    protected fun shot(name: String) {
        ui.waitForIdle()
        val v = a.window.decorView
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        ui.runOnUiThread { v.draw(Canvas(b)) }
        File("build/screens/$name.png").run { parentFile!!.mkdirs(); outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) } }
    }

    protected fun load() {
        store.settings["root"] = root.path
        ui.runOnUiThread { store.rescan() }
        ui.waitUntil(10_000) { !store.library.value.scanning && store.library.value.games.isNotEmpty() }
    }
    protected fun install(vararg p: String) = p.forEach { shadowOf(a.packageManager).installPackage(android.content.pm.PackageInfo().apply { packageName = it; applicationInfo = android.content.pm.ApplicationInfo().apply { packageName = it; enabled = true } }) }
    /** Cores that are on the device already. */
    protected fun cores(vararg names: String) { names.forEach { a.app.emulators.retro.core(it).run { parentFile!!.mkdirs(); writeText(it) } }; a.app.emulators.refresh() }
    protected fun started(): Intent = shadowOf(a).nextStartedActivity
    /** Scrolls the open popup to a line. */
    protected fun see(t: String) { ui.waitForIdle(); if (ui.onAllNodesWithText(t).fetchSemanticsNodes().isEmpty()) ui.onAllNodes(hasScrollAction()).onLast().performScrollToNode(hasText(t)); ui.waitForIdle() }
    protected fun waitText(t: String) = ui.waitUntil(10_000) { ui.onAllNodesWithText(t, substring = true).fetchSemanticsNodes().isNotEmpty() }
}

class GamesUiTest : UiTest() {
    @Test fun startsInLandscapeAndAsksForTheFolder() {
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, a.requestedOrientation)
        ui.onAllNodesWithText("Choose your games folder").onFirst().assertIsDisplayed(); shot("01-start")
        press(A); ui.onNodeWithText("Choose a folder").assertIsDisplayed(); press(B)
        ui.runOnUiThread { a.nav.open(FolderPage(root.path) { store.settings["root"] = it }) }
        waitText("7 folders here are named after a system"); shot("02-folder")
        press(A); assertEquals(root.path, store.settings["root"]); assertTrue(a.nav.pages.isEmpty())
    }

    @Test fun aGamepadReachesAGameAndStartsRetroArch() {
        cores("snes9x"); load()
        press(down); assertEquals(1, a.nav.tab); shot("03-games")
        ui.onAllNodesWithText("Super Nintendo").onFirst().assertIsDisplayed()
        press(A); assertEquals(SystemPage("snes"), a.nav.pages.last()); shot("04-system")
        press(right); ui.onAllNodesWithText("Donkey Kong Country").onFirst().assertIsDisplayed()
        press(Y); assertTrue(store.stats.value.fav("snes/Donkey Kong Country (USA).sfc"))
        press(A)
        val i = started()
        assertEquals("inside Simu", a.packageName, i.component!!.packageName); assertEquals("com.simu.app.RetroActivity", i.component!!.className); assertEquals(0, i.flags and Intent.FLAG_ACTIVITY_CLEAR_TASK)
        assertEquals(File(root, "snes/Donkey Kong Country (USA).sfc").path, i.getStringExtra("ROM"))
        assertTrue(File(i.getStringExtra("LIBRETRO")!!).run { exists() && name == "snes9x_libretro_android.so" })
        assertTrue(File(i.getStringExtra("CONFIGFILE")!!).readLines().containsAll(listOf("menu_driver = \"simu\"", "quit_on_close_content = \"1\"", "menu_swap_ok_cancel_buttons = \"true\"")))
        // Half an hour later the person is back.
        assertTrue(a.app.emulators.ended(System.currentTimeMillis() + 1800_000))
        assertEquals(1, store.stats.value.games["snes/Donkey Kong Country (USA).sfc"]!!.times)
        press(B, B); assertEquals(0, a.nav.tab)
        waitText("Last played"); shot("05-home")
        press(X); shot("22-game-menu"); see("Achievements"); for (gone in listOf("Play", "Select several", "Download achievements")) ui.onNodeWithText(gone).assertDoesNotExist()
        // Y marks it here too, and the popup stays.
        press(Y); assertFalse(store.stats.value.fav("snes/Donkey Kong Country (USA).sfc")); ui.onNodeWithText("Add to favorites").assertIsDisplayed(); press(Y); ui.onNodeWithText("Remove from favorites").assertIsDisplayed(); assertTrue(store.stats.value.fav("snes/Donkey Kong Country (USA).sfc"))
        press(A); waitText("Connect RetroAchievements"); press(B)
        press(X, down, A); assertTrue(a.nav.pages.last() is GamePage); shot("06-game"); press(Y); assertFalse(store.stats.value.fav("snes/Donkey Kong Country (USA).sfc"))
    }

    @Test fun bLeavesSimuFromTheHomeTab() {
        load(); shadowOf(a).clearNextStartedActivities(); press(down); assertEquals(1, a.nav.tab); press(A); assertEquals(1, a.nav.pages.size)
        press(B); press(B); assertEquals("first back to the home tab", 0, a.nav.tab); assertNull(shadowOf(a).nextStartedActivity)
        ui.runOnUiThread { simuMenu(a) }; ui.waitForIdle(); press(B); assertNull(a.nav.ask); assertNull("a popup closes first", shadowOf(a).nextStartedActivity)
        press(B); assertTrue(started().hasCategory(Intent.CATEGORY_HOME)); assertFalse("still open", a.isFinishing); shot("88-home-hints")
        ui.runOnUiThread { a.onBackPressedDispatcher.onBackPressed() }; ui.waitForIdle(); assertTrue(started().hasCategory(Intent.CATEGORY_HOME)); assertFalse(a.isFinishing)
    }

    @Test fun fileNamesShowTheRegion() {
        val long = "A Very Long Name of a Game That Goes On and On - The Second Part of the Whole Story, Special Edition for Everyone Who Waited (Europe) (En,Fr,De,Es,It) (Rev 2).sfc"; File(root, "snes/$long").writeText("x")
        load(); store.change { it.played("d", "snes/Super Metroid (USA).sfc", 60, 5, true) }; waitText("Super Metroid (USA).sfc"); shot("79-file-name-home")
        ui.runOnUiThread { a.nav.open(SystemPage("snes")) }; waitText(long); shot("80-file-name")
        ui.runOnUiThread { a.nav.open(ListPage("display")) }; ui.waitForIdle(); see("File names"); ui.onAllNodesWithText("File names").onFirst().performClick(); assertEquals("0", store.settings["filenames"])
        press(B); ui.onNodeWithText(long).assertDoesNotExist(); press(B); ui.onNodeWithText("Super Metroid (USA).sfc").assertDoesNotExist()
    }

    @Test fun installedCoresDecide() {
        load(); assertEquals("snes9x", a.app.emulators.chosen(Systems["snes"]!!))
        cores("bsnes")
        assertEquals(setOf("bsnes"), a.app.emulators.cores.value)
        assertEquals("bsnes", a.app.emulators.chosen(Systems["snes"]!!))
        val snes = store.library.value.bySystem["snes"]!!.first(); assertNull(a.app.emulators.missing(snes))
        store.settings["core:snes"] = "snes9x"; assertEquals("the person's choice comes first", "snes9x", a.app.emulators.missing(snes))
        ui.runOnUiThread { a.nav.open(ListPage("core:snes")) }; ui.waitForIdle(); shot("89-cores")
        ui.runOnUiThread { a.nav.back(); a.nav.open(ListPage("emulation")) }; ui.waitForIdle(); shot("90-emulation"); see("Logging"); see("RetroArch's main menu"); see("Controllers")
        ui.onNodeWithText("Controllers").performClick(); assertEquals("settings/input_settings", started().getStringExtra(RetroLink.WAY)); assertEquals("no game", "", store.settings["session"])
    }

    @Test fun aMissingCoreIsDownloadedAndThenTheGameStarts() {
        load(); val g = store.library.value.bySystem["gba"]!!.single()
        ui.runOnUiThread { a.play(g) }; waitText("couldn't be downloaded"); shot("91-no-core"); assertNull(shadowOf(a).nextStartedActivity); press(A)
        val asked = java.util.Collections.synchronizedList(ArrayList<String>()); val go = java.util.concurrent.CountDownLatch(1)
        TestApp.web = { url ->
            asked += url; go.await(10, java.util.concurrent.TimeUnit.SECONDS)
            ByteArrayInputStream(java.io.ByteArrayOutputStream().also { o -> java.util.zip.ZipOutputStream(o).use { z -> z.putNextEntry(java.util.zip.ZipEntry("mgba_libretro_android.so")); z.write(ByteArray(300_000) { 7 }) } }.toByteArray())
        }
        ui.runOnUiThread { a.play(g) }; waitText("Getting the core"); shot("92-core-progress"); go.countDown()
        ui.waitUntil(10_000) { shadowOf(a).peekNextStartedActivity() != null }
        assertEquals(listOf("https://buildbot.libretro.com/nightly/android/latest/arm64-v8a/mgba_libretro_android.so.zip"), asked)
        assertEquals(300_000L, File(started().getStringExtra("LIBRETRO")!!).length()); assertNull(a.nav.ask)
        // The next time nothing is downloaded.
        ui.runOnUiThread { a.play(g) }; assertEquals(g.path, started().getStringExtra("ROM")); assertEquals(1, asked.size)
    }

    @Test fun aGameThatStillRunsIsOfferedAgain() {
        val mark = RetroLink.running(a); mark.writeText("Chrono Trigger")
        assertNull("its process is gone: a core crashed", a.app.emulators.running()); assertFalse(mark.exists())
        mark.writeText("Chrono Trigger"); cores("snes9x"); load()
        shadowOf(a.getSystemService(android.app.ActivityManager::class.java)).setProcesses(listOf(android.app.ActivityManager.RunningAppProcessInfo("com.simu.app:retroarch", 5, null)))
        store.settings["session"] = "1 snes/Chrono Trigger (USA).sfc"; ui.runOnUiThread { a.app.resumed() }; assertTrue("it isn't over", store.settings["session"].isNotEmpty())
        ui.runOnUiThread { a.play(store.library.value.bySystem["snes"]!!.first()) }; waitText("Chrono Trigger is still open"); shot("93-still-open"); assertNull(shadowOf(a).nextStartedActivity)
        press(A); started().let { assertEquals("com.simu.app.RetroActivity", it.component!!.className); assertNull(it.action); assertNull(it.getStringExtra("ROM")) }
        ui.runOnUiThread { a.play(store.library.value.bySystem["snes"]!!.first()) }; ui.waitForIdle(); press(down, A); assertEquals(RetroLink.CLOSE, started().action)
    }

    @Test fun retroArchsMenuLooksLikeSimu() {
        val sent = ArrayList<Triple<Int, Int, String?>>()
        fun page(vararg extra: Pair<String, Any>) = RetroPage.of(org.json.JSONObject(mapOf("alive" to 1, "game" to 1, "title" to "Quick Menu", "label" to "content_settings", "quick" to 1, "depth" to 2, "bottom" to 1, "size" to 9, "sel" to 0, "from" to 0,
            "rows" to org.json.JSONArray(listOf("Resume" to "", "Restart" to "", "Close Content" to "", "Take Screenshot" to "", "State Slot" to "0", "Save State" to "", "Load State" to "", "Core Options" to "", "Controls" to "").map { (t, v) -> org.json.JSONObject(mapOf("t" to t, "s" to "What “$t” does", "v" to v, "l" to t.lowercase())) })) + extra).toString())
        val now = androidx.compose.runtime.mutableStateOf(page())
        ui.runOnUiThread { a.setContentView(androidx.compose.ui.platform.ComposeView(a).apply { setBackgroundColor(0xFF2255AA.toInt()); setContent { RetroMenu(now.value, store.settings) { w, n, t -> sent += Triple(w, n, t) } } }) }
        ui.waitForIdle(); shot("94-quick-menu"); ui.onNodeWithText("Save State").assertIsDisplayed()
        ui.onNodeWithText("Save State").performClick(); assertEquals(listOf(Triple(Retro.SELECT, 5, null), Triple(Retro.ACTION, Retro.OK, null)), sent); sent.clear()
        now.value = page("sel" to 8); ui.waitForIdle(); ui.onNodeWithText("Controls").assertIsDisplayed()
        ui.onNodeWithText("Resume").performClick(); assertEquals("the hint, the row is scrolled away", Triple(Retro.ACTION, Retro.CANCEL, null), sent.single()); sent.clear()
        now.value = page("message" to "[3 seconds remaining]\n\nPress a button for\nB Button (down)"); ui.waitForIdle(); shot("95-bind"); now.value = page()
        now.value = page("ask" to "Username", "typed" to "me"); ui.waitForIdle(); shot("96-type"); ui.onNodeWithTag("text").performTextInput("and"); ui.onNodeWithTag("text").performImeAction(); ui.waitForIdle()
        assertEquals(listOf(Triple(Retro.TEXT, 0, "meand")), sent); sent.clear()
        now.value = page("game" to 0, "quick" to 0, "title" to "Video", "note" to "Downloading: mgba 42%"); ui.waitForIdle(); shot("97-settings")
    }

    @Test fun saveStatesShowTheirPictures() {
        val dir = File(a.cacheDir, "states").apply { deleteRecursively(); mkdirs() }; val base = File(dir, "Chrono Trigger (USA).state").path; val t = System.currentTimeMillis()
        fun state(slot: Int, at: Long, shot: Long?) { SaveState.file(base, slot).run { writeText("s"); setLastModified(at) }; if (shot != null) File(SaveState.file(base, slot).path + ".png").run { outputStream().use { o -> android.graphics.Bitmap.createBitmap(256, 224, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF8844CC.toInt()) }.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, o) }; setLastModified(shot) } }
        state(0, t - 90_000_000, t - 90_000_000); state(3, t, t + 1000); state(5, t, t - 3_600_000); state(-1, t, null); File(dir, "Chrono Trigger (USA).state.bak").writeText("x")
        assertEquals("$base.auto", SaveState.file(base, -1).path); assertEquals(base, SaveState.file(base, 0).path); assertNull(SaveState.of(base, 1)); assertNotNull(SaveState.of(base, 3)!!.picture); assertNull("of an earlier state", SaveState.of(base, 5)!!.picture); assertNull(SaveState.of(base, -1)!!.picture)
        assertEquals(setOf(-1, 0, 3, 5), SaveState.all(base).keys)
        fun page(slot: Int, slots: Boolean, sel: Int, rows: List<Pair<String, String>>, size: Int = rows.size) = RetroPage.of(org.json.JSONObject(mapOf("alive" to 1, "game" to 1, "title" to if (slots) "State Slot" else "Quick Menu", "quick" to if (slots) 0 else 1, "depth" to if (slots) 3 else 2, "size" to size, "sel" to sel, "from" to 0, "states" to base, "slot" to slot, "slots" to if (slots) 1 else 0,
            "rows" to org.json.JSONArray(rows.map { (x, v) -> org.json.JSONObject(mapOf("t" to x, "v" to v)) }))).toString())
        val quick = listOf("Resume" to "", "State Slot" to "3", "Save State" to "", "Load State" to ""); val now = androidx.compose.runtime.mutableStateOf(page(3, false, 3, quick))
        ui.runOnUiThread { a.setContentView(androidx.compose.ui.platform.ComposeView(a).apply { setBackgroundColor(0xFF2255AA.toInt()); setContent { RetroMenu(now.value, store.settings) { _, _, _ -> } } }) }
        ui.waitUntil(10_000) { ui.onAllNodesWithTag("state", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }; ui.onNodeWithText("Slot 3").assertIsDisplayed(); Thread.sleep(300); ui.waitForIdle(); shot("129-state-picture")
        now.value = page(7, false, 2, quick); waitText("Empty"); ui.onNodeWithTag("state", useUnmergedTree = true).assertDoesNotExist()
        state(7, t, t); ui.waitUntil(10_000) { ui.onAllNodesWithTag("state", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        now.value = page(3, true, 4, (-1..12).map { "$it" to "" }, 14); ui.waitUntil(10_000) { ui.onAllNodesWithText("Empty").fetchSemanticsNodes().isNotEmpty() }; waitText("Slot 3"); Thread.sleep(300); ui.waitForIdle(); shot("130-state-slots")
        now.value = page(-1, true, 0, (-1..12).map { "$it" to "" }, 14); waitText("Automatic state"); waitText("No picture")
    }

    @Test fun controlsForAConsoleAndForOneGame() {
        load(); val snes = store.library.value.bySystem["snes"]!!; val g = snes.first(); val all = a.app.buttons; val con = all.console("snes")
        PadMap.connected = { true }
        try {
            ui.runOnUiThread { a.nav.open(ButtonsPage("snes", null)) }; waitText("Set all buttons"); shot("131-controls"); assertFalse(all.has(con))
            // B of the console is pressed by A of the gamepad. Now by Y of the gamepad, which did X.
            press(down, down); press(A); assertTrue(a.nav.ask is Press); shot("132-listen"); press(KeyEvent.KEYCODE_BUTTON_Y); assertNull(a.nav.ask)
            all.read(con)!!.let { assertEquals(listOf(9), it.of(0)); assertEquals(listOf(0), it.of(9)) }; assertTrue("input_player1_btn_x = \"0\"" in all.file(con).readLines()); assertTrue("input_player4_btn_b = \"9\"" in all.file(con).readLines())
            // The button that opens the question isn't its answer, and B can be one.
            press(A); assertTrue(a.nav.ask is Press); press(B); assertNull(a.nav.ask); assertEquals(listOf(8), all.read(con)!!.of(0)); assertTrue("still on the page", a.nav.pages.isNotEmpty())
            press(A); ui.runOnUiThread { a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)); a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK)) }; assertNull("Android's Back cancels", a.nav.ask); assertEquals(1, a.nav.pages.size)
            // A game begins with the console's and then has its own.
            ui.runOnUiThread { a.nav.open(ButtonsPage("snes", g)) }; waitText("ONLY FOR THIS GAME"); assertEquals(all.read(con)!!.map, all.now("snes", g).map)
            press(down, down); press(KeyEvent.KEYCODE_BUTTON_START); waitText("No button"); press(down, down, A); assertEquals(emptyList<Int>(), all.read(g.id)!!.of(0)); assertEquals(listOf(8), all.read(con)!!.of(0)); shot("133-controls-game")
            // A game that starts brings both along.
            cores("snes9x"); ui.runOnUiThread { a.play(g) }; assertEquals(listOf(all.file(g.id).path, all.file(con).path, all.namesFile("snes9x", "snes").path), started().getStringArrayExtra(RetroLink.BUTTONS)!!.toList())
            RetroLink.running(a).delete(); store.settings["session"] = ""
            // All in a row; the names are the core's own once a game ran.
            all.namesFile("snes9x", "snes").writeText((listOf("Bee", "Why") + List(22) { "" }).joinToString("\n")); ui.runOnUiThread { a.nav.back(); all.remove(con) }; waitText("Bee")
            ui.runOnUiThread { a.nav.spot("buttons/snes/").intValue = 0 }; ui.waitForIdle(); press(A); waitText("Press the button for Bee"); press(KeyEvent.KEYCODE_BUTTON_X); waitText("Press the button for Why"); press(A); assertNull(a.nav.ask)
            assertEquals(listOf(1), all.read(con)!!.of(0)); assertEquals(listOf(0), all.read(con)!!.of(1))
            all.copy(g.id, "snes/other.sfc"); assertTrue(all.has("snes/other.sfc")); ui.runOnUiThread { a.nav.pages.clear(); a.nav.open(ListPage("controls")) }; waitText("Changed"); shot("134-controls-list")
        } finally { PadMap.connected = { PadMap.gamepad() != null } }
    }

    @Test fun pspOpensInPpssppAndPlaylistsStandForTheirDiscs() {
        load()
        assertEquals(listOf("Crash Bandicoot", "Final Fantasy VII"), store.library.value.bySystem["psx"]!!.map { it.title })
        val g = store.library.value.bySystem["psp"]!!.single()
        assertEquals("without PPSSPP", "ppsspp", a.app.emulators.missing(g))
        install("org.ppsspp.ppsspp"); assertEquals("also with it", "ppsspp", a.app.emulators.chosen(g)); store.settings["core:psp"] = "ppsspp-app"
        assertNull(a.app.emulators.launch(a, g))
        val i = started()
        assertEquals(Intent.ACTION_VIEW, i.action); assertEquals("org.ppsspp.ppsspp.PpssppActivity", i.component!!.className); assertEquals("content", i.data!!.scheme)
        assertTrue(i.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals("psp/Lumines (USA).iso", a.contentResolver.openInputStream(i.data!!)!!.readBytes().decodeToString())
        // PPSSPP reads these by position.
        val columns = arrayOf("_display_name", "_size", "flags", "mime_type", "last_modified")
        a.contentResolver.query(i.data!!, columns, null, null, null)!!.use { assertTrue(it.moveToFirst()); assertEquals("Lumines (USA).iso", it.getString(0)); assertEquals(21L, it.getLong(1)); assertTrue(it.getLong(4) > 0) }
        assertNull(a.contentResolver.query(i.data!!.buildUpon().path("/psp/../../secret").build(), columns, null, null, null))
    }
}

class PspUiTest : UiTest() {
    @Test fun gameCubeGamesRunInSimuAndWiiDiscsDont() {
        fun zip(vararg f: Pair<String, String>) = java.io.ByteArrayOutputStream().also { o -> java.util.zip.ZipOutputStream(o).use { z -> f.forEach { (n, t) -> z.putNextEntry(java.util.zip.ZipEntry(n)); z.write(t.encodeToByteArray()); z.closeEntry() } } }.toByteArray()
        TestApp.web = { u -> when { u.endsWith("/dolphin_libretro_android.so.zip") -> ByteArrayInputStream(zip("dolphin_libretro_android.so" to "core")); u.endsWith("/system/Dolphin.zip") -> ByteArrayInputStream(zip("dolphin-emu/Sys/codehandler.bin" to "c", "dolphin-emu/Sys/GameSettings/G.ini" to "g")); else -> throw IOException("offline") } }
        fun disc(name: String, at: Int, mark: Long, head: Long = 0) = File(root, "gcn/$name").run { parentFile!!.mkdirs(); writeBytes(java.nio.ByteBuffer.allocate(40000).putInt(0, head.toInt()).putInt(at, mark.toInt()).array()) }
        disc("Luigi's Mansion (USA).iso", 0x1C, 0xC2339F3D); disc("Wii Sports (USA).iso", 0x18, 0x5D1C9EA3); disc("Wii Play (USA).rvz", 0x48, 2, 0x52565A01); disc("Pikmin (USA).rvz", 0x48, 1, 0x52565A01); disc("Wii Fit (USA).ciso", 0x8018, 0x5D1C9EA3, 0x4349534F); disc("F-Zero GX (USA).gcz", 4, 0, 0x01C00BB1); disc("Wii Music (USA).gcz", 4, 0x01000000, 0x01C00BB1); disc("x.wbfs", 0, 0)
        load(); val gc = store.library.value.bySystem["gc"]!!; assertEquals(7, gc.size); assertEquals(setOf("Wii Sports", "Wii Play", "Wii Fit", "Wii Music"), gc.filter { Emulators.isWii(it.file) }.map { it.title }.toSet()); assertNull(Systems["wii"])
        ui.runOnUiThread { a.play(gc.first { it.title == "Luigi's Mansion" }) }; ui.waitUntil(20_000) { shadowOf(a).peekNextStartedActivity() != null }; assertTrue(started().getStringExtra("LIBRETRO")!!.endsWith("dolphin_libretro_android.so"))
        @Suppress("DEPRECATION") assertEquals("g", File(android.os.Environment.getExternalStorageDirectory(), "RetroArch/system/dolphin-emu/Sys/GameSettings/G.ini").readText())
        RetroLink.running(a).delete(); ui.runOnUiThread { a.play(gc.first { it.title == "Wii Sports" }) }; waitText("Simu plays GameCube games only"); shot("105-wii")
    }

    @Test fun gamesConvertedOnAPcKeepWhatWasTheirs() {
        load(); File(root, "psx/Spyro (USA).cue").writeText("FILE \"Spyro (USA).bin\" BINARY\n"); File(root, "psx/Spyro (USA).bin").writeText("x"); load(); ui.waitUntil(10_000) { store.library.value.byId["psx/Spyro (USA).cue"] != null }
        val old = store.library.value.byId["psx/Spyro (USA).cue"]!!; toggle(old); store.settings["core:${old.id}"] = "pcsx_rearmed"
        File(root, "psx/Spyro (USA).chd").writeText("chd"); ui.runOnUiThread { store.rescan() }; ui.waitUntil(10_000) { store.library.value.byId["psx/Spyro (USA).chd"] != null }
        ui.waitUntil(10_000) { store.stats.value.fav("psx/Spyro (USA).chd") && store.settings["core:psx/Spyro (USA).chd"].isNotEmpty() }; assertFalse(store.stats.value.fav(old.id)); assertNull("hidden by it", store.library.value.byId[old.id]); assertEquals("pcsx_rearmed", store.settings["core:psx/Spyro (USA).chd"])
        // Once: what the person changes afterwards stays.
        toggle(store.library.value.byId["psx/Spyro (USA).chd"]!!); toggle(old); ui.runOnUiThread { store.rescan() }; ui.waitForIdle(); Thread.sleep(500); assertFalse(store.stats.value.fav("psx/Spyro (USA).chd"))
    }
    private fun toggle(e: Entry) = toggleFav(a, e)

    @Test fun theFirstPspGameBringsItsSavesAndFiles() {
        fun zip(vararg f: Pair<String, String>) = java.io.ByteArrayOutputStream().also { o -> java.util.zip.ZipOutputStream(o).use { z -> f.forEach { (n, t) -> z.putNextEntry(java.util.zip.ZipEntry(n)); z.write(t.encodeToByteArray()); z.closeEntry() } } }.toByteArray()
        val asked = ArrayList<String>()
        TestApp.web = { u -> asked += u; when { u.endsWith("/ppsspp_libretro_android.so.zip") -> ByteArrayInputStream(zip("ppsspp_libretro_android.so" to "core")); u.endsWith("/system/PPSSPP.zip") -> ByteArrayInputStream(zip("PPSSPP/compat.ini" to "c", "PPSSPP/flash0/font/ltn0.pgf" to "f", "../evil" to "x")); else -> throw IOException("offline") } }
        load()
        val stick = File(storages(a).first(), "PSP"); FakePsp.save(stick, "ULUS10002DATA", "hello", 1_700_000_000_000L); FakePsp.state(File(stick, "PPSSPP_STATE/ULUS10002_1.00_0.ppst"), "Lumines", 1_700_000_000_000L)
        val g = store.library.value.bySystem["psp"]!!.single()
        ui.runOnUiThread { a.play(g) }; waitText("Your PSP saves are here"); shot("101-psp-saves")
        ui.onNodeWithText("Play Lumines").performClick(); ui.waitForIdle(); assertEquals(RetroActivity::class.java.name, started().component!!.className); assertTrue(store.settings.on(PspSaves.DONE))
        @Suppress("DEPRECATION") val ra = File(android.os.Environment.getExternalStorageDirectory(), "RetroArch")
        assertEquals("f", File(ra, "system/PPSSPP/flash0/font/ltn0.pgf").readText()); assertEquals("DATA.BIN hello", File(ra, "saves/PPSSPP/PSP/SAVEDATA/ULUS10002DATA/DATA.BIN").readText()); assertArrayEquals(FakePsp.data, FakePsp.unpack(File(ra, "states/PPSSPP/Lumines (USA).state")))
        assertFalse(a.app.emulators.retro.lacksFiles("ppsspp")); assertNull("all here", a.app.emulators.missing(g)); assertEquals(1, asked.count { it.endsWith("/system/PPSSPP.zip") })
        // Without its own files the core still plays: they may come another time.
        File(ra, "system/PPSSPP/compat.ini").delete(); TestApp.web = { throw IOException("offline") }; assertEquals("ppsspp", a.app.emulators.missing(g))
        RetroLink.running(a).delete(); ui.runOnUiThread { a.play(g) }; ui.waitUntil(10_000) { shadowOf(a).peekNextStartedActivity() != null }; assertEquals(RetroActivity::class.java.name, started().component!!.className)
        ui.runOnUiThread { a.nav.open(ListPage("core:psp")) }; ui.waitForIdle(); see("Bring saves from the PPSSPP app"); ui.onNodeWithText("Bring saves from the PPSSPP app").performClick(); waitText("Nothing new to copy"); shot("102-emulators")
    }
}

class SettingsUiTest : UiTest() {
    @Test fun coversAreFetchedAndShown() {
        val png = java.io.ByteArrayOutputStream().also { o -> Bitmap.createBitmap(300, 400, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFFCC5522.toInt()) }.compress(Bitmap.CompressFormat.PNG, 90, o) }.toByteArray()
        TestApp.web = { u -> when {
            u.endsWith("Named_Boxarts/") && "Super%20Nintendo" in u -> ByteArrayInputStream("<a href=\"Super%20Metroid%20%28Japan%2C%20USA%29.png\">x</a><a href=\"EarthBound%20%28USA%29.png\">".encodeToByteArray())
            u.endsWith("/") -> ByteArrayInputStream(ByteArray(0))
            u.endsWith(".png") -> ByteArrayInputStream(png)
            else -> throw IOException("offline")
        } }
        load(); a.app.art.fetchMissing()
        ui.waitUntil(20_000) { a.app.art.progress.value == null }
        val snes = store.library.value.bySystem["snes"]!!
        assertEquals(setOf("Super Metroid", "EarthBound"), snes.filter { a.app.art.cover(it) != null }.map { it.title }.toSet())
        press(down, A, right, right); Thread.sleep(500); shot("07-covers")
    }

    @Test fun retroAchievementsSignInShowsProgress() {
        TestApp.sums["Super Metroid"] = "abc"
        TestApp.web = { u -> ByteArrayInputStream(when {
            "GetUserProfile" in u -> """{"User":"Tester","UserPic":"/UserPic/T.png","TotalPoints":1234,"TotalSoftcorePoints":0}"""
            "CompletionProgress" in u -> """{"Count":1,"Total":1,"Results":[{"GameID":5,"Title":"Super Metroid","ConsoleName":"SNES","ImageIcon":"/i.png","NumAwarded":30,"MaxPossible":40,"HighestAwardKind":null}]}"""
            "RecentAchievements" in u -> """[{"AchievementID":1,"Title":"Morph","Description":"Get the Morph Ball","Points":5,"BadgeName":"1","Date":"2026-12-01","HardcoreMode":1,"GameTitle":"Super Metroid"}]"""
            "GetGameList" in u -> """[{"ID":5,"Title":"Super Metroid","Hashes":["abc"]}]"""
            "GameInfoAndUser" in u -> """{"ID":5,"Title":"Super Metroid","ImageIcon":"/i.png","ImageBoxArt":"/b.png","Achievements":{"1":{"ID":1,"Title":"Morph","Description":"Get the Morph Ball","Points":5,"BadgeName":"1","DisplayOrder":1,"DateEarned":"2026-12-01"},"2":{"ID":2,"Title":"Bombs","Description":"Get bombs","Points":5,"BadgeName":"2","DisplayOrder":2}}}"""
            else -> throw IOException("offline")
        }.encodeToByteArray()) }
        load()
        assertNull(kotlinx.coroutines.runBlocking { a.app.ra.signIn("tester", "key") })
        assertEquals(RaTotals("Tester", 30, 0), store.stats.value.ra.copy(at = 0))
        ui.waitUntil(10_000) { store.profile.value.xp == 35 }      // worked out in the background
        val g = store.library.value.games.first { it.title == "Super Metroid" }
        store.change { it.played("d", g.id, 5000, 9, true) }
        waitText("1 of 2 achievements"); waitText("LAST PLAYED"); shot("08-home-achievements")
        ui.runOnUiThread { a.nav.open(RaPage(5)) }; waitText("Get the Morph Ball"); shot("09-achievements")
        press(right); waitText("Get bombs"); waitText("Not unlocked yet"); press(right, down); waitText("Get bombs"); press(KeyEvent.KEYCODE_DPAD_LEFT); waitText("Get the Morph Ball"); ui.onNodeWithContentDescription("Bombs").performClick(); waitText("Get bombs")
        press(B, down, down, down); waitText("Sign in with Sink"); shot("10-profile"); assertEquals(3, a.nav.tab)
        for (gone in listOf("Awards", "Diamond trophies", "Latest achievements")) ui.onNodeWithContentDescription(gone).assertDoesNotExist()
        ui.runOnUiThread { a.nav.open(ListPage("achievements")) }; waitText("Simu's awards"); waitText("30/40"); shot("135-achievements"); ui.onNodeWithText("Diamond trophies").performClick(); waitText("None yet"); press(B)
        ui.runOnUiThread { store.notice.value = null; a.nav.open(ListPage("awards")) }; waitText("Play your first game"); shot("11-awards")
    }

    @Test fun aVersionThatIsNotSupportedSaysSo() {
        TestApp.sums["Super Metroid"] = "feed"
        TestApp.web = { u -> ByteArrayInputStream(when {
            "GetUserProfile" in u -> """{"User":"Tester","UserPic":"","TotalPoints":1,"TotalSoftcorePoints":0}"""
            "CompletionProgress" in u -> """{"Count":0,"Total":0,"Results":[]}"""
            "RecentAchievements" in u -> "[]"
            "GetGameList" in u -> """[{"ID":5,"Title":"Super Metroid","Hashes":["abc"]}]"""
            "GetGameHashes" in u -> """{"Results":[{"Name":"Super Metroid (Japan, USA).sfc","MD5":"abc"}]}"""
            "GameInfoAndUser" in u -> """{"ID":5,"Title":"Super Metroid","ImageIcon":"/i.png","ImageBoxArt":"/b.png","Achievements":{"1":{"ID":1,"Title":"Morph","Description":"x","Points":5,"BadgeName":"1","DisplayOrder":1}}}"""
            else -> throw IOException("offline")
        }.encodeToByteArray()) }
        load(); assertNull(kotlinx.coroutines.runBlocking { a.app.ra.signIn("tester", "key") })
        val g = store.library.value.games.first { it.title == "Super Metroid" }
        assertEquals(RaMatch(5, false), a.app.ra.match(g)); assertEquals("remembered", RaMatch(5, false), a.app.ra.match(g))
        store.change { it.played("d", g.id, 5000, 9, true) }
        waitText("can't earn achievements"); shot("121-home-unfit")
        ui.runOnUiThread { a.nav.open(GamePage(g)) }; waitText("This version can't earn"); see("This version can't earn achievements"); shot("122-game-unfit")
        assertTrue("nothing to download", ui.onAllNodesWithText("Download achievements").fetchSemanticsNodes().isEmpty())
        ui.onNodeWithText("This version can't earn achievements").performClick(); ui.waitUntil(10_000) { a.nav.ask != null }; waitText("Super Metroid (Japan, USA).sfc"); shot("123-unfit")
        // The right file in its place is noticed.
        ui.runOnUiThread { a.nav.ask = null }; g.file.writeText("another version"); TestApp.sums["Super Metroid"] = "abc"; assertEquals(RaMatch(5, true), a.app.ra.match(g))
        TestApp.sums.clear(); g.file.writeText("a third one, unreadable"); assertFalse("an unknown checksum is not a fit", a.app.ra.match(g)!!.fits == true)
    }

    @Test fun aGameWithEverythingIsADiamond() {
        var won = ""
        TestApp.web = { u -> ByteArrayInputStream(when {
            "GetUserProfile" in u -> """{"User":"Tester","UserPic":"","TotalPoints":1,"TotalSoftcorePoints":0}"""
            "CompletionProgress" in u -> """{"Count":2,"Total":2,"Results":[{"GameID":5,"Title":"Old One","ConsoleName":"SNES","ImageIcon":"/i.png","NumAwarded":40,"MaxPossible":40,"HighestAwardKind":"mastered"},{"GameID":6,"Title":"Crash Bandicoot","ConsoleName":"PlayStation","ImageIcon":"/i.png","NumAwarded":${if (won == "") 9 else 10},"MaxPossible":10,"HighestAwardKind":null}$won]}"""
            "RecentAchievements" in u -> "[]"
            else -> throw IOException("offline")
        }.encodeToByteArray()) }
        load(); assertNull(kotlinx.coroutines.runBlocking { a.app.ra.signIn("tester", "key") })
        assertEquals("those from before are not celebrated", emptyList<Diamond>(), a.app.diamonds.show.value); assertEquals(1, store.stats.value.ra.mastered)
        // One RetroArch has shown already, and one it hasn't.
        RetroLink.diamonds(a.app).writeText("8\n"); won = """,{"GameID":8,"Title":"Shown","ConsoleName":"SNES","ImageIcon":"/i.png","NumAwarded":3,"MaxPossible":3,"HighestAwardKind":null}"""
        ui.mainClock.autoAdvance = false
        kotlinx.coroutines.runBlocking { a.app.ra.refresh() }
        assertEquals(listOf("Crash Bandicoot"), a.app.diamonds.show.value.map { it.title }); assertEquals(3, store.stats.value.ra.mastered)
        ui.mainClock.advanceTimeByFrame(); ui.mainClock.advanceTimeByFrame()
        for ((n, ms) in listOf(450L, 400L, 700L, 2200L).withIndex()) { ui.mainClock.advanceTimeBy(ms); shot("124-diamond-$n") }
        ui.onNodeWithText("DIAMOND TROPHY").assertIsDisplayed(); ui.onNodeWithText("Crash Bandicoot").assertExists()
        ui.mainClock.autoAdvance = true; press(A); ui.waitUntil(10_000) { a.app.diamonds.show.value.isEmpty() }; ui.onNodeWithTag("diamond").assertDoesNotExist()
        kotlinx.coroutines.runBlocking { a.app.ra.refresh() }; assertEquals("only once", 0, a.app.diamonds.show.value.size)
        ui.runOnUiThread { a.nav.tab = 2; a.nav.open(ListPage("diamonds")) }; waitText("3 games"); shot("125-diamonds"); ui.onNodeWithText("Old One").assertIsDisplayed()
        val p = RetroPage.of("""{"alive":0,"game":1,"diamond":1,"diamondId":6,"diamondTitle":"Crash Bandicoot"}"""); assertEquals(Triple(1, 6, "Crash Bandicoot"), Triple(p.diamond, p.diamondId, p.diamondTitle))
    }

    @Test fun achievementsAreEarnedAndDownloadedForOffline() {
        val ra = FakeRa(); TestApp.fake = ra; RetroAchievements.PAUSE = 0; TestApp.sums["Super Metroid"] = "abc"
        TestApp.web = { u -> ByteArrayInputStream(when {
            "GetUserProfile" in u -> """{"User":"Ada","UserPic":"","TotalPoints":1,"TotalSoftcorePoints":0}"""
            "CompletionProgress" in u -> """{"Count":1,"Total":1,"Results":[{"GameID":7,"Title":"Super Metroid","ConsoleName":"SNES","ImageIcon":"/i.png","NumAwarded":1,"MaxPossible":3,"HighestAwardKind":null}]}"""
            "RecentAchievements" in u -> "[]"
            "GetGameList" in u -> """[{"ID":7,"Title":"Super Metroid","Hashes":["abc","def"]}]"""
            else -> throw IOException("offline")
        }.encodeToByteArray()) }
        try {
            load(); assertNull(kotlinx.coroutines.runBlocking { a.app.ra.signIn("ada", "key") }); ra.unlocks[1] = ra.now
            // Without the password a list can only be looked at: the trophy has a cloud beside it.
            a.app.lists(); ui.waitUntil(20_000) { a.app.ra.work.value == null }; ui.waitUntil(5000) { a.app.ra.marks.value.values.count { it.earns } == 1 }; assertEquals(0, a.app.ra.offline.count())
            ui.runOnUiThread { a.nav.open(SystemPage("snes")) }; ui.waitForIdle(); ui.onNodeWithContentDescription("Achievements not downloaded").assertExists(); shot("136-cloud"); ui.runOnUiThread { a.nav.pages.clear() }
            ui.runOnUiThread { a.nav.open(ListPage("ra")) }; ui.onNodeWithText("Earn achievements in games").performClick(); ui.waitForIdle(); shot("98-ra-password")
            (a.nav.ask as Type).let { assertTrue(it.secret); ui.runOnUiThread { a.nav.ask = null; it.done("wrong") } }; waitText("Invalid user/password"); assertFalse(a.app.ra.plays)
            ui.onNodeWithText("Earn achievements in games").performClick(); (a.nav.ask as Type).let { ui.runOnUiThread { a.nav.ask = null; it.done("right") } }
            ui.waitUntil(10_000) { a.app.ra.plays }; ui.waitForIdle(); shot("99-ra-on")
            // RetroArch gets the same sign-in, and signing out there counts here.
            val cfg = a.app.emulators.retro.config; a.app.emulators.retro.configure()
            assertTrue(cfg.readLines().containsAll(listOf("cheevos_enable = \"true\"", "cheevos_username = \"Ada\"", "cheevos_token = \"TOKEN\"", "cheevos_hardcore_mode_enable = \"false\"")))
            cfg.writeText(cfg.readText().replace("cheevos_enable = \"true\"", "cheevos_enable = \"false\"")); a.app.emulators.retro.configure(); assertTrue("turned off there stays off", "cheevos_enable = \"false\"" in cfg.readLines())
            // Nobody asked for it: the list and the pictures of the one game with achievements came along.
            ui.waitUntil(20_000) { a.app.ra.work.value == null && a.app.ra.offline.count() == 1 }; assertFalse(a.app.ra.quiet)
            val metroid = store.library.value.games.first { it.title == "Super Metroid" }; ui.waitUntil(5000) { a.app.ra.marks.value[metroid.id] == RaMark(7, true, 1, 3, true, false) }; assertTrue("with pictures", a.app.ra.offline.badge("1").exists())
            ui.runOnUiThread { a.nav.pages.clear(); a.nav.open(SystemPage("snes")); a.nav.spot("system/snes").intValue = store.library.value.bySystem["snes"]!!.indexOf(metroid) }; ui.waitForIdle(); ui.onAllNodesWithContentDescription("Has achievements").assertCountEquals(1); ui.onNodeWithContentDescription("Achievements not downloaded").assertDoesNotExist(); shot("137-trophy")
            val once = ra.asked.count { it["r"] == "achievementsets" }; load(); ui.waitUntil(20_000) { a.app.ra.work.value == null }; assertEquals("not asked for again", once, ra.asked.count { it["r"] == "achievementsets" })
            val said = java.util.concurrent.CopyOnWriteArrayList<String>(); ui.runOnUiThread { a.app.ra.download(store.library.value.games) { said += it } }; ui.waitUntil(20_000) { a.app.ra.work.value == null && said.isNotEmpty() }; assertTrue("$said", said.single().contains("1 game ready")); assertEquals(1, a.app.ra.offline.count())
            ui.runOnUiThread { a.nav.open(GamePage(metroid)) }; waitText("Play with"); shot("103-game"); ui.onNodeWithText("Download achievements").assertDoesNotExist(); ui.runOnUiThread { a.nav.back() }
            ui.runOnUiThread { gameMenu(a, metroid) }; waitText("1 of 3 unlocked"); shot("104-game-menu"); press(A); assertEquals(RaPage(7, metroid), a.nav.pages.last()); waitText("1 of 3"); press(B)
            // Among the favorites it says how far it is.
            ui.runOnUiThread { store.change { it.toggleFav(metroid.id, 5) }; a.nav.pages.clear(); a.nav.side = true }; waitText("1/3"); Thread.sleep(600); shot("138-favorites-trophy"); ui.runOnUiThread { a.nav.side = false }
            // Now without internet: earned, shown, and sent later.
            ra.up = false; TestApp.web = { throw IOException("offline") }
            val sum = java.security.MessageDigest.getInstance("MD5").digest("2Ada0".encodeToByteArray()).joinToString("") { "%02x".format(it) }
            assertTrue(a.app.ra.offline.answer("r=awardachievement&u=Ada&t=TOKEN&a=2&h=0&m=def&v=$sum", "Simu/1").good)
            ui.runOnUiThread { a.nav.open(RaPage(7)) }; waitText("2 of 3"); press(right); waitText("Waiting to be sent"); ui.onNodeWithText("2 of 3").assertIsDisplayed(); shot("100-ra-waiting"); assertEquals("counted before the site knows", 2, a.app.ra.marks.value[metroid.id]!!.have)
            ra.up = true; ra.now = System.currentTimeMillis() / 1000; assertNull(kotlinx.coroutines.runBlocking { a.app.ra.sendLate() }); assertTrue(2 in ra.unlocks)
            cfg.writeText(cfg.readText().replace("\"TOKEN\"", "\"\"")); a.app.emulators.retro.adopt(); assertFalse("signed out in RetroArch's menu", a.app.ra.plays)
        } finally { TestApp.fake = null; RetroAchievements.PAUSE = 1000 }
    }

    @Test fun settingsWorkWithTheGamepad() {
        load(); press(down, down, down, down); assertEquals(4, a.nav.tab); shot("12-settings")
        press(A); waitText("Rescan"); shot("13-games-settings"); press(B)
        ui.runOnUiThread { a.nav.open(ListPage("display")) }; ui.waitForIdle()
        press(A); assertTrue(a.nav.ask is Choose); press(down, down, down, A); assertEquals("night", store.settings["look"]); assertNull(a.nav.ask); shot("14-night")
        ui.onNodeWithText("Rotation").assertDoesNotExist(); assertEquals("always", ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, a.requestedOrientation)
        press(down, down, A); assertEquals("0", store.settings["flow"]); press(down, A); assertEquals("1", store.settings["swap"]); press(A); assertTrue("A is now back", a.nav.pages.isEmpty())
        for (id in listOf("emulation", "connections", "art", "art:ss", "ra", "drive", "ftp", "account", "about", "level", "played", "achievements", "recent", "core:psp")) {
            ui.runOnUiThread { a.nav.open(ListPage(id)) }; ui.waitForIdle(); shot("15-${id.replace(':', '-')}"); ui.runOnUiThread { a.nav.back() }
        }
    }

    @Test fun updatesComeFromGitHub() {
        val apk = "new apk".encodeToByteArray()
        val sum = java.security.MessageDigest.getInstance("SHA-256").digest(apk).joinToString("") { "%02x".format(it) }
        var asked = ""
        TestApp.web = { u -> if ("/releases/latest" in u) { asked = u; ByteArrayInputStream("""{"tag_name":"v99.0.0","assets":[{"name":"Simu-99.0.0.apk","browser_download_url":"https://x/a.apk","size":${apk.size},"digest":"sha256:$sum"}]}""".encodeToByteArray()) } else if (u == "https://x/a.apk") ByteArrayInputStream(apk) else throw IOException("offline") }
        a.app.updater.check(asked = true)
        waitText("Simu 99.0.0 is ready"); shot("19-update")
        assertEquals("https://api.github.com/repos/CoolBeanGames/simu-releases/releases/latest", asked)
        press(down, A); assertNull(a.nav.ask); ui.onAllNodesWithText("Update to Simu 99.0.0").onFirst().assertExists()
        assertFalse("not installed by itself yet, so Android has to ask", a.app.updater.canInstallQuietly())
    }

    @Test fun theProfilePictureShowsInTheCorner() {
        val jpeg = java.io.ByteArrayOutputStream().also { o -> Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFFFF00FF.toInt()) }.compress(Bitmap.CompressFormat.JPEG, 90, o) }.toByteArray()
        val plain = java.util.Base64.getEncoder().encodeToString(jpeg)
        assertTrue(photo("data:image/jpeg;base64,$plain") is Bitmap); assertTrue(photo(plain) is Bitmap); assertNull(photo("")); assertNull(photo("nonsense"))
        val s = Session("u", "r")
        File(a.noBackupFilesDir, "account.json").writeText(Identity(s, "ann", "k".repeat(30), s, "Ann", plain, "hi").toJson())
        val (x, y) = a.app.projects()
        ui.runOnUiThread { a.app.account = AccountStore(a.app, store, x, y); a.nav.open(ListPage("account")) }
        ui.waitForIdle(); press(B); waitText("Ann"); Thread.sleep(500); shot("20-photo")
        // Magenta in the top right corner, which nothing else in Simu has.
        val b = android.graphics.BitmapFactory.decodeFile("build/screens/20-photo.png")
        val seen = (b.width * 3 / 4 until b.width).sumOf { i -> (0 until b.height / 5).count { j -> b.getPixel(i, j).let { c -> android.graphics.Color.red(c) > 230 && android.graphics.Color.green(c) < 40 && android.graphics.Color.blue(c) > 230 } } }
        assertTrue("$seen", seen > 4000)
    }

    @Test fun searchTypesAndFinds() {
        load(); press(KeyEvent.KEYCODE_BUTTON_SELECT); ui.onNodeWithTag("text").performTextInput("metroid"); shot("16-search")
        ui.onNodeWithTag("text").performImeAction()
        waitText("1 of 2"); assertEquals(SearchPage("metroid"), a.nav.pages.last())
        press(B); assertTrue(a.nav.pages.isEmpty())
    }

    @Test @Config(qualifiers = "w411dp-h891dp-port-xhdpi") fun fitsInPortrait() { load(); shot("17-portrait"); press(down, A); shot("18-portrait-system") }
}

class SoundUiTest : UiTest() {
    @Test fun musicPlaysQuietlyWhileSimuIsOpen() {
        val f = File(a.filesDir, "music").apply { writeText("song") }
        val source = org.robolectric.shadows.util.DataSource.toDataSource(f.path)
        org.robolectric.shadows.ShadowMediaPlayer.addMediaInfo(source, org.robolectric.shadows.ShadowMediaPlayer.MediaInfo(60_000, 0))
        var made: android.media.MediaPlayer? = null
        org.robolectric.shadows.ShadowMediaPlayer.setCreateListener { p, _ -> made = p }
        ui.runOnUiThread { a.app.music = Music(a.app, store); a.app.music.show() }
        val p = made!!
        assertTrue(p.isPlaying); assertTrue(p.isLooping); assertEquals("starts silent", 0f, shadowOf(p).leftVolume, .02f)
        faded(); assertEquals(.15f, shadowOf(p).leftVolume, 0f)
        // It fades: still there right after leaving, lower half way, then silent. Coming back in the middle turns it up again.
        ui.runOnUiThread { a.app.music.hide() }; assertTrue(p.isPlaying)
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(350)); assertTrue(p.isPlaying); assertEquals(.075f, shadowOf(p).leftVolume, .02f)
        ui.runOnUiThread { a.app.music.show() }; faded(); assertTrue(p.isPlaying); assertEquals(.15f, shadowOf(p).leftVolume, 0f)
        ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED); faded(); assertFalse("silent behind a game", p.isPlaying)
        ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED); assertTrue(p.isPlaying)
        ui.runOnUiThread { store.settings["music"] = "0"; a.app.music.update() }; faded(); assertFalse(p.isPlaying)
        ui.runOnUiThread { store.settings["music"] = "1"; store.settings["music.level"] = "medium"; a.app.music.update() }; faded(); assertTrue(p.isPlaying); assertEquals(.35f, shadowOf(p).leftVolume, 0f)
    }

    @Test fun theThemePlaysWithoutASong() {
        val used = ArrayList<String>()
        org.robolectric.shadows.ShadowMediaPlayer.setMediaInfoProvider { used += it.toString(); org.robolectric.shadows.ShadowMediaPlayer.MediaInfo(60_000, 0) }
        var made: android.media.MediaPlayer? = null
        org.robolectric.shadows.ShadowMediaPlayer.setCreateListener { p, _ -> made = p }
        ui.runOnUiThread { a.app.music.hide(); a.app.music = Music(a.app, store); a.app.music.show() }
        assertFalse(a.app.music.song.value); assertTrue(made!!.isPlaying); assertTrue(made!!.isLooping); assertEquals(1, used.size)
        // Other music has the word when Simu opens, until the person asks for Simu's.
        ui.runOnUiThread { a.app.music.hide() }; faded(); ui.runOnUiThread { shadowOf(a.getSystemService(android.media.AudioManager::class.java)).setIsMusicActive(true); a.app.music.show() }; assertFalse(made!!.isPlaying)
        ui.runOnUiThread { a.app.music.update() }; assertFalse(made!!.isPlaying)
        ui.runOnUiThread { a.app.music.update(asked = true) }; assertTrue(made!!.isPlaying)
    }

    @Test fun buttonsTrophiesAndUpdatesMakeTheirSound() {
        val heard = java.util.Collections.synchronizedList(ArrayList<Sound>())
        ui.runOnUiThread { a.app.sounds = object : Sounds(a.app, store.settings) { override fun start(s: Sound) { heard += s } } }
        fun after(what: () -> Unit): List<Sound> { Thread.sleep(Sounds.TOGETHER + 50); heard.clear(); what(); ui.waitForIdle(); return heard.toList() }
        assertEquals("tab", listOf(Sound.CHANGE), after { press(down) })
        assertEquals("back to home", listOf(Sound.BACK), after { press(B) })
        assertEquals("leaves Simu", listOf(Sound.BACK), after { press(B) })
        assertEquals("panel", listOf(Sound.CHANGE), after { press(right) })
        assertEquals("end of the row", emptyList<Sound>(), after { press(right, right, right).also { heard.clear() }; press(right) })
        ui.runOnUiThread { a.nav.tab = 4; a.nav.pages.clear() }
        assertEquals("open a page", listOf(Sound.SELECT), after { press(A) })
        assertEquals("row", listOf(Sound.CHANGE), after { press(down) })
        assertEquals("leave it", listOf(Sound.BACK), after { press(B) })
        ui.runOnUiThread { a.nav.ask = Choose("Pick", items = listOf(Item("One") {}, Item("Two") {})) }; ui.waitForIdle()
        assertEquals("tap", listOf(Sound.SELECT), after { ui.onNodeWithText("Two").performClick() })
        ui.runOnUiThread { a.nav.ask = Choose("Pick", items = listOf(Item("One") {})) }; ui.waitForIdle()
        assertEquals("tap Back", listOf(Sound.BACK), after { ui.onAllNodesWithText("Back").onLast().performClick() })
        ui.runOnUiThread { a.nav.ask = Choose("Pick", items = listOf(Item("Only words"))) }; ui.waitForIdle()
        assertEquals("a line that does nothing", emptyList<Sound>(), after { press(A) }); press(B)

        val ten = (1..10).map { "snes/$it" }
        assertEquals("trophy", listOf(Sound.TROPHY), after { ten.forEach { g -> store.change { it.toggleFav(g, 5) } } })
        waitText("Trophy unlocked"); waitText("Shortlist · 25 XP"); shot("21-trophy")
        val other = Stats().let { s -> (1..3).fold(s) { x, n -> x.toggleFav("nes/$n", 5) } }
        assertEquals("from another device", emptyList<Sound>(), after { store.change { s -> s.toggleFav("snes/1", 9) }; store.merge(other) })

        store.settings["sounds"] = "0"; assertEquals("off", emptyList<Sound>(), after { press(down) }); store.settings["sounds"] = "1"
        val apk = "new apk".encodeToByteArray()
        TestApp.web = { u -> if ("/releases/latest" in u) ByteArrayInputStream("""{"tag_name":"v99.0.0","assets":[{"name":"Simu-99.0.0.apk","browser_download_url":"https://x/a.apk","size":${apk.size}}]}""".encodeToByteArray()) else ByteArrayInputStream(apk) }
        assertEquals("update", listOf(Sound.UPDATE), after { a.app.updater.check(asked = true); waitText("Simu 99.0.0 is ready") })
    }
}

class ToolsUiTest : UiTest() {
    private val start = KeyEvent.KEYCODE_BUTTON_START
    private val psx get() = store.library.value.bySystem["psx"].orEmpty()
    private fun choose(text: String) { waitText(""); see(text); ui.onAllNodesWithText(text).onFirst().performClick(); ui.waitForIdle() }
    private fun sector(n: Int) = ByteArray(2352).also { s -> for (k in 1..10) s[k] = -1; s[15] = 2; for (k in 16 until 2352) s[k] = (n * k / 50).toByte() }
    private fun disc(name: String) { File(root, "psx/$name.bin").outputStream().use { o -> repeat(160) { o.write(sector(it)) } }; File(root, "psx/$name.cue").writeText("FILE \"$name.bin\" BINARY\n  TRACK 01 MODE2/2352\n    INDEX 01 00:00:00\n") }

    @Test fun startMakesAPlaylistThatHidesTheDiscs() {
        for (n in 1..3) File(root, "psx/Riven (USA) (Disc $n).chd").writeText("disc $n")
        load(); assertEquals(5, psx.size)
        val one = psx.first { it.title == "Riven (Disc 1)" }
        store.change { it.toggleFav(one.id, 5) }
        ui.runOnUiThread { a.nav.open(SystemPage("psx")); a.nav.spot("system/psx").intValue = psx.indexOf(one) }; ui.waitForIdle()
        press(start); see("Generate playlist"); shot("23-playlist")
        choose("Generate playlist"); ui.waitUntil(10_000) { psx.any { it.title == "Riven" } }; shot("24-notice")
        assertEquals(listOf("Crash Bandicoot", "Final Fantasy VII", "Riven"), psx.map { it.title })
        assertEquals("Riven (USA) (Disc 1).chd\nRiven (USA) (Disc 2).chd\nRiven (USA) (Disc 3).chd\n", File(root, "psx/Riven (USA).m3u").readText())
        for (n in 1..3) assertEquals("disc $n", File(root, "psx/Riven (USA) (Disc $n).chd").readText())
        assertTrue("the mark goes along", store.stats.value.fav("psx/Riven (USA).m3u")); assertEquals(1, store.stats.value.favs.values.count { it.on })
        ui.runOnUiThread { gameMenu(a, psx.first { it.title == "Riven" }) }; choose("Remove playlist"); choose("Remove")
        ui.waitUntil(10_000) { psx.size == 5 }; assertFalse(File(root, "psx/Riven (USA).m3u").exists())
    }

    @Test fun allPlaylistsOfASystemAtOnce() {
        for (g in listOf("Riven", "Myst")) for (n in 1..2) { File(root, "ps2").mkdirs(); File(root, "ps2/$g (Disc $n).iso").writeText("$g $n") }
        File(root, "dreamcast").mkdirs(); File(root, "dreamcast/Sonic.chd").writeText("x"); load()
        fun of(s: String) = store.library.value.bySystem[s].orEmpty()
        ui.runOnUiThread { systemMenu(a, "ps2", "PlayStation 2", of("ps2")) }; see("Make all playlists"); shot("70-all-playlists"); choose("Make all playlists"); waitText("2 playlists made")
        assertEquals(listOf("Myst", "Riven"), of("ps2").map { it.title }); assertEquals("Riven 2", File(root, "ps2/Riven (Disc 2).iso").readText())
        ui.runOnUiThread { systemMenu(a, "dreamcast", "Dreamcast", of("dreamcast")) }; choose("Make all playlists"); waitText("Nothing to do")
    }

    @Test fun deletingTakesThePlaylistAndItsDiscsButNothingElse() {
        disc("Riven (Disc 1)"); disc("Riven (Disc 2)"); disc("Shared"); disc("Solo"); val outside = File(root, "snes/Super Metroid (USA).sfc"); File(root, "psx/saves.srm").writeText("save")
        File(root, "psx/Riven.m3u").writeText("Riven (Disc 1).cue\nRiven (Disc 2).cue\nShared.cue\n../snes/Super Metroid (USA).sfc\n"); File(root, "psx/Best of.m3u").writeText("Shared.cue\n")
        load(); val before = File(root, "psx").list()!!.toSet()
        fun there() = File(root, "psx").list()!!.toSet()
        fun game(t: String) = psx.first { it.title == t }
        ui.runOnUiThread { gameMenu(a, game("Riven")) }; choose("Delete with all discs"); waitText("This deletes 5 files"); shot("71-delete"); press(A); assertNull(a.nav.ask); assertEquals("Cancel comes first", before, there())
        ui.runOnUiThread { a.nav.open(GamePage(game("Riven"))); gameMenu(a, game("Riven")) }; choose("Delete with all discs"); waitText("This deletes 5 files"); choose("Delete 5 files"); waitText("Riven deleted")
        assertEquals(before - setOf("Riven.m3u", "Riven (Disc 1).cue", "Riven (Disc 1).bin", "Riven (Disc 2).cue", "Riven (Disc 2).bin"), there()); assertTrue(outside.exists())
        ui.waitUntil(10_000) { psx.none { it.title.startsWith("Riven") } }; assertTrue(a.nav.pages.isEmpty())
        ui.runOnUiThread { gameMenu(a, game("Solo")) }; choose("Delete"); waitText("This deletes 2 files"); choose("Delete 2 files"); waitText("Solo deleted"); assertFalse(File(root, "psx/Solo.bin").exists()); assertTrue(File(root, "psx/Shared.bin").exists())
    }

    @Test fun gamesGoByTheirTags() {
        val names = listOf("nes/One (Japan).nes", "nes/Two (USA, Japan).nes", "gba/Three (Europe) (Demo).gba", "gba/Four [JP].gba", "gba/Five (USA).gba")
        names.forEach { File(root, it).apply { parentFile!!.mkdirs(); writeText(it) } }; load()
        fun there() = names.filter { File(root, it).exists() }.map { it.substringAfter('/').substringBefore(' ') }
        ui.runOnUiThread { a.nav.open(ListPage("games")) }; choose("Delete games by tag"); see("Delete 0 games"); press(KeyEvent.KEYCODE_BUTTON_X); waitText("First tick the tags"); assertNull(a.nav.ask)
        choose("Japan"); see("Delete 2 games"); choose("Also games for several regions"); see("Delete 3 games"); choose("Also games for several regions"); choose("Demo"); see("Delete 3 games"); shot("81-tags")
        val rest = store.library.value.games.size - 3
        choose("Look through them first"); assertEquals(3, a.nav.picked(TagPage(TagRule()))!!.size); shot("82-tag-list"); assertTrue(there().size == 5)
        // The first one, Four, stays after all.
        press(KeyEvent.KEYCODE_BUTTON_X); press(KeyEvent.KEYCODE_BUTTON_START); choose("Delete 2 games"); waitText("This deletes 2 files"); press(A); assertEquals("Cancel comes first", 5, there().size)
        press(KeyEvent.KEYCODE_BUTTON_START); choose("Delete 2 games"); waitText("This deletes 2 files"); choose("Delete 2 files"); waitText("2 games deleted"); assertEquals(listOf("Two", "Four", "Five"), there())
        press(B); ui.waitUntil(10_000) { store.library.value.games.size == rest + 1 }; see("Delete 1 game"); press(KeyEvent.KEYCODE_BUTTON_X); waitText("Delete Four?"); shot("83-tag-delete"); press(down, A); waitText("Four deleted"); assertEquals(listOf("Two", "Five"), there())
        // Everything in one system that isn't for the USA.
        File(root, "gba/Six (Europe).gba").writeText("6"); File(root, "gba/Seven.gba").writeText("7"); File(root, "nes/Eight (Japan).nes").writeText("8"); ui.runOnUiThread { store.rescan() }; ui.waitUntil(10_000) { store.library.value.games.any { it.title == "Eight" } }
        ui.runOnUiThread { a.nav.pages.clear(); systemMenu(a, "gba", "Game Boy Advance", store.library.value.bySystem["gba"]!!) }; choose("Delete games by tag"); choose("With a ticked tag"); see("Delete 0 games"); shot("84-tags-without")
        choose("USA"); val gba = store.library.value.bySystem["gba"]!!; val out = gba.count { Tags.of(it.stem).let { t -> t.isNotEmpty() && t.none { x -> x.name == "USA" } } }; see(if (out == 1) "Delete 1 game" else "Delete $out games")
        choose("Also games without any tag"); val loose = gba.count { Tags.of(it.stem).isEmpty() }; assertTrue(loose > 0); see("Delete ${out + loose} games"); choose("Also games without any tag")
        choose("Systems"); see("All systems"); choose("Nintendo Entertainment System"); assertEquals(2, a.nav.tags.systems.size); shot("85-tag-systems"); choose("All systems"); assertTrue(a.nav.tags.systems.isEmpty()); choose("Game Boy Advance"); press(B)
        press(KeyEvent.KEYCODE_BUTTON_X); waitText("It can't be undone"); press(down, A); ui.waitUntil(10_000) { !File(root, "gba/Six (Europe).gba").exists() }
        assertTrue(File(root, "gba/Seven.gba").exists()); assertTrue(File(root, "gba/Five (USA).gba").exists()); assertTrue(File(root, "nes/Eight (Japan).nes").exists())
    }

    @Test fun deletingManyShowsHowFarItIs() {
        for (n in 1..60) disc("Many $n (Japan)"); load(); val many = psx.filter { "Many" in it.title }; assertEquals(60, many.size)
        val all = Discs.files(many, psx); assertEquals(120, all.size)
        // Stopped before it began: nothing goes. Stopped during a game: that game goes completely.
        Deletion.stop = true; assertEquals(0 to 0, Deletion.run(all, many)); assertEquals(1 to 0, Deletion.run(listOf(File(root, "psx/Many 1 (Japan).bin")), many)); assertTrue(File(root, "psx/Many 1 (Japan).cue").exists()); Deletion.stop = false; Deletion.state.value = null
        ui.runOnUiThread { byTag(a) }; choose("Japan"); press(KeyEvent.KEYCODE_BUTTON_X); waitText("This deletes 119 files"); assertNull("the check is over", Deletion.state.value); assertTrue(a.nav.ask is Choose)
        press(B); Deletion.state.value = Work(Deletion.TITLE, "37 of 119 files · Many 19 (Japan).bin", .31f); press(KeyEvent.KEYCODE_BUTTON_X); waitText("37 of 119 files"); waitText("31%"); see("Stop"); shot("89-deleting")
        press(B); ui.runOnUiThread { a.nav.pages.clear() }; waitText("Deleting: 37 of 119 files"); shot("90-deleting-home"); assertEquals(120 - 1, all.count { it.exists() }); Deletion.state.value = null; ui.waitForIdle()
        ui.runOnUiThread { byTag(a) }; choose("Japan"); press(KeyEvent.KEYCODE_BUTTON_X); waitText("This deletes 119 files"); press(down, A); waitText("60 games deleted")
        assertTrue(all.none { it.exists() }); assertNull(Deletion.state.value); ui.waitForIdle(); assertNull(a.nav.ask); ui.waitUntil(10_000) { psx.none { "Many" in it.title } }
    }

    @Test fun severalGamesAtOnce() {
        for (n in 1..2) disc("Riven (Disc $n)"); disc("Solo"); disc("Keep"); load(); val before = File(root, "psx").list()!!.toSet()
        fun ids() = a.nav.picked(SystemPage("psx"))
        val x = KeyEvent.KEYCODE_BUTTON_X; val start = KeyEvent.KEYCODE_BUTTON_START
        fun at(t: String) { ui.runOnUiThread { a.nav.spot("system/psx").intValue = psx.indexOfFirst { it.title.startsWith(t) || it.stem == t } }; ui.waitForIdle() }
        ui.runOnUiThread { a.nav.open(SystemPage("psx")) }; ui.waitForIdle(); at("Riven (Disc 1)"); press(x)
        val riven = psx.first { it.stem == "Riven (Disc 1)" }; val solo = psx.first { it.title == "Solo" }
        assertEquals(setOf(riven.id), ids()); press(x); assertEquals(emptySet<String>(), ids()); press(start); assertNull(a.nav.ask); waitText("Nothing is selected"); press(x)
        at("Solo"); press(x); assertEquals(setOf(riven.id, solo.id), ids()); shot("76-bulk"); press(A); assertEquals("A never starts a game here", setOf(riven.id), ids()); press(x)
        press(start); see("Convert to CHD"); see("Delete 2 games"); shot("77-bulk-menu"); choose("Make playlists"); ui.waitUntil(10_000) { psx.any { it.title == "Riven" } }; ui.waitForIdle()
        assertEquals("the hidden disc no longer counts", 1, psx.count { it.id in ids()!! }); at("Riven"); press(x)
        press(start); choose("Delete 2 games"); waitText("This deletes 7 files"); shot("78-bulk-delete"); press(A); assertNotNull("cancel keeps the selection", ids()); assertTrue(File(root, "psx/Solo.cue").exists())
        press(start); choose("Delete 2 games"); waitText("This deletes 7 files"); choose("Delete 7 files"); waitText("2 games deleted"); assertNull(ids())
        assertEquals(before.filter { "Riven" !in it && "Solo" !in it }.toSet(), File(root, "psx").list()!!.toSet())
        ui.waitUntil(10_000) { psx.none { it.title == "Solo" } }; ui.waitForIdle()
        press(x); press(Y); if (ids()!!.isEmpty()) press(Y); assertEquals(psx.map { it.id }.toSet(), ids()); press(Y); assertEquals(emptySet<String>(), ids()); press(Y); press(start); choose("Add to favorites"); assertTrue(psx.all { store.stats.value.fav(it.id) })
        press(start); choose("Convert to CHD"); waitText("Convert to CHD?"); press(B); press(start); choose("Scrape artwork again"); waitText("again?"); press(B)
        press(B); assertNull("B stops selecting", ids()); assertEquals(1, a.nav.pages.size); press(x); assertEquals("X starts it with the game in front", setOf(psx.first { it.title == "Keep" }.id), ids()); assertNull(a.nav.ask); press(B); shot("87-list"); press(B); assertTrue(a.nav.pages.isEmpty())
        val one = AndroidApp("com.a", "x", "A", true); val two = AndroidApp("com.b", "x", "B", true); shadowOf(a).clearNextStartedActivities(); ui.runOnUiThread { a.uninstall(listOf(one, two)) }
        assertEquals("package:com.a", shadowOf(a).nextStartedActivityForResult.also { i -> ui.runOnUiThread { shadowOf(a).receiveResult(i.intent, 0, null) } }.intent.dataString); assertEquals("package:com.b", shadowOf(a).nextStartedActivityForResult.intent.dataString)
    }

    @Test fun batteriesShowInTheCornerOfEveryScreen() {
        load(); assertEquals(50, Batteries.percent(100, 200)); assertNull(Batteries.percent(-1, 100))
        @Suppress("DEPRECATION") a.app.sendStickyBroadcast(Intent(Intent.ACTION_BATTERY_CHANGED).putExtra("level", 43).putExtra("scale", 50).putExtra("plugged", 1)); shadowOf(android.os.Looper.getMainLooper()).idle(); a.app.batteries.again()
        waitText("86%"); assertTrue(a.app.batteries.state.value.charging); ui.onNodeWithContentDescription("Gamepad").assertDoesNotExist(); ui.onNodeWithContentDescription("Headphones").assertDoesNotExist()
        ui.runOnUiThread { a.app.batteries.stop() }; Thread.sleep(200)
        a.app.batteries.state.value = Power(86, false, 12, 100); waitText("100%"); ui.onNodeWithContentDescription("No internet").assertExists(); a.app.net.state.value = Link.WIFI; ui.waitForIdle(); ui.onNodeWithContentDescription("Wi-Fi").assertExists(); shot("72-battery-home"); a.app.net.state.value = Link.MOBILE
        for (p in listOf(SystemPage("snes"), ListPage("display"), GamePage(psx.first()))) { ui.runOnUiThread { a.nav.open(p) }; waitText("86%"); waitText("12%"); waitText("100%") }; shot("73-battery-game")
        val r = ui.onNodeWithTag("power").fetchSemanticsNode().boundsInRoot; assertTrue("$r", r.right > 1500 && r.bottom < 60)
        a.app.batteries.state.value = Power(86, locked = true); waitText("Show the battery of your headphones?"); press(B); assertEquals("1", store.settings["bluetooth.asked"]); a.app.batteries.state.value = Power(85, locked = true); ui.waitForIdle(); assertNull("asked once", a.nav.ask)
    }

    @Test fun renamedDiscsAreFoundAndMissingOnesNamed() {
        fun cue(name: String, vararg files: String) = File(root, "psx/$name.cue").writeText(files.mapIndexed { n, f -> "FILE $f BINARY\r\n  TRACK 0${n + 1} MODE2/2352\r\n    INDEX 01 00:00:00\r\n" }.joinToString(""))
        fun bin(name: String) = File(root, "psx/$name").apply { parentFile!!.mkdirs(); outputStream().use { o -> repeat(160) { o.write(sector(it)) } } }
        cue("Renamed (USA)", "\"SLUS-00001.BIN\""); bin("Renamed (USA).bin")
        cue("Spaces", "Old Name With Spaces.bin"); bin("Old Name With Spaces.bin")
        cue("Tracks", "\"x1.bin\"", "\"x2.bin\""); bin("Tracks (Track 1).bin"); bin("Tracks (Track 02).bin")
        cue("PC", "\"C:\\games\\pc.bin\""); bin("pc.bin"); cue("Folder", "\"in.bin\""); bin("Folder/in.bin")
        cue("Gone", "\"Gone.bin\""); bin("Gone 2.bin"); load()
        fun of(n: String) = Scanner.parts(File(root, "psx/$n.cue")).map { it.name.takeIf { _ -> it.isFile } }
        assertEquals(listOf("Renamed (USA).bin"), of("Renamed (USA)")); assertEquals(listOf("Old Name With Spaces.bin"), of("Spaces")); assertEquals(listOf("Tracks (Track 1).bin", "Tracks (Track 02).bin"), of("Tracks"))
        assertEquals(1, of("PC").filterNotNull().size); assertEquals(listOf("in.bin"), of("Folder")); assertEquals("never another game's file", listOf(null), of("Gone"))
        assertEquals("found tracks aren't games of their own", listOf("Gone 2"), psx.filter { it.file.extension == "bin" }.map { it.title })
        val five = psx.filter { it.file.extension == "cue" }; assertEquals(6, five.size); assertTrue(Discs.files(five, psx).size == 6 + 6)
        ui.runOnUiThread { convert(a, five, "PlayStation") }; waitText("5 discs, 2 MB"); waitText("“Gone.cue” needs “Gone.bin”"); shot("91-convert-missing")
        press(A); ui.waitUntil(60_000) { a.app.converter.state.value == null && (a.nav.ask as? Choose)?.title == "Conversion finished" }
        for (n in listOf("Renamed (USA)", "Spaces", "Tracks", "PC", "Folder")) assertTrue(n, File(root, "psx/$n.chd").length() > 0); assertFalse(File(root, "psx/Gone.chd").exists())
    }

    @Test fun convertsAndAsksAboutTheOriginals() {
        disc("Solo"); disc("Duo (Disc 1)"); disc("Duo (Disc 2)"); File(root, "psx/Duo.m3u").writeText("Duo (Disc 1).cue\nDuo (Disc 2).cue\n"); File(root, "psx/Bad.cue").writeText("FILE gone.bin BINARY\n")
        load()
        ui.runOnUiThread { gameMenu(a, psx.first { it.title == "Solo" }) }; choose("Convert to CHD"); waitText("Your original files are kept"); shot("25-convert")
        press(A); waitText("Conversion finished"); shot("26-converted")
        assertTrue(File(root, "psx/Solo.chd").length() > 0); assertTrue(File(root, "psx/Solo.bin").exists()); assertTrue(psx.any { it.id == "psx/Solo.chd" }); assertTrue(psx.none { it.id == "psx/Solo.cue" })
        press(A); assertNull(a.nav.ask); assertTrue("kept by default", File(root, "psx/Solo.cue").exists())
        // The whole folder: the discs of a playlist too, and the playlist then names the new files.
        ui.runOnUiThread { systemMenu(a, "psx", "PlayStation", psx) }; choose("Convert all to CHD"); waitText("2 discs"); waitText("“Bad.cue” needs “gone.bin”"); press(A); waitText("Conversion finished")
        assertEquals("Duo (Disc 1).chd\nDuo (Disc 2).chd\n", File(root, "psx/Duo.m3u").readText())
        assertEquals(setOf("Bad", "Crash Bandicoot", "Duo", "Final Fantasy VII", "Solo"), psx.map { it.title }.toSet())
        choose("Delete the originals"); ui.waitUntil(10_000) { !File(root, "psx/Duo (Disc 2).bin").exists() && !File(root, "psx/Duo (Disc 1).cue").exists() }
        assertTrue(File(root, "psx/Duo (Disc 1).chd").length() > 0); assertTrue("not part of it", File(root, "psx/Solo.bin").exists() && File(root, "psx/Bad.cue").exists())
        assertTrue(File(root, "psx").list()!!.none { it.endsWith(".part") })
    }

    @Test fun popupsLookTheSameAndShowProgress() {
        load()
        val w = kotlinx.coroutines.flow.MutableStateFlow<Work?>(Work("", "1 of 3 · Final Fantasy VII (USA) (Disc 1)", .42f)); var stopped = 0
        ui.runOnUiThread { a.nav.ask = Progress("Convert to CHD", Icons.Default.Compress, w) { stopped++ } }; waitText("42%"); shot("27-progress")
        press(B); assertNull(a.nav.ask); assertEquals("hiding isn't stopping", 0, stopped)
        ui.runOnUiThread { a.nav.ask = Progress("Convert to CHD", Icons.Default.Compress, w) { stopped++ } }; waitText("42%"); press(down, A); assertEquals(1, stopped)
        ui.runOnUiThread { a.nav.ask = Progress("Convert to CHD", Icons.Default.Compress, w) {} }; waitText("42%"); w.value = null; ui.waitUntil(5000) { a.nav.ask == null }
        // A game that can't start says why, until it is read.
        ui.runOnUiThread { a.play(psx.first()) }; waitText("couldn't be downloaded"); shot("28-problem"); press(A); assertNull(a.nav.ask)
    }

    @Test fun everyWayToOpenTheMenu() {
        load(); press(down)
        for (k in listOf(start, KeyEvent.KEYCODE_BUTTON_THUMBR, X)) { press(k); see("Scrape missing artwork"); press(B); assertNull(a.nav.ask) }
        press(right, right, right, right)      // its panel to the front
        ui.onNodeWithContentDescription("PlayStation").performTouchInput { longClick() }; assertTrue((a.nav.ask as Choose).title.startsWith("PlayStation ·")); see("Convert all to CHD"); shot("29-system-menu"); press(B)
        @OptIn(ExperimentalTestApi::class) ui.onNodeWithContentDescription("PlayStation").performMouseInput { rightClick() }; assertTrue((a.nav.ask as Choose).title.startsWith("PlayStation ·")); see("Convert all to CHD"); press(B)
        ui.runOnUiThread { a.nav.tab = 4 }; ui.waitForIdle(); press(start); shot("30-simu-menu"); see("Artwork for every game".uppercase())
        choose("Scrape settings"); waitText("Sources, asked in this order".uppercase()); waitText("Scrape missing artwork"); shot("31-scrape-settings")
    }

    @Test fun scrapesOneGame() {
        val png = java.io.ByteArrayOutputStream().also { o -> Bitmap.createBitmap(30, 40, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 90, o) }.toByteArray()
        TestApp.web = { u -> if (u.endsWith("Named_Boxarts/")) ByteArrayInputStream("<a href=\"Crash%20Bandicoot%20%28USA%29.png\">".encodeToByteArray()) else if (u.endsWith(".png")) ByteArrayInputStream(png) else throw IOException("offline") }
        load(); ui.waitUntil(10_000) { a.app.art.progress.value == null }
        val g = psx.first { it.title == "Crash Bandicoot" }; a.app.art.remove(g, Kind.BOX); assertNull(a.app.art.cover(g))
        ui.runOnUiThread { gameMenu(a, g) }; choose("Scrape"); choose("All"); waitText("Artwork found"); assertNotNull(a.app.art.cover(g)); ui.waitUntil(5000) { a.nav.ask == null }
    }
}

/** Pictures, songs and NetherSX2. */
class ArtUiTest : UiTest() {
    private fun png(color: Long, w: Int, h: Int) = java.io.ByteArrayOutputStream().also { o -> Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(color.toInt()) }.compress(Bitmap.CompressFormat.PNG, 90, o) }.toByteArray()
    private val pink = png(0xFFFF00FF, 320, 200); private val cyan = png(0xFF00FFFF, 200, 60); private val yellow = png(0xFFFFFF00, 128, 128)
    private val asked = java.util.Collections.synchronizedList(ArrayList<String>())
    private fun choose(text: String) { see(text); ui.onAllNodesWithText(text).onFirst().performClick(); ui.waitForIdle() }
    /** The part of a screen, given in hundredths, that has a color like this. */
    private fun part(name: String, x: IntRange, y: IntRange, like: (Int, Int, Int) -> Boolean): Int { val b = android.graphics.BitmapFactory.decodeFile("build/screens/$name.png"); val all = x.flatMap { i -> y.map { j -> b.getPixel(b.width * i / 100, b.height * j / 100) } }; return all.count { like(android.graphics.Color.red(it), android.graphics.Color.green(it), android.graphics.Color.blue(it)) } * 100 / all.size }
    private fun libretro() { TestApp.web = { u -> asked += u; when {
        u.endsWith("Named_Snaps/") && "Super%20Nintendo" in u -> ByteArrayInputStream("<a href=\"Super%20Metroid%20%28USA%29.png\"><a href=\"Super%20Metroid%20%28Europe%29.png\">".encodeToByteArray())
        u.endsWith("Named_Logos/") && "Super%20Nintendo" in u -> ByteArrayInputStream("<a href=\"Super%20Metroid%20%28USA%29.png\">".encodeToByteArray())
        u.startsWith("https://thumbnails") && u.endsWith("/") -> ByteArrayInputStream(ByteArray(0))
        "Named_Logos" in u -> ByteArrayInputStream(cyan)
        u.endsWith(".png") -> ByteArrayInputStream(pink)
        "play.google.com" in u -> ByteArrayInputStream("""<meta property="og:image" content="https://play-lh.googleusercontent.com/icon=s0-br30"><img src="https://play-lh.googleusercontent.com/small=w48" alt="Icon image"><img src="https://play-lh.googleusercontent.com/one=w526-h296" srcset="https://play-lh.googleusercontent.com/one=w1052-h592 2x" class="x" alt="Screenshot 1 of 2"><img src="https://play-lh.googleusercontent.com/two=w526-h296" alt="Screenshot 2 of 2">""".encodeToByteArray())
        "play-lh" in u && "icon" in u -> ByteArrayInputStream(yellow)
        "play-lh" in u -> ByteArrayInputStream(pink)
        else -> throw IOException("offline")
    } } }
    /** A picture is loaded in the background: looks until the screen stays the same. */
    private fun settled(name: String) { var last = 0; var same = 0; for (n in 1..40) { Thread.sleep(150); shot(name); val now = File("build/screens/$name.png").readBytes().contentHashCode(); if (now == last) { if (++same == 4) return } else same = 0; last = now } }
    private fun settle() { ui.waitUntil(20_000) { a.app.art.progress.value == null }; ui.waitForIdle() }

    @Test fun aScreenshotFillsTheBackgroundAndTheLastPlayedPanel() {
        libretro(); load(); a.app.art.fetchMissing(); settle()
        val g = store.library.value.games.first { it.title == "Super Metroid" }; val other = store.library.value.games.first { it.title == "EarthBound" }
        assertNotNull(a.app.art.art(g, Kind.SCREEN)); assertNotNull(a.app.art.art(g, Kind.LOGO)); assertNull(a.app.art.cover(g)); assertNull(a.app.art.art(other, Kind.SCREEN))
        val snes = store.library.value.bySystem["snes"]!!
        ui.runOnUiThread { a.nav.open(SystemPage("snes")); a.nav.spot("system/snes").intValue = snes.indexOf(g) }; ui.waitForIdle(); Thread.sleep(500)
        ui.waitUntil(5000) { ui.onAllNodesWithTag("behind").fetchSemanticsNodes().isNotEmpty() }; settled("50-background")
        assertTrue(part("50-background", 1..2, 45..70) { r, _, b -> r > 200 && b > 200 } > 80); assertTrue("pink", part("50-background", 1..2, 45..70) { r, gr, _ -> r - gr > 80 } > 60)
        ui.runOnUiThread { a.nav.spot("system/snes").intValue = snes.indexOf(other) }; ui.waitForIdle(); ui.waitUntil(5000) { ui.onAllNodesWithTag("behind").fetchSemanticsNodes().isEmpty() }
        press(B); store.change { it.played("d", g.id, 5000, 9, true) }; waitText("Last played"); settled("51-last-played")
        assertTrue("logo", part("51-last-played", 27..40, 50..57) { r, gr, b -> r < 60 && gr > 150 && b > 150 } > 90)
        // A square picture goes before the screenshot, which stays in the background.
        assertTrue(a.app.art.use(g, Kind.SQUARE, yellow)); settled("64-last-played-square")
        assertTrue("square", part("64-last-played-square", 5..22, 52..60) { r, gr, b -> r > 150 && gr > 150 && b < 90 } > 90)
        assertTrue("logo", part("64-last-played-square", 27..40, 50..57) { r, gr, b -> r < 60 && gr > 150 && b > 150 } > 90)
        assertTrue(a.app.art.use(g, Kind.SQUARE, png(0xFF00FF00, 128, 128))); settled("65-replaced")
        assertTrue("the new picture shows at once", part("65-replaced", 5..22, 52..60) { r, gr, b -> gr > 150 && r < 90 && b < 90 } > 90)
        // Another game is played: this one moves back, with the same picture.
        assertTrue(a.app.art.use(other, Kind.SQUARE, yellow)); store.change { it.played("d", other.id, 50, 99, true) }; ui.waitForIdle(); settled("66-two-games")
        assertTrue("second game", part("66-two-games", 5..20, 45..58) { r, gr, b -> r > 150 && gr > 150 && b < 90 } > 90)
        assertTrue("first game behind it and the screenshots", part("66-two-games", 62..66, 54..60) { r, gr, b -> gr > 120 && r < 90 && b < 90 } > 80)
        assertTrue("background", part("64-last-played-square", 84..95, 45..70) { r, gr, b -> r > 200 && b > 200 && r - gr > 80 } > 80)
    }

    @Test fun oneGameIsScrapedAndThePersonPicksTheScreenshot() {
        libretro(); load(); settle()
        val g = store.library.value.games.first { it.title == "Super Metroid" }
        ui.runOnUiThread { gameMenu(a, g) }; ui.waitForIdle(); shot("52-game-menu"); choose("Scrape"); ui.waitForIdle(); for (t in listOf("Cover", "Screenshot", "Logo", "Square picture", "All Super Nintendo games", "All games for all consoles")) see(t); shot("139-scrape")
        choose("All games for all consoles"); see("Only what is missing"); choose("Everything again"); waitText("Scrape ${store.library.value.games.size} games again?"); press(B)
        ui.runOnUiThread { gameMenu(a, g) }; choose("Scrape"); choose("All")
        ui.waitUntil(20_000) { a.nav.pages.lastOrNull() is ArtPage }; assertEquals(Kind.SCREEN, (a.nav.pages.last() as ArtPage).kind)
        waitText("1 of 2"); Thread.sleep(300); shot("53-pick-screenshot"); asked.clear()
        press(right, A); waitText("Screenshot changed"); assertTrue("$asked", asked.any { it.endsWith("%28Europe%29.png") }); assertTrue(a.nav.pages.isEmpty())
        ui.runOnUiThread { changeArt(a, g) }; ui.waitForIdle(); shot("54-artwork"); choose("Logo"); waitText("Choose a logo"); press(X); assertNull(a.app.art.art(g, Kind.LOGO))
    }

    @Test fun allArtworkIsChosenOneAfterAnother() {
        libretro(); load(); settle(); val g = store.library.value.games.first { it.title == "Super Metroid" }
        ui.runOnUiThread { changeArt(a, g) }; choose("Choose all"); val r1 = KeyEvent.KEYCODE_BUTTON_R1
        fun at(k: Kind, n: Int) { val p = a.nav.pages.single() as ArtPage; assertEquals(k, p.kind); waitText("$n of 4 · Super Metroid") }
        at(Kind.BOX, 1); press(r1)
        at(Kind.SCREEN, 2); waitText("Libretro Thumbnails"); shot("67-choose-all"); press(A)
        at(Kind.LOGO, 3); waitText("Libretro Thumbnails"); press(A)
        at(Kind.SQUARE, 4); press(r1); assertTrue(a.nav.pages.isEmpty()); waitText("That was all the artwork")
        ui.waitUntil(5000) { a.app.art.art(g, Kind.SCREEN) != null && a.app.art.art(g, Kind.LOGO) != null }
        ui.runOnUiThread { changeArt(a, g) }; choose("Choose all"); at(Kind.BOX, 1); press(B); assertTrue("stops", a.nav.pages.isEmpty())
    }

    @Test fun choosingArtworkShowsWhatIsGoingOn() {
        load(); settle(); val g = store.library.value.games.first { it.title == "Super Metroid" }
        val hold = java.util.concurrent.CountDownLatch(1); val none = TestApp.web
        TestApp.web = { u -> if ("Named_Snaps/" in u) hold.await(20, java.util.concurrent.TimeUnit.SECONDS); if (u.endsWith("/")) ByteArrayInputStream(ByteArray(0)) else none(u) }
        File(a.cacheDir.path).listFiles()!!.filter { it.name.startsWith("thumbs-") }.forEach { it.delete() }; ui.runOnUiThread { a.app.art = ArtStore(a.app, store, a.app.ra, a.app.http) }
        val page = ArtPage(g, Kind.SCREEN, "Super Metroid")
        ui.runOnUiThread { a.nav.open(page) }; waitText("Looking for a screenshot"); ui.onNodeWithTag("spinner").assertExists(); shot("61-looking")
        hold.countDown(); waitText("No screenshot found"); ui.onNodeWithTag("spinner").assertDoesNotExist(); shot("62-nothing"); press(B)
        TestApp.web = none; ui.runOnUiThread { a.app.art = ArtStore(a.app, store, a.app.ra, a.app.http); File(a.cacheDir.path).listFiles()!!.filter { it.name.startsWith("thumbs-") }.forEach { it.delete() }; a.nav.open(page) }
        waitText("Couldn't reach every source"); waitText("Libretro Thumbnails"); shot("63-offline"); press(B); assertTrue(a.nav.pages.isEmpty())
    }

    @Test fun scrapingSaysWhichGameItIsAt() {
        val hold = java.util.concurrent.CountDownLatch(1); TestApp.web = { hold.await(); throw IOException("offline") }
        load(); val all = store.library.value.games; a.app.art.fetchMissing(); ui.waitUntil(5000) { a.app.art.progress.value?.now?.size == minOf(4, all.size) }; val now = a.app.art.progress.value!!.now
        assertTrue(all.map(a.app.art::nameOf).containsAll(now)); waitText("Finding artwork: 0 of ${all.size} · ${now.last()}"); shot("86-scraping")
        hold.countDown(); settle(); assertNull(a.app.art.progress.value)
    }

    @Test fun androidGamesHaveArtworkToo() {
        libretro()
        val game = AndroidApp("com.example.game", "x", "Example Game", true); val tool = AndroidApp("com.example.tool", "x", "A Tool", false)
        @Suppress("UNCHECKED_CAST") val apps = a.app.emulators.apps as kotlinx.coroutines.flow.MutableStateFlow<List<AndroidApp>>
        apps.value = listOf(tool, game); a.app.art.fetchMissing(); settle()
        assertNotNull(a.app.art.art(game, Kind.SQUARE)); assertNotNull(a.app.art.art(game, Kind.SCREEN)); assertFalse("only games by themselves", a.app.art.lacks(tool).not())
        assertEquals("one page, asked once", listOf("https://play.google.com/store/apps/details?id=com.example.game&hl=en"), asked.filter { "play.google.com" in it })
        ui.runOnUiThread { a.nav.open(SystemPage("android")); a.nav.spot("system/android").intValue = 1 }; ui.waitForIdle(); Thread.sleep(800); shot("55-android")
        assertTrue("its icon fills the panel", part("55-android", 8..25, 40..60) { r, gr, b -> r > 200 && gr > 200 && b < 90 } > 70)
        press(KeyEvent.KEYCODE_BUTTON_START); see("Scrape"); see("Choose a song"); shot("56-android-menu"); press(B)
        load(); val metroid = store.library.value.bySystem["snes"]!!.first { it.title == "Super Metroid" }; store.change { it.toggleFav(metroid.id, 5) }
        press(Y); assertTrue(store.stats.value.fav(game.id)); see("Favorite"); shot("74-android-favorite")
        ui.runOnUiThread { a.nav.pages.clear(); a.nav.tab = 1; a.nav.spot("tab1").intValue = 0 }; ui.waitForIdle(); assertEquals("only the hint, no box of their own", 1, ui.onAllNodesWithText("Favorites").fetchSemanticsNodes().size)
        press(Y); waitText("1 of 2"); see("Example Game"); assertEquals(listOf(game, metroid), favorites(store.library.value.games, apps.value, store.stats.value)); Thread.sleep(800); shot("75-favorites")
        press(KeyEvent.KEYCODE_BUTTON_START); see("Uninstall"); press(Y, B); waitText("1 of 1"); assertFalse(store.stats.value.fav(game.id)); see("Super Metroid")
        press(Y); assertFalse(a.nav.side); assertEquals("the page below kept its place", 1, a.nav.tab)
        ui.runOnUiThread { a.nav.open(ListPage("display")) }; press(Y); assertTrue(a.nav.side); press(B); assertFalse(a.nav.side); assertEquals("B closed only the side", 1, a.nav.pages.size)
        press(Y, X); waitText("No favorites yet"); assertFalse(store.stats.value.fav(metroid.id)); shot("120-no-favorites"); press(KeyEvent.KEYCODE_BUTTON_SELECT); assertFalse("searching closes them", a.nav.side); assertTrue(a.nav.ask is Type); ui.runOnUiThread { a.nav.ask = null }
        ui.runOnUiThread { a.nav.pages.clear(); systemMenu(a, "android", "Android", listOf(game)) }; ui.waitForIdle(); see("Scrape missing artwork")
    }

    @Test fun aSystemCanHaveAPictureOfItsOwn() {
        load(); assertTrue(a.app.art.use(Panel("nes", ""), Kind.SCREEN, pink)); assertFalse("no picture", a.app.art.use(Panel("snes", ""), Kind.SCREEN, "text".encodeToByteArray())); assertNull(a.app.art.panel("snes"))
        assertTrue(a.app.art.use(Panel("genesis", ""), Kind.SCREEN, pink)); press(down); val at = Systems.all.filter { it.id in store.library.value.bySystem }.indexOfFirst { it.id == "genesis" }
        ui.runOnUiThread { a.nav.spot("tab1").intValue = at }; ui.waitForIdle(); Thread.sleep(800); shot("57-system-picture")
        assertTrue(part("57-system-picture", 5..20, 45..60) { r, _, b -> r > 200 && b > 200 } > 80)
        press(KeyEvent.KEYCODE_BUTTON_START); see("Change the picture of this panel"); choose("Remove the picture of this panel"); assertNull(a.app.art.panel("genesis"))
    }

    @Test fun aConsolePictureComesFromTheSourcesOrTheBrowser() {
        libretro(); load(); a.app.art.fetchMissing(); settle(); shadowOf(a).clearNextStartedActivities()
        ui.runOnUiThread { systemMenu(a, "snes", "Super Nintendo", store.library.value.bySystem["snes"]!!) }; choose("Choose a picture for this panel"); waitText("1 of 5"); shot("68-console-picture")
        val found = kotlinx.coroutines.runBlocking { var x = ArtSearch(0); a.app.art.all(Panel("snes", "Super Nintendo"), Kind.SCREEN).collect { x = it }; x.found }
        assertEquals("its game's screenshot and RetroArch's icons", 5, found.size); assertEquals(1, found.count { !it.url.startsWith("https:") }); assertTrue(found.any { it.url.endsWith("/systematic/png/Nintendo%20-%20Super%20Nintendo%20Entertainment%20System.png") })
        press(KeyEvent.KEYCODE_BUTTON_L1); waitText("Share image"); shot("69-google"); press(A)
        assertEquals("https://www.google.com/search?udm=2&q=Super%20Nintendo%20console", started().dataString)
        val uri = android.net.Uri.parse("content://browser/picture"); shadowOf(a.contentResolver).registerInputStreamSupplier(uri) { ByteArrayInputStream(yellow) }
        fun share(u: android.net.Uri) { ui.runOnUiThread { org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(a, "onNewIntent", org.robolectric.util.ReflectionHelpers.ClassParameter.from(Intent::class.java, Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, u))) } }
        share(android.net.Uri.fromFile(File(a.filesDir, "settings.json"))); waitText("couldn't be loaded"); assertNull(a.app.art.panel("snes"))
        share(uri); waitText("Picture set"); assertNotNull(a.app.art.panel("snes")); ui.waitForIdle(); assertTrue(a.nav.pages.isEmpty()); assertFalse("an icon is shown whole", a.app.art.isWide(a.app.art.panel("snes")!!))
        // Heard, not looked for on the screen: it is only there for a moment.
        val said = java.util.concurrent.CopyOnWriteArrayList<String>(); val ear = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined).launch { store.notice.collect { n -> n?.let { said += it.text } } }
        share(uri); ui.waitUntil(10_000) { said.any { it.startsWith("First choose what the picture is for") } }; ear.cancel()
    }

    @Test fun theLatestAchievementFillsItsPanel() {
        // A badge with a frame of 2 of its 64 pixels, which the panel cuts off.
        val badge = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF00FFFF.toInt()); for (x in 2..61) for (y in 2..61) setPixel(x, y, 0xFFFF00FF.toInt()) }
        coil.Coil.setImageLoader(coil.ImageLoader.Builder(a.app).components { add(coil.intercept.Interceptor { c ->
            if ("/Badge/" in c.request.data.toString()) coil.request.SuccessResult(android.graphics.drawable.BitmapDrawable(a.resources, badge), c.request, coil.decode.DataSource.MEMORY) else c.proceed(c.request)
        }) }.build())
        store.secrets["ra.user"] = "t"; store.secrets["ra.key"] = "k"
        File(a.filesDir, "ra/me.json").writeText("""{"profile":{"User":"t"},"games":[],"recent":[{"AchievementID":1,"Title":"Morph","Description":"Get it","Points":5,"BadgeName":"1","Date":"2026-12-01","GameTitle":"Super Metroid"}]}""")
        ui.runOnUiThread { a.app.ra = RetroAchievements(a.app, store, a.app.http) { null }; a.nav.tab = 1 }; ui.waitForIdle()
        ui.runOnUiThread { a.nav.tab = 0; a.nav.spot("tab0").intValue = 1 }; waitText("Latest achievement"); Thread.sleep(500); shot("58-achievement")
        coil.Coil.setImageLoader(coil.ImageLoader(a.app))
        val b = android.graphics.BitmapFactory.decodeFile("build/screens/58-achievement.png")
        for (x in listOf(50, 230, 412)) assertEquals("at $x", 0xFFFF00FF.toInt(), b.getPixel(x, 350))
    }

    @Test fun aGameBringsItsOwnSong() {
        org.robolectric.shadows.ShadowMediaPlayer.setMediaInfoProvider { org.robolectric.shadows.ShadowMediaPlayer.MediaInfo(60_000, 0) }
        val made = ArrayList<android.media.MediaPlayer>(); org.robolectric.shadows.ShadowMediaPlayer.setCreateListener { p, _ -> made += p }
        load(); val snes = store.library.value.bySystem["snes"]!!
        val tune = File(root, "tune.mp3").apply { writeText("tune") }
        ui.runOnUiThread { a.app.music.hide(); a.app.music = Music(a.app, store); a.app.music.show() }
        val theme = made.last(); assertTrue(theme.isPlaying)
        assertTrue(a.app.songs.choose(snes[1], android.net.Uri.fromFile(tune))); assertNotNull(a.app.songs.of(snes[1])); assertNull(a.app.songs.of(snes[0]))
        ui.runOnUiThread { a.nav.open(SystemPage("snes")) }; ui.waitForIdle(); assertTrue("no song here", theme.isPlaying)
        press(right); ui.waitUntil(5000) { faded(); !theme.isPlaying }; val song = made.last(); assertNotSame(theme, song); assertTrue(song.isPlaying); assertTrue(song.isLooping); assertEquals(.15f, shadowOf(song).leftVolume, 0f)
        ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED); faded(); assertFalse("silent behind a game", song.isPlaying); assertFalse(theme.isPlaying)
        ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED); faded(); assertTrue(song.isPlaying); assertFalse(theme.isPlaying)
        press(right); ui.waitUntil(5000) { faded(); theme.isPlaying }; assertTrue(shadowOf(song).state == org.robolectric.shadows.ShadowMediaPlayer.State.END)
        ui.runOnUiThread { store.settings["music"] = "0"; a.app.music.update() }; press(KeyEvent.KEYCODE_DPAD_LEFT); Thread.sleep(700); faded(); assertFalse("music is off", theme.isPlaying || made.last().isPlaying)
        a.app.songs.remove(snes[1]); assertNull(a.app.songs.of(snes[1]))
    }

    @Test fun netherSx2GetsAnAddressInsideItsFolder() {
        val i = Emulators.netherIntent("xyz.aethersx2.android", "/storage/emulated/0/ROMs/ps2/Ico (USA).iso", "/storage/emulated/0/ROMs/ps2")!!
        assertEquals("xyz.aethersx2.android.EmulationActivity", i.component!!.className); assertEquals(Intent.ACTION_MAIN, i.action)
        assertEquals("content://com.android.externalstorage.documents/tree/primary%3AROMs%2Fps2/document/primary%3AROMs%2Fps2%2FIco%20(USA).iso", i.getStringExtra("bootPath"))
        assertEquals("content://com.android.externalstorage.documents/tree/1A2B-3C4D%3Aps2/document/1A2B-3C4D%3Aps2%2Fsub%2FOkami.chd", Emulators.netherIntent("xyz.aethersx2.tturnip", "/storage/1A2B-3C4D/ps2/sub/Okami.chd", "/storage/1A2B-3C4D/ps2")!!.getStringExtra("bootPath"))
        assertNull(Emulators.netherIntent("x", "/data/ps2/a.iso", "/data/ps2"))
        File(root, "ps2").mkdirs(); File(root, "ps2/Ico (USA).iso").writeText("ico"); load()
        val g = store.library.value.bySystem["ps2"]!!.single(); val sys = Systems["ps2"]!!
        assertEquals("without NetherSX2", "armsx2", a.app.emulators.chosen(sys))
        install("xyz.aethersx2.android"); assertEquals("nethersx2-app", a.app.emulators.chosen(sys)); assertEquals("NetherSX2 (standalone)", coreName("nethersx2-app"))
        ui.runOnUiThread { a.play(g) }; waitText("Once, before the first game"); shot("59-nethersx2"); assertNull(shadowOf(a).nextStartedActivity)
        choose("Done, play Ico"); assertEquals("1", store.settings["nether.told"]); waitText("SD card"); press(A)
        ui.runOnUiThread { a.nav.open(ListPage("core:ps2")) }; ui.waitForIdle(); see("Games folder for NetherSX2"); shot("60-emulator-ps2")
    }
}

/** The app with its start video. */
class BootApp : TestApp() {
    override val boots = true
    override fun onCreate() {
        song = null      // the one of the test before may still be fading
        org.robolectric.shadows.ShadowMediaPlayer.setMediaInfoProvider { org.robolectric.shadows.ShadowMediaPlayer.MediaInfo(60_000, 0) }
        org.robolectric.shadows.ShadowMediaPlayer.setCreateListener { p, _ -> song = p }
        super.onCreate()
    }
    companion object { var song: android.media.MediaPlayer? = null }
}

@Config(application = BootApp::class)
class BootUiTest : UiTest() {
    private fun video(v: android.view.View = a.window.decorView): android.widget.VideoView? = v as? android.widget.VideoView ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { video(g.getChildAt(it)) } }
    private fun playing() = a.boot.value && ui.onAllNodesWithTag("boot").fetchSemanticsNodes().isNotEmpty() && video() != null
    private fun open() = !a.boot.value && ui.onAllNodesWithTag("boot").fetchSemanticsNodes().isEmpty() && ui.onAllNodesWithText("Choose your games folder").fetchSemanticsNodes().isNotEmpty()
    /** How light the middle of the screen is, 0 to 255. */
    private fun bright(): Int { shot("41-after-boot"); val b = android.graphics.BitmapFactory.decodeFile("build/screens/41-after-boot.png"); return (0 until 100).map { android.graphics.Color.green(b.getPixel(b.width * it / 100, b.height * 9 / 10)) }.average().toInt() }
    private fun music() = BootApp.song?.isPlaying == true

    @Test fun playsAtAFreshStartOnly() {
        ui.waitForIdle(); assertTrue(playing()); assertFalse("music waits", music())
        val v = video()!!
        assertEquals("android.resource://com.simu.app/${R.raw.boot}", shadowOf(v).videoURIString); assertTrue(v.isPlaying)
        shot("40-boot")
        ui.runOnUiThread { shadowOf(v).onCompletionListener.onCompletion(null) }; ui.waitForIdle()
        assertTrue(open()); assertTrue(music())
        assertTrue("faded in completely", bright() > 150)
        // Back from a game, and back after Android had thrown Simu out of memory.
        ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED); ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED); ui.waitForIdle()
        assertTrue(open())
        ui.activityRule.scenario.recreate(); ui.waitForIdle()
        assertTrue(ui.onAllNodesWithTag("boot").fetchSemanticsNodes().isEmpty()); ui.onAllNodesWithText("Choose your games folder").onFirst().assertExists()
    }

    @Test fun theDashboardComesUpFromBlack() {
        ui.waitForIdle(); ui.mainClock.autoAdvance = false
        ui.runOnUiThread { shadowOf(video()!!).onCompletionListener.onCompletion(null) }
        val steps = (1..20).map { ui.mainClock.advanceTimeBy(80); bright() }.drop(1)      // the first is from before the switch
        assertTrue("$steps", steps.first() < 20); assertTrue("$steps", steps.zipWithNext().all { (x, y) -> y >= x - 1 }); assertTrue("$steps", steps.any { it in 40..150 }); assertTrue("$steps", steps.last() > 150)
        ui.mainClock.autoAdvance = true
    }

    @Test fun skippingFadesPictureAndSound() {
        ui.waitForIdle(); ui.mainClock.autoAdvance = false; val p = android.media.MediaPlayer()
        ui.runOnUiThread { shadowOf(video()!!).onPreparedListener.onPrepared(p) }; assertEquals(.5f, shadowOf(p).leftVolume, 0f)
        ui.mainClock.advanceTimeBy(50); ui.runOnUiThread { a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, A)) }
        val steps = (1..6).map { ui.mainClock.advanceTimeBy(64); shadowOf(p).leftVolume }
        assertTrue("$steps", steps.last() in .01f..(.3f) && steps.zipWithNext().all { (x, y) -> y <= x }); assertTrue("still the video", a.boot.value); assertFalse(music())
        ui.mainClock.autoAdvance = true; ui.waitForIdle(); assertTrue(open()); assertTrue(music())
    }

    @Test fun aButtonSkipsItAndDoesNothingElse() {
        ui.waitForIdle(); press(down, right); assertTrue("not a direction", playing())
        press(A); assertTrue(open()); assertNull(a.nav.ask); assertTrue(a.nav.pages.isEmpty()); assertEquals(0, a.nav.tab)
        press(down); assertEquals(1, a.nav.tab)
    }

    @Test fun aTapSkipsIt() { ui.waitForIdle(); ui.onNodeWithTag("boot").performTouchInput { click() }; ui.waitForIdle(); assertTrue(open()) }

    @Test fun backSkipsIt() { ui.waitForIdle(); ui.runOnUiThread { a.onBackPressedDispatcher.onBackPressed() }; ui.waitForIdle(); assertTrue(open()); assertFalse(a.isFinishing) }

    @Test fun aVideoThatFailsOpensSimu() { ui.waitForIdle(); ui.runOnUiThread { shadowOf(video()!!).onErrorListener.onError(null, 1, 0) }; ui.waitForIdle(); assertTrue(open()) }

    @Test fun leavingEndsIt() {
        ui.waitForIdle(); ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED); assertFalse(a.boot.value); assertFalse(music())
        ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED); ui.waitForIdle(); assertTrue(open()); assertTrue(music())
    }

    @Test fun fitsEveryScreen() {
        fun size(w: Int, h: Int) = bootSize(androidx.compose.ui.unit.Dp(w.toFloat()), androidx.compose.ui.unit.Dp(h.toFloat())).let { Math.round(it.first.value) to Math.round(it.second.value) }
        assertEquals(1600 to 900, size(1600, 900))
        assertEquals("phone: fills", 2000 to 1125, size(2000, 900))
        assertEquals("4:3 handheld: fills", 853 to 480, size(640, 480))
        assertEquals("portrait: whole picture", 400 to 225, size(400, 900))
        assertEquals("very wide: whole picture", 1600 to 900, size(3000, 900))
    }
}
