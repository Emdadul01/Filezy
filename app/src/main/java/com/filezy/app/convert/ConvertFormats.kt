package com.filezy.app.convert

/** A format the converter can write. */
class OutFormat(val ext: String, val label: String, val video: Boolean)

enum class Quality { ORIGINAL, HIGH, MEDIUM, SMALL }

/** What is inside the source file (read with FFprobe). */
class Source(
    val videoCodec: String?,
    val audioCodecs: List<String>,
    val subtitleCodecs: List<String>,
    val width: Int,
    val height: Int,
    val fps: Double,
    val channels: Int,
    val durationMs: Long
)

/**
 * Builds the FFmpeg commands. No Android code here.
 *
 * [plan] gives a list of attempts, best first: a straight copy (instant, nothing is lost) when the new container can
 * hold the old streams, then a real re-encode, then simpler encoders for phones where the first one does not work.
 */
object ConvertFormats {

    val VIDEO = listOf(
        "mp4" to "MP4", "mkv" to "MKV", "mov" to "MOV", "webm" to "WEBM",
        "avi" to "AVI", "3gp" to "3GP", "flv" to "FLV", "wmv" to "WMV",
        "mpg" to "MPG", "ts" to "TS", "m4v" to "M4V", "ogv" to "OGV",
        "gif" to "GIF"
    ).map { OutFormat(it.first, it.second, true) }

    val AUDIO = listOf(
        "mp3" to "MP3", "m4a" to "M4A", "aac" to "AAC", "wav" to "WAV",
        "flac" to "FLAC", "ogg" to "OGG", "opus" to "OPUS", "wma" to "WMA",
        "amr" to "AMR", "ac3" to "AC3", "aiff" to "AIFF", "mp2" to "MP2"
    ).map { OutFormat(it.first, it.second, false) }

    /** Only used to hide the video buttons when every chosen file is a sound. */
    val AUDIO_ONLY_EXT = AUDIO.map { it.ext }.toSet() + setOf("mka", "oga", "m4b", "mid", "ape", "awb", "caf")

    fun plan(input: String, output: String, format: OutFormat, src: Source, quality: Quality): List<List<String>> {
        if (!format.video) {
            require(src.audioCodecs.isNotEmpty()) { "no audio" }
        } else {
            require(src.videoCodec != null) { "no video" }
        }
        val head = listOf("-hide_banner", "-y", "-i", input)
        val tail = ArrayList<String>()
        tail += listOf("-map_metadata", "0")
        if (format.ext in listOf("mp4", "m4v", "mov", "m4a", "3gp")) tail += listOf("-movflags", "+faststart")
        when (format.ext) {
            "mpg" -> tail += listOf("-f", "vob")
            "aac" -> tail += listOf("-f", "adts")
        }
        tail += output

        val bodies = ArrayList<List<String>>()
        if (quality == Quality.ORIGINAL) copyBody(format, src)?.let { bodies += it }
        if (format.video) bodies += videoBodies(format.ext, src, quality) else bodies += audioBody(format.ext, src, quality)
        return bodies.map { head + it + tail }
    }

    // ------------------------------------------------------------------ copy without re-encoding

