package com.simu.app

import android.os.Environment
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File

class PhotosTest : UiTest() {
    private val from get() = RetroFiles.screenshots()
    private fun take(name: String) = File(from, "snes/$name.png").apply { parentFile!!.mkdirs(); writeText(name) }
    @Before fun before() = after()
    @After fun after() { from.deleteRecursively(); a.app.photos.folder.deleteRecursively() }

    @Test fun screenshotsAreCopiedOnceForGooglePhotos() {
        val p = a.app.photos; val old = take("Metroid-270101-120000"); p.run(); assertFalse("off at first", p.folder.exists())
        p.turnOn(old = false); assertEquals(0, p.folder.listFiles().orEmpty().size)
        val new = take("Metroid-270101-130000"); p.run(); val copy = p.folder.listFiles()!!.single(); assertEquals("Metroid-270101-130000 (snes).png", copy.name); assertEquals(new.readText(), copy.readText()); assertEquals(Environment.DIRECTORY_PICTURES, p.folder.parentFile!!.name)
        // Google Photos frees up space: the screenshot stays, and the copy doesn't come back.
        copy.delete(); p.run(); assertFalse(copy.exists()); assertTrue(new.exists() && old.exists())
        // Deleted in Simu: the copy goes too, the others stay.
        val third = take("Metroid-270101-140000"); p.run(); a.app.shots.look(); assertTrue(File(p.folder, "Metroid-270101-140000 (snes).png").exists())
        assertTrue(a.app.shots.delete(a.app.shots.all.value.first { it.file == third })); assertEquals(0, p.folder.listFiles()!!.size)
        p.turnOff(); take("Metroid-270101-150000"); p.run(); assertEquals(0, p.folder.listFiles()!!.size); assertEquals(1, p.waiting())
        p.turnOn(old = true); assertEquals(1, p.folder.listFiles()!!.size)
    }

    @Test fun itIsExplained() {
        take("Metroid-270101-120000"); a.app.photos.turnOff(); ui.runOnUiThread { a.nav.open(ListPage("display")) }; ui.waitForIdle(); see("Google Photos"); ui.runOnUiThread { photosItem(a).onClick!!() }; waitText("Turn on, also for the ones you have"); shot("photos")
        press(A); waitText("One more step"); shot("photos-how"); assertTrue(a.app.photos.on)
    }
}
