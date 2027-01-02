package com.filezy.app

import android.app.Activity
import android.app.AlertDialog
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import kotlin.concurrent.thread

/** Root chmod/chown editor. */
object PermEditor {
    fun show(a: Activity, path: String) = thread {
        val (code, out) = RootShell.run("stat -c '%a %U:%G' ${RootShell.q(path)}")
        a.runOnUiThread {
            val parts = out.trim().split(' ')
            if (code != 0 || parts.size < 2) {
                Toast.makeText(a, "Root lagbe: $out", Toast.LENGTH_LONG).show()
                return@runOnUiThread
            }
            val pad = (20 * a.resources.displayMetrics.density).toInt()
            val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0) }
            val mode = EditText(a).apply { hint = "Mode, e.g. 755"; setText(parts[0]) }
            val owner = EditText(a).apply { hint = "owner:group"; setText(parts[1]) }
            val deep = CheckBox(a).apply { text = "Vitorer shob file eo (-R)" }
            box.addView(mode); box.addView(owner); box.addView(deep)
            AlertDialog.Builder(a).setTitle("Permissions").setIcon(android.R.drawable.ic_lock_lock).setView(box)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton("Apply") { _, _ ->
                    val m = mode.text.toString().trim()
                    val o = owner.text.toString().trim()
                    if (!m.matches(Regex("[0-7]{3,4}")) || !o.matches(Regex("[\\w.]+:[\\w.]+"))) {
                        Toast.makeText(a, "Mode ba owner vul", Toast.LENGTH_SHORT).show()
                    } else apply(a, path, m, o, if (deep.isChecked) "-R " else "")
                }.show()
        }
    }

    private fun apply(a: Activity, path: String, m: String, o: String, r: String) = thread {
        val p = RootShell.q(path)
        // chown first: it can clear setuid bits that chmod then restores
        val (code, out) = RootShell.run("chown $r$o $p && chmod $r$m $p")
        a.runOnUiThread { Toast.makeText(a, if (code == 0) "Done" else out, Toast.LENGTH_LONG).show() }
    }
}
