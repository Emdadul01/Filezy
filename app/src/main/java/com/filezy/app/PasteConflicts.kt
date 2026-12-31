package com.filezy.app

import android.app.Activity
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.text.DateFormat
import java.util.Date
import kotlin.concurrent.thread

/**
 * "File already exists" handling for copy / move (paste), ZArchiver style:
 * a dialog with Cancel / Rename / Skip / Replace and "Apply to all files".
 *
 * It runs BEFORE the copy job is queued (nothing blocks the worker thread, and it does not matter
 * if the screen is gone while the job runs). The answers are handed to the job as a map
 * `source path -> REPLACE / RENAME / SKIP`. Items that are not in the map had no clash.
 */
object PasteConflicts {

    const val REPLACE = 0
    const val RENAME = 1
    const val SKIP = 2

    private class Info(val isDir: Boolean, val size: Long, val modified: Long, val count: Int)

    private class Clash(val entry: FileEntry, val src: Info, val dst: Info)

    /**
     * Must be called on the main thread. [onDone] is called on the main thread with the answers,
     * or with null if the user cancelled (then nothing must be copied).
     */
    fun resolve(
        activity: Activity,
        prefs: Prefs,
        items: List<FileEntry>,
        dest: File,
        cut: Boolean,
        viaRoot: Boolean,
        onDone: (Map<String, Int>?) -> Unit
    ) {
        // setting off: old behaviour, the job adds " (1)" to the name
        if (!prefs.overwriteConfirm) {
            onDone(emptyMap())
            return
        }
        thread {
            val clashes = ArrayList<Clash>()
            for (e in items) {
                try {
                    if (cut && e.file.parentFile == dest) continue
                    if (e.isDir && FileOps.isInside(dest, e.file)) continue
                    val target = File(dest, e.name)
                    val exists = if (viaRoot) RootShell.exists(target.path) else target.exists()
                    if (!exists) continue
                    // pasting a copy into its own folder: never replace the file with itself
                    val same = if (viaRoot) e.file.path == target.path || RootShell.sameFile(e.file.path, target.path)
                        else sameFile(e.file, target)
                    if (same) continue
                    // an item that is still inside an archive: its size / date / count come from the archive listing
                    val srcInfo = if (e.path.startsWith(ArcPaste.PREFIX)) {
                        Info(e.isDir, e.size, e.modified, e.count)
                    } else {
                        infoOf(e.file, e.isDir, false)
                    }
                    clashes.add(Clash(e, srcInfo, infoOf(target, null, viaRoot)))
                } catch (ex: Exception) {
                    // cannot tell: the job will fall back to a new name
                }
            }
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) {
                    onDone(null)
                } else if (clashes.isEmpty()) {
                    onDone(emptyMap())
                } else {
                    ask(activity, clashes, 0, HashMap(), null, onDone)
                }
            }
        }
    }

    private fun sameFile(a: File, b: File): Boolean = try {
        a.canonicalPath == b.canonicalPath
    } catch (e: Exception) {
        false
    }

    private fun infoOf(f: File, knownDir: Boolean?, viaRoot: Boolean): Info {
        if (viaRoot && !f.canRead()) {
            val (code, out) = RootShell.run("stat -c '%F|%s|%Y' ${RootShell.q(f.path)}")
            val p = out.trim().split('|')
            if (code == 0 && p.size == 3) {
                val dir = p[0].contains("directory")
                return Info(dir, p[1].toLongOrNull() ?: 0L, (p[2].toLongOrNull() ?: 0L) * 1000L, -1)
            }
        }
        val dir = knownDir ?: f.isDirectory
        return if (dir) {
            Info(true, 0L, f.lastModified(), f.list()?.size ?: -1)
        } else {
            Info(false, f.length(), f.lastModified(), -1)
        }
    }

    private fun ask(
        a: Activity,
        clashes: List<Clash>,
        index: Int,
        answers: HashMap<String, Int>,
        allChoice: Int?,
        onDone: (Map<String, Int>?) -> Unit
    ) {
        if (index >= clashes.size) {
            onDone(answers)
            return
        }
        if (allChoice != null) {
            for (i in index until clashes.size) answers[clashes[i].entry.path] = allChoice
            onDone(answers)
            return
        }
        if (a.isFinishing || a.isDestroyed) {
            onDone(null)
            return
        }
        val c = clashes[index]
        val isDir = c.entry.isDir
        val dp = a.resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(24), px(4), px(24), 0)
        }

        fun text(s: String, sizeSp: Float, secondary: Boolean, topDp: Int) = TextView(a).apply {
            this.text = s
            textSize = sizeSp
            if (secondary) alpha = 0.7f
            setPadding(if (secondary) px(12) else 0, px(topDp), 0, 0)
        }

        val dateFmt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
        fun lines(i: Info): List<String> {
            val l = ArrayList<String>()
            if (i.isDir) {
                if (i.count >= 0) l.add(a.getString(R.string.ov_items, i.count))
            } else {
                l.add(a.getString(R.string.ov_size, Formatter.formatFileSize(a, i.size)))
            }
            if (i.modified > 0) l.add(a.getString(R.string.ov_modified, dateFmt.format(Date(i.modified))))
            return l
        }

        box.addView(text(a.getString(if (isDir) R.string.ov_folder_exists else R.string.ov_file_exists, c.entry.name), 16f, false, 0))
        box.addView(text(a.getString(if (c.dst.isDir) R.string.ov_existing_folder else R.string.ov_existing_file), 16f, false, 8))
        lines(c.dst).forEach { box.addView(text(it, 14f, true, 2)) }
        box.addView(text(a.getString(R.string.ov_replace_with), 16f, false, 8))
        lines(c.src).forEach { box.addView(text(it, 14f, true, 2)) }
        if (isDir && c.dst.isDir) box.addView(text(a.getString(R.string.ov_merge_hint), 12f, true, 8))

        val applyAll = CheckBox(a).apply {
            text = a.getString(R.string.ov_apply_all)
            visibility = if (clashes.size - index > 1) View.VISIBLE else View.GONE
        }
        box.addView(applyAll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = px(8)
        })

        val row = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        box.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = px(8)
            bottomMargin = px(8)
        })

        var handled = false
        val dialog = MaterialAlertDialogBuilder(a)
            .setTitle(if (isDir) R.string.ov_title_folder else R.string.ov_title_file)
            .setView(android.widget.ScrollView(a).apply { addView(box) })
            .setCancelable(true)
            .create()

        fun answer(choice: Int) {
            if (handled) return
            handled = true
            answers[c.entry.path] = choice
            val all = if (applyAll.isChecked && applyAll.visibility == View.VISIBLE) choice else null
            dialog.dismiss()
            ask(a, clashes, index + 1, answers, all, onDone)
        }

        fun button(label: Int, onClick: () -> Unit) = Button(a, null, android.R.attr.borderlessButtonStyle).apply {
            setText(label)
            minWidth = 0
            minimumWidth = 0
            setSingleLine()
            setPadding(px(10), 0, px(10), 0)
            setOnClickListener { onClick() }
        }

        row.addView(button(R.string.cancel) {
            if (!handled) {
                handled = true
                dialog.dismiss()
                onDone(null)
            }
        })
        row.addView(View(a), LinearLayout.LayoutParams(0, 1, 1f))
        row.addView(button(R.string.rename) { answer(RENAME) })
        row.addView(button(R.string.ov_skip) { answer(SKIP) })
        row.addView(button(R.string.ov_replace) { answer(REPLACE) })

        dialog.setOnCancelListener {
            if (!handled) {
                handled = true
                onDone(null)
            }
        }
        dialog.show()
    }
}
