package com.simu.app

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo.CodecCapabilities
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.os.Build
import android.os.PowerManager
import android.util.Base64
import android.util.Log
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

/**
 * What the encoders made, one piece after the other, as it comes: {type, flags, time, size, data}. An MP4 only works once its end is written, and would be lost
 * when the game crashes or the battery dies. This can be read up to where it stops, so the video is made from it afterwards (finish), without encoding again.
 */
object RecFile {
    private const val MAGIC = 0x53494D55      // SIMU
    const val END = "rec"
    const val PARTS = ".parts"
    const val VIDEO = 0; const val SOUND = 1
    class Piece(val type: Int, val flags: Int, val at: Long, val data: ByteArray)
    private const val FORMAT = 16

    class Writer(val file: File) : AutoCloseable {
        private val out = DataOutputStream(file.outputStream().buffered(1 shl 18)).apply { writeInt(MAGIC) }
        private var flushed = System.nanoTime()
        fun format(type: Int, f: MediaFormat) {
            val o = JSONObject().put("mime", f.getString(MediaFormat.KEY_MIME))
            for (k in NUMBERS) if (f.containsKey(k)) runCatching { o.put(k, f.getInteger(k)) }
            for (k in listOf("csd-0", "csd-1")) f.getByteBuffer(k)?.let { b -> val d = b.duplicate().apply { rewind() }; o.put(k, Base64.encodeToString(ByteArray(d.remaining()).also(d::get), Base64.NO_WRAP)) }
            piece(type or FORMAT, 0, 0, o.toString().encodeToByteArray())
        }
        fun piece(type: Int, flags: Int, at: Long, data: ByteArray) {
            out.writeByte(type); out.writeInt(flags); out.writeLong(at); out.writeInt(data.size); out.write(data)
            val now = System.nanoTime(); if (now - flushed > 1_000_000_000) { out.flush(); flushed = now }
        }
        override fun close() = out.close()
    }
    private val NUMBERS = listOf(MediaFormat.KEY_WIDTH, MediaFormat.KEY_HEIGHT, MediaFormat.KEY_SAMPLE_RATE, MediaFormat.KEY_CHANNEL_COUNT, MediaFormat.KEY_BIT_RATE, MediaFormat.KEY_COLOR_STANDARD, MediaFormat.KEY_COLOR_RANGE, MediaFormat.KEY_COLOR_TRANSFER)

    /** All whole pieces; what was cut off at the end isn't there. */
    fun read(f: File, format: (Int, JSONObject) -> Unit, piece: (Piece) -> Unit) {
        DataInputStream(f.inputStream().buffered(1 shl 18)).use { i ->
            if (runCatching { i.readInt() }.getOrNull() != MAGIC) throw IOException("not a recording")
            try { while (true) {
                val type = i.readUnsignedByte(); val flags = i.readInt(); val at = i.readLong(); val n = i.readInt()
                if (n !in 0..(64 shl 20) || type and 15 > 1) return
                val data = ByteArray(n); i.readFully(data)
                if (type and FORMAT != 0) format(type and 15, JSONObject(data.decodeToString())) else piece(Piece(type, flags, at, data))
            } } catch (_: EOFException) {}
        }
    }

    /** videos/.parts/psx~Crash-270101-120000.rec belongs to videos/psx/Crash-270101-120000.mp4. */
    fun part(videos: File, system: String, name: String) = File(videos, "$PARTS/$system~$name.$END")
    private fun target(part: File) = part.nameWithoutExtension.let { n -> File(part.parentFile!!.parentFile, "${n.substringBefore('~')}/${n.substringAfter('~')}.mp4") }
    fun picture(video: File) = File(video.parentFile, ".${video.nameWithoutExtension}.jpg")