    private fun copyBody(format: OutFormat, src: Source): List<String>? {
        val a = src.audioCodecs
        if (!format.video) {
            val ok = when (format.ext) {
                "mp3" -> a.first() == "mp3"
                "m4a" -> a.first() == "aac" || a.first() == "alac"
                "aac" -> a.first() == "aac"
                "ogg" -> a.first() == "vorbis" || a.first() == "opus"
                "opus" -> a.first() == "opus"
                "flac" -> a.first() == "flac"
                "ac3" -> a.first() == "ac3"
                "wav" -> a.first() == "pcm_s16le"
                else -> false
            }
            return if (ok) listOf("-vn", "-sn", "-map", "0:a:0", "-c:a", "copy") else null
        }
        val v = src.videoCodec ?: return null
        val videoOk: Set<String>
        val audioOk: Set<String>
        when (format.ext) {
            "mp4", "m4v", "mov" -> {
                videoOk = setOf("h264", "hevc", "mpeg4")
                audioOk = setOf("aac", "mp3", "ac3")
            }
            "mkv" -> {
                videoOk = setOf("h264", "hevc", "mpeg4", "vp8", "vp9", "av1", "mpeg2video", "theora")
                audioOk = setOf("aac", "mp3", "ac3", "eac3", "opus", "vorbis", "flac", "dts")
            }
            "webm" -> {
                videoOk = setOf("vp8", "vp9", "av1")
                audioOk = setOf("opus", "vorbis")
            }
            "ts" -> {
                videoOk = setOf("h264", "hevc", "mpeg2video")
                audioOk = setOf("aac", "mp3", "ac3", "mp2")
            }
            "3gp" -> {
                videoOk = setOf("h264", "mpeg4", "h263")
                audioOk = setOf("aac", "amr_nb")
            }
            "flv" -> {
                videoOk = setOf("h264")
                audioOk = setOf("aac")
            }
            else -> return null
        }
        if (v !in videoOk) return null
        val args = ArrayList<String>()
        args += listOf("-map", "0:V:0", "-map", audioMap(format.ext), "-c:v", "copy")
        if (a.all { it in audioOk }) {
            args += listOf("-c:a", "copy")
        } else {
            // the picture fits as it is, so only the sound is converted (much faster than doing both)
            args += listOf("-c:a", if (format.ext == "webm") "libopus" else "aac", "-b:a", "192k")
            if (src.channels > 2) args += listOf("-ac", "2")
        }
        if (format.ext == "mkv") args += subtitles(src)
        if (v == "hevc" && format.ext in listOf("mp4", "m4v", "mov")) args += listOf("-tag:v", "hvc1")
        return args
    }

    /** MP4 style files and MKV keep every sound track (dual audio anime stays dual audio). */
    private fun audioMap(ext: String) = if (ext in listOf("mp4", "m4v", "mov", "mkv")) "0:a?" else "0:a:0?"

    private fun subtitles(src: Source): List<String> {
        val s = src.subtitleCodecs
        if (s.isEmpty()) return emptyList()
        val keep = setOf("subrip", "ass", "ssa", "hdmv_pgs_subtitle", "dvd_subtitle", "webvtt")
        return when {
            s.all { it in keep } -> listOf("-map", "0:s?", "-c:s", "copy")
            s.all { it == "mov_text" } -> listOf("-map", "0:s?", "-c:s", "srt")
            else -> emptyList()
        }
    }

    // ------------------------------------------------------------------ video

    private fun videoBitrate(src: Source, quality: Quality): String {
        var w = if (src.width > 0) src.width else 1280
        var h = if (src.height > 0) src.height else 720
        val short = minOf(w, h)
        if (quality == Quality.SMALL && short > 480) {
            w = w * 480 / short
            h = h * 480 / short
        }
        val fps = if (src.fps in 1.0..60.0) src.fps else 30.0
        val perPixel = when (quality) {
            Quality.ORIGINAL, Quality.HIGH -> 0.13
            Quality.MEDIUM -> 0.08
            Quality.SMALL -> 0.06
        }
        val bits = (w.toDouble() * h * fps * perPixel).toLong().coerceIn(200_000L, 25_000_000L)
        return (bits / 1000).toString() + "k"
    }

    /** Encoders want even sizes. SMALL also brings the short side down to 480. */
    private fun scale(quality: Quality): String =
        if (quality == Quality.SMALL) {
            "scale='if(gt(iw,ih),-2,trunc(min(480,iw)/2)*2)':'if(gt(iw,ih),trunc(min(480,ih)/2)*2,-2)'"
        } else {
            "scale=trunc(iw/2)*2:trunc(ih/2)*2"
        }

