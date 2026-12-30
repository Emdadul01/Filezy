package com.filezy.app

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.widget.SwitchCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * NBT editor: Minecraft level.dat (Bedrock and Java), servers.dat, .mcstructure ... A tree of every tag: tap a value to
 * change it, switch the on/off ones, long-press for rename / duplicate / delete / add. "Common settings" on top collects
 * the usual world options (name, game mode, difficulty, cheats, keep inventory, seed, spawn ...).
 * Files only root can read are edited as a copy and written back with root, like the text editor.
 */
class NbtEditorActivity : PlainActivity() {

    companion object {
        const val EXTRA_PATH = "path"
        private const val M_SAVE = 1
        private const val M_EXPAND = 2
        private const val M_COLLAPSE = 3

        private val COMMON = listOf(
            "LevelName", "GameType", "Difficulty", "RandomSeed", "cheatsEnabled", "commandsEnabled", "allowCommands",
            "keepinventory", "pvp", "mobgriefing", "dodaylightcycle", "doweathercycle", "domobspawning",
            "naturalregeneration", "showcoordinates", "tntexplodes", "bonusChestEnabled", "Generator", "permissionsLevel",
            "playerPermissionsLevel", "hasBeenLoadedInCreative", "hardcore", "Time", "DayTime", "SpawnX", "SpawnY", "SpawnZ"
        )

        private val ENUMS: Map<String, List<String>> = mapOf(
            "GameType" to listOf("Survival", "Creative", "Adventure", "Spectator"),
            "Difficulty" to listOf("Peaceful", "Easy", "Normal", "Hard"),
            "Generator" to listOf("Legacy", "Infinite", "Flat"),
            "permissionsLevel" to listOf("Visitor", "Member", "Operator", "Custom"),
            "playerPermissionsLevel" to listOf("Visitor", "Member", "Operator", "Custom")
        )

        private val BADGE = arrayOf(
            "", "byte", "short", "int", "long", "float", "double", "bytes", "str", "list", "cmp", "ints", "longs"
        )
        private val BADGE_COLOR = intArrayOf(
            0, 0xFF607D8B.toInt(), 0xFF607D8B.toInt(), 0xFF1E88E5.toInt(), 0xFF3949AB.toInt(), 0xFF00897B.toInt(),
            0xFF00ACC1.toInt(), 0xFF8D6E63.toInt(), 0xFF43A047.toInt(), 0xFFF57C00.toInt(), 0xFFEF6C00.toInt(),
            0xFF8D6E63.toInt(), 0xFF8D6E63.toInt()
        )
    }

    private class Row(val tag: NbtTag?, val depth: Int, val label: String?, val parent: NbtTag?)

