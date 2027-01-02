package com.filezy.app.convert

import android.content.Context
import android.media.MediaScannerConnection
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFprobeKit
import com.arthenica.ffmpegkit.ReturnCode
import com.filezy.app.CancelledException
import com.filezy.app.Job
import com.filezy.app.R
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Runs the conversions with FFmpeg. Blocking: call it from a JobQueue task only. */
object Converter {

    /** Converts the files one by one and returns the new files. One bad file does not stop the others. */
    fun run(ctx: Context, job: Job, files: List<File>, format: OutFormat, quality: Quality, folder: File?): List<File> {
        val made = ArrayList<File>()
        val failed = ArrayList<String>()
        files.forEachIndexed { index, file ->
            job.check()
            val label = if (files.size > 1) "${index + 1}/${files.size}  ${file.name}" else file.name
            job.report(label, index * 100L, files.size * 100L)
            try {
                made += one(ctx, job, file, format, quality, folder ?: file.absoluteFile.parentFile!!) { percent ->
                    job.report(label, index * 100L + percent, files.size * 100L)
                }
            } catch (e: CancelledException) {
                throw e
            } catch (e: Throwable) {
                // Throwable: a phone without the FFmpeg library throws an Error, not an Exception
                failed += file.name + ": " + (e.message ?: e.javaClass.simpleName)
            }
        }
        if (made.isNotEmpty()) {
            MediaScannerConnection.scanFile(ctx, made.map { it.absolutePath }.toTypedArray(), null, null)
        }
        if (failed.isNotEmpty()) throw IOException(failed.joinToString("\n"))
        return made
    }

    private fun one(
        ctx: Context,
        job: Job,
        file: File,
        format: OutFormat,
        quality: Quality,
        folder: File,
        progress: (Long) -> Unit
    ): File {
        if (!file.isFile || !file.canRead()) throw IOException(ctx.getString(R.string.conv_cannot_read))
        val source = probe(ctx, file)
        if (format.video && source.videoCodec == null) throw IOException(ctx.getString(R.string.conv_no_video))
        if (!format.video && source.audioCodecs.isEmpty()) throw IOException(ctx.getString(R.string.conv_no_audio))

        // written under a temporary name first, so a stopped conversion never leaves a broken file behind
        val temp = File(folder, ".converting-" + System.currentTimeMillis() + "." + format.ext)
        var log = ""
        try {
            for (args in ConvertFormats.plan(file.absolutePath, temp.absolutePath, format, source, quality)) {
                job.check()
                temp.delete()
                val error = ffmpeg(job, args, source.durationMs, progress)
                if (error == null && temp.length() > 0) {
                    val target = freeName(folder, file.nameWithoutExtension, format.ext)
                    if (!temp.renameTo(target)) throw IOException(ctx.getString(R.string.conv_cannot_write))
                    return target
                }
                log = error ?: ""
            }
        } finally {
            temp.delete()
        }
        throw IOException(ctx.getString(R.string.conv_failed) + "\n" + log)
    }

    /** null = it worked, otherwise the last lines of FFmpeg's log. */
    private fun ffmpeg(job: Job, args: List<String>, durationMs: Long, progress: (Long) -> Unit): String? {
        val done = CountDownLatch(1)
        val session = FFmpegKit.executeWithArgumentsAsync(
            args.toTypedArray(),
            { done.countDown() },
            null,
            { stats ->
                if (durationMs > 0) progress((stats.time.toDouble() * 100 / durationMs).toLong().coerceIn(0L, 99L))
            }
        )
        while (!done.await(200, TimeUnit.MILLISECONDS)) {
            if (job.cancelled) FFmpegKit.cancel(session.sessionId)
        }
        if (job.cancelled) throw CancelledException()
        if (ReturnCode.isSuccess(session.returnCode)) return null
        return session.allLogsAsString.orEmpty().trim().lines().takeLast(4).joinToString("\n")
    }

    private fun probe(ctx: Context, file: File): Source {
        val info = FFprobeKit.getMediaInformation(file.absolutePath).mediaInformation
            ?: throw IOException(ctx.getString(R.string.conv_not_media))
        var video: String? = null
        var width = 0
        var height = 0
        var fps = 0.0
        var channels = 0
        val audio = ArrayList<String>()
        val subtitles = ArrayList<String>()
        for (s in info.streams) {
            val codec = s.codec ?: "unknown"
            when (s.type) {
                "video" -> {
                    // the cover picture of a song is a "video" stream too: skip it
                    val cover = s.allProperties?.optJSONObject("disposition")?.optInt("attached_pic") == 1
                    if (!cover && video == null) {
                        video = codec
                        width = s.width?.toInt() ?: 0
                        height = s.height?.toInt() ?: 0
                        fps = rate(s.averageFrameRate)
                    }
                }
                "audio" -> {
                    audio += codec
                    if (channels == 0) channels = s.allProperties?.optInt("channels") ?: 0
                }
                "subtitle" -> subtitles += codec
            }
        }
        val duration = ((info.duration?.toDoubleOrNull() ?: 0.0) * 1000).toLong()
        return Source(video, audio, subtitles, width, height, fps, channels, duration)
    }

    /** "30000/1001" -> 29.97 */
    private fun rate(text: String?): Double {
        val parts = text?.split('/') ?: return 0.0
        val top = parts[0].toDoubleOrNull() ?: return 0.0
        val bottom = parts.getOrNull(1)?.toDoubleOrNull() ?: 1.0
        return if (bottom > 0) top / bottom else 0.0
    }

    /** name.mp4, name (1).mp4, name (2).mp4 ... an existing file is never replaced. */
    private fun freeName(folder: File, base: String, ext: String): File {
        var file = File(folder, "$base.$ext")
        var n = 1
        while (file.exists()) file = File(folder, "$base (${n++}).$ext")
        return file
    }
}