    private fun videoBodies(ext: String, src: Source, quality: Quality): List<List<String>> {
        if (ext == "gif") {
            val side = when (quality) {
                Quality.ORIGINAL, Quality.HIGH -> 480
                Quality.MEDIUM -> 360
                Quality.SMALL -> 240
            }
            return listOf(
                listOf(
                    "-an", "-sn", "-filter_complex",
                    "[0:V:0]fps=12,scale='min($side,iw)':-1:flags=lanczos,split[a][b];[a]palettegen[p];[b][p]paletteuse",
                    "-loop", "0"
                )
            )
        }
        val rate = videoBitrate(src, quality)
        val audioRate = when (quality) {
            Quality.ORIGINAL, Quality.HIGH -> "192k"
            Quality.MEDIUM -> "128k"
            Quality.SMALL -> "96k"
        }
        val stereo = if (src.channels > 2) listOf("-ac", "2") else emptyList()
        fun audio(codec: String, vararg extra: String): List<String> =
            listOf("-c:a", codec) +
                (if (codec == "libvorbis") listOf("-q:a", vorbisQuality(quality)) else listOf("-b:a", audioRate)) +
                stereo + extra

        fun body(video: List<String>, audioArgs: List<String>): List<String> =
            listOf("-map", "0:V:0", "-map", audioMap(ext), "-vf", scale(quality)) +
                video + audioArgs +
                (if (ext == "mkv") subtitles(src) else listOf("-sn"))

        val h264 = listOf("h264_mediacodec", "libopenh264").map {
            listOf("-c:v", it, "-b:v", rate, "-pix_fmt", "yuv420p")
        }
        val mpeg4 = listOf("-c:v", "mpeg4", "-b:v", rate, "-pix_fmt", "yuv420p")

        return when (ext) {
            "webm" -> listOf(
                body(
                    listOf("-c:v", "libvpx", "-b:v", rate, "-deadline", "realtime", "-cpu-used", "5", "-pix_fmt", "yuv420p"),
                    audio("libopus")
                )
            )
            "avi" -> listOf(body(mpeg4 + listOf("-vtag", "XVID"), audio("libmp3lame")))
            "3gp" -> listOf(body(mpeg4, audio("aac")))
            "wmv" -> listOf(body(listOf("-c:v", "wmv2", "-b:v", rate, "-pix_fmt", "yuv420p"), audio("wmav2")))
            "mpg" -> {
                // MPEG-2 only knows a few frame rates, so always write 30
                val video = listOf("-c:v", "mpeg2video", "-b:v", rate, "-r", "30", "-pix_fmt", "yuv420p")
                listOf(body(video, audio("mp2", "-ar", "48000")))
            }
            "ogv" -> {
                val q = when (quality) {
                    Quality.ORIGINAL, Quality.HIGH -> "7"
                    Quality.MEDIUM -> "5"
                    Quality.SMALL -> "4"
                }
                listOf(body(listOf("-c:v", "libtheora", "-q:v", q, "-pix_fmt", "yuv420p"), audio("libvorbis")))
            }
            "flv" -> {
                val sound = audio("aac", "-ar", "44100")
                h264.map { body(it, sound) } + listOf(body(listOf("-c:v", "flv", "-b:v", rate), sound))
            }
            else -> (h264 + listOf(mpeg4)).map { body(it, audio("aac")) }
        }
    }

    // ------------------------------------------------------------------ sound only

    /** Vorbis gets a quality level: a fixed high bitrate makes it refuse mono or low sample rate sound. */
    private fun vorbisQuality(quality: Quality) = when (quality) {
        Quality.ORIGINAL -> "7"
        Quality.HIGH -> "6"
        Quality.MEDIUM -> "4"
        Quality.SMALL -> "2"
    }

    private fun audioBody(ext: String, src: Source, quality: Quality): List<String> {
        val rate = when (quality) {
            Quality.ORIGINAL -> "320k"
            Quality.HIGH -> "256k"
            Quality.MEDIUM -> "160k"
            Quality.SMALL -> "96k"
        }
        val stereo = if (src.channels > 2) listOf("-ac", "2") else emptyList()
        val codec = when (ext) {
            "mp3" -> listOf("-c:a", "libmp3lame", "-b:a", rate) + stereo
            "m4a", "aac" -> listOf("-c:a", "aac", "-b:a", rate)
            "wav" -> listOf("-c:a", "pcm_s16le")
            "flac" -> listOf("-c:a", "flac")
            "ogg" -> listOf("-c:a", "libvorbis", "-q:a", vorbisQuality(quality)) + stereo
            "opus" -> listOf("-c:a", "libopus", "-b:a", if (quality == Quality.ORIGINAL) "192k" else rate) + stereo
            "wma" -> listOf("-c:a", "wmav2", "-b:a", rate) + stereo
            // AMR is the old phone call format: 8000 Hz, mono, always small
            "amr" -> listOf("-c:a", "libopencore_amrnb", "-ar", "8000", "-ac", "1", "-b:a", "12.2k")
            "ac3" -> listOf("-c:a", "ac3", "-b:a", rate)
            "aiff" -> listOf("-c:a", "pcm_s16be")
            "mp2" -> listOf("-c:a", "mp2", "-b:a", rate, "-ar", "48000") + stereo
            else -> error("unknown format $ext")
        }
        return listOf("-vn", "-sn", "-map", "0:a:0") + codec
    }
}
