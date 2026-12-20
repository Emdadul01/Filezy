package com.filezy.app

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.graphics.ColorUtils
import androidx.core.widget.NestedScrollView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors

/**
 * The "An update is available" sheet: header, installed -> new, a count of what is new, then a timeline with one card per
 * CI build / release. Each entry has its own New / Fixes / Changes lists (only what changed in THAT build). Built in code,
 * so it follows the app's light / dark colours.
 */
object UpdateSheet {

    private const val NEW = "New"
    private const val FIXES = "Fixes"

    private val BLUE = Color.parseColor("#4C8DF6")
    private val AMBER = Color.parseColor("#F2A516")
    private val GREEN = Color.parseColor("#3FB950")
    private val VIOLET = Color.parseColor("#9B7BFF")

    private class Ui(val a: Activity) {
        private val density = a.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()
        val onSurface: Int = MaterialColors.getColor(a, com.google.android.material.R.attr.colorOnSurface, Color.BLACK)
        val primary: Int = MaterialColors.getColor(a, androidx.appcompat.R.attr.colorPrimary, Color.rgb(85, 69, 200))
        val tile: Int = MaterialColors.getColor(a, R.attr.fzTile, Color.argb(40, 128, 128, 128))
        val divider: Int = MaterialColors.getColor(a, R.attr.fzDivider, Color.argb(70, 128, 128, 128))
        val muted: Int = ColorUtils.setAlphaComponent(onSurface, 150)
    }

