package com.simu.app

import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.KeyEvent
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
class TestApp : App() {
    override val http = object : Http() {
        override fun open(url: String): InputStream = web(url)
        override fun bytes(url: String, headers: Map<String, String>, method: String, body: ByteArray?): ByteArray = web(url).readBytes()
    }
    override fun filesAllowed() = true
    override fun projects() = Firebase("demo-accounts", "fake", emulator = true) to Firebase("demo-own", "fake", emulator = true)
    companion object { @Volatile var web: (String) -> InputStream = { throw IOException("offline") } }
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
        for (n in listOf("snes/Super Metroid (USA).sfc", "snes/Chrono Trigger (USA).sfc", "snes/Legend of Zelda, The - A Link to the Past (USA).sfc", "snes/EarthBound (USA).sfc", "snes/Donkey Kong Country (USA).sfc", "snes/F-Zero (USA).sfc",
            "psx/Final Fantasy VII (USA) (Disc 1).chd", "psx/Final Fantasy VII (USA) (Disc 2).chd", "psx/Crash Bandicoot (USA).chd", "psp/Lumines (USA).iso", "gba/Metroid Fusion (USA).gba", "arcade/mslug.zip", "genesis/Sonic The Hedgehog (USA).md", "n64/Super Mario 64 (USA).z64"))
            File(root, n).run { parentFile!!.mkdirs(); writeText(n) }
        File(root, "psx/Final Fantasy VII (USA).m3u").writeText("Final Fantasy VII (USA) (Disc 1).chd\nFinal Fantasy VII (USA) (Disc 2).chd")
    }
    @After fun clean() { root.deleteRecursively(); TestApp.web = { throw IOException("offline") } }

    protected fun press(vararg keys: Int) = keys.forEach { k ->
        ui.runOnUiThread { a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, k)); a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, k)) }
        ui.waitForIdle()
    }
    protected val A = KeyEvent.KEYCODE_BUTTON_A; protected val B = KeyEvent.KEYCODE_BUTTON_B; protected val X = KeyEvent.KEYCODE_BUTTON_X; protected val Y = KeyEvent.KEYCODE_BUTTON_Y
    protected val up = KeyEvent.KEYCODE_DPAD_UP; protected val down = KeyEvent.KEYCODE_DPAD_DOWN; protected val right = KeyEvent.KEYCODE_DPAD_RIGHT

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
    protected fun started(): Intent = shadowOf(a).nextStartedActivity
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
        install("com.retroarch.aarch64"); load()
        press(down); assertEquals(1, a.nav.tab); shot("03-games")
        ui.onAllNodesWithText("Super Nintendo").onFirst().assertIsDisplayed()
        press(A); assertEquals(SystemPage("snes"), a.nav.pages.last()); shot("04-system")
        press(right); ui.onAllNodesWithText("Donkey Kong Country").onFirst().assertIsDisplayed()
        press(Y); assertTrue(store.stats.value.fav("snes/Donkey Kong Country (USA).sfc"))
        press(A)
        val i = started()
        assertEquals("com.retroarch.aarch64", i.component!!.packageName); assertEquals("com.retroarch.browser.retroactivity.RetroActivityFuture", i.component!!.className)
        assertEquals(File(root, "snes/Donkey Kong Country (USA).sfc").path, i.getStringExtra("ROM"))
        assertEquals("/data/data/com.retroarch.aarch64/cores/snes9x_libretro_android.so", i.getStringExtra("LIBRETRO"))
        // Half an hour later the person is back.
        assertTrue(a.app.emulators.ended(System.currentTimeMillis() + 1800_000))
        assertEquals(1, store.stats.value.games["snes/Donkey Kong Country (USA).sfc"]!!.times)
        press(B, B); assertEquals(0, a.nav.tab)
        waitText("Last played"); shot("05-home")
        press(X); assertTrue(a.nav.pages.last() is GamePage); shot("06-game")
    }

    @Test fun installedCoresDecide() {
        install("com.retroarch"); load()
        a.sendBroadcast(Intent("com.retroarch.INSTALLED_CORES_RESULT").putExtra("CORES", arrayOf("bsnes_libretro_android.so", "evil_libretro_android.so")))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(setOf("bsnes"), a.app.emulators.cores.value)
        assertEquals("bsnes", a.app.emulators.chosen(Systems["snes"]!!))
        val e = a.app.emulators.launch(a, store.library.value.bySystem["gba"]!!.first())
        assertTrue(e!!, "mgba" in e); assertNull(shadowOf(a).nextStartedActivity)
    }

    @Test fun pspOpensInPpssppAndPlaylistsStandForTheirDiscs() {
        load()
        assertEquals(listOf("Crash Bandicoot", "Final Fantasy VII"), store.library.value.bySystem["psx"]!!.map { it.title })
        val g = store.library.value.bySystem["psp"]!!.single()
        assertTrue("PPSSPP isn't installed" in a.app.emulators.launch(a, g)!!)
        install("org.ppsspp.ppsspp")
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
        ui.waitUntil(10_000) { store.profile.value.xp == 30 }      // worked out in the background
        val g = store.library.value.games.first { it.title == "Super Metroid" }
        store.change { it.played("d", g.id, 5000, 9, true) }
        waitText("1 of 2 achievements"); shot("08-home-achievements")
        ui.runOnUiThread { a.nav.open(RaPage(5)) }; waitText("Bombs"); shot("09-achievements")
        press(B, down, down); waitText("Sign in with Sink"); shot("10-profile")
        press(right, right, A); waitText("Press start"); shot("11-awards")
    }

    @Test fun settingsWorkWithTheGamepad() {
        load(); press(down, down, down); assertEquals(3, a.nav.tab); shot("12-settings")
        press(A); waitText("Rescan"); shot("13-games-settings"); press(B)
        ui.runOnUiThread { a.nav.open(ListPage("display")) }; ui.waitForIdle()
        press(A); assertTrue(a.nav.ask is Choose); press(down, down, down, A); assertEquals("night", store.settings["look"]); assertNull(a.nav.ask); shot("14-night")
        press(down, A, down, down, A); assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT, a.requestedOrientation)
        press(down, A); assertEquals("1", store.settings["swap"]); press(A); assertTrue("A is now back", a.nav.pages.isEmpty())
        for (id in listOf("emulators", "art", "art:ss", "ra", "drive", "ftp", "account", "about", "level", "played", "ragames", "recent", "core:psp")) {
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
        load(); press(Y); ui.onNodeWithTag("text").performTextInput("metroid"); shot("16-search")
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
        assertTrue(p.isPlaying); assertTrue(p.isLooping); assertEquals(.15f, shadowOf(p).leftVolume, 0f)
        ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED); assertFalse("silent behind a game", p.isPlaying)
        ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED); assertTrue(p.isPlaying)
        ui.runOnUiThread { store.settings["music"] = "0"; a.app.music.update() }; assertFalse(p.isPlaying)
        ui.runOnUiThread { store.settings["music"] = "1"; store.settings["music.level"] = "medium"; a.app.music.update() }; assertTrue(p.isPlaying); assertEquals(.35f, shadowOf(p).leftVolume, 0f)
    }

    @Test fun theThemePlaysWithoutASong() {
        val used = ArrayList<String>()
        org.robolectric.shadows.ShadowMediaPlayer.setMediaInfoProvider { used += it.toString(); org.robolectric.shadows.ShadowMediaPlayer.MediaInfo(60_000, 0) }
        var made: android.media.MediaPlayer? = null
        org.robolectric.shadows.ShadowMediaPlayer.setCreateListener { p, _ -> made = p }
        ui.runOnUiThread { a.app.music.hide(); a.app.music = Music(a.app, store); a.app.music.show() }
        assertFalse(a.app.music.song.value); assertTrue(made!!.isPlaying); assertTrue(made!!.isLooping); assertEquals(1, used.size)
        // Other music has the word when Simu opens, until the person asks for Simu's.
        ui.runOnUiThread { a.app.music.hide(); shadowOf(a.getSystemService(android.media.AudioManager::class.java)).setIsMusicActive(true); a.app.music.show() }; assertFalse(made!!.isPlaying)
        ui.runOnUiThread { a.app.music.update() }; assertFalse(made!!.isPlaying)
        ui.runOnUiThread { a.app.music.update(asked = true) }; assertTrue(made!!.isPlaying)
    }

    @Test fun buttonsTrophiesAndUpdatesMakeTheirSound() {
        val heard = java.util.Collections.synchronizedList(ArrayList<Sound>())
        ui.runOnUiThread { a.app.sounds = object : Sounds(a.app, store.settings) { override fun start(s: Sound) { heard += s } } }
        fun after(what: () -> Unit): List<Sound> { Thread.sleep(Sounds.TOGETHER + 50); heard.clear(); what(); ui.waitForIdle(); return heard.toList() }
        assertEquals("tab", listOf(Sound.CHANGE), after { press(down) })
        assertEquals("back to home", listOf(Sound.BACK), after { press(B) })
        assertEquals("nothing to go back to", emptyList<Sound>(), after { press(B) })
        assertEquals("panel", listOf(Sound.CHANGE), after { press(right) })
        assertEquals("end of the row", emptyList<Sound>(), after { press(right, right, right).also { heard.clear() }; press(right) })
        ui.runOnUiThread { a.nav.tab = 3; a.nav.pages.clear() }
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
        waitText("Trophy unlocked: Shortlist · 25 XP"); shot("21-trophy")
        val other = Stats().let { s -> (1..3).fold(s) { x, n -> x.toggleFav("nes/$n", 5) } }
        assertEquals("from another device", emptyList<Sound>(), after { store.change { s -> s.toggleFav("snes/1", 9) }; store.merge(other) })

        store.settings["sounds"] = "0"; assertEquals("off", emptyList<Sound>(), after { press(down) }); store.settings["sounds"] = "1"
        val apk = "new apk".encodeToByteArray()
        TestApp.web = { u -> if ("/releases/latest" in u) ByteArrayInputStream("""{"tag_name":"v99.0.0","assets":[{"name":"Simu-99.0.0.apk","browser_download_url":"https://x/a.apk","size":${apk.size}}]}""".encodeToByteArray()) else ByteArrayInputStream(apk) }
        assertEquals("update", listOf(Sound.UPDATE), after { a.app.updater.check(asked = true); waitText("Simu 99.0.0 is ready") })
    }
}
