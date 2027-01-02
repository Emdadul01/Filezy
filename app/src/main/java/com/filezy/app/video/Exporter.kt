package com.filezy.app.video

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import com.filezy.app.CancelledException
import com.filezy.app.Job
import com.filezy.app.photo.ColorParams
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/** Renders a [VideoEdit] to an MP4 (or only its sound to M4A). Runs on a JobQueue worker thread. */
class Exporter(private val context: Context, private val source: File, private val edit: VideoEdit, private val job: Job) {

    /** true after [export] when the normal video settings failed and a smaller video was saved. */
    var reduced = false
        private set

    fun export(out: File, audioOnly: Boolean) {
        job.check()
        val tmp = File(context.cacheDir, "video-edit-" + System.nanoTime())
        tmp.mkdirs()
        val part = File(out.path + ".part")
        var step = "read video"
        var about = ""
        var firstError = ""
        try {
            val info = VideoInfo.read(source.path)
            about = "${info.width}x${info.height} r${info.rotation} ${info.fps}fps ${info.durationMs}ms"
            val ranges = edit.ranges(info.durationMs)
            require(ranges.isNotEmpty()) { "Nothing left to export" }
            report(1)
            step = "sound"
            val audio = File(tmp, "audio.m4a")
            val hasAudio = AudioPipe.build(source.path, ranges, edit, tmp, audio, job)
            report(10)
            if (audioOnly) {
                step = "save sound"
                check(hasAudio) { "This video has no sound" }
                audio.copyTo(part, overwrite = true)
            } else {
                val sound = if (hasAudio) audio else null
                step = "video"
                try {
                    video(info, ranges, sound, tmp, part, false)
                } catch (e: CancelledException) {
                    throw e
                } catch (e: Exception) {
                    // some encoders refuse big or 60 fps video: try once more with easy settings
                    android.util.Log.e("Filezy", "video export failed, trying safe settings", e)
                    firstError = describe(e)
                    step = "video (safe settings)"
                    part.delete()
                    video(info, ranges, sound, tmp, part, true)
                    reduced = true
                }
            }
            step = "save file"
            check(part.renameTo(out)) { "Could not save the file" }
        } catch (e: CancelledException) {
            throw e
        } catch (e: Throwable) {
            android.util.Log.e("Filezy", "export failed at $step", e)
            val first = if (firstError.isEmpty()) "" else "\n\nFirst try:\n$firstError"
            throw IOException(
                "Step: $step\n${describe(e)}$first\n\n$about\n${Build.MODEL}, Android ${Build.VERSION.RELEASE}", e
            )
        } finally {
            part.delete()
            tmp.deleteRecursively()
        }
        MediaScannerConnection.scanFile(context.applicationContext, arrayOf(out.path), null, null)
    }

    private fun describe(e: Throwable): String {
        val codec = (e as? MediaCodec.CodecException)?.diagnosticInfo?.let { "\n$it" } ?: ""
        return "${e.javaClass.simpleName}: ${e.message}$codec\n" + e.stackTrace.take(5).joinToString("\n") {
            "  ${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}"
        }
    }

    private fun report(percent: Int) = job.report(source.name, percent.toLong(), 100)

    private fun video(info: VideoInfo, ranges: List<LongArray>, audio: File?, tmp: File, out: File, safe: Boolean) {
        val fps = info.fps.coerceIn(24, if (safe) 30 else 60)
        val side = if (safe) minOf(edit.maxSide, 1280) else edit.maxSide
        val speed = edit.speed.toDouble()
        val size = edit.copy(maxSide = side).canvas(info.shownWidth, info.shownHeight)
        val bitrate = (size.first.toLong() * size.second * fps * 12 / 100).coerceIn(1_500_000L, if (safe) 6_000_000L else 20_000_000L).toInt()
        val total = ranges.sumOf { it[1] - it[0] }
        if (!edit.reverse) {
            Writer(out, size.first, size.second, fps, bitrate, false, audio).use { w ->
                w.style(info.shownWidth, info.shownHeight, info.rotation, edit.fill, edit)
                var base = 0L
                for (r in ranges) {
                    decode(source.path, r[0], r[1], w) { pts ->
                        val t = base + ((pts - r[0]) / speed).toLong()
                        report(10 + (t * 89 / (total / speed).toLong().coerceAtLeast(1)).toInt())
                        t
                    }
                    base += ((r[1] - r[0]) / speed).toLong()
                }
                w.finish()
            }
            return
        }
        // Reverse: first a copy in which every frame is a key frame, then that copy is read from the end.
        val copy = File(tmp, "frames.mp4")
        val plain = edit.copy(ratio = Ratio.ORIGINAL, maxSide = if (safe) 1280 else 1920).canvas(info.shownWidth, info.shownHeight)
        val high = (plain.first.toLong() * plain.second * fps * 3 / 10).coerceAtMost(if (safe) 20_000_000L else 60_000_000L).toInt()
        Writer(copy, plain.first, plain.second, fps, high, true, null).use { w ->
            w.style(info.shownWidth, info.shownHeight, info.rotation, true, null)
            var base = 0L
            for (r in ranges) {
                decode(source.path, r[0], r[1], w) { pts ->
                    val t = base + pts - r[0]
                    report(10 + (t * 40 / total.coerceAtLeast(1)).toInt())
                    t
                }
                base += r[1] - r[0]
            }
            w.finish()
        }
        Writer(out, size.first, size.second, fps, bitrate, false, audio).use { w ->
            w.style(plain.first, plain.second, 0, edit.fill, edit)
            backwards(copy.path, w)
            w.finish()
        }
    }

