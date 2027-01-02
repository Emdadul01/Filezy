package com.filezy.app.video

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

/** Thumbnail strip with two handles for the cut, and the play position. */
class TrimBar(context: Context, private val accent: Int) : View(context) {
    var duration = 1L
    var start = 0L
    var end = 1L
    var position = 0L
        set(value) {
            field = value
            invalidate()
        }
    var removeMode = false
    val pictures = ArrayList<Bitmap>()
    var onRange: ((moved: Long) -> Unit)? = null
    var onSeek: ((Long) -> Unit)? = null

    private val density = resources.displayMetrics.density
    private val handle = 14f * density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var dragging = 0 // 1 start, 2 end, 3 play position

    private fun at(ms: Long) = handle + (width - 2 * handle) * (ms.toFloat() / duration)
    private fun time(px: Float) = ((px - handle) / (width - 2 * handle) * duration).toLong().coerceIn(0L, duration)

    override fun onDraw(canvas: Canvas) {
        val top = 3f * density
        val bottom = height - top
        if (pictures.isNotEmpty()) {
            val each = (width - 2 * handle) / pictures.size
            pictures.forEachIndexed { i, b ->
                val dst = RectF(handle + i * each, top, handle + (i + 1) * each, bottom)
                // centre crop
                val w = minOf(b.width.toFloat(), b.height * dst.width() / dst.height()).toInt().coerceAtLeast(1)
                val left = (b.width - w) / 2
                canvas.drawBitmap(b, Rect(left, 0, left + w, b.height), dst, paint)
            }
        }
        val a = at(start)
        val b = at(end)
        paint.style = Paint.Style.FILL
        if (removeMode) {
            paint.color = Color.argb(170, 150, 20, 20)
            canvas.drawRect(a, top, b, bottom, paint)
        } else {
            paint.color = Color.argb(170, 0, 0, 0)
            canvas.drawRect(handle, top, a, bottom, paint)
            canvas.drawRect(b, top, width - handle, bottom, paint)
        }
        paint.color = accent
        canvas.drawRect(a, 0f, b, top, paint)
        canvas.drawRect(a, bottom, b, height.toFloat(), paint)
        val round = 5f * density
        canvas.drawRoundRect(RectF(a - handle, 0f, a, height.toFloat()), round, round, paint)
        canvas.drawRoundRect(RectF(b, 0f, b + handle, height.toFloat()), round, round, paint)
        paint.color = Color.WHITE
        for (cx in floatArrayOf(a - handle / 2, b + handle / 2)) {
            canvas.drawRect(cx - density, height * 0.3f, cx + density, height * 0.7f, paint)
        }
        val p = at(position)
        canvas.drawRect(p - density, 0f, p + density, height.toFloat(), paint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        val px = event.x
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            parent?.requestDisallowInterceptTouchEvent(true)
            val toStart = abs(px - (at(start) - handle / 2))
            val toEnd = abs(px - (at(end) + handle / 2))
            dragging = when {
                minOf(toStart, toEnd) > 24f * density -> 3
                toStart <= toEnd -> 1
                else -> 2
            }
        }
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            dragging = 0
            return true
        }
        val gap = minOf(300L, duration)
        when (dragging) {
            1 -> {
                start = time(px + handle / 2).coerceIn(0L, maxOf(0L, end - gap))
                position = start
                onRange?.invoke(start)
            }
            2 -> {
                end = time(px - handle / 2).coerceIn(minOf(duration, start + gap), duration)
                position = end
                onRange?.invoke(end)
            }
            3 -> {
                position = time(px)
                onSeek?.invoke(position)
            }
        }
        return true
    }
}
