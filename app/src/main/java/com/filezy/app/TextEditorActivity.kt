package com.filezy.app

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import com.filezy.app.editor.CodeEditorView
import com.filezy.app.editor.DocIO
import com.filezy.app.editor.DocInfo
import com.filezy.app.editor.EditorTheme
import com.filezy.app.editor.FindOptions
import com.filezy.app.editor.Finder
import com.filezy.app.editor.LangDetect
import com.filezy.app.editor.Language
import com.filezy.app.editor.Languages
import com.filezy.app.editor.P
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import kotlin.concurrent.thread

/**
 * Text / code editor. The heavy lifting is done by [CodeEditorView]; this class loads and saves the file, detects the
 * language, and hosts the find bar, symbol bar and menus.
 */
class TextEditorActivity : AppCompatActivity(), CodeEditorView.Host {

    companion object {
        const val EXTRA_PATH = "path"
        const val MAX_EDIT = 16L * 1024 * 1024
        private val SIZES = floatArrayOf(12f, 14f, 17f, 20f)
        private const val COUNT_LIMIT_CHARS = 3_000_000
        private val SYMBOLS = listOf(
            "{", "}", "(", ")", "[", "]", "<", ">", ";", ":", "\"", "'", "=", "+", "-", "*", "/", "\\", "|", "&",
            "!", "_", "#", "$", "%", "?", ",", ".", "~", "@", "^", "`"
        )
    }

    private lateinit var prefs: Prefs
    private lateinit var editor: CodeEditorView
    private lateinit var file: File
    private var rootTarget: String? = null
    private val displayName: String get() = rootTarget?.let { File(it).name } ?: file.name
    private lateinit var findBar: View
    private lateinit var findInput: EditText
    private lateinit var replaceInput: EditText
    private lateinit var findCase: CheckBox
    private lateinit var findWord: CheckBox
    private lateinit var findRegex: CheckBox
    private lateinit var findInfo: TextView
    private lateinit var statusText: TextView
    private lateinit var loadingView: View
    private lateinit var symbolScroll: View
    private var menuRef: Menu? = null

    private var info: DocInfo? = null
    private var loaded = false
    private var forceDirty = false
    private var discarding = false
    private var draftPending = false
    private var lastDirty = false
    private var fileStamp: FileStamp? = null
    private var saving = false
    private var keepStaged = false

    /** Language chosen by the user, or null for automatic detection. */
    private var manualLang: Language? = null
    private var detectedLang: Language = Languages.PLAIN
    private var detectedByContent = false

    private val ui = Handler(Looper.getMainLooper())
    private var statusPosted = false
    private val statusRunnable = Runnable {
        statusPosted = false
        updateStatus()
    }
    private val countRunnable = Runnable { applyFind(jump = false) }