    private fun shape(color: Int, radius: Float): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = radius
        setColor(color)
    }

    private fun circle(color: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    private fun label(ui: Ui, s: CharSequence, sp: Float, color: Int, bold: Boolean = false): TextView =
        TextView(ui.a).apply {
            text = s
            textSize = sp
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }

    private fun pill(ui: Ui, s: String, fg: Int, bg: Int, sp: Float = 12f): TextView =
        label(ui, s, sp, fg, true).apply {
            gravity = Gravity.CENTER
            setPadding(ui.dp(10), ui.dp(4), ui.dp(10), ui.dp(4))
            background = shape(bg, ui.dp(50).toFloat())
        }

    private fun margins(l: Int, t: Int, r: Int, b: Int, w: Int = ViewGroup.LayoutParams.WRAP_CONTENT): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(w, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(l, t, r, b) }

    private fun kindColor(kind: String): Int = when (kind) {
        NEW -> BLUE
        FIXES -> AMBER
        else -> VIOLET
    }

    private fun kindIcon(kind: String): Int = when (kind) {
        NEW -> R.drawable.ic_up_new
        FIXES -> R.drawable.ic_up_fix
        else -> R.drawable.ic_up_change
    }

    /** "1 new", "2 fixes", "3 changes" */
    private fun countText(kind: String, n: Int): String = when (kind) {
        NEW -> "$n new"
        FIXES -> if (n == 1) "1 fix" else "$n fixes"
        else -> if (n == 1) "1 change" else "$n changes"
    }

    private fun totals(entries: List<Updater.Entry>): List<Pair<String, Int>> {
        val out = ArrayList<Pair<String, Int>>()
        for (k in listOf(NEW, FIXES, "Changes")) {
            val n = entries.sumOf { e -> e.groups.filter { it.first == k }.sumOf { it.second.size } }
            if (n > 0) out.add(Pair(k, n))
        }
        return out
    }

    fun show(a: Activity, u: Updater.Update, onDownload: () -> Unit) {
        val ui = Ui(a)
        val ci = u.channel == Updater.CHANNEL_CI
        val installedCode = Updater.installedCode(a)
        val installedName = Updater.installedName(a)

        // CI: the builds newer than the installed one, plus the installed build when the list still has it.
        // Release: the notes of the new release.
        val fresh: List<Updater.Entry> = if (ci) u.entries.filter { it.build > installedCode } else u.entries
        val current: Updater.Entry? = if (ci) u.entries.firstOrNull { it.build == installedCode } else null

        val dialog = BottomSheetDialog(a)
        val root = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL }

        // ---- header
        val header = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ui.dp(20), ui.dp(20), ui.dp(20), ui.dp(12))
        }
        header.addView(ImageView(a).apply {
            setImageResource(R.drawable.ic_launcher)
            layoutParams = LinearLayout.LayoutParams(ui.dp(48), ui.dp(48))
        })
        val titles = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = ui.dp(14) }
        }
        titles.addView(label(ui, "An update is available", 20f, ui.onSurface, true))
        val newVersion = u.version.ifEmpty { u.label }
        titles.addView(label(ui, "Filezy \u00B7 v" + newVersion + (if (ci) " \u00B7 CI build" else ""), 14f, ui.muted))
        header.addView(titles)
        root.addView(header)

        // ---- scrolling body
        val body = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(20), ui.dp(4), ui.dp(20), ui.dp(8))
        }
        val maxHeight = (a.resources.displayMetrics.heightPixels * 0.62f).toInt()
        val scroll = object : NestedScrollView(a) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(maxHeight, View.MeasureSpec.AT_MOST))
            }
        }
        scroll.addView(body)
        root.addView(scroll)

        // summary card: installed -> new
        val summary = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(16))
            background = shape(ui.tile, ui.dp(20).toFloat())
        }
        // CI builds of the same version differ only by the build number, so that is what the two chips show
        val sameVersion = installedName == newVersion
        val fromText = when {
            ci && sameVersion -> "build $installedCode"
            ci -> "v$installedName \u00B7 $installedCode"
            else -> "v$installedName"
        }
        val toText = when {
            ci && u.build > 0 && sameVersion -> "build ${u.build}"
            ci && u.build > 0 -> "v$newVersion \u00B7 ${u.build}"
            else -> "v$newVersion"
        }
        val chips = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        chips.addView(pill(ui, fromText, ui.onSurface, ColorUtils.setAlphaComponent(ui.onSurface, 30), 13f))
        chips.addView(label(ui, "\u2192", 18f, ui.muted).apply {
            layoutParams = margins(ui.dp(8), 0, ui.dp(8), 0)
        })
        chips.addView(pill(ui, toText, ui.primary, ColorUtils.setAlphaComponent(ui.primary, 60), 13f))
        summary.addView(chips)
        val headline = when {
            ci && fresh.size > 1 -> "${fresh.size} new builds"
            ci -> "1 new build"
            else -> "New release"
        }
        summary.addView(label(ui, headline, 18f, ui.onSurface, true).apply {
            layoutParams = margins(0, ui.dp(12), 0, 0)
        })
        val counts = totals(fresh)
        if (counts.isNotEmpty()) {
            val row = LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            for ((i, c) in counts.withIndex()) {
                row.addView(pill(ui, countText(c.first, c.second), kindColor(c.first), ColorUtils.setAlphaComponent(kindColor(c.first), 50), 13f).apply {
                    layoutParams = margins(if (i == 0) 0 else ui.dp(8), 0, 0, 0)
                })
            }
            row.layoutParams = margins(0, ui.dp(10), 0, 0)
            summary.addView(row)
        }
        body.addView(summary, margins(0, ui.dp(4), 0, ui.dp(16), ViewGroup.LayoutParams.MATCH_PARENT))

        // timeline
        if (fresh.isEmpty()) {
            body.addView(noEntries(ui, u))
        } else {
            val all = ArrayList<Pair<Updater.Entry, Boolean>>()
            for (e in fresh) all.add(Pair(e, false))
            if (current != null) all.add(Pair(current, true))
            for ((i, p) in all.withIndex()) {
                body.addView(entryView(ui, p.first, ci, p.second, i == all.size - 1, expanded = !p.second))
            }
        }

        // ---- buttons
        val buttons = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(ui.dp(20), ui.dp(8), ui.dp(20), ui.dp(20))
        }
        val github = MaterialButton(a, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "GitHub"
            setAllCaps(false)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                val page = u.page.ifEmpty { "https://github.com/" + Updater.REPO + "/releases" }
                try {
                    a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(page)))
                } catch (e: Exception) {
                    Toast.makeText(a, page, Toast.LENGTH_LONG).show()
                }
            }
        }
        val sizeText = if (u.size > 0) " (" + android.text.format.Formatter.formatShortFileSize(a, u.size) + ")" else ""
        val download = MaterialButton(a).apply {
            text = "Download$sizeText"
            setAllCaps(false)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.5f).apply { marginStart = ui.dp(10) }
            setOnClickListener {
                dialog.dismiss()
                onDownload()
            }
        }
        buttons.addView(github)
        buttons.addView(download)
        root.addView(buttons)

        dialog.setContentView(root)
        dialog.behavior.skipCollapsed = true
        dialog.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        dialog.show()
    }

    /** No structured list (an older release, or the list could not be read): show the plain text, or say there is none. */
    private fun noEntries(ui: Ui, u: Updater.Update): View {
        val plain = Updater.plainNotes(u.notes).let { if (it.length > 2500) it.take(2500) + "..." else it }
        val card = LinearLayout(ui.a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(14), ui.dp(14), ui.dp(14), ui.dp(14))
            background = shape(ui.tile, ui.dp(16).toFloat())
        }
        card.addView(label(ui, "What's new", 16f, ui.onSurface, true))
        card.addView(
            label(ui, plain.ifEmpty { "No change notes were published for this version." }, 15f, if (plain.isEmpty()) ui.muted else ui.onSurface).apply {
                layoutParams = margins(0, ui.dp(8), 0, 0)
            }
        )
        return card
    }

    private fun entryView(ui: Ui, e: Updater.Entry, ci: Boolean, installed: Boolean, last: Boolean, expanded: Boolean): View {
        val a = ui.a
        val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }

        // gutter: dot + line
        val dotColor = if (installed) GREEN else ui.primary
        val gutter = FrameLayout(a).apply { layoutParams = LinearLayout.LayoutParams(ui.dp(24), ViewGroup.LayoutParams.MATCH_PARENT) }
        if (!last) {
            gutter.addView(View(a).apply {
                setBackgroundColor(ui.divider)
                layoutParams = FrameLayout.LayoutParams(ui.dp(2), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER_HORIZONTAL).apply {
                    topMargin = ui.dp(14)
                }
            })
        }
        gutter.addView(View(a).apply {
            background = circle(dotColor)
            layoutParams = FrameLayout.LayoutParams(ui.dp(12), ui.dp(12), Gravity.CENTER_HORIZONTAL or Gravity.TOP).apply {
                topMargin = ui.dp(8)
            }
        })
        row.addView(gutter)

        val col = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, ui.dp(16))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        // title line
        val head = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ui.dp(6), 0, 0, 0)
            isClickable = true
        }
        val titleBox = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val titleRow = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = if (e.version.isNotEmpty()) "v" + e.version else if (ci) "CI build" else "Release"
        titleRow.addView(label(ui, title, 17f, ui.onSurface, true))
        val badge = when {
            installed -> pill(ui, "Installed", GREEN, ColorUtils.setAlphaComponent(GREEN, 50), 11f)
            ci -> pill(ui, "CI build", AMBER, ColorUtils.setAlphaComponent(AMBER, 50), 11f)
            else -> pill(ui, "Release", BLUE, ColorUtils.setAlphaComponent(BLUE, 50), 11f)
        }
        badge.layoutParams = margins(ui.dp(8), 0, 0, 0)
        titleRow.addView(badge)
        titleBox.addView(titleRow)

        val sub = ArrayList<String>()
        if (e.build > 0) sub.add("build " + e.build)
        val ago = GitHubRepoPicker.agoMs(e.timeMs)
        if (ago.isNotEmpty()) sub.add(ago)
        for (c in totals(listOf(e))) sub.add(countText(c.first, c.second))
        if (sub.isNotEmpty()) {
            titleBox.addView(label(ui, sub.joinToString("  \u00B7  "), 13f, ui.muted).apply {
                layoutParams = margins(0, ui.dp(2), 0, 0)
            })
        }
        head.addView(titleBox)
        val chevron = label(ui, if (expanded) "\u25B4" else "\u25BE", 18f, ui.muted).apply {
            setPadding(ui.dp(12), ui.dp(8), ui.dp(4), ui.dp(8))
        }
        head.addView(chevron)
        col.addView(head)

        // details
        val details = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(6), 0, 0, 0)
            visibility = if (expanded) View.VISIBLE else View.GONE
        }
        if (e.intro.isNotEmpty()) {
            details.addView(label(ui, e.intro, 15f, ui.onSurface).apply {
                layoutParams = margins(0, ui.dp(10), 0, 0)
            })
        }
        if (e.groups.isEmpty() && e.intro.isEmpty()) {
            details.addView(label(ui, "No change notes for this one.", 14f, ui.muted).apply {
                layoutParams = margins(0, ui.dp(10), 0, 0)
            })
        }
        for (g in e.groups) details.addView(groupCard(ui, g.first, g.second))
        col.addView(details)

        head.setOnClickListener {
            val show = details.visibility != View.VISIBLE
            details.visibility = if (show) View.VISIBLE else View.GONE
            chevron.text = if (show) "\u25B4" else "\u25BE"
        }
        row.addView(col)
        return row
    }

    private fun groupCard(ui: Ui, kind: String, items: List<String>): View {
        val a = ui.a
        val color = kindColor(kind)
        val card = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(12))
            background = shape(ui.tile, ui.dp(16).toFloat())
            layoutParams = margins(0, ui.dp(10), 0, 0, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        val head = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val tile = FrameLayout(a).apply {
            background = shape(ColorUtils.setAlphaComponent(color, 60), ui.dp(10).toFloat())
            layoutParams = LinearLayout.LayoutParams(ui.dp(34), ui.dp(34))
        }
        tile.addView(ImageView(a).apply {
            setImageResource(kindIcon(kind))
            setColorFilter(color)
            layoutParams = FrameLayout.LayoutParams(ui.dp(20), ui.dp(20), Gravity.CENTER)
        })
        head.addView(tile)
        head.addView(label(ui, kind, 16f, ui.onSurface, true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = ui.dp(12) }
        })
        head.addView(pill(ui, items.size.toString(), ui.onSurface, ColorUtils.setAlphaComponent(ui.onSurface, 30), 12f))
        card.addView(head)

        for (item in items) {
            val line = LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = margins(0, ui.dp(10), 0, 0, ViewGroup.LayoutParams.MATCH_PARENT)
            }
            line.addView(View(a).apply {
                background = circle(color)
                layoutParams = LinearLayout.LayoutParams(ui.dp(7), ui.dp(7)).apply {
                    topMargin = ui.dp(8)
                    marginEnd = ui.dp(10)
                }
            })
            line.addView(label(ui, item, 15f, ui.onSurface).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            card.addView(line)
        }
        return card
    }
}
