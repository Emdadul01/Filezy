package com.filezy.app

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.text.format.Formatter
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/**
 * The "Size: ..." line of the Information dialogs, with a small pill that changes the unit it is shown in.
 * The chosen unit is remembered. Every unit is offered for every size.
 */
class SizeInfo(private val context: Context, private val label: String) {

    private val prefs = Prefs(context)
    private val density = context.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    private val text = TextView(context).apply { setTextIsSelectable(true) }
    private val pill = TextView(context).apply {
        textSize = 12f
        setPadding(dp(10), dp(4), dp(10), dp(4))
        setOnClickListener { pick() }
    }

    /** Add this to the dialog. */
    val view: LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(text, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(pill, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { marginStart = dp(8) })
    }

    /** Null while the size is still being counted. */
    var bytes: Long? = null
        set(value) {
            field = value
            render()
        }

    init {
        // the pill follows the dialog's text colour, so it works in the light and the dark theme
        val ink = text.currentTextColor
        pill.setTextColor(ink)
        pill.background = GradientDrawable().apply {
            cornerRadius = dp(20).toFloat()
            setColor((ink and 0x00FFFFFF) or 0x14000000)
            setStroke(dp(1), (ink and 0x00FFFFFF) or 0x40000000)
        }
        render()
    }

    private fun unit() = prefs.sizeUnit.coerceIn(0, UNITS.size - 1)

    private fun format(n: Long, unit: Int): String = when (unit) {
        0 -> Formatter.formatFileSize(context, n) + " (" + n + " B)"
        1 -> "$n B"
        else -> scaled(n, unit - 1) + " " + UNITS[unit]
    }

    private fun render() {
        val n = bytes
        text.text = label + ": " + if (n == null) "..." else format(n, unit())
        pill.text = UNITS[unit()] + " \u25BE"
        pill.isEnabled = n != null
    }

    private fun pick() {
        val n = bytes ?: return
        val menu = PopupMenu(context, pill)
        for (i in UNITS.indices) {
            // each choice already shows what the size looks like in it
            val title = if (i == 0) "Auto  \u00B7  " + Formatter.formatFileSize(context, n) else UNITS[i] + "  \u00B7  " + format(n, i)
            menu.menu.add(0, i, i, title)
        }
        menu.setOnMenuItemClickListener {
            prefs.sizeUnit = it.itemId
            render()
            true
        }
        menu.show()
    }

    companion object {
        private val UNITS = arrayOf("Auto", "Bytes", "KB", "MB", "GB")

        /** [bytes] / 1000^[power] (the same decimal units Android uses); small values keep 3 significant digits. */
        fun scaled(bytes: Long, power: Int): String {
            val v = BigDecimal.valueOf(bytes).movePointLeft(3 * power)
            if (v.signum() == 0) return "0"
            val r = if (v >= BigDecimal.ONE) v.setScale(2, RoundingMode.HALF_UP) else v.round(MathContext(3, RoundingMode.HALF_UP))
            return r.stripTrailingZeros().toPlainString()
        }
    }
}
