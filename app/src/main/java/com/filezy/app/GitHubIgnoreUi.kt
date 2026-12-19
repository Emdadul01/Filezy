package com.filezy.app

import android.app.Activity
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.filezy.app.github.GitIgnore
import com.filezy.app.github.IgnoreConfig
import com.filezy.app.github.IgnoreRule
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.io.IOException

/**
 * The two screens that decide what is NOT pushed:
 *  - [pickItems]: a checklist of the folders and files inside the chosen folder. Unchecked = left out.
 *  - [editRules]: the rules as text (.gitignore syntax) with ready-made presets and "Save as .gitignore" into the folder.
 * Both work on the person's own rule lines. .gitignore files that are already in the folder are used but never changed
 * (except by the explicit "Save as .gitignore" button, which only appends).
 */
object GitHubIgnoreUi {

    // ================================================================ checklist

    private class Item(val name: String, val rel: String, val isDir: Boolean, val info: String, var rule: IgnoreRule?)

    private class PickHolder(v: View) : RecyclerView.ViewHolder(v) {
        val check: CheckBox = v.findViewById(R.id.ghkCheck)
        val name: TextView = v.findViewById(R.id.ghkName)
        val info: TextView = v.findViewById(R.id.ghkInfo)
        val open: TextView = v.findViewById(R.id.ghkOpen)
    }

    private class Picker(
        val activity: Activity,
        val root: File,
        val useGitignore: Boolean,
        val skipJunk: Boolean,
        rulesIn: String
    ) {
        val rules = ArrayList<String>()
        var relDir = ""
        var items: List<Item> = emptyList()
        val view: View = LayoutInflater.from(activity).inflate(R.layout.sheet_gh_pick, null)
        private val pathText: TextView = view.findViewById(R.id.ghkPath)
        private val upBtn: Button = view.findViewById(R.id.ghkUp)
        private val allBtn: Button = view.findViewById(R.id.ghkAll)
        private val noneBtn: Button = view.findViewById(R.id.ghkNone)
        private val list: RecyclerView = view.findViewById(R.id.ghkList)

        private val adapter = object : RecyclerView.Adapter<PickHolder>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PickHolder =
                PickHolder(LayoutInflater.from(parent.context).inflate(R.layout.item_gh_pick, parent, false))

            override fun getItemCount(): Int = items.size

            override fun onBindViewHolder(h: PickHolder, position: Int) {
                val e = items[position]
                val r = e.rule
                h.name.text = if (e.isDir) e.name + "/" else e.name
                h.check.isChecked = r == null
                h.info.text = if (r == null) e.info else activity.getString(R.string.gh_pick_ignored, r.raw.trim(), r.source)
                h.open.visibility = if (e.isDir) View.VISIBLE else View.INVISIBLE
                h.itemView.alpha = if (r == null) 1f else 0.6f
                h.check.setOnClickListener {
                    setIncluded(e, h.check.isChecked)
                    evaluate()
                }
                h.itemView.setOnClickListener { h.check.performClick() }
                h.open.setOnClickListener {
                    if (e.rule != null) {
                        Toast.makeText(activity, R.string.gh_pick_include_first, Toast.LENGTH_SHORT).show()
                    } else if (e.isDir) {
                        relDir = e.rel
                        listDir()
                    }
                }
            }
        }

        init {
            for (line in rulesIn.lines()) if (line.isNotBlank()) rules.add(line.trimEnd())
            list.layoutManager = LinearLayoutManager(activity)
            list.adapter = adapter
            upBtn.setOnClickListener {
                relDir = relDir.substringBeforeLast('/', "")
                listDir()
            }
            allBtn.setOnClickListener {
                for (e in items) if (e.rule != null) setIncluded(e, true)
                evaluate()
            }
            noneBtn.setOnClickListener {
                for (e in items) if (e.rule == null) setIncluded(e, false)
                evaluate()
            }
            listDir()
        }

        fun cfg() = IgnoreConfig(useGitignore, skipJunk, rules.joinToString("\n"))

        fun text(): String = rules.joinToString("\n")

        /** Reads the folder that is shown now. */
        fun listDir() {
            val dir = if (relDir.isEmpty()) root else File(root, relDir)
            val kids = (dir.listFiles() ?: emptyArray())
                .filter { it.name != ".git" }
                .sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
            items = kids.map { f ->
                val rel = if (relDir.isEmpty()) f.name else relDir + "/" + f.name
                val info = if (f.isDirectory) {
                    activity.getString(R.string.gh_pick_folder_items, f.list()?.size ?: 0)
                } else {
                    Formatter.formatShortFileSize(activity, f.length())
                }
                Item(f.name, rel, f.isDirectory, info, null)
            }
            pathText.text = root.name + "/" + (if (relDir.isEmpty()) "" else "$relDir/")
            upBtn.visibility = if (relDir.isEmpty()) View.GONE else View.VISIBLE
            evaluate()
        }

