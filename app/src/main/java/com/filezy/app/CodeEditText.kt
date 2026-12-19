package com.filezy.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatEditText

/** EditText that draws line numbers in a gutter (only when word wrap is off). */
class CodeEditText @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) :
    AppCompatEditText(ctx, attrs) {

    var lineNumbers = true
        set(v) {
            field = v
            if (ready) updateGutter()
        }

    var wrap = false
        set(v) {
            field = v
            setHorizontallyScrolling(!v)
            if (ready) updateGutter()
        }

    private val density = resources.displayMetrics.density
    private val numPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.MONOSPACE
        textAlign = Paint.Align.RIGHT
        color = 0xFF8A8F98.toInt()
    }
    private val gutterPaint = Paint().apply { color = 0x22808080 }
    private var gutter = 0
    private val basePad = (8 * density).toInt()
    private var ready = false

    init {
        typeface = Typeface.MONOSPACE
        setHorizontallyScrolling(true)
        ready = true
        updateGutter()
    }

    override fun setTextSize(size: Float) {
        super.setTextSize(size)
        if (ready) updateGutter()
    }

    override fun onTextChanged(text: CharSequence?, start: Int, lengthBefore: Int, lengthAfter: Int) {
        super.onTextChanged(text, start, lengthBefore, lengthAfter)
        if (ready && lengthBefore != lengthAfter) updateGutter()
    }

    private fun updateGutter() {
        numPaint.textSize = textSize * 0.85f
        val want = if (lineNumbers && !wrap) {
            val digits = maxOf(2, lineCount.toString().length)
            (numPaint.measureText("0") * digits + 14 * density).toInt()
        } else {
            0
        }
        if (want != gutter) {
            gutter = want
            setPadding(gutter + basePad, paddingTop, paddingRight, paddingBottom)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val l = layout
        if (lineNumbers && !wrap && l != null && gutter > 0) {
            val top = scrollY
            val bottom = scrollY + height
            canvas.drawRect(scrollX.toFloat(), top.toFloat(), (scrollX + gutter).toFloat(), bottom.toFloat(), gutterPaint)
            val first = l.getLineForVertical(top)
            val last = l.getLineForVertical(bottom)
            val x = (scrollX + gutter - 6 * density)
            for (i in first..last) {
                val y = (l.getLineBaseline(i) + extendedPaddingTop).toFloat()
                canvas.drawText((i + 1).toString(), x, y, numPaint)
            }
        }
        super.onDraw(canvas)
    }
}