    private fun decoder(ex: MediaExtractor, path: String, surface: Surface): MediaCodec {
        ex.setDataSource(path)
        val track = VideoInfo.track(ex, "video/") ?: error("No video track")
        ex.selectTrack(track)
        val format = ex.getTrackFormat(track)
        format.setInteger("rotation-degrees", 0) // turning is done by the renderer
        // a 4K decoder can be busy for a moment after another one was closed: wait and try again
        var attempt = 0
        while (true) {
            val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            try {
                codec.configure(format, surface, null, 0)
                codec.start()
                return codec
            } catch (e: Exception) {
                codec.release() // a decoder that did not start must not be left open
                if (++attempt >= 4) throw e
                job.check()
                Thread.sleep(700)
            }
        }
    }

    /** Sends the frames of [from] until [to] to [w]; [time] gives each one its place in the output. */
    private fun decode(path: String, from: Long, to: Long, w: Writer, time: (Long) -> Long) {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            val dec = decoder(ex, path, w.surface)
            codec = dec
            ex.seekTo(from, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var idle = 0
            while (true) {
                job.check()
                if (!inputDone) {
                    val i = dec.dequeueInputBuffer(5000)
                    if (i >= 0) {
                        val size = ex.readSampleData(dec.getInputBuffer(i)!!, 0)
                        // samples can be stored out of order, so read a little past the end
                        if (size < 0 || ex.sampleTime > to + 500_000) {
                            dec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            dec.queueInputBuffer(i, 0, size, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val o = dec.dequeueOutputBuffer(info, 5000)
                if (o >= 0) {
                    idle = 0
                    val pts = info.presentationTimeUs
                    var show = info.size > 0 && pts >= from && pts < to
                    val t = if (show) time(pts) else 0L
                    if (show && !w.wants(t)) show = false
                    dec.releaseOutputBuffer(o, show)
                    if (show) w.draw(t)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0 || pts >= to) break
                } else if (inputDone && ++idle > 600) {
                    break
                }
            }
        } finally {
            runCatching { codec?.stop() }
            codec?.release()
            ex.release()
        }
    }

    private fun backwards(path: String, w: Writer) {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            val dec = decoder(ex, path, w.surface)
            codec = dec
            val times = ArrayList<Long>()
            while (ex.sampleTime >= 0) {
                check(ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) { "Reverse does not work with this phone's encoder" }
                times.add(ex.sampleTime)
                ex.advance()
            }
            check(times.isNotEmpty()) { "No video frames" }
            times.sort()
            val last = times.last()
            var next = times.size - 1
            var inputDone = false
            var idle = 0
            val info = MediaCodec.BufferInfo()
            while (true) {
                job.check()
                if (!inputDone) {
                    val i = dec.dequeueInputBuffer(5000)
                    if (i >= 0) {
                        if (next < 0) {
                            dec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            ex.seekTo(times[next], MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                            val size = ex.readSampleData(dec.getInputBuffer(i)!!, 0)
                            // the decoder gets rising times; the number tells which frame it is
                            dec.queueInputBuffer(i, 0, maxOf(0, size), (times.size - 1 - next) * 10_000L, 0)
                            next--
                        }
                    }
                }
                val o = dec.dequeueOutputBuffer(info, 5000)
                if (o >= 0) {
                    idle = 0
                    val number = (info.presentationTimeUs / 10_000L).toInt()
                    var show = info.size > 0 && number in times.indices
                    val t = if (show) ((last - times[times.size - 1 - number]) / edit.speed.toDouble()).toLong() else 0L
                    if (show && !w.wants(t)) show = false
                    dec.releaseOutputBuffer(o, show)
                    if (show) {
                        w.draw(t)
                        report(50 + (number * 49L / times.size).toInt())
                    }
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                } else if (inputDone && ++idle > 600) {
                    break
                }
            }
        } finally {
            runCatching { codec?.stop() }
            codec?.release()
            ex.release()
        }
    }

    /** The output side: GL renderer, H.264 encoder and the MP4 file. */
    private inner class Writer(
        out: File, width: Int, height: Int, fps: Int, bitrate: Int, private val allKeys: Boolean, private val audio: File?
    ) : AutoCloseable {
        private var width = width
        private var height = height
        private val encoder = MediaCodec.createEncoderByType("video/avc")
        private val input: Surface
        private val egl: Egl
        private val renderer: FrameRenderer
        private val texture: SurfaceTexture
        val surface: Surface
        private val thread = HandlerThread("video-frames").apply { start() }
        private val arrived = Semaphore(0)
        private val muxer: MediaMuxer
        private var started = false
        private var videoTrack = -1
        private var audioTrack = -1
        private val info = MediaCodec.BufferInfo()
        private val matrix = FloatArray(16)
        private val minGap = 1_000_000L / fps
        private var lastTime = -1L
        private var nextTime = 0L

        private var sourceWidth = width
        private var sourceHeight = height
        private var rotation = 0
        private var fill = true

        init {
            val codecInfo = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.firstOrNull { it.name == encoder.name }
            val caps = codecInfo?.getCapabilitiesForType("video/avc")?.videoCapabilities
            while (caps != null && !caps.isSizeSupported(this.width, this.height) && maxOf(this.width, this.height) > 320) {
                this.width = VideoEdit.align(this.width * 0.8f)
                this.height = VideoEdit.align(this.height * 0.8f)
            }
            val format = MediaFormat.createVideoFormat("video/avc", this.width, this.height)
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            format.setInteger(MediaFormat.KEY_BIT_RATE, caps?.bitrateRange?.clamp(bitrate) ?: bitrate)
            format.setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, if (allKeys) 0 else 1)
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            input = encoder.createInputSurface()
            encoder.start()
            egl = Egl(input, true)
            renderer = FrameRenderer()
            texture = SurfaceTexture(renderer.videoTexture)
            texture.setOnFrameAvailableListener({ arrived.release() }, Handler(thread.looper))
            surface = Surface(texture)
            muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        }

        /** [look] = null: a plain copy without colours and text. */
        fun style(srcWidth: Int, srcHeight: Int, turn: Int, crop: Boolean, look: VideoEdit?) {
            sourceWidth = srcWidth
            sourceHeight = srcHeight
            rotation = turn
            fill = crop
            renderer.setColor(look?.color ?: ColorParams())
            renderer.setText(look?.let { TextArt.draw(it.texts, width, height) })
        }

        /** false = too close to the frame before (speeding up gives more frames than needed). */
        fun wants(time: Long): Boolean = when {
            lastTime < 0 -> true
            // sped up: keep exactly [fps] pictures a second (4x must not make a 40 or 80 fps file)
            !allKeys && edit.speed > 1f -> time >= nextTime - minGap / 4
            else -> time - lastTime >= minGap * 3 / 4
        }

        fun draw(time: Long) {
            check(arrived.tryAcquire(3, TimeUnit.SECONDS)) { "The video decoder stopped responding" }
            texture.updateTexImage()
            texture.getTransformMatrix(matrix)
            renderer.draw(
                matrix, rotation, sourceWidth.toFloat() / sourceHeight, width.toFloat() / height, fill,
                sourceWidth, sourceHeight, 0, 0, width, height
            )
            if (allKeys) encoder.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
            egl.swap(time * 1000)
            lastTime = time
            nextTime = if (time >= nextTime + minGap) time + minGap else nextTime + minGap
            drain(false)
        }

        private fun drain(end: Boolean) {
            var waits = 0
            while (true) {
                val o = encoder.dequeueOutputBuffer(info, if (end) 10_000L else 0L)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    videoTrack = muxer.addTrack(encoder.outputFormat)
                    if (audio != null) {
                        val ex = MediaExtractor()
                        ex.setDataSource(audio.path)
                        audioTrack = muxer.addTrack(ex.getTrackFormat(0))
                        ex.release()
                    }
                    muxer.start()
                    started = true
                } else if (o >= 0) {
                    waits = 0
                    val data = encoder.getOutputBuffer(o)!!
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (info.size > 0 && started) muxer.writeSampleData(videoTrack, data, info)
                    encoder.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                } else if (o == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (!end) return
                    job.check()
                    check(++waits < 1000) { "The video encoder stopped responding" }
                }
            }
        }

        fun finish() {
            check(lastTime >= 0) { "No video frames in the selected part" }
            encoder.signalEndOfInputStream()
            drain(true)
            if (audio != null) {
                val ex = MediaExtractor()
                ex.setDataSource(audio.path)
                ex.selectTrack(0)
                val data = ByteBuffer.allocate(256 * 1024)
                val sample = MediaCodec.BufferInfo()
                while (true) {
                    job.check()
                    val size = ex.readSampleData(data, 0)
                    if (size < 0) break
                    sample.set(0, size, ex.sampleTime, MediaCodec.BUFFER_FLAG_KEY_FRAME)
                    muxer.writeSampleData(audioTrack, data, sample)
                    ex.advance()
                }
                ex.release()
            }
            muxer.stop()
        }

        override fun close() {
            runCatching { surface.release() }
            runCatching { texture.release() }
            runCatching { renderer.release() }
            runCatching { egl.release() }
            runCatching { encoder.stop() }
            runCatching { encoder.release() }
            runCatching { input.release() }
            runCatching { muxer.release() }
            thread.quitSafely()
        }
    }
}
