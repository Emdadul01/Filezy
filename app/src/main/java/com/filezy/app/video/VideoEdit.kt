package com.filezy.app.video

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import com.filezy.app.photo.ColorParams
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class Ratio(val w: Int, val h: Int) { ORIGINAL(0, 0), WIDE(16, 9), TALL(9, 16), SQUARE(1, 1), PORTRAIT(4, 5), CLASSIC(4, 3) }

/** One piece of text on the video. [size] is a fraction of the shorter side, [x]/[y] are the centre (0..1). */
data class TextLayer(
    val text: String, val color: Int = Color.WHITE, val size: Float = 0.08f,
    val x: Float = 0.5f, val y: Float = 0.5f, val background: Boolean = false
)

/** Everything the video editor does to one video. */
data class VideoEdit(
    val startMs: Long, val endMs: Long,
    /** false = keep the selected part, true = cut it out and keep the rest. */
    val removeSelection: Boolean,
    val speed: Float, val volume: Int, val reverse: Boolean,
    val sound: File?, val soundVolume: Int, val soundLoop: Boolean,
    val texts: List<TextLayer>,
    val ratio: Ratio, val fill: Boolean,
    val color: ColorParams,
    val maxSide: Int = 1920
) {
    /** The kept parts of the source, in microseconds. */
    fun ranges(durationMs: Long): List<LongArray> {
        val list = if (removeSelection) listOf(longArrayOf(0, startMs), longArrayOf(endMs, durationMs))
        else listOf(longArrayOf(startMs, endMs))
        return list.filter { it[1] - it[0] >= 50 }.map { longArrayOf(it[0] * 1000, it[1] * 1000) }
    }

    /** Output picture size for a source that is shown as [srcW] x [srcH]. */
    fun canvas(srcW: Int, srcH: Int): Pair<Int, Int> {
        var w = srcW.toFloat()
        var h = srcH.toFloat()
        if (ratio != Ratio.ORIGINAL) {
            val r = ratio.w.toFloat() / ratio.h
            if ((w / h > r) == fill) w = h * r else h = w / r
        }
        val k = min(1f, min(maxSide / max(w, h), maxSide * 9f / 16f / min(w, h)))
        return align(w * k) to align(h * k)
    }

    companion object {
        fun align(v: Float): Int = max(16, v.roundToInt() / 8 * 8)
    }
}

class VideoInfo(val width: Int, val height: Int, val rotation: Int, val durationMs: Long, val fps: Int) {
    val shownWidth get() = if (rotation % 180 == 0) width else height
    val shownHeight get() = if (rotation % 180 == 0) height else width

    companion object {
        fun track(ex: MediaExtractor, type: String): Int? = (0 until ex.trackCount).firstOrNull {
            ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith(type) == true
        }

        fun read(path: String): VideoInfo {
            val mmr = MediaMetadataRetriever()
            val ex = MediaExtractor()
            try {
                mmr.setDataSource(path)
                fun number(key: Int) = mmr.extractMetadata(key)?.toLongOrNull() ?: 0L
                val w = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH).toInt()
                val h = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).toInt()
                val rotation = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION).toInt()
                val duration = number(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ex.setDataSource(path)
                val t = track(ex, "video/") ?: error("No video track")
                val fps = try {
                    ex.getTrackFormat(t).getInteger(MediaFormat.KEY_FRAME_RATE)
                } catch (e: Exception) {
                    30
                }
                require(w > 0 && h > 0 && duration > 0) { "Unsupported video" }
                return VideoInfo(w, h, rotation, duration, fps)
            } finally {
                mmr.release()
                ex.release()
            }
        }
    }
}

/** Draws the text layers on a clear picture; preview and export use the same code. */
object TextArt {
    fun draw(texts: List<TextLayer>, width: Int, height: Int): Bitmap? {
        if (texts.isEmpty()) return null
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.typeface = Typeface.DEFAULT_BOLD
        paint.textAlign = Paint.Align.CENTER
        for (t in texts) {
            paint.textSize = t.size * min(width, height)
            val lines = t.text.split('\n')
            val step = paint.textSize * 1.2f
            val cx = t.x * width
            var y = t.y * height - step * (lines.size - 1) / 2f + paint.textSize * 0.35f
            for (line in lines) {
                if (t.background) {
                    val half = paint.measureText(line) / 2f + paint.textSize * 0.3f
                    paint.style = Paint.Style.FILL
                    paint.color = if (t.color == Color.BLACK) Color.argb(200, 255, 255, 255) else Color.argb(170, 0, 0, 0)
                    canvas.drawRoundRect(
                        RectF(cx - half, y - paint.textSize, cx + half, y + paint.textSize * 0.35f),
                        paint.textSize * 0.2f, paint.textSize * 0.2f, paint
                    )
                } else {
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = paint.textSize * 0.1f
                    paint.color = if (t.color == Color.BLACK) Color.WHITE else Color.BLACK
                    canvas.drawText(line, cx, y, paint)
                }
                paint.style = Paint.Style.FILL
                paint.color = t.color
                canvas.drawText(line, cx, y, paint)
                y += step
            }
        }
        return out
    }
}