    // ------------------------------------------------------------------ create

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        val reqPath = intent.getStringExtra(EXTRA_PATH) ?: ""
        RootFiles.open(this, prefs, reqPath, { setContentView(ProgressBar(this)) }) { ready, target ->
            file = ready
            rootTarget = target
            openEditor()
        }
    }

    private fun openEditor() {
        if (file.isFile && file.length() > MAX_EDIT) {
            keepStaged = true // the large file viewer reads the staged copy
            startActivity(Intent(this, LargeTextActivity::class.java).putExtra(LargeTextActivity.EXTRA_PATH, file.path))
            finish()
            return
        }
        if (prefs.editorClassic) {
            startActivity(Intent(this, ClassicEditorActivity::class.java).putExtra(EXTRA_PATH, rootTarget ?: file.path))
            finish()
            return
        }
        setContentView(R.layout.activity_code_editor)
        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = displayName

        editor = findViewById(R.id.editor)
        findBar = findViewById(R.id.findBar)
        findInput = findViewById(R.id.findInput)
        replaceInput = findViewById(R.id.replaceInput)
        findCase = findViewById(R.id.findCase)
        findWord = findViewById(R.id.findWord)
        findRegex = findViewById(R.id.findRegex)
        findInfo = findViewById(R.id.findInfo)
        statusText = findViewById(R.id.statusText)
        loadingView = findViewById(R.id.loading)
        symbolScroll = findViewById(R.id.symbolScroll)

        applyTheme()
        editor.host = this
        editor.showLineNumbers = prefs.editorLines
        editor.wrapLines = prefs.editorWrap
        editor.textSizeSp = currentTextSize()
        editor.isEnabled = false
        buildSymbolBar()
        setupFindBar()
        statusText.setOnClickListener { pickLanguage() }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (findBar.visibility == View.VISIBLE) {
                    closeFind()
                } else {
                    tryExit()
                }
            }
        })

        load()
    }

    private fun isNight(): Boolean =
        (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    private fun applyTheme() {
        editor.theme = if (isNight()) EditorTheme.DARK else EditorTheme.LIGHT
    }

    private fun currentTextSize(): Float {
        val idx = prefs.editorSize.coerceIn(0, SIZES.size - 1)
        return if (prefs.editorTextSp > 0 && prefs.editorTextSpFor == idx) prefs.editorTextSp.toFloat() else SIZES[idx]
    }

    // ------------------------------------------------------------------ load

    private fun draftFile(): File {
        val dir = File(cacheDir, "editor_drafts")
        val key = File(rootTarget ?: file.absolutePath)
        return File(dir, Integer.toHexString(key.path.hashCode()) + "_" + key.name.take(40))
    }

    private fun load() {
        thread(name = "editor-load") {
            var failed = false
            var loadedDoc: DocIO.Loaded? = null
            var lang: LangDetect.Result? = null
            var draft: DocIO.Loaded? = null
            var draftCursor = 0
            var changedOutside = false
            try {
                fileStamp = FileStamp.current(file, rootTarget)
                if (file.exists()) {
                    val l = DocIO.load(file)
                    loadedDoc = l
                    lang = LangDetect.detect(file.name, l.sample, l.lines.size <= 400)
                } else {
                    loadedDoc = DocIO.Loaded(arrayListOf(""), DocInfo(Charsets.UTF_8, null, "\n", "    "), "")
                    lang = LangDetect.detect(file.name, "", true)
                }
                // unsaved text is never thrown away here: if the file changed meanwhile, the person chooses
                val d = draftFile()
                val meta = File(d.path + ".meta")
                if (d.isFile && meta.isFile) {
                    val m = meta.readLines()
                    val saved = DocIO.load(d)
                    changedOutside = m.getOrNull(0)?.toLongOrNull() != (fileStamp?.mtime ?: 0L)
                    if (changedOutside && saved.lines == loadedDoc?.lines) {
                        d.delete() // same text as the file: nothing to choose
                        meta.delete()
                    } else {
                        draft = saved
                        draftCursor = m.getOrNull(1)?.toIntOrNull() ?: 0
                    }
                }
            } catch (e: Throwable) {
                failed = true
            }
            val doc = loadedDoc
            val det = lang
            val dr = draft
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (failed || doc == null || det == null) {
                    Toast.makeText(this, R.string.failed, Toast.LENGTH_SHORT).show()
                    finish()
                    return@runOnUiThread
                }
                info = doc.info
                detectedLang = det.language
                detectedByContent = det.byContent
                editor.loadDocument(doc.lines, effectiveLanguage(), doc.info.indentUnit)
                val rt = rootTarget
                if (rt != null && !RootFiles.allowed(prefs, rt, true)) editor.readOnly = true
                if (doc.info.hasNul) {
                    editor.readOnly = true
                    Toast.makeText(this, R.string.editor_binary, Toast.LENGTH_LONG).show()
                }
                if (dr != null) {
                    if (changedOutside) draftPending = true else applyDraft(dr.lines, draftCursor)
                }
                loaded = true
                loadingView.visibility = View.GONE
                editor.isEnabled = true
                editor.requestFocus()
                lastDirty = isDirty()
                updateTitle()
                updateUndoState()
                updateStatus()
                if (dr != null && draftPending) askDraft(dr.lines, draftCursor)
            }
        }
    }

    private fun applyDraft(lines: List<String>, cursor: Int) {
        editor.core.replaceRange(0L, editor.doc.end(), lines.joinToString("\n"))
        editor.core.setCursor(editor.doc.posOf(cursor))
        editor.core.undo.breakMerge()
        Toast.makeText(this, R.string.editor_recovered, Toast.LENGTH_SHORT).show()
    }

    private fun askDraft(lines: List<String>, cursor: Int) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.editor_draft_title)
            .setMessage(R.string.editor_draft_message)
            .setPositiveButton(R.string.editor_draft_mine) { _, _ ->
                draftPending = false
                applyDraft(lines, cursor)
                onDocumentChanged()
            }
            .setNegativeButton(R.string.editor_draft_disk) { _, _ ->
                draftPending = false
                deleteDraft()
            }
            // Back / tap outside: leave the editor and keep the draft for next time
            .setOnCancelListener { finish() }
            .show()
    }

    private fun effectiveLanguage(): Language {
        manualLang?.let { return it }
        return if (prefs.editorHighlight) detectedLang else Languages.PLAIN
    }

    // ------------------------------------------------------------------ editor host

    override fun onDocumentChanged() {
        if (!loaded) return
        val d = isDirty()
        if (d != lastDirty) {
            lastDirty = d
            updateTitle()
        }
        updateUndoState()
        scheduleStatus()
        if (findBar.visibility == View.VISIBLE && editor.findOptions != null) {
            ui.removeCallbacks(countRunnable)
            ui.postDelayed(countRunnable, 400)
        }
    }

    override fun onCaretMoved() {
        scheduleStatus()
    }

    override fun onTextSizeChanged(sp: Float) {
        prefs.editorTextSpFor = prefs.editorSize.coerceIn(0, SIZES.size - 1)
        prefs.editorTextSp = Math.round(sp)
    }

    override fun onShortcut(id: Int) {
        when (id) {
            CodeEditorView.SHORTCUT_SAVE -> save()
            CodeEditorView.SHORTCUT_FIND -> showFind()
            CodeEditorView.SHORTCUT_GOTO -> askGoto()
        }
    }

    private fun isDirty(): Boolean = loaded && (forceDirty || !editor.core.undo.isClean)

    private fun updateTitle() {
        title = (if (isDirty()) "* " else "") + displayName
    }

    private fun scheduleStatus() {
        if (statusPosted) return
        statusPosted = true
        ui.postDelayed(statusRunnable, 60)
    }

    private fun updateStatus() {
        if (!loaded) return
        val core = editor.core
        val sb = StringBuilder()
        sb.append("Ln ").append(editor.cursorLine + 1).append(", Col ").append(editor.cursorColumn + 1)
        if (core.hasSelection) {
            val a = core.selStart
            val b = core.selEnd
            sb.append(" (")
            if (P.line(a) == P.line(b)) {
                sb.append(getString(R.string.editor_status_selected, P.col(b) - P.col(a)))
            } else {
                sb.append(getString(R.string.editor_status_lines, P.line(b) - P.line(a) + 1))
            }
            sb.append(')')
        }
        val lang = editor.language
        sb.append("  ·  ").append(lang.name)
        if (manualLang == null && detectedByContent) sb.append(" (auto)")
        info?.let {
            sb.append("  ·  ").append(it.charsetName).append("  ·  ").append(it.eolName)
        }
        statusText.text = sb
    }

    private fun updateUndoState() {
        val m = menuRef ?: return
        m.findItem(R.id.action_undo)?.isEnabled = editor.core.undo.canUndo
        m.findItem(R.id.action_redo)?.isEnabled = editor.core.undo.canRedo
        m.findItem(R.id.action_save)?.isEnabled = loaded && !editor.readOnly
    }

    // ------------------------------------------------------------------ language

    private fun pickLanguage() {
        if (!loaded) return
        val all = Languages.all
        val names = ArrayList<String>()
        names.add(getString(R.string.editor_auto_detected, detectedLang.name))
        for (l in all) names.add(l.name)
        val cur = manualLang
        val checked = if (cur == null) 0 else all.indexOfFirst { it.id == cur.id } + 1
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.editor_language)
            .setSingleChoiceItems(names.toTypedArray(), checked) { d, which ->
                manualLang = if (which == 0) null else all[which - 1]
                editor.setLanguage(effectiveLanguage())
                updateStatus()
                d.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** After saving, a file that was empty / unknown may now have recognisable content. */
    private fun redetectLanguage() {
        if (manualLang != null || !prefs.editorHighlight) return
        if (detectedLang !== Languages.PLAIN && !Languages.isGenericTextName(file.name)) return
        val sb = StringBuilder()
        val doc = editor.doc
        var i = 0
        while (i < minOf(doc.lineCount, 400) && sb.length < 16000) {
            if (i > 0) sb.append('\n')
            val t = doc.text(i)
            sb.append(if (t.length > 400) t.substring(0, 400) else t)
            i++
        }
        val r = LangDetect.detect(file.name, sb.toString(), doc.lineCount <= 400)
        if (r.language !== detectedLang) {
            detectedLang = r.language
            detectedByContent = r.byContent
            editor.setLanguage(effectiveLanguage())
            updateStatus()
        }
    }

    // ------------------------------------------------------------------ symbol bar

    private fun buildSymbolBar() {
        val bar = findViewById<LinearLayout>(R.id.symbolBar)
        val dp = resources.displayMetrics.density
        fun addKey(label: String, wide: Boolean, action: () -> Unit) {
            val tv = TextView(this)
            tv.text = label
            tv.gravity = Gravity.CENTER
            tv.textSize = 16f
            tv.isFocusable = false
            tv.isFocusableInTouchMode = false
            tv.minWidth = ((if (wide) 56 else 38) * dp).toInt()
            tv.setPadding((6 * dp).toInt(), 0, (6 * dp).toInt(), 0)
            val out = android.util.TypedValue()
            theme.resolveAttribute(android.R.attr.selectableItemBackground, out, true)
            tv.setBackgroundResource(out.resourceId)
            tv.setTextColor(statusText.textColors)
            tv.setOnClickListener { action() }
            bar.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        addKey("⇥", true) { editor.typeTab() }
        for (s in SYMBOLS) addKey(s, false) { editor.insert(s) }
    }

    // ------------------------------------------------------------------ find / replace

    private fun setupFindBar() {
        findInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}

            override fun afterTextChanged(s: Editable?) {
                applyFind(jump = true)
            }
        })
        val toggled = { _: android.widget.CompoundButton, _: Boolean -> applyFind(jump = true) }
        findCase.setOnCheckedChangeListener(toggled)
        findWord.setOnCheckedChangeListener(toggled)
        findRegex.setOnCheckedChangeListener(toggled)
        findViewById<Button>(R.id.findNext).setOnClickListener { step(true) }
        findViewById<Button>(R.id.findPrev).setOnClickListener { step(false) }
        findInput.setOnEditorActionListener { _, _, _ ->
            step(true)
            true
        }
        findViewById<Button>(R.id.replaceOne).setOnClickListener {
            editor.replaceCurrent(replaceInput.text.toString())
            applyFind(jump = false)
        }
        findViewById<Button>(R.id.replaceAll).setOnClickListener {
            val n = editor.replaceAll(replaceInput.text.toString())
            findInfo.text = getString(R.string.editor_replaced, n)
        }
    }

    private fun options(): FindOptions? {
        val q = findInput.text.toString()
        if (q.isEmpty()) return null
        return FindOptions(q, findCase.isChecked, findRegex.isChecked, findWord.isChecked)
    }

    /** Applies the find bar to the editor: highlights matches, optionally jumps to the first one at / after the caret. */
    private fun applyFind(jump: Boolean) {
        if (findBar.visibility != View.VISIBLE) return
        val o = options()
        editor.findOptions = o
        if (o == null) {
            findInfo.text = ""
            return
        }
        if (!o.isValid) {
            findInfo.text = getString(R.string.editor_bad_regex)
            return
        }
        if (jump) {
            val core = editor.core
            if (core.hasSelection) core.setCursor(core.selStart)
            editor.findNext(true)
        }
        if (editor.doc.length > COUNT_LIMIT_CHARS) {
            findInfo.text = ""
            return
        }
        val n = Finder.count(editor.doc, o, 9999)
        findInfo.text = when {
            n == 0 -> getString(R.string.editor_no_match)
            n >= 9999 -> getString(R.string.editor_matches, 9999) + "+"
            else -> getString(R.string.editor_matches, n)
        }
    }

    private fun step(forward: Boolean) {
        val o = options() ?: return
        editor.findOptions = o
        if (!o.isValid) {
            findInfo.text = getString(R.string.editor_bad_regex)
            return
        }
        if (!editor.findNext(forward)) findInfo.text = getString(R.string.editor_no_match)
    }

    private fun showFind() {
        findBar.visibility = View.VISIBLE
        val core = editor.core
        if (core.hasSelection && P.line(core.selStart) == P.line(core.selEnd)) {
            val t = core.selectedText()
            if (t.length < 200) findInput.setText(t)
        }
        findInput.requestFocus()
        findInput.selectAll()
        applyFind(jump = false)
    }

    private fun closeFind() {
        findBar.visibility = View.GONE
        editor.findOptions = null
        editor.requestFocus()
    }

    // ------------------------------------------------------------------ save / exit

    private fun tryExit() {
        if (saving) return
        if (!isDirty()) {
            finish()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setMessage(R.string.unsaved_changes)
            .setPositiveButton(R.string.save) { _, _ -> save({ finish() }) }
            .setNegativeButton(R.string.discard) { _, _ ->
                discarding = true
                deleteDraft()
                finish()
            }
            .setNeutralButton(R.string.cancel, null)
            .show()
    }

    private fun save(after: (() -> Unit)? = null, overwrite: Boolean = false) {
        if (info == null || !loaded || editor.readOnly || saving) return
        saving = true
        thread(name = "editor-check") {
            val changed = !overwrite && FileStamp.current(file, rootTarget) != fileStamp
            runOnUiThread {
                if (changed) {
                    saving = false
                    if (!isFinishing && !isDestroyed) FileStamp.askOverwrite(this) { save(after, true) }
                } else {
                    write(after)
                }
            }
        }
    }

    private fun write(after: (() -> Unit)?) {
        val inf = info ?: return
        val text = editor.fullText(inf.eol)
        // The state that is being written is now the clean state; a failed write marks the document dirty again.
        editor.core.undo.markClean()
        forceDirty = false
        lastDirty = false
        updateTitle()
        thread(name = "editor-save") {
            val r = DocIO.save(file, text, inf)
            val rt = rootTarget
            val saved = r.ok && (rt == null || RootFiles.writeBack(file, rt))
            // after a failed root write the target was restored, which gives it a new time
            val stamp = if (saved || (r.ok && rt != null)) FileStamp.current(file, rt) else fileStamp
            runOnUiThread {
                saving = false
                fileStamp = stamp
                if (saved) {
                    deleteDraft()
                    if (isDirty()) writeDraft() // edited while the save was running
                    Toast.makeText(this, if (r.charsetChanged) R.string.editor_saved_utf8 else R.string.saved, Toast.LENGTH_SHORT).show()
                    redetectLanguage()
                    updateStatus()
                    after?.invoke()
                } else {
                    forceDirty = true
                    lastDirty = true
                    updateTitle()
                    writeDraft()
                    Toast.makeText(this, R.string.failed, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    // ------------------------------------------------------------------ draft (unsaved changes survive recreation / process death)

    private fun deleteDraft() {
        val d = draftFile()
        d.delete()
        File(d.path + ".meta").delete()
    }

    private fun writeDraft() {
        val inf = info ?: return
        try {
            val d = draftFile()
            d.parentFile?.mkdirs()
            d.writeText(editor.fullText("\n"))
            File(d.path + ".meta").writeText("${fileStamp?.mtime ?: 0L}\n${editor.doc.offsetOf(editor.core.cursor)}\n")
        } catch (e: Exception) {
            // best effort
        }
    }

    override fun onStop() {
        if (loaded && !discarding && !draftPending) {
            if (isDirty() || saving) writeDraft() else deleteDraft()
        }
        super.onStop()
    }

    private fun checkSyntax() {
        val err = SyntaxCheck.check(editor.fullText("\n"), !file.name.lowercase().endsWith(".py"))
        android.app.AlertDialog.Builder(this)
            .setTitle(if (err == null) "\u2705 Syntax OK" else "\u274C Syntax error")
            .setMessage(err ?: "Basic check e kono vul paowa jay nai.")
            .setPositiveButton(android.R.string.ok, null)
            .apply {
                val line = err?.let { Regex("Line (\\d+)").find(it)?.groupValues?.get(1)?.toInt() }
                if (line != null) setNeutralButton("Line e jao") { _, _ -> editor.gotoLine(line) }
            }.show()
    }

    // ------------------------------------------------------------------ menu

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        if (!::editor.isInitialized) return false
        menuInflater.inflate(R.menu.code_editor_menu, menu)
        menuRef = menu
        menu.findItem(R.id.action_wrap)?.isChecked = editor.wrapLines
        menu.findItem(R.id.action_lines)?.isChecked = editor.showLineNumbers
        val n = file.name.lowercase()
        menu.findItem(R.id.action_syntax)?.isVisible = listOf(".py", ".lua", ".luau").any { n.endsWith(it) }
        updateUndoState()
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_save -> save()
            R.id.action_undo -> editor.undo()
            R.id.action_redo -> editor.redo()
            R.id.action_find -> if (findBar.visibility == View.VISIBLE) closeFind() else showFind()
            R.id.action_language -> pickLanguage()
            R.id.action_goto -> askGoto()
            R.id.action_syntax -> checkSyntax()
            R.id.action_comment -> editor.toggleComment()
            R.id.action_eol -> pickEol()
            R.id.action_wrap -> {
                editor.wrapLines = !editor.wrapLines
                prefs.editorWrap = editor.wrapLines
                item.isChecked = editor.wrapLines
            }
            R.id.action_lines -> {
                editor.showLineNumbers = !editor.showLineNumbers
                prefs.editorLines = editor.showLineNumbers
                item.isChecked = editor.showLineNumbers
            }
            R.id.action_size_up -> changeSize(1f)
            R.id.action_size_down -> changeSize(-1f)
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    private fun changeSize(delta: Float) {
        editor.textSizeSp = editor.textSizeSp + delta
        onTextSizeChanged(editor.textSizeSp)
    }

    private fun pickEol() {
        val inf = info ?: return
        val names = arrayOf("LF (Unix)", "CRLF (Windows)", "CR (old Mac)")
        val values = arrayOf("\n", "\r\n", "\r")
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.editor_eol)
            .setSingleChoiceItems(names, values.indexOf(inf.eol).coerceAtLeast(0)) { d, which ->
                if (values[which] != inf.eol) {
                    inf.eol = values[which]
                    inf.mixedEol = false
                    forceDirty = true
                    lastDirty = true
                    updateTitle()
                    updateStatus()
                }
                d.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun askGoto() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = getString(R.string.line_number) + " (1-" + editor.doc.lineCount + ")"
            setSingleLine()
        }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val box = FrameLayout(this).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(input, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.editor_goto)
            .setView(box)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val n = input.text.toString().toIntOrNull() ?: return@setPositiveButton
                editor.requestFocus()
                editor.gotoLine(n)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    override fun onSupportNavigateUp(): Boolean {
        tryExit()
        return true
    }

    override fun onDestroy() {
        ui.removeCallbacksAndMessages(null)
        if (rootTarget != null && !keepStaged && !saving) RootFiles.discard(this, file)
        super.onDestroy()
    }
}
