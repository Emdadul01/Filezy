package com.filezy.app.video

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Handler
import android.os.Looper
import android.view.Surface
import kotlin.math.max

/**
 * Preview for high speeds. MediaPlayer stops showing pictures when the phone cannot decode fast enough, so here
 * the frames are decoded one by one and only some are shown. Picture only: the editor plays the sound itself.
 * It loops over [ranges] (microseconds) until [stop] is called. Both callbacks come on the main thread.
 */
class FastPlayer(
    private val path: String, private val surface: Surface, private val rotation: Int,
    private val speed: Float, private val fps: Int, private val ranges: List<LongArray>, private val startUs: Long,
    private val onFrame: (player: FastPlayer, ms: Long, jumped: Boolean) -> Unit,
    private val onError: (player: FastPlayer) -> Unit
) {
    @Volatile
    private var stopped = false
    private val main = Handler(Looper.getMainLooper())

    // started last: everything above must be ready
    private val thread = Thread({ run() }, "video-fast").apply { start() }

    /** Waits until the decoder has let go of the surface, so a new player can use it. */
    fun stop() {
        stopped = true
        runCatching { thread.join(1000) }
    }

    private fun now() = System.nanoTime() / 1000

    private fun open(ex: MediaExtractor): Int {
        ex.setDataSource(path)
        val track = VideoInfo.track(ex, "video/") ?: error("No video track")
        ex.selectTrack(track)
        return track
    }

    private fun run() {
        val ex = MediaExtractor()
        val probe = MediaExtractor() // only used to look for key frames ahead
        var codec: MediaCodec? = null
        try {
            val track = open(ex)
            open(probe)
            val format = ex.getTrackFormat(track)
            format.setInteger("rotation-degrees", rotation)
            val mime = format.getString(MediaFormat.KEY_MIME)!!
            var dec = MediaCodec.createDecoderByType(mime)
            codec = dec
            // without this the decoder runs at the video's own rate and cannot keep up with 3x or 4x
            format.setInteger(MediaFormat.KEY_OPERATING_RATE, (fps * speed).toInt())
            format.setInteger(MediaFormat.KEY_PRIORITY, 0)
            try {
                dec.configure(format, surface, null, 0)
            } catch (e: Exception) {
                // a decoder that does not accept the speed request still works without it
                dec.release()
                format.setInteger(MediaFormat.KEY_OPERATING_RATE, fps)
                format.setInteger(MediaFormat.KEY_PRIORITY, 1)
                dec = MediaCodec.createDecoderByType(mime)
                codec = dec
                dec.configure(format, surface, null, 0)
            }
            dec.start()
            var index = ranges.indexOfFirst { startUs < it[1] }.coerceAtLeast(0)
            var from = max(startUs, ranges[index][0])
            var empty = 0
            while (!stopped) {
                if (playRange(dec, ex, probe, from, ranges[index][1])) empty = 0
                else check(stopped || ++empty <= ranges.size) { "No video frames" }
                if (stopped) break
                index = (index + 1) % ranges.size
                from = ranges[index][0]
                dec.flush()
            }
        } catch (e: Exception) {
            android.util.Log.e("Filezy", "fast preview", e)
            if (!stopped) main.post { onError(this) }
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            ex.release()
            probe.release()
        }
    }

    /** false = not one picture was shown. */
    private fun playRange(dec: MediaCodec, ex: MediaExtractor, probe: MediaExtractor, from: Long, to: Long): Boolean {
        ex.seekTo(from, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var shown = false
        var baseClock = 0L
        var basePts = -1L
        var lastShown = 0L
        var lastDue = 0L
        var idle = 0
        while (!stopped) {
            while (!inputDone) {
                val i = dec.dequeueInputBuffer(0)
                if (i < 0) break
                val size = ex.readSampleData(dec.getInputBuffer(i)!!, 0)
                if (size < 0 || ex.sampleTime > to + 500_000) {
                    dec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    inputDone = true
                } else {
                    dec.queueInputBuffer(i, 0, size, ex.sampleTime, 0)
                    ex.advance()
                }
            }
            val o = dec.dequeueOutputBuffer(info, 5000)
            if (o < 0) {
                if (inputDone && ++idle > 600) break
                continue
            }
            idle = 0
            val pts = info.presentationTimeUs
            val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            if (info.size <= 0 || pts < from || pts >= to) {
                dec.releaseOutputBuffer(o, false)
                if (end || pts >= to) break
                continue
            }
            if (basePts < 0) {
                basePts = pts
                baseClock = now()
            }
            val due = baseClock + ((pts - basePts) / speed).toLong()
            while (!stopped && due > now()) Thread.sleep(((due - now()) / 1000).coerceIn(1L, 20L))
            if (stopped) break
            val time = now()
            val late = time - due
            val gap = time - lastShown
            // about 30 evenly spaced pictures a second; a slow phone still gets at least 20 chances a second
            val show = !shown || (due - lastDue >= 30_000 && gap >= 20_000) || gap >= 50_000
            dec.releaseOutputBuffer(o, show)
            if (show) {
                val first = !shown
                shown = true
                lastShown = time
                lastDue = due
                main.post { if (!stopped) onFrame(this, pts / 1000, first) }
            }
            if (end) break
            // far behind: jump to a later key frame, or if there is none just go on a bit slower
            if (late > 700_000 && !inputDone && ex.sampleTime >= 0) {
                val want = basePts + ((time - baseClock) * speed).toLong()
                probe.seekTo(want, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                val key = probe.sampleTime
                if (key > ex.sampleTime && key < to) {
                    ex.seekTo(key, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                    dec.flush()
                } else {
                    basePts = pts
                    baseClock = time
                }
            }
        }
        return shown
    }
}
