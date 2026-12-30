package com.filezy.app

import android.os.Bundle
import android.os.Environment
import android.text.InputType
import android.text.format.Formatter
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import kotlin.concurrent.thread

/**
 * Rule based automation: "in folder X, files like this (older than N days) -> delete / move / copy".
 * Rules run by themselves on a schedule, or with "Run all rules now". Every rule can be previewed first.
 */
class AutomationActivity : PlainActivity() {

    private lateinit var box: LinearLayout
    private var rules: MutableList<Rule> = ArrayList()
    private val root: File = Environment.getExternalStorageDirectory()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.auto_title)
        val sv = ScrollView(this)
        box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(16), dp(12), dp(16), dp(28))
        sv.addView(box)
        content.addView(sv)
    }

    override fun onResume() {
        super.onResume()
        rules = AutomationStore.load(this)
        render()
    }

    private fun save() {
        AutomationStore.save(this, rules)
        AutomationScheduler.sync(this)
    }

    // ------------------------------------------------------------------ main screen

    private fun render() {
        box.removeAllViews()
        val intro = TextView(this)
        intro.text = getString(R.string.auto_intro)
        intro.textSize = 13f
        intro.setTextColor(attrColor(android.R.attr.textColorSecondary))
        box.addView(intro)

        val interval = AutomationScheduler.LABELS[prefs.autoInterval.coerceIn(0, AutomationScheduler.LABELS.size - 1)]
        val last = prefs.autoLastRun.toLongOrNull()
        val lastText = if (last == null) getString(R.string.auto_never_run) else
            android.text.format.DateUtils.getRelativeTimeSpanString(last, System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS)
                .toString() + ": " + prefs.autoLastText
        box.addView(row(getString(R.string.auto_schedule), interval + "\n" + lastText) { askInterval() })

        val runAll = Button(this)
        runAll.text = getString(R.string.auto_run_all)
        runAll.setOnClickListener { confirmRunAll() }
        box.addView(runAll, lp(top = 8))

        val head = TextView(this)
        head.text = getString(R.string.auto_rules)
        head.textSize = 14f
        head.setPadding(0, dp(18), 0, dp(4))
        head.setTextColor(attrColor(android.R.attr.textColorSecondary))
        box.addView(head)

        if (rules.isEmpty()) {
            val none = TextView(this)
            none.text = getString(R.string.auto_no_rules)
            none.setPadding(0, dp(8), 0, dp(8))
            box.addView(none)
        }
        for (r in rules) box.addView(ruleRow(r))

        val add = Button(this)
        add.text = getString(R.string.auto_add)
        add.setOnClickListener { askPreset() }
        box.addView(add, lp(top = 12))
    }

    private fun lp(top: Int = 0): LinearLayout.LayoutParams {
        val p = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        p.topMargin = dp(top)
        return p
    }

    private fun selectable(): Int {
        val tv = TypedValue()
        theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
        return tv.resourceId
    }

    private fun row(title: String, sub: String, onClick: () -> Unit): View {
        val v = LinearLayout(this)
        v.orientation = LinearLayout.VERTICAL
        v.setPadding(dp(2), dp(12), dp(2), dp(12))
        v.setBackgroundResource(selectable())
        val t = TextView(this)
        t.text = title
        t.textSize = 15f
        t.setTextColor(attrColor(android.R.attr.textColorPrimary))
        val s = TextView(this)
        s.text = sub
        s.textSize = 12.5f
        s.setTextColor(attrColor(android.R.attr.textColorSecondary))
        v.addView(t)
        v.addView(s)
        v.setOnClickListener { onClick() }
        return v
    }

    private fun ruleRow(r: Rule): View {
        val v = layoutInflater.inflate(R.layout.item_pref, box, false)
        v.findViewById<TextView>(R.id.prefTitle).text = r.name.ifEmpty { getString(R.string.auto_unnamed) }
        val sub = StringBuilder(summary(r))
        if (r.lastRun > 0 && r.lastText.isNotEmpty()) sub.append("\n").append(r.lastText)
        v.findViewById<TextView>(R.id.prefSummary).text = sub.toString()
        val sw = v.findViewById<SwitchCompat>(R.id.prefSwitch)
        sw.visibility = View.VISIBLE
        sw.isChecked = r.enabled
        sw.setOnCheckedChangeListener { _, c ->
            r.enabled = c
            save()
        }
        v.setOnClickListener { ruleMenu(r) }
        return v
    }

    private fun kindName(k: Int): String = getString(
        when (k) {
            Rule.KIND_IMAGES -> R.string.auto_kind_images
            Rule.KIND_VIDEOS -> R.string.auto_kind_videos
            Rule.KIND_AUDIO -> R.string.auto_kind_audio
            Rule.KIND_DOCS -> R.string.auto_kind_docs
            Rule.KIND_ARCHIVES -> R.string.auto_kind_archives
            Rule.KIND_APK -> R.string.auto_kind_apk
            Rule.KIND_SCREENSHOTS -> R.string.auto_kind_screenshots
            Rule.KIND_EXT -> R.string.auto_kind_ext
            else -> R.string.auto_kind_any
        }
    )

    private fun actionName(a: Int): String = getString(
        when (a) {
            Rule.ACTION_MOVE -> R.string.auto_act_move
            Rule.ACTION_COPY -> R.string.auto_act_copy
            else -> R.string.auto_act_delete
        }
    )

    private fun summary(r: Rule): String {
        val sb = StringBuilder()
        sb.append(File(r.source).name.ifEmpty { r.source }).append(" | ").append(kindName(r.kind))
        if (r.kind == Rule.KIND_EXT && r.ext.isNotEmpty()) sb.append(" (").append(r.ext).append(')')
        if (r.nameContains.isNotEmpty()) sb.append(" | \"").append(r.nameContains).append('"')
        if (r.olderDays > 0) sb.append(" | ").append(getString(R.string.auto_older_than, r.olderDays))
        if (r.minSizeMb > 0) sb.append(" | >").append(r.minSizeMb).append(" MB")
        sb.append("\n").append(actionName(r.action))
        if (r.action != Rule.ACTION_DELETE) sb.append(" -> ").append(File(r.dest).name.ifEmpty { r.dest })
        return sb.toString()
    }

    // ------------------------------------------------------------------ schedule / run

    private fun askInterval() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.auto_schedule)
            .setSingleChoiceItems(AutomationScheduler.LABELS.toTypedArray(), prefs.autoInterval.coerceIn(0, AutomationScheduler.LABELS.size - 1)) { d, i ->
                prefs.autoInterval = i
                AutomationScheduler.sync(this)
                d.dismiss()
                render()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun confirmRunAll() {
        val active = rules.count { it.enabled }
        if (active == 0) {
            toast(R.string.auto_none_active)
            return
        }
        val deletes = rules.any { it.enabled && it.action == Rule.ACTION_DELETE }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.auto_run_all)
            .setMessage(getString(if (deletes) R.string.auto_run_all_confirm_delete else R.string.auto_run_all_confirm, active))
            .setPositiveButton(R.string.auto_run) { _, _ -> runAllNow() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun runAllNow() {
        toast(R.string.auto_running)
        val app = applicationContext
        thread {
            val text = AutomationRunner.runAll(app)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                rules = AutomationStore.load(this)
                render()
                showMessage(getString(R.string.auto_title), text)
            }
        }
    }

    private fun ruleMenu(r: Rule) {
        val items = arrayOf(
            getString(R.string.auto_preview), getString(R.string.auto_run_this),
            getString(R.string.auto_edit), getString(R.string.auto_delete_rule)
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(r.name.ifEmpty { getString(R.string.auto_unnamed) })
            .setItems(items) { _, i ->
                when (i) {
                    0 -> preview(r, null)
                    1 -> runOne(r)
                    2 -> edit(r, false)
                    else -> {
                        rules.remove(r)
                        save()
                        render()
                    }
                }
            }
            .show()
    }

    private fun problem(code: String): String = getString(
        when (code) {
            "root" -> R.string.auto_err_root
            "android" -> R.string.auto_err_android
            "missing" -> R.string.auto_err_missing
            else -> R.string.auto_err_other
        }
    )

    /** Shows what the rule would do right now. [after] = buttons "keep on / turn off" for a new rule. */
    private fun preview(r: Rule, after: ((Boolean) -> Unit)?) {
        toast(R.string.auto_scanning)
        thread {
            val o = AutomationRunner.preview(r)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                var msg = if (o.error.isNotEmpty()) {
                    problem(o.error)
                } else if (o.count == 0) {
                    getString(R.string.auto_preview_none)
                } else {
                    getString(
                        R.string.auto_preview_text, o.count, Formatter.formatShortFileSize(this, o.bytes),
                        actionName(r.action).lowercase(), o.sample.joinToString("\n") + if (o.count > o.sample.size) "\n..." else ""
                    )
                }
                if (o.truncated) msg += "\n\n" + getString(R.string.auto_scan_limit)
                val b = MaterialAlertDialogBuilder(this).setTitle(R.string.auto_preview).setMessage(msg)
                if (after != null) {
                    b.setPositiveButton(R.string.auto_keep_on) { _, _ -> after(true) }
                    b.setNegativeButton(R.string.auto_turn_off) { _, _ -> after(false) }
                    b.setCancelable(false)
                } else {
                    b.setPositiveButton(android.R.string.ok, null)
                }
                b.show()
            }
        }
    }

    private fun runOne(r: Rule) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.auto_run_this)
            .setMessage(getString(if (r.action == Rule.ACTION_DELETE) R.string.auto_run_one_delete else R.string.auto_run_one))
            .setPositiveButton(R.string.auto_run) { _, _ ->
                toast(R.string.auto_running)
                val app = applicationContext
                thread {
                    val o = AutomationRunner.execute(r)
                    r.lastRun = System.currentTimeMillis()
                    r.lastText = AutomationRunner.describe(app, o)
                    AutomationStore.save(app, rules)
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        render()
                        showMessage(r.name, r.lastText)
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ------------------------------------------------------------------ new rule / editor

    private fun firstDir(vararg names: String): File {
        for (n in names) {
            val f = File(root, n)
            if (f.isDirectory) return f
        }
        return File(root, names[0])
    }

    private fun blank(): Rule = Rule(Rule.newId(), "", true, File(root, "Download").path, false, Rule.KIND_ANY, "", "", 0, 0, Rule.ACTION_MOVE, "", 0L, "")

    private fun askPreset() {
        val items = arrayOf(
            getString(R.string.auto_preset_downloads), getString(R.string.auto_preset_screenshots),
            getString(R.string.auto_preset_photos), getString(R.string.auto_preset_videos), getString(R.string.auto_preset_custom)
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.auto_add)
            .setItems(items) { _, i ->
                val r = blank()
                when (i) {
                    0 -> {
                        r.name = getString(R.string.auto_preset_downloads)
                        r.source = File(root, "Download").path
                        r.olderDays = 30
                        r.action = Rule.ACTION_DELETE
                    }
                    1 -> {
                        r.name = getString(R.string.auto_preset_screenshots)
                        r.source = firstDir("Pictures/Screenshots", "DCIM/Screenshots", "Screenshots").path
                        r.kind = Rule.KIND_SCREENSHOTS
                        r.dest = File(root, "Filezy/Screenshots").path
                    }
                    2 -> {
                        r.name = getString(R.string.auto_preset_photos)
                        r.source = firstDir("DCIM/Camera", "DCIM").path
                        r.kind = Rule.KIND_IMAGES
                        r.dest = File(root, "Filezy/Photos").path
                    }
                    3 -> {
                        r.name = getString(R.string.auto_preset_videos)
                        r.source = firstDir("DCIM/Camera", "DCIM").path
                        r.kind = Rule.KIND_VIDEOS
                        r.dest = File(root, "Filezy/Videos").path
                    }
                }
                edit(r, true)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun edit(r: Rule, isNew: Boolean) {
        var source = r.source
        var dest = r.dest

        val form = LinearLayout(this)
        form.orientation = LinearLayout.VERTICAL
        form.setPadding(dp(22), dp(8), dp(22), dp(4))

        fun label(t: String): TextView {
            val tv = TextView(this)
            tv.text = t
            tv.textSize = 12f
            tv.setPadding(0, dp(12), 0, 0)
            tv.setTextColor(attrColor(android.R.attr.textColorSecondary))
            return tv
        }

        val name = EditText(this)
        name.hint = getString(R.string.auto_name)
        name.setText(r.name)
        name.setSingleLine(true)
        form.addView(name)

        form.addView(label(getString(R.string.auto_folder)))
        val srcBtn = Button(this)
        srcBtn.isAllCaps = false
        srcBtn.text = source
        srcBtn.setOnClickListener {
            FolderPicker.show(this, File(source).takeIf { it.isDirectory } ?: root, prefs.showHidden) { dir ->
                source = dir.absolutePath
                srcBtn.text = source
            }
        }
        form.addView(srcBtn)
        val sub = CheckBox(this)
        sub.text = getString(R.string.auto_subfolders)
        sub.isChecked = r.subfolders
        form.addView(sub)

        form.addView(label(getString(R.string.auto_files)))
        val kinds = intArrayOf(
            Rule.KIND_ANY, Rule.KIND_IMAGES, Rule.KIND_VIDEOS, Rule.KIND_AUDIO, Rule.KIND_DOCS,
            Rule.KIND_ARCHIVES, Rule.KIND_APK, Rule.KIND_SCREENSHOTS, Rule.KIND_EXT
        )
        val kindSpin = Spinner(this)
        kindSpin.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, kinds.map { kindName(it) })
        kindSpin.setSelection(kinds.indexOf(r.kind).coerceAtLeast(0))
        form.addView(kindSpin)
        val ext = EditText(this)
        ext.hint = getString(R.string.auto_ext_hint)
        ext.setText(r.ext)
        ext.setSingleLine(true)
        form.addView(ext)
        val contains = EditText(this)
        contains.hint = getString(R.string.auto_contains_hint)
        contains.setText(r.nameContains)
        contains.setSingleLine(true)
        form.addView(contains)
        kindSpin.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                ext.visibility = if (kinds[position] == Rule.KIND_EXT) View.VISIBLE else View.GONE
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        form.addView(label(getString(R.string.auto_conditions)))
        val days = EditText(this)
        days.hint = getString(R.string.auto_days_hint)
        days.inputType = InputType.TYPE_CLASS_NUMBER
        if (r.olderDays > 0) days.setText(r.olderDays.toString())
        form.addView(days)
        val minMb = EditText(this)
        minMb.hint = getString(R.string.auto_size_hint)
        minMb.inputType = InputType.TYPE_CLASS_NUMBER
        if (r.minSizeMb > 0) minMb.setText(r.minSizeMb.toString())
        form.addView(minMb)

        form.addView(label(getString(R.string.auto_then)))
        val acts = intArrayOf(Rule.ACTION_DELETE, Rule.ACTION_MOVE, Rule.ACTION_COPY)
        val actSpin = Spinner(this)
        actSpin.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, acts.map { actionName(it) })
        actSpin.setSelection(acts.indexOf(r.action).coerceAtLeast(0))
        form.addView(actSpin)
        val destBtn = Button(this)
        destBtn.isAllCaps = false
        destBtn.text = if (dest.isEmpty()) getString(R.string.auto_pick_dest) else dest
        destBtn.setOnClickListener {
            FolderPicker.show(this, File(dest).takeIf { it.isDirectory } ?: root, prefs.showHidden) { dir ->
                dest = dir.absolutePath
                destBtn.text = dest
            }
        }
        form.addView(destBtn)
        actSpin.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                destBtn.visibility = if (acts[position] == Rule.ACTION_DELETE) View.GONE else View.VISIBLE
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        val sv = ScrollView(this)
        sv.addView(form)
        val dlg = MaterialAlertDialogBuilder(this)
            .setTitle(if (isNew) R.string.auto_add else R.string.auto_edit)
            .setView(sv)
            .setPositiveButton(R.string.save, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        dlg.setOnShowListener {
            dlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val action = acts[actSpin.selectedItemPosition]
                val bad = AutomationRunner.safeSource(File(source))
                if (bad != null) {
                    toast(problem(bad))
                    return@setOnClickListener
                }
                if (action != Rule.ACTION_DELETE && dest.isEmpty()) {
                    toast(R.string.auto_pick_dest)
                    return@setOnClickListener
                }
                if (action != Rule.ACTION_DELETE && File(dest).canonicalPath == File(source).canonicalPath) {
                    toast(R.string.auto_dest_same)
                    return@setOnClickListener
                }
                val kind = kinds[kindSpin.selectedItemPosition]
                if (kind == Rule.KIND_EXT && ext.text.toString().trim().isEmpty()) {
                    toast(R.string.auto_ext_hint)
                    return@setOnClickListener
                }
                r.name = name.text.toString().trim().ifEmpty { File(source).name }
                r.source = source
                r.subfolders = sub.isChecked
                r.kind = kind
                r.ext = ext.text.toString().trim()
                r.nameContains = contains.text.toString().trim()
                r.olderDays = days.text.toString().trim().toIntOrNull() ?: 0
                r.minSizeMb = minMb.text.toString().trim().toIntOrNull() ?: 0
                r.action = action
                r.dest = if (action == Rule.ACTION_DELETE) "" else dest
                dlg.dismiss()
                if (isNew) rules.add(r)
                save()
                render()
                // a rule that deletes: look at what it would remove before it is left switched on
                if (r.action == Rule.ACTION_DELETE) {
                    preview(r) { keep ->
                        r.enabled = keep
                        save()
                        render()
                    }
                }
            }
        }
        dlg.show()
    }
}