    /** Tests replace it: the JVM has no muxer. */
    interface Maker { fun track(o: JSONObject): Int; fun start(); fun write(track: Int, p: Piece); fun end() }
    var maker: (File) -> Maker = ::Mp4
    private class Mp4(to: File) : Maker {
        private val m = MediaMuxer(to.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        private val info = MediaCodec.BufferInfo()
        override fun track(o: JSONObject): Int {
            val f = MediaFormat(); f.setString(MediaFormat.KEY_MIME, o.getString("mime"))
            for (k in NUMBERS) if (o.has(k)) f.setInteger(k, o.getInt(k))
            for (k in listOf("csd-0", "csd-1")) if (o.has(k)) f.setByteBuffer(k, ByteBuffer.wrap(Base64.decode(o.getString(k), Base64.NO_WRAP)))
            return m.addTrack(f)
        }
        override fun start() = m.start()
        override fun write(track: Int, p: Piece) { info.set(0, p.data.size, p.at, p.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME); m.writeSampleData(track, ByteBuffer.wrap(p.data), info) }
        override fun end() { try { m.stop() } finally { m.release() } }
    }

    /** Makes the video. The recording goes only when the video is whole. Null: there was nothing in it. */
    fun finish(part: File): File? {
        val formats = HashMap<Int, JSONObject>(); var first = false
        read(part, { t, o -> formats.putIfAbsent(t, o) }) { if (it.type == VIDEO) first = true }
        if (!first || formats[VIDEO] == null) { part.delete(); return null }
        val to = target(part).apply { parentFile!!.mkdirs() }
        val tmp = File(part.path + ".mp4")
        try {
            val m = maker(tmp); var wrote = 0
            val tracks = formats.toSortedMap().mapValues { m.track(it.value) }; m.start()
            val last = HashMap<Int, Long>()
            var key = false
            read(part, { _, _ -> }) { p ->
                val t = tracks[p.type] ?: return@read
                if (p.type == VIDEO && !key) { if (p.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME == 0) return@read; key = true }
                if (p.at <= (last[p.type] ?: -1)) return@read      // the muxer stops at a time that goes back
                last[p.type] = p.at; m.write(t, p); if (p.type == VIDEO) wrote++
            }
            if (wrote == 0) throw IOException("no pictures")
            m.end()
            if (tmp.length() < 1000) throw IOException("empty")
            tmp.setLastModified(part.lastModified())
            tmp.replace(to)
        } finally { tmp.delete() }
        part.delete()
        thumb(to)
        return to
    }

    fun thumb(video: File) {
        val p = picture(video); if (p.exists()) return
        runCatching {
            val r = MediaMetadataRetriever()
            val b = try { r.setDataSource(video.path); r.getFrameAtTime(1_000_000) ?: r.frameAtTime } finally { r.release() }
            if (b != null) p.outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, it) }
        }.onFailure { Log.w("RecFile", it) }
    }
}

/** Encodes what the game shows and plays, in RetroArch's process, on a thread of its own. Waits for the game, never the other way round. */
class Recorder(private val ctx: Context, private val number: Int, private val part: File, private val done: (why: String?) -> Unit) : Thread("recorder") {
    @Volatile private var why: String? = null

    override fun run() {
        priority = NORM_PRIORITY - 1
        try { work() } catch (e: Exception) { Log.w("Recorder", e); if (why == null) why = "The recording stopped: this device couldn't encode it." }
        runCatching { Retro.recStop(number) }
        done(why)
    }

    private fun work() {
        val (w, h, fps) = Retro.recSize()
        part.parentFile!!.mkdirs()
        if (part.parentFile!!.usableSpace < START) { why = "There isn't enough space on this device for a video."; return }
        val video = video(w, h, fps)
        val sound = try { sound() } catch (e: Exception) { video.release(); throw e }
        try { RecFile.Writer(part).use { loop(video, sound, it) } } finally { for (c in listOf(video, sound)) { runCatching { c.stop() }; c.release() } }
    }

