package com.filezy.app.photo

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.exifinterface.media.ExifInterface
import com.filezy.app.BitmapUtil
import com.filezy.app.SafeWrite
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** Opening and saving pictures for the editor. */
object PhotoIO {

    /** Formats that can be written back over the original without losing what kind of file it is. */
    private val JPEG = setOf("jpg", "jpeg")

    /** The largest picture that is safe to edit with this app's memory. */
    fun maxPixels(): Int = (Runtime.getRuntime().maxMemory() / 20L).coerceIn(4_000_000L, 24_000_000L).toInt()

    class Loaded(val bitmap: Bitmap, val reduced: Boolean)

    /** Decodes upright (EXIF), smaller only when the longest side is over [maxSide] or the area over [maxPixels]. */
    fun load(path: String, maxSide: Int, maxPixels: Int): Loaded? {
        val bounds = BitmapFactory.Options()
        bounds.inJustDecodeBounds = true
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > maxSide || bounds.outHeight / sample > maxSide ||
            (bounds.outWidth / sample).toLong() * (bounds.outHeight / sample) > maxPixels
        ) sample *= 2
        val opts = BitmapFactory.Options()
        opts.inSampleSize = sample
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888
        val bmp = BitmapFactory.decodeFile(path, opts) ?: return null
        return Loaded(BitmapUtil.upright(bmp, path), sample > 1)
    }

    /** The small copy the editor works on: the longest side is [side] pixels, or less for a small picture. */
    fun preview(path: String, side: Int): Bitmap? {
        // decoded with up to twice the size first, then scaled: sharper than the power of two steps alone
        val big = load(path, side * 2, side * side * 3)?.bitmap ?: return null
        val longest = maxOf(big.width, big.height)
        if (longest <= side) return big
        val k = side.toFloat() / longest
        return Bitmap.createScaledBitmap(big, maxOf(1, (big.width * k).toInt()), maxOf(1, (big.height * k).toInt()), true)
    }

    fun isJpeg(file: File) = file.extension.lowercase() in JPEG

    /** "Replace original" is offered only when the new file can be the same kind as the old one. */
    fun canReplace(file: File, png: Boolean): Boolean =
        file.canWrite() && if (png) file.extension.lowercase() == "png" else isJpeg(file)

    /** A free "name_edited.ext" next to the original. */
    fun copyTarget(source: File, png: Boolean): File {
        val ext = if (png) "png" else "jpg"
        val stem = source.nameWithoutExtension.take(80) + "_edited"
        var f = File(source.parentFile, "$stem.$ext")
        var n = 2
        while (f.exists()) f = File(source.parentFile, "$stem (${n++}).$ext")
        return f
    }

    /** Writes [bitmap] to [target] through [cacheDir]; a JPEG keeps the camera details of [source]. */
    fun save(bitmap: Bitmap, source: File, target: File, png: Boolean, quality: Int, cacheDir: File) {
        val tmp = File.createTempFile("fz-photo", if (png) ".png" else ".jpg", cacheDir)
        try {
            FileOutputStream(tmp).use {
                val flat = if (!png && bitmap.hasAlpha()) onWhite(bitmap) else bitmap
                val format = if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
                if (!flat.compress(format, quality, it)) throw IOException("Could not encode the picture")
                if (flat !== bitmap) flat.recycle()
            }
            if (!png && isJpeg(source)) copyExif(source, tmp, bitmap.width, bitmap.height)
            SafeWrite.replace(target) { out -> tmp.inputStream().use { it.copyTo(out) } }
        } finally {
            tmp.delete()
        }
    }

    /** JPEG has no transparency: empty areas become white instead of black. */
    private fun onWhite(src: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(src, 0f, 0f, Paint())
        return out
    }

    private fun copyExif(from: File, to: File, width: Int, height: Int) {
        val tags = arrayOf(
            ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME_DIGITIZED,
            ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL, ExifInterface.TAG_F_NUMBER,
            ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
            ExifInterface.TAG_FOCAL_LENGTH, ExifInterface.TAG_FLASH, ExifInterface.TAG_WHITE_BALANCE,
            ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF, ExifInterface.TAG_GPS_LONGITUDE,
            ExifInterface.TAG_GPS_LONGITUDE_REF, ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_ALTITUDE_REF,
            ExifInterface.TAG_GPS_DATESTAMP, ExifInterface.TAG_GPS_TIMESTAMP
        )
        try {
            val old = ExifInterface(from.path)
            val new = ExifInterface(to.path)
            for (tag in tags) old.getAttribute(tag)?.let { new.setAttribute(tag, it) }
            // the pixels are already upright and may have a new size
            new.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            new.setAttribute(ExifInterface.TAG_PIXEL_X_DIMENSION, width.toString())
            new.setAttribute(ExifInterface.TAG_PIXEL_Y_DIMENSION, height.toString())
            new.saveAttributes()
        } catch (e: Exception) {
            // the picture itself is fine without the details
        }
    }
}
