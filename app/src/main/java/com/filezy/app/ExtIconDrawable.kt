package com.filezy.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat

/**
 * A file's icon: a solid rounded tile in the category color with the extension on it (like "ZIP").
 * The paint is shared (drawing happens on the UI thread only), so creating one per row costs almost nothing.
 */
class ExtIconDrawable(ext: String, private val color: Int, private val face: Typeface) : Drawable() {

    private val label = ext.uppercase().take(4)
    private var alphaValue = 255
    private var filter: ColorFilter? = null

    override fun draw(canvas: Canvas) {
        val b = bounds
        val side = minOf(b.width(), b.height()).toFloat()
        if (side <= 0f) return
        val l = b.exactCenterX() - side / 2f
        val t = b.exactCenterY() - side / 2f
        paint.color = color
        paint.alpha = alphaValue
        paint.colorFilter = filter
        val radius = side * 0.27f
        canvas.drawRoundRect(l, t, l + side, t + side, radius, radius, paint)
        if (label.isEmpty()) return
        paint.color = Color.WHITE
        paint.alpha = alphaValue
        paint.typeface = face
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = side * (if (label.length > 3) 0.23f else 0.27f)
        canvas.drawText(label, b.exactCenterX(), b.exactCenterY() + paint.textSize * 0.36f, paint)
    }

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

    companion object {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var mono: Typeface? = null

        fun of(ctx: Context, ext: String, category: Int): ExtIconDrawable {
            val face = mono ?: (ResourcesCompat.getFont(ctx, R.font.jbm_bold) ?: Typeface.DEFAULT_BOLD).also { mono = it }
            val color = when (category) {
                FileTypes.ARCHIVE -> R.color.fz_arc
                FileTypes.IMAGE -> R.color.fz_img
                FileTypes.VIDEO -> R.color.fz_vid
                FileTypes.AUDIO -> R.color.fz_aud
                FileTypes.APK -> R.color.fz_apk
                FileTypes.DOC -> R.color.fz_doc
                else -> R.color.fz_other
            }
            return ExtIconDrawable(ext, ContextCompat.getColor(ctx, color), face)
        }
    }
}

/** Draws [base] (a folder) with [badge] (an app icon) in its bottom right corner. */
class BadgedDrawable(private val base: Drawable, private val badge: Drawable?) : Drawable() {

    override fun draw(canvas: Canvas) {
        val b = bounds
        base.bounds = b
        base.draw(canvas)
        val icon = badge ?: return
        val s = (minOf(b.width(), b.height()) * 0.56f).toInt()
        icon.setBounds(b.right - s, b.bottom - s, b.right, b.bottom)
        icon.draw(canvas)
    }

    override fun setAlpha(alpha: Int) {
        base.alpha = alpha
        badge?.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        base.colorFilter = colorFilter
        badge?.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun getIntrinsicWidth(): Int = 96

    override fun getIntrinsicHeight(): Int = 96
}
