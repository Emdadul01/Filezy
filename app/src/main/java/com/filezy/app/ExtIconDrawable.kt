package com.filezy.app

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable

/**
 * A document icon in the category color with the file extension written on it (like "ZIP").
 * Paints and paths are shared (drawing happens on the UI thread only), so creating one per row costs almost nothing.
 */
class ExtIconDrawable(ext: String, private val baseColor: Int, private val tile: Boolean = false) : Drawable() {

    private val label = ext.uppercase().take(4)
    private var alphaValue = 255

    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        if (w <= 0f || h <= 0f) return
        if (tile) {
            drawTile(canvas, b.left + w * 0.10f, b.top + h * 0.10f, b.right - w * 0.10f, b.bottom - h * 0.10f)
            return
        }
        val l = b.left + w * 0.16f
        val r = b.right - w * 0.16f
        val t = b.top + h * 0.06f
        val bt = b.bottom - h * 0.06f
        val c = w * 0.26f
        body.color = baseColor
        body.alpha = alphaValue * Color.alpha(baseColor) / 255
        body.colorFilter = filter
        path.reset()
        path.moveTo(l, t)
        path.lineTo(r - c, t)
        path.lineTo(r, t + c)
        path.lineTo(r, bt)
        path.lineTo(l, bt)
        path.close()
        canvas.drawPath(path, body)
        foldPath.reset()
        foldPath.moveTo(r - c, t)
        foldPath.lineTo(r - c, t + c)
        foldPath.lineTo(r, t + c)
        foldPath.close()
        fold.alpha = 90 * alphaValue / 255
        canvas.drawPath(foldPath, fold)
        if (label.isNotEmpty()) {
            textPaint.alpha = alphaValue
            textPaint.colorFilter = filter
            textPaint.textSize = (r - l) * (if (label.length > 3) 0.30f else 0.36f)
            canvas.drawText(label, (l + r) / 2f, bt - h * 0.13f, textPaint)
        }
    }

    /** The "Bold" style: a rounded colored tile with the extension in the middle. */
    private fun drawTile(canvas: Canvas, l: Float, t: Float, r: Float, bt: Float) {
        body.color = baseColor
        body.alpha = alphaValue * Color.alpha(baseColor) / 255
        body.colorFilter = filter
        val radius = (r - l) * 0.28f
        canvas.drawRoundRect(l, t, r, bt, radius, radius, body)
        if (label.isNotEmpty()) {
            textPaint.alpha = alphaValue
            textPaint.colorFilter = filter
            textPaint.textSize = (r - l) * (if (label.length > 3) 0.30f else 0.38f)
            canvas.drawText(label, (l + r) / 2f, (t + bt) / 2f + textPaint.textSize * 0.35f, textPaint)
        }
    }

    private var filter: ColorFilter? = null

    override fun setAlpha(alpha: Int) {
        alphaValue = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        filter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun getIntrinsicWidth(): Int = 96

    override fun getIntrinsicHeight(): Int = 96

    private companion object {
        val body = Paint(Paint.ANTI_ALIAS_FLAG)
        val fold = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(255, 255, 255, 255) }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        val path = Path()
        val foldPath = Path()
    }
}
