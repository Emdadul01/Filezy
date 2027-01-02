package com.filezy.app.video

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import com.filezy.app.Job
import java.io.File
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer
import java.nio.channels.FileChannel
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * The sound side of the editor. Everything is turned into 16 bit stereo PCM temp files (so long videos do not fill
 * the memory), then cut, reversed, sped up (pitch stays the same), mixed and saved as AAC.
 */
object AudioPipe {
    private const val RATE = 44100

    /** Writes the edited sound to [out] (.m4a). false = there is nothing to hear. */
    fun build(source: String, ranges: List<LongArray>, edit: VideoEdit, tmp: File, out: File, job: Job): Boolean {
        val inFrames = ranges.sumOf { (it[1] - it[0]) * RATE / 1_000_000 }
        val outFrames = (inFrames / edit.speed.toDouble()).toLong()
        val mainFile = File(tmp, "main.pcm")
        var hasMain = false
        if (edit.volume > 0) {
            mainFile.outputStream().use { hasMain = decode(source, ranges, true, it, job) }
        }
        val musicFile = File(tmp, "music.pcm")
        var hasMusic = false
        val sound = edit.sound
        if (sound != null && edit.soundVolume > 0) {
            val need = longArrayOf(0, outFrames * 1_000_000 / RATE)
            musicFile.outputStream().use { hasMusic = decode(sound.path, listOf(need), false, it, job) }
        }
        if (!hasMain && !hasMusic) return false

        val main = Stretcher(if (hasMain) map(mainFile) else null, edit.speed, edit.reverse)
        val music = if (hasMusic) map(musicFile) else null
        val musicFrames = (music?.limit() ?: 0) / 2
        val gain = edit.volume / 100f
        val musicGain = edit.soundVolume / 100f
        var at = 0L
        encode(out, outFrames, job) { chunk, frames ->
            for (i in 0 until frames) {
                main.advance()
                var m = -1
                if (music != null && musicFrames > 0) {
                    val p = if (edit.soundLoop) at % musicFrames else at
                    if (p < musicFrames) m = p.toInt()
                }
                for (ch in 0..1) {
                    var v = main.sample(ch) * gain
                    if (m >= 0) v += music!!.get(m * 2 + ch) * musicGain
                    chunk[i * 2 + ch] = v.toInt().coerceIn(-32768, 32767).toShort()
                }
                at++
            }
        }
        return true
    }