    /** In the size of the game; a smaller one where the encoder doesn't take that. */
    private fun video(w: Int, h: Int, fps: Int): MediaCodec {
        var last: Exception? = null
        for (part in listOf(1.0, 2 / 3.0, .5)) {
            val x = maxOf(128, (w * part / 16).toInt() * 16); val y = maxOf(128, (h * part / 16).toInt() * 16)
            val f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, x, y).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, CodecCapabilities.COLOR_FormatYUV420Flexible)
                setInteger(MediaFormat.KEY_BIT_RATE, (x.toLong() * y * fps * 12 / 100).coerceIn(2_000_000, 12_000_000).toInt())
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
                setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT601_NTSC); setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED); setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
            }
            val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            try { c.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); c.start(); wide = x; high = y; return c } catch (e: Exception) { c.release(); last = e }
        }
        throw last!!
    }
    private var wide = 0; private var high = 0
    private fun sound(): MediaCodec {
        val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 2).apply { setInteger(MediaFormat.KEY_BIT_RATE, 160_000); setInteger(MediaFormat.KEY_AAC_PROFILE, CodecProfileLevel.AACObjectLC); setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384) }
        val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        return try { c.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); c.start(); c } catch (e: Exception) { c.release(); throw e }
    }

    private val info = MediaCodec.BufferInfo()
    /** Everything the encoder has ready; true after its last piece. */
    private fun take(c: MediaCodec, type: Int, to: RecFile.Writer): Boolean {
        while (true) {
            val i = c.dequeueOutputBuffer(info, 0)
            if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { to.format(type, c.outputFormat); continue }
            if (i < 0) return false
            if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                val b = c.getOutputBuffer(i)!!; b.position(info.offset); b.limit(info.offset + info.size)
                to.piece(type, info.flags, info.presentationTimeUs, ByteArray(info.size).also(b::get))
            }
            c.releaseOutputBuffer(i, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return true
        }
    }

    private fun loop(video: MediaCodec, sound: MediaCodec, to: RecFile.Writer) {
        var heard = 0L; var at = 0L; var look = 0L
        while (true) {
            val what = Retro.recWait(number, 50)
            if (what < 0) break
            if (what and 1 != 0) video.dequeueInputBuffer(4000).let { i -> if (i >= 0) {
                val m = video.getInputImage(i) ?: throw IOException("no image")
                val (y, u, v) = m.planes
                val t = Retro.recPicture(y.buffer, u.buffer, v.buffer, wide, high, y.rowStride, u.rowStride, u.pixelStride)
                if (t < 0) { video.queueInputBuffer(i, 0, 0, at, 0); throw IOException("the encoder's memory is laid out oddly") }
                at = t; video.queueInputBuffer(i, 0, wide * high * 3 / 2, at, 0)
            } }
            if (what and 2 != 0) heard = feed(sound, heard)
            take(video, RecFile.VIDEO, to); take(sound, RecFile.SOUND, to)
            val now = System.nanoTime()
            if (why == null && now - look > 3_000_000_000) { look = now; problem()?.let { why = it; Retro.recStop(number) } }
        }
        // The last pieces. An encoder that hangs mustn't keep what is there.
        val until = System.nanoTime() + 2_000_000_000
        end(video, at + 1); end(sound, heard * 1_000_000 / RATE)
        var a = false; var b = false
        while (!(a && b) && System.nanoTime() < until) { if (!a) a = take(video, RecFile.VIDEO, to); if (!b) b = take(sound, RecFile.SOUND, to); sleep(5) }
    }
    private fun feed(c: MediaCodec, heard: Long): Long {
        val i = c.dequeueInputBuffer(4000); if (i < 0) return heard
        val b = c.getInputBuffer(i)!!; val n = Retro.recSound(b, minOf(b.capacity(), 8192))
        c.queueInputBuffer(i, 0, n, heard * 1_000_000 / RATE, 0)
        return heard + n / 4
    }
    private fun end(c: MediaCodec, at: Long) { runCatching { val i = c.dequeueInputBuffer(200_000); if (i >= 0) c.queueInputBuffer(i, 0, 0, at, MediaCodec.BUFFER_FLAG_END_OF_STREAM) } }

    private fun problem(): String? = trouble(part.length(), part.parentFile!!.usableSpace, if (Build.VERSION.SDK_INT >= 29) ctx.getSystemService(PowerManager::class.java).currentThermalStatus else 0)

    companion object {
        const val RATE = 48_000
        private const val START = 500L shl 20
        private const val SPARE = 300L shl 20
        private const val LONGEST = 3500L shl 20
        /** Why to stop now. The finished video needs as much space again before the recording can go. heat: PowerManager.THERMAL_STATUS. */
        fun trouble(size: Long, free: Long, heat: Int) = when {
            free < size + SPARE -> "The recording stopped: this device is almost full."
            size > LONGEST -> "The recording stopped: it reached the longest a video can be."
            heat >= 4 -> "The recording stopped: this device is too hot."
            else -> null
        }
    }
}