    private lateinit var file: File
    private var rootTarget: String? = null
    private var origPath = ""
    private var doc: NbtDoc? = null
    private var dirty = false
    private var saving = false
    private var fileStamp: FileStamp? = null
    private var backedUp = false
    private var commonOpen = true
    private var filter = ""
    private val rows = ArrayList<Row>()
    private lateinit var list: RecyclerView
    private lateinit var status: TextView
    private val adapter = RowAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        origPath = intent.getStringExtra(EXTRA_PATH) ?: run {
            finish()
            return
        }
        RootFiles.open(this, prefs, origPath, { content.addView(android.widget.ProgressBar(this)) }) { ready, target ->
            content.removeAllViews()
            file = ready
            rootTarget = target
            openEditor()
        }
    }

    private fun openEditor() {
        updateTitle()

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        status = TextView(this)
        status.textSize = 12f
        status.setPadding(dp(14), dp(8), dp(14), dp(2))
        status.setTextColor(attrColor(android.R.attr.textColorSecondary))
        val search = EditText(this)
        search.hint = getString(R.string.nbt_search_hint)
        search.setSingleLine(true)
        search.setPadding(dp(14), dp(8), dp(14), dp(8))
        list = RecyclerView(this)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        root.addView(status, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(search, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        content.addView(root)

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                filter = s?.toString() ?: ""
                rebuild()
            }
        })

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (saving) return
                if (!dirty) {
                    finish()
                    return
                }
                MaterialAlertDialogBuilder(this@NbtEditorActivity)
                    .setMessage(R.string.unsaved_changes)
                    .setPositiveButton(R.string.save) { _, _ -> save({ finish() }) }
                    .setNegativeButton(R.string.discard) { _, _ -> finish() }
                    .setNeutralButton(R.string.cancel, null)
                    .show()
            }
        })

        val f = file
        thread {
            fileStamp = FileStamp.current(f, rootTarget)
            val r = runCatching { Nbt.read(f.readBytes()) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                r.onSuccess { d ->
                    doc = d
                    val kind = when {
                        d.headerVersion >= 0 -> "Bedrock"
                        d.gzip -> "Java (gzip)"
                        d.littleEndian -> "little-endian"
                        else -> "big-endian"
                    }
                    status.text = kind + "  |  " + android.text.format.Formatter.formatShortFileSize(this, f.length())
                    rebuild()
                }.onFailure {
                    toast(R.string.nbt_invalid_file)
                    finish()
                }
            }
        }
    }

    override fun onDestroy() {
        if (rootTarget != null && !saving) RootFiles.discard(this, file)
        super.onDestroy()
    }

    private fun updateTitle() {
        title = (if (dirty) "* " else "") + File(origPath).name
    }

    private fun markDirty() {
        dirty = true
        updateTitle()
    }

    // ------------------------------------------------------------------ menu

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, M_SAVE, 0, R.string.save).setIcon(R.drawable.ic_save).setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        menu.add(0, M_EXPAND, 1, R.string.nbt_expand_all).setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        menu.add(0, M_COLLAPSE, 2, R.string.nbt_collapse_all).setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            M_SAVE -> save()
            M_EXPAND -> {
                doc?.root?.let { setExpanded(it, true) }
                rebuild()
            }
            M_COLLAPSE -> {
                doc?.root?.let {
                    setExpanded(it, false)
                    it.expanded = true
                }
                commonOpen = false
                rebuild()
            }
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    private fun setExpanded(t: NbtTag, on: Boolean) {
        if (!t.isContainer) return
        t.expanded = on
        for (c in t.children) setExpanded(c, on)
    }

    // ------------------------------------------------------------------ rows

    private fun commonSource(d: NbtDoc): NbtTag {
        val data = d.root.children.firstOrNull { it.name == "Data" && it.type == Nbt.COMPOUND }
        return data ?: d.root
    }

    private fun rebuild() {
        val d = doc ?: return
        rows.clear()
        val q = filter.trim().lowercase(Locale.ROOT)
        if (q.isEmpty()) {
            val src = commonSource(d)
            val common = ArrayList<NbtTag>()
            for (k in COMMON) src.children.firstOrNull { it.name == k && !it.isContainer }?.let { common.add(it) }
            if (common.isNotEmpty()) {
                rows.add(Row(null, 0, getString(R.string.nbt_common), null))
                if (commonOpen) for (t in common) rows.add(Row(t, 1, null, src))
            }
            walk(d.root, 0)
        } else {
            search(d.root, q, "")
        }
        adapter.notifyDataSetChanged()
    }

    private fun walk(parent: NbtTag, depth: Int) {
        for (c in parent.children) {
            rows.add(Row(c, depth, null, parent))
            if (c.isContainer && c.expanded) walk(c, depth + 1)
        }
    }

    private fun search(parent: NbtTag, q: String, path: String) {
        for ((i, c) in parent.children.withIndex()) {
            val nm = c.name ?: "[$i]"
            if (rows.size > 500) return
            if (nm.lowercase(Locale.ROOT).contains(q) || (!c.isContainer && Nbt.valueText(c).lowercase(Locale.ROOT).contains(q))) {
                rows.add(Row(c, 0, path, parent))
            }
            if (c.isContainer) search(c, q, if (path.isEmpty()) nm else "$path › $nm")
        }
    }

    private fun nameOf(r: Row): String {
        val t = r.tag ?: return ""
        return t.name ?: "[" + (r.parent?.children?.indexOf(t) ?: 0) + "]"
    }

    private fun hint(t: NbtTag): String {
        val v = t.value
        val en = ENUMS[t.name ?: ""]
        if (en != null && t.type == Nbt.INT && v is Int && v in en.indices) return "$v · ${en[v]}"
        if (t.name == "LastPlayed" && t.type == Nbt.LONG && v is Long && v in 1_000_000_000L..4_000_000_000L) {
            return "$v · " + SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(v * 1000L))
        }
        return Nbt.valueText(t)
    }

    private fun isBool(t: NbtTag): Boolean = t.type == Nbt.BYTE && ((t.value as? Byte)?.toInt() ?: 2) in 0..1

    // ------------------------------------------------------------------ actions

    private fun onRowClick(r: Row) {
        val t = r.tag
        if (t == null) {
            commonOpen = !commonOpen
            rebuild()
            return
        }
        if (t.isContainer) {
            t.expanded = !t.expanded
            rebuild()
        } else {
            editValue(t)
        }
    }

    private fun onRowLong(r: Row) {
        val t = r.tag ?: return
        val parent = r.parent ?: return
        val labels = ArrayList<String>()
        val acts = ArrayList<() -> Unit>()
        if (!t.isContainer) {
            labels.add(getString(R.string.nbt_edit_value))
            acts.add { editValue(t) }
        }
        if (t.isContainer) {
            labels.add(getString(R.string.nbt_add))
            acts.add { addTag(t) }
        }
        if (parent.type == Nbt.COMPOUND && t.name != null) {
            labels.add(getString(R.string.rename))
            acts.add { renameTag(t, parent) }
        }
        labels.add(getString(R.string.nbt_duplicate))
        acts.add { duplicate(t, parent) }
        labels.add(getString(R.string.delete))
        acts.add { confirmDelete(t, parent) }
        MaterialAlertDialogBuilder(this)
            .setTitle(nameOf(r))
            .setItems(labels.toTypedArray()) { _, which -> acts[which]() }
            .show()
    }

    private fun editValue(t: NbtTag) {
        val en = ENUMS[t.name ?: ""]
        if (en != null && t.type == Nbt.INT) {
            val cur = (t.value as? Int) ?: -1
            MaterialAlertDialogBuilder(this)
                .setTitle(t.name)
                .setSingleChoiceItems(en.toTypedArray(), if (cur in en.indices) cur else -1) { dlg, which ->
                    t.value = which
                    markDirty()
                    rebuild()
                    dlg.dismiss()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
            return
        }
        val et = EditText(this)
        when (t.type) {
            Nbt.BYTE, Nbt.SHORT, Nbt.INT, Nbt.LONG ->
                et.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
            Nbt.FLOAT, Nbt.DOUBLE ->
                et.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED or InputType.TYPE_NUMBER_FLAG_DECIMAL
            else -> {
                et.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                et.minLines = 2
                et.gravity = Gravity.TOP
            }
        }
        et.setText(Nbt.valueText(t))
        et.setSelection(et.text.length)
        val box = LinearLayout(this)
        box.setPadding(dp(20), dp(8), dp(20), 0)
        box.addView(et, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        MaterialAlertDialogBuilder(this)
            .setTitle(t.name ?: Nbt.typeNames[t.type])
            .setView(box)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                try {
                    t.value = Nbt.parseValue(t.type, et.text.toString())
                    markDirty()
                    rebuild()
                } catch (e: Exception) {
                    toast(R.string.nbt_invalid_value)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun addTag(container: NbtTag) {
        val isList = container.type == Nbt.LIST
        val types = (1..12).toList()
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(dp(20), dp(8), dp(20), 0)
        val typeSp = Spinner(this)
        typeSp.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, types.map { Nbt.typeNames[it] })
        val nameEt = EditText(this)
        nameEt.hint = getString(R.string.nbt_name)
        nameEt.setSingleLine(true)
        val valEt = EditText(this)
        valEt.hint = getString(R.string.nbt_value)
        if (isList) {
            nameEt.visibility = View.GONE
            if (container.children.isNotEmpty()) {
                typeSp.setSelection((container.listType - 1).coerceIn(0, 11))
                typeSp.isEnabled = false
            }
        }
        box.addView(typeSp)
        box.addView(nameEt)
        box.addView(valEt)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.nbt_add)
            .setView(box)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val type = types[typeSp.selectedItemPosition]
                val name = if (isList) null else nameEt.text.toString().trim()
                if (!isList && name.isNullOrEmpty()) {
                    toast(R.string.nbt_invalid_value)
                    return@setPositiveButton
                }
                if (!isList && container.children.any { it.name == name }) {
                    toast(R.string.nbt_name_exists)
                    return@setPositiveButton
                }
                try {
                    val value = if (type == Nbt.LIST || type == Nbt.COMPOUND) Nbt.defaultValue(type) else Nbt.parseValue(type, valEt.text.toString())
                    val tag = NbtTag(type, name, value)
                    if (isList && container.children.isEmpty()) container.listType = type
                    container.children.add(tag)
                    container.expanded = true
                    markDirty()
                    rebuild()
                } catch (e: Exception) {
                    toast(R.string.nbt_invalid_value)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun renameTag(t: NbtTag, parent: NbtTag) {
        val et = EditText(this)
        et.setSingleLine(true)
        et.setText(t.name)
        et.setSelection(et.text.length)
        val box = LinearLayout(this)
        box.setPadding(dp(20), dp(8), dp(20), 0)
        box.addView(et, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.rename)
            .setView(box)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val n = et.text.toString().trim()
                if (n.isEmpty()) return@setPositiveButton
                if (parent.children.any { it !== t && it.name == n }) {
                    toast(R.string.nbt_name_exists)
                    return@setPositiveButton
                }
                t.name = n
                markDirty()
                rebuild()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun duplicate(t: NbtTag, parent: NbtTag) {
        val c = Nbt.copy(t)
        if (parent.type == Nbt.COMPOUND) {
            var n = (t.name ?: "tag") + "_copy"
            var i = 2
            while (parent.children.any { it.name == n }) n = (t.name ?: "tag") + "_copy" + i++
            c.name = n
        }
        val idx = parent.children.indexOf(t)
        parent.children.add(if (idx < 0) parent.children.size else idx + 1, c)
        markDirty()
        rebuild()
    }

    private fun confirmDelete(t: NbtTag, parent: NbtTag) {
        MaterialAlertDialogBuilder(this)
            .setTitle(t.name ?: Nbt.typeNames[t.type])
            .setMessage(R.string.nbt_delete_confirm)
            .setPositiveButton(R.string.delete) { _, _ ->
                parent.children.remove(t)
                markDirty()
                rebuild()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // ------------------------------------------------------------------ save

    private fun save(after: (() -> Unit)? = null, overwrite: Boolean = false) {
        val d = doc ?: return
        if (saving) return
        saving = true
        thread {
            val changed = !overwrite && FileStamp.current(file, rootTarget) != fileStamp
            val ok = !changed && try {
                val bytes = Nbt.write(d)
                val rt = rootTarget
                if (rt != null && !RootFiles.allowed(prefs, rt, true)) {
                    false
                } else {
                    if (!backedUp) {
                        try {
                            if (rt != null) {
                                RootShell.run("cp -a ${RootShell.q(rt)} ${RootShell.q("$rt.bak")}")
                            } else if (file.exists()) {
                                file.copyTo(File(file.path + ".bak"), true)
                            }
                        } catch (e: Exception) {
                            // the backup is a courtesy: never block saving
                        }
                        backedUp = true
                    }
                    SafeWrite.replace(file) { it.write(bytes) }
                    rt == null || RootFiles.writeBack(file, rt)
                }
            } catch (e: Throwable) {
                false
            }
            val stamp = if (changed) fileStamp else FileStamp.current(file, rootTarget)
            runOnUiThread {
                saving = false
                fileStamp = stamp
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (changed) {
                    FileStamp.askOverwrite(this) { save(after, true) }
                } else if (ok) {
                    dirty = false
                    updateTitle()
                    toast(R.string.saved)
                    after?.invoke()
                } else {
                    toast(R.string.failed)
                }
            }
        }
    }

    // ------------------------------------------------------------------ adapter

    private inner class VH(
        val root: LinearLayout,
        val indent: View,
        val arrow: TextView,
        val badge: TextView,
        val name: TextView,
        val value: TextView,
        val sw: SwitchCompat
    ) : RecyclerView.ViewHolder(root)

    private inner class RowAdapter : RecyclerView.Adapter<VH>() {

        override fun getItemCount(): Int = rows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val ctx = parent.context
            val root = LinearLayout(ctx)
            root.orientation = LinearLayout.HORIZONTAL
            root.gravity = Gravity.CENTER_VERTICAL
            root.setPadding(dp(8), dp(7), dp(10), dp(7))
            root.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            val ta = ctx.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
            root.foreground = ta.getDrawable(0)
            ta.recycle()
            val indent = View(ctx)
            val arrow = TextView(ctx)
            arrow.gravity = Gravity.CENTER
            arrow.textSize = 14f
            arrow.setTextColor(attrColor(android.R.attr.textColorSecondary))
            val badge = TextView(ctx)
            badge.textSize = 10f
            badge.setTextColor(Color.WHITE)
            badge.gravity = Gravity.CENTER
            badge.setPadding(dp(6), dp(1), dp(6), dp(1))
            val col = LinearLayout(ctx)
            col.orientation = LinearLayout.VERTICAL
            val name = TextView(ctx)
            name.textSize = 15f
            name.setTextColor(attrColor(android.R.attr.textColorPrimary))
            name.maxLines = 1
            name.ellipsize = android.text.TextUtils.TruncateAt.END
            val value = TextView(ctx)
            value.textSize = 13f
            value.setTextColor(attrColor(android.R.attr.textColorSecondary))
            value.maxLines = 2
            value.ellipsize = android.text.TextUtils.TruncateAt.END
            col.addView(name)
            col.addView(value)
            val sw = SwitchCompat(ctx)
            root.addView(indent, LinearLayout.LayoutParams(0, 1))
            root.addView(arrow, LinearLayout.LayoutParams(dp(20), ViewGroup.LayoutParams.WRAP_CONTENT))
            root.addView(badge, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(8)
            })
            root.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            root.addView(sw, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            val vh = VH(root, indent, arrow, badge, name, value, sw)
            root.setOnClickListener {
                val p = vh.bindingAdapterPosition
                if (p >= 0 && p < rows.size) onRowClick(rows[p])
            }
            root.setOnLongClickListener {
                val p = vh.bindingAdapterPosition
                if (p >= 0 && p < rows.size) onRowLong(rows[p])
                true
            }
            return vh
        }

        override fun onBindViewHolder(h: VH, position: Int) {
            val r = rows[position]
            val t = r.tag
            if (t == null) {
                // the "Common settings" header
                h.root.setBackgroundColor(attrColorOr(com.google.android.material.R.attr.colorSurface, Color.TRANSPARENT))
                h.indent.layoutParams.width = 0
                h.arrow.text = if (commonOpen) "▾" else "▸"
                h.badge.visibility = View.GONE
                h.name.text = "★  " + r.label
                h.name.setTypeface(null, Typeface.BOLD)
                h.value.visibility = View.GONE
                h.sw.visibility = View.GONE
                return
            }
            h.root.setBackgroundColor(Color.TRANSPARENT)
            h.indent.layoutParams.width = dp(14) * r.depth
            h.indent.requestLayout()
            h.badge.visibility = View.VISIBLE
            h.badge.text = BADGE[t.type]
            val bg = GradientDrawable()
            bg.cornerRadius = dp(4).toFloat()
            bg.setColor(BADGE_COLOR[t.type])
            h.badge.background = bg
            h.name.setTypeface(null, if (t.isContainer) Typeface.BOLD else Typeface.NORMAL)
            val nm = nameOf(r)
            h.name.text = nm
            h.arrow.text = if (!t.isContainer) "" else if (t.expanded) "▾" else "▸"
            if (t.isContainer) {
                h.value.visibility = View.VISIBLE
                val n = t.children.size
                h.value.text = (if (!r.label.isNullOrEmpty()) r.label + "  |  " else "") + n + " " + getString(R.string.nbt_items)
                h.sw.visibility = View.GONE
            } else {
                val shown = hint(t)
                val withPath = if (!r.label.isNullOrEmpty()) r.label + "  |  " + shown else shown
                h.value.visibility = View.VISIBLE
                h.value.text = withPath
                if (isBool(t)) {
                    h.sw.setOnCheckedChangeListener(null)
                    h.sw.isChecked = ((t.value as Byte).toInt() == 1)
                    h.sw.visibility = View.VISIBLE
                    h.sw.setOnCheckedChangeListener { _, on ->
                        t.value = (if (on) 1 else 0).toByte()
                        markDirty()
                        h.value.text = hint(t)
                    }
                } else {
                    h.sw.visibility = View.GONE
                }
            }
        }

        private fun attrColorOr(attr: Int, def: Int): Int {
            val tv = android.util.TypedValue()
            if (!theme.resolveAttribute(attr, tv, true)) return def
            return if (tv.type >= android.util.TypedValue.TYPE_FIRST_COLOR_INT && tv.type <= android.util.TypedValue.TYPE_LAST_COLOR_INT) tv.data else def
        }
    }
}