    private fun map(file: File): ShortBuffer? {
        if (file.length() < 4) return null
        return RandomAccessFile(file, "r").use {
            it.channel.map(FileChannel.MapMode.READ_ONLY, 0, file.length()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        }
    }

    /** false when the file has no audio track. With [pad] every range gets exactly its own length. */
    private fun decode(path: String, ranges: List<LongArray>, pad: Boolean, out: OutputStream, job: Job): Boolean {
        val probe = MediaExtractor()
        var found: Int? = null
        try {
            probe.setDataSource(path)
            found = VideoInfo.track(probe, "audio/")
        } finally {
            probe.release()
        }
        val track = found ?: return false
        for (range in ranges) decodeRange(path, track, range[0], range[1], pad, out, job)
        return true
    }

    private fun decodeRange(path: String, track: Int, from: Long, to: Long, pad: Boolean, out: OutputStream, job: Job) {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(path)
            ex.selectTrack(track)
            val format = ex.getTrackFormat(track)
            val dec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec = dec
            dec.configure(format, null, null, 0)
            dec.start()
            ex.seekTo(from, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var floats = false
            val want = (to - from) * RATE / 1_000_000
            var written = 0L
            val buffer = ByteBuffer.allocate(64 * 1024).order(ByteOrder.LITTLE_ENDIAN)
            fun emit(l: Int, r: Int) {
                if (written >= want) return
                buffer.putShort(l.toShort()).putShort(r.toShort())
                written++
                if (!buffer.hasRemaining()) {
                    out.write(buffer.array())
                    buffer.clear()
                }
            }
            // linear resampling that carries on from one decoded block to the next
            var pos = 0.0
            var lastL = 0
            var lastR = 0

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var first = true
            var idle = 0
            while (written < want) {
                job.check()
                if (!inputDone) {
                    val i = dec.dequeueInputBuffer(5000)
                    if (i >= 0) {
                        val size = ex.readSampleData(dec.getInputBuffer(i)!!, 0)
                        if (size < 0 || ex.sampleTime >= to) {
                            dec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            dec.queueInputBuffer(i, 0, size, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val o = dec.dequeueOutputBuffer(info, 5000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = dec.outputFormat
                    rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    floats = f.containsKey("pcm-encoding") && f.getInteger("pcm-encoding") == 4
                } else if (o >= 0) {
                    idle = 0
                    val data = dec.getOutputBuffer(o)!!
                    data.position(info.offset)
                    data.limit(info.offset + info.size)
                    data.order(ByteOrder.nativeOrder())
                    val floatData = if (floats) data.asFloatBuffer() else null
                    val shortData = if (floats) null else data.asShortBuffer()
                    val n = info.size / ((if (floats) 4 else 2) * channels)
                    val pts = info.presentationTimeUs
                    val skip = if (pts < from) ((from - pts) * rate / 1_000_000).toInt() else 0
                    if (n > skip) {
                        if (first && pad && pts > from) {
                            repeat(((pts - from) * RATE / 1_000_000).toInt()) { emit(0, 0) }
                        }
                        first = false
                        fun value(frame: Int, ch: Int): Int {
                            val k = (skip + frame) * channels + minOf(ch, channels - 1)
                            return if (floatData != null) (floatData.get(k) * 32767f).toInt().coerceIn(-32768, 32767)
                            else shortData!!.get(k).toInt()
                        }
                        val count = n - skip
                        val step = rate.toDouble() / RATE
                        while (pos <= count - 1) {
                            val i = floor(pos).toInt()
                            val f = pos - i
                            val next = minOf(i + 1, count - 1)
                            val l0 = if (i < 0) lastL else value(i, 0)
                            val r0 = if (i < 0) lastR else value(i, 1)
                            emit((l0 + (value(next, 0) - l0) * f).toInt(), (r0 + (value(next, 1) - r0) * f).toInt())
                            pos += step
                        }
                        pos -= count
                        lastL = value(count - 1, 0)
                        lastR = value(count - 1, 1)
                    }
                    dec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0 || pts >= to) break
                } else if (inputDone && ++idle > 600) {
                    break
                }
            }
            if (pad) while (written < want) emit(0, 0)
            out.write(buffer.array(), 0, buffer.position())
        } finally {
            runCatching { codec?.stop() }
            codec?.release()
            ex.release()
        }
    }

    /** Reads PCM forwards or backwards at [speed] with overlap-add, so voices keep their pitch. */
    private class Stretcher(private val src: ShortBuffer?, private val speed: Float, private val reverse: Boolean) {
        private val frames = (src?.limit() ?: 0) / 2
        private val hop = 882
        private val reach = 441
        private val out = ShortArray(hop * 2)
        private var used = hop - 1
        private var block = 0
        private var previous = 0

        private fun get(i: Int, ch: Int): Int {
            if (i < 0 || i >= frames) return 0
            val k = if (reverse) frames - 1 - i else i
            return src!!.get(k * 2 + ch).toInt()
        }

        fun advance() {
            if (++used >= hop) {
                fill()
                used = 0
            }
        }

        fun sample(ch: Int): Int = out[used * 2 + ch].toInt()

        private fun fill() {
            if (speed == 1f) {
                for (i in 0 until hop) for (ch in 0..1) out[i * 2 + ch] = get(block * hop + i, ch).toShort()
            } else {
                val ideal = (block.toLong() * hop * speed.toDouble()).toInt()
                val natural = if (block == 0) 0 else previous + hop
                var best = ideal
                if (block > 0) {
                    var bestScore = -Double.MAX_VALUE
                    var d = -reach
                    while (d <= reach) {
                        var sum = 0L
                        var norm = 1L
                        var i = 0
                        while (i < hop) {
                            val a = get(ideal + d + i, 0).toLong()
                            sum += a * get(natural + i, 0)
                            norm += a * a
                            i += 4
                        }
                        val score = sum / sqrt(norm.toDouble())
                        if (score > bestScore) {
                            bestScore = score
                            best = ideal + d
                        }
                        d += 3
                    }
                }
                for (i in 0 until hop) {
                    val w = i.toFloat() / hop
                    for (ch in 0..1) out[i * 2 + ch] = (get(natural + i, ch) * (1f - w) + get(best + i, ch) * w).toInt().toShort()
                }
                previous = best
            }
            block++
        }
    }

    private fun encode(out: File, total: Long, job: Job, next: (ShortArray, Int) -> Unit) {
        val format = MediaFormat.createAudioFormat("audio/mp4a-latm", RATE, 2)
        format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        format.setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
        format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        val codec = MediaCodec.createEncoderByType("audio/mp4a-latm")
        var muxer: MediaMuxer? = null
        var started = false
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            val mux = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = mux
            var track = -1
            val info = MediaCodec.BufferInfo()
            val chunk = ShortArray(2048)
            var done = 0L
            var inputDone = false
            while (true) {
                job.check()
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(5000)
                    if (i >= 0) {
                        val n = minOf(1024L, total - done).toInt()
                        val time = done * 1_000_000 / RATE
                        if (n <= 0) {
                            codec.queueInputBuffer(i, 0, 0, time, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            next(chunk, n)
                            val data = codec.getInputBuffer(i)!!
                            data.clear()
                            data.order(ByteOrder.nativeOrder()).asShortBuffer().put(chunk, 0, n * 2)
                            codec.queueInputBuffer(i, 0, n * 4, time, 0)
                            done += n
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 5000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    track = mux.addTrack(codec.outputFormat)
                    mux.start()
                    started = true
                } else if (o >= 0) {
                    val data = codec.getOutputBuffer(o)!!
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                    if (info.size > 0 && started) mux.writeSampleData(track, data, info)
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
            mux.stop()
        } finally {
            runCatching { codec.stop() }
            codec.release()
            runCatching { muxer?.release() }
        }
    }
}