        /** Asks the rules again for every row (after a change). */
        fun evaluate() {
            val v = cfg().verdicts(root, relDir, items.map { Pair(it.name, it.isDir) })
            for (i in items.indices) items[i].rule = v[i]
            adapter.notifyDataSetChanged()
        }

        /** Changes the person's rules so that [e] is pushed ([include]) or left out. */
        fun setIncluded(e: Item, include: Boolean) {
            val excl = GitIgnore.ruleFor(e.rel, e.isDir)
            val incl = "!$excl"
            if (include) {
                rules.remove(excl)
                if (cfg().verdict(root, e.rel, e.isDir) != null) {
                    rules.remove(incl)
                    rules.add(incl)
                }
            } else {
                rules.remove(incl)
                if (cfg().verdict(root, e.rel, e.isDir) == null) rules.add(excl)
            }
        }
    }

    /** Checklist of what is inside [root]. [onDone] gets the new rule text when the person taps OK. */
    fun pickItems(
        activity: Activity,
        root: File,
        useGitignore: Boolean,
        skipJunk: Boolean,
        rulesIn: String,
        onDone: (String) -> Unit
    ) {
        val picker = Picker(activity, root, useGitignore, skipJunk, rulesIn)
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.gh_pick_title)
            .setView(picker.view)
            .setPositiveButton(android.R.string.ok) { _, _ -> onDone(picker.text()) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ================================================================ rules as text

    /** Adds the lines of a rule block that are not in [current] yet; returns the new text. */
    private fun mergeBlock(current: String, block: String): String {
        val have = current.lines().map { it.trim() }.toSet()
        val add = block.lines().map { it.trimEnd() }.filter { it.isNotBlank() && it.trim() !in have }
        if (add.isEmpty()) return current
        val sb = StringBuilder(current.trimEnd())
        if (sb.isNotEmpty()) sb.append('\n')
        for (l in add) sb.append(l).append('\n')
        return sb.toString()
    }

    /** Appends the rules that [folder]/.gitignore does not have yet. Returns how many lines were added. */
    fun appendToGitignore(folder: File, rules: String): Int {
        val f = File(folder, ".gitignore")
        val existing = if (f.isFile) f.readText(Charsets.UTF_8) else ""
        val have = existing.lines().map { it.trim() }.toSet()
        val add = rules.lines().map { it.trimEnd() }.filter { it.isNotBlank() && it.trim() !in have }
        if (add.isEmpty()) return 0
        val sb = StringBuilder(existing)
        if (sb.isNotEmpty() && !sb.endsWith("\n")) sb.append('\n')
        if (existing.isNotEmpty()) sb.append('\n')
        sb.append("# Added by Filezy\n")
        for (l in add) sb.append(l).append('\n')
        f.writeText(sb.toString(), Charsets.UTF_8)
        return add.size
    }

    /** Text editor for the rules. [onDone] gets the new text when the person taps OK. */
    fun editRules(
        activity: Activity,
        folder: File,
        useGitignore: Boolean,
        rulesIn: String,
        onDone: (String) -> Unit
    ) {
        val view = LayoutInflater.from(activity).inflate(R.layout.dialog_gh_rules, null)
        val edit: EditText = view.findViewById(R.id.ghrRules)
        val presets: ChipGroup = view.findViewById(R.id.ghrPresets)
        edit.setText(rulesIn)
        for ((label, block) in GitIgnore.PRESETS) {
            val chip = Chip(activity)
            chip.text = label
            chip.setOnClickListener {
                edit.setText(mergeBlock(edit.text.toString(), block))
                edit.setSelection(edit.text.length)
            }
            presets.addView(chip)
        }
        val dlg: AlertDialog = MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.gh_rules_title)
            .setView(view)
            .setPositiveButton(android.R.string.ok) { _, _ -> onDone(edit.text.toString()) }
            .setNeutralButton(R.string.gh_rules_save_file, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dlg.show()
        // "Save as .gitignore" must not close the dialog
        dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            val text = edit.text.toString()
            if (text.isBlank()) {
                Toast.makeText(activity, R.string.gh_rules_empty, Toast.LENGTH_SHORT).show()
            } else {
                try {
                    val n = appendToGitignore(folder, text)
                    if (n == 0) {
                        Toast.makeText(activity, R.string.gh_rules_nothing_new, Toast.LENGTH_SHORT).show()
                    } else {
                        // the rules now live in the file, so the box can be emptied
                        edit.setText("")
                        val msg = if (useGitignore) activity.getString(R.string.gh_rules_saved, n)
                        else activity.getString(R.string.gh_rules_saved_off, n)
                        Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                    }
                } catch (e: IOException) {
                    Toast.makeText(activity, activity.getString(R.string.gh_rules_error, e.message ?: ""), Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}
