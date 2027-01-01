package com.simu.app

import android.graphics.Bitmap
import android.graphics.Canvas
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import java.io.File
import java.time.Duration

/** The ribbons behind everything. Compose's test rule switches endless animations off, so this one goes without it.
 * instrumentedPackages gives it a sandbox of its own: Compose keeps its frame clock in a static, and a frame that is still due at the end would stop every later test. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = TestApp::class, qualifiers = "w800dp-h360dp-land-xhdpi", instrumentedPackages = ["simu.flow.own.sandbox"])
class FlowTest {
    @Test(timeout = 60_000) fun theRibbonsFlowUnlessTheyAreTurnedOff() {
        // Or the frames of an endless animation would follow each other without any time passing.
        ShadowChoreographer.setPaused(true); ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val c = Robolectric.buildActivity(MainActivity::class.java).setup(); val a = c.get()
        /** Frame by frame: one long step would only bring one picture. */
        fun wait(ms: Int) = repeat(ms / 16) { shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
        fun shot(name: String): Bitmap { val v = a.window.decorView; return Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888).also { b -> v.draw(Canvas(b)); File("build/screens/$name.png").run { parentFile!!.mkdirs(); outputStream().use { o -> b.compress(Bitmap.CompressFormat.PNG, 90, o) } } } }
        /** Hundredths of the picture that differ, and the largest difference of a color. */
        fun differs(x: Bitmap, y: Bitmap): Pair<Int, Int> { var n = 0; var most = 0; var all = 0; for (i in 0 until x.width step 8) for (j in 0 until x.height step 8) { all++; val d = Math.abs((x.getPixel(i, j) and 255) - (y.getPixel(i, j) and 255)); if (d > 2) n++; most = maxOf(most, d) }; return n * 100 / all to most }
        wait(3000); val one = shot("140-flow-1"); wait(100); val soon = shot("140-flow-soon"); wait(3000); val two = shot("140-flow-2"); wait(6000); shot("140-flow-3")
        assertTrue("moves: ${differs(one, two)}", differs(one, two).first > 5); assertTrue("slowly: ${differs(one, soon)}", differs(one, soon).first < differs(one, two).first / 2)
        a.app.store.settings["flow"] = "0"; wait(500); val still = shot("140-still"); wait(3000); assertEquals("turned off", 0 to 0, differs(still, shot("140-still")))
        a.app.store.settings["flow"] = "1"; wait(1000); assertTrue("goes on from where it was", differs(still, shot("140-flow-4")).first in 1..40)
        c.pause().stop().destroy(); wait(500)
    }
}
