package com.simu.app

import android.content.Intent
import android.media.MediaCodec
import android.media.MediaFormat
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

class VideosTest : UiTest() {
    private val dir get() = RetroFiles.videos()
    private val real = RecFile.maker
    private val made = ArrayList<String>()
    private var fails = false
    /** Writes down what the muxer would get. */
    private inner class Pretend(val to: File) : RecFile.Maker {
        private var n = 0
        override fun track(o: JSONObject): Int { made += "track ${o.getString("mime")} ${o.optString("csd-0")}"; return n++ }
        override fun start() { made += "start" }
        override fun write(track: Int, p: RecFile.Piece) { made += "$track@${p.at}" }
        override fun end() { if (fails) throw IOException("full"); to.writeBytes(ByteArray(5000)) }
    }
    @Before fun before() { dir.deleteRecursively(); RecFile.maker = ::Pretend }
    @After fun after() { RecFile.maker = real; dir.deleteRecursively() }

    private fun record(name: String): File {
        val part = RecFile.part(dir, "psx", name).apply { parentFile!!.mkdirs() }
        RecFile.Writer(part).use { w ->
            w.format(RecFile.VIDEO, MediaFormat.createVideoFormat("video/avc", 960, 720).apply { setByteBuffer("csd-0", ByteBuffer.wrap(byteArrayOf(1, 2, 3))) })
            w.format(RecFile.SOUND, MediaFormat.createAudioFormat("audio/mp4a-latm", 48000, 2))
            w.piece(RecFile.VIDEO, 0, 0, ByteArray(10)); w.piece(RecFile.VIDEO, MediaCodec.BUFFER_FLAG_KEY_FRAME, 16_000, ByteArray(900)); w.piece(RecFile.SOUND, 0, 20_000, ByteArray(50)); w.piece(RecFile.VIDEO, 0, 15_000, ByteArray(9)); w.piece(RecFile.VIDEO, 0, 33_000, ByteArray(300))
        }
        return part
    }

    @Test fun aRecordingThatWasCutOffStillBecomesAVideo() {
        val part = record("Crash-270101-120000"); part.writeBytes(part.readBytes().let { it.copyOf(it.size - 100) })      // the game crashed while the last picture was written
        fails = true; a.app.videos.finish(); assertTrue("no space: the recording stays", part.exists()); assertEquals(listOf(part.name), part.parentFile!!.list()!!.toList()); made.clear()
        fails = false; a.app.videos.finish(); assertFalse(part.exists())
        // Begins with a whole picture, and never goes back in time.
        assertEquals(listOf("track video/avc AQID", "track audio/mp4a-latm ", "start", "0@16000", "1@20000"), made)
        val video = File(dir, "psx/Crash-270101-120000.mp4"); assertTrue(video.exists())
        a.app.shots.look(); val s = a.app.shots.all.value.first { it.video }; assertEquals("Crash", s.title); assertEquals("psx", s.system)
        RecFile.part(dir, "psx", "Empty").writeBytes(byteArrayOf(0x53, 0x49, 0x4D, 0x55)); a.app.videos.finish(); assertEquals("nothing in it", 0, File(dir, RecFile.PARTS).list()!!.size)
        RecFile.part(dir, "psx", "Strange").writeText("something else"); a.app.videos.finish(); assertEquals("not ours: left alone", 1, File(dir, RecFile.PARTS).list()!!.size)
    }

    @Test fun whenToStop() {
        val gb = 1L shl 30
        assertNull(Recorder.trouble(gb, 2 * gb, 0)); assertNotNull("it needs the space again at the end", Recorder.trouble(gb, gb, 0)); assertNotNull(Recorder.trouble(4 * gb, 50 * gb, 0)); assertNull(Recorder.trouble(0, gb, 3)); assertNotNull(Recorder.trouble(0, gb, 4))
    }

    @Test fun theButtonsDontMeetThoseForScreenshots() {
        fun of(vararg x: Pair<HotKey, String>) = HotKey.of { k -> x.firstOrNull { it.first.key == k }?.second.orEmpty() }
        assertEquals(listOf(setOf(2, 11), setOf(2, 10), setOf(2, 3), setOf(2, 9)), of().values.toList()); assertEquals(setOf(2, 12), of(HotKey.SHOT to "2+10")[HotKey.REC]); assertEquals(setOf(8), of(HotKey.REC to "8")[HotKey.REC]); assertTrue(of(HotKey.REC to "off")[HotKey.REC]!!.isEmpty())
        // Whatever was chosen for one before, none of the others is the same.
        for (one in listOf("3", "9", "2+9", "2+3", "2+12", "10", "13+9", "off")) of(HotKey.SHOT to one).let { m -> for (x in HotKey.entries) { assertTrue("$one $x", x == HotKey.SHOT || m[x]!!.isNotEmpty()); for (y in HotKey.entries) if (x != y) assertFalse("$one: $x $y", RecButtons.clash(m[x]!!, m[y]!!)) } }
        assertTrue(RecButtons.clash(setOf(2), setOf(2, 11))); assertFalse(RecButtons.clash(setOf(2, 10), setOf(2, 11))); assertFalse(RecButtons.clash(emptySet(), setOf(2)))
    }

    @Test fun aVideoIsHandedToYouTube() {
        record("Crash-270101-120000"); a.app.videos.finish(); ui.runOnUiThread { a.nav.open(ShotsPage) }; waitText("Upload to YouTube"); shot("videos")
        press(android.view.KeyEvent.KEYCODE_BUTTON_START); waitText("With any app on this device"); shot("video-menu"); press(B)
        press(X); ui.waitUntil(10_000) { shadowOf(a).peekNextStartedActivity() != null }; val i = started()
        // Robolectric has no YouTube, and starts it all the same.
        assertEquals(Intent.ACTION_SEND, i.action); assertEquals("com.google.android.youtube", i.`package`); assertEquals("Crash", i.getStringExtra(Intent.EXTRA_TITLE)); assertTrue(i.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        val uri = GameProvider.video(a, File(dir, "psx/Crash-270101-120000.mp4")); assertEquals("video/mp4", a.contentResolver.getType(uri)); assertEquals(5000, a.contentResolver.openInputStream(uri)!!.use { it.readBytes() }.size)
        assertThrows(java.io.FileNotFoundException::class.java) { a.contentResolver.openInputStream(uri.buildUpon().path("~videos/../screenshots/x.mp4").build()) }
    }
}
