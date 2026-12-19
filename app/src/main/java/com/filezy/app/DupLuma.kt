package com.filezy.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import java.io.File

/** Reads a photo as a tiny grayscale picture (at most 64 pixels on the long side) for [PerceptualHash]. */
object DupLuma {

    fun load(f: File): Luma? {
        val bounds = BitmapFactory.Options()
        bounds.inJustDecodeBounds = true
        BitmapFactory.decodeFile(f.path, bounds)
        if (bounds.outWidth < DupScanner.MIN_PHOTO_SIDE || bounds.outHeight < DupScanner.MIN_PHOTO_SIDE) return null
        val bmp: Bitmap = BitmapUtil.decodeScaled(f.path, 64) ?: return null
        try {
            val w = bmp.width
            val h = bmp.height
            val px = IntArray(w * h)
            bmp.getPixels(px, 0, w, 0, 0, w, h)
            val out = IntArray(w * h)
            for (i in px.indices) {
                val p = px[i]
                val a = Color.alpha(p)
                var r = Color.red(p)
                var g = Color.green(p)
                var b = Color.blue(p)
                if (a < 255) {
                    // transparent pixels count as white
                    r = (r * a + 255 * (255 - a)) / 255
                    g = (g * a + 255 * (255 - a)) / 255
                    b = (b * a + 255 * (255 - a)) / 255
                }
                out[i] = (r * 299 + g * 587 + b * 114) / 1000
            }
            return Luma(w, h, out)
        } finally {
            bmp.recycle()
        }
    }
}
