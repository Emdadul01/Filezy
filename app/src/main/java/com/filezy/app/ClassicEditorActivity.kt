package com.filezy.app

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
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
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import kotlin.concurrent.thread

/** Classic text editor (previous engine, kept as a fallback), line numbers, find / replace, undo / redo. */
class ClassicEditorActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PATH = "path"
        const val MAX_EDIT = 8L * 1024 * 1024
        private const val MAX_HIGHLIGHT = 300_000
        private val SIZES = floatArrayOf(12f, 14f, 17f, 20f)
    }

    private class SyntaxSpan(color: Int) : ForegroundColorSpan(color)
    private class MatchSpan(color: Int) : BackgroundColorSpan(color)

    private lateinit var prefs: Prefs
    private lateinit var edit: CodeEditText
    private lateinit var file: File
    private var rootTarget: String? = null
    private val displayName: String get() = rootTarget?.let { File(it).name } ?: file.name
    private lateinit var undo: UndoHelper
    private lateinit var findBar: View
    private lateinit var findInput: EditText
    private lateinit var replaceInput: EditText
    private lateinit var findCase: CheckBox
    private lateinit var findInfo: TextView
    private var menuRef: Menu? = null
    private var saved = ""
    private var loaded = false
    private var saving = false
    private var keepStaged = false
    private var fileStamp: FileStamp? = null
    private var lang: SyntaxHighlighter.Lang? = null
    private var dark = false
    private var highlightVersion = 0
    private val handler = Handler(Looper.getMainLooper())
    private val highlightRunnable = Runnable { runHighlight() }
    private var currentStart = -1
    private var searchPos = 0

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
            keepStaged = true
            startActivity(Intent(this, LargeTextActivity::class.java).putExtra(LargeTextActivity.EXTRA_PATH, file.path))
            finish()
            return
        }
        setContentView(R.layout.activity_editor)
        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = displayName

        dark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        lang = if (prefs.editorHighlight) SyntaxHighlighter.langFor(file.extension) else null

        edit = findViewById(R.id.editor)
        edit.lineNumbers = prefs.editorLines
        edit.wrap = prefs.editorWrap
        edit.textSize = SIZES[prefs.editorSize.coerceIn(0, SIZES.size - 1)]
        undo = UndoHelper(edit)
        undo.onChanged = { updateUndoState() }

        findBar = findViewById(R.id.findBar)
        findInput = findViewById(R.id.findInput)
        replaceInput = findViewById(R.id.replaceInput)
        findCase = findViewById(R.id.findCase)
        findInfo = findViewById(R.id.findInfo)
        setupFindBar()

        edit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}

            override fun afterTextChanged(s: Editable?) {
                if (!loaded) return
                title = (if (isDirty()) "* " else "") + displayName
                highlightVersion++
                handler.removeCallbacks(highlightRunnable)
                handler.postDelayed(highlightRunnable, 500)
            }
        })

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (findBar.visibility == View.VISIBLE) {
                    findBar.visibility = View.GONE
                    clearMatches()
                } else {
                    tryExit()
                }
            }
        })

        thread {
            fileStamp = FileStamp.current(file, rootTarget)
            val text = try {
                file.readText()
            } catch (e: Exception) {
                null
            }
            runOnUiThread {
                if (text == null) {
                    Toast.makeText(this, R.string.failed, Toast.LENGTH_SHORT).show()
                    finish()
                } else {
                    edit.setText(text)
                    saved = text
                    loaded = true
                    undo.attach()
                    undo.clear()
                    runHighlight()
                }
            }
        }
    }

    private fun isDirty(): Boolean = loaded && edit.text.toString() != saved

    // ---------------------------------------------------------------- highlighting

    private fun runHighlight() {
        val l = lang ?: return
        if (!loaded || edit.text!!.length > MAX_HIGHLIGHT) return
        val snapshot = edit.text.toString()
        val v = highlightVersion
        thread {
            val spans = SyntaxHighlighter.highlight(snapshot, l, dark)
            runOnUiThread {
                if (v != highlightVersion || isFinishing) return@runOnUiThread
                val ed = edit.text!!
                for (old in ed.getSpans(0, ed.length, SyntaxSpan::class.java)) ed.removeSpan(old)
                for (s in spans) {
                    if (s.end <= ed.length) ed.setSpan(SyntaxSpan(s.color), s.start, s.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
        }
    }

    // ---------------------------------------------------------------- find / replace

    private fun setupFindBar() {
        findInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}

            override fun afterTextChanged(s: Editable?) {
                searchPos = 0
                currentStart = -1
                markMatches()
            }
        })
        findCase.setOnCheckedChangeListener { _, _ -> markMatches() }
        findViewById<Button>(R.id.findNext).setOnClickListener { findNext(true) }
        findViewById<Button>(R.id.findPrev).setOnClickListener { findNext(false) }
        findInput.setOnEditorActionListener { _, _, _ ->
            findNext(true)
            true
        }
        findViewById<Button>(R.id.replaceOne).setOnClickListener { replaceOne() }
        findViewById<Button>(R.id.replaceAll).setOnClickListener { replaceAll() }
    }

    private fun clearMatches() {
        val ed = edit.text!!
        for (old in ed.getSpans(0, ed.length, MatchSpan::class.java)) ed.removeSpan(old)
    }

    private fun markMatches() {
        clearMatches()
        val q = findInput.text.toString()
        if (q.isEmpty()) {
            findInfo.text = ""
            return
        }
        val text = edit.text.toString()
        val ic = !findCase.isChecked
        var count = 0
        var i = text.indexOf(q, 0, ic)
        val ed = edit.text!!
        while (i >= 0) {
            if (count < 1500) ed.setSpan(MatchSpan(0x66FFEB3B), i, i + q.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            count++
            i = text.indexOf(q, i + maxOf(1, q.length), ic)
        }
        findInfo.text = if (count == 0) getString(R.string.editor_no_match) else getString(R.string.editor_matches, count)
    }

    private fun findNext(forward: Boolean) {
        val q = findInput.text.toString()
        if (q.isEmpty()) return
        val text = edit.text.toString()
        val ic = !findCase.isChecked
        var idx = if (forward) {
            text.indexOf(q, searchPos.coerceIn(0, text.length), ic)
        } else {
            text.lastIndexOf(q, (if (currentStart > 0) currentStart - 1 else text.length), ic)
        }
        if (idx < 0) {
            idx = if (forward) text.indexOf(q, 0, ic) else text.lastIndexOf(q, text.length, ic)
        }
        if (idx < 0) {
            findInfo.text = getString(R.string.editor_no_match)
            return
        }
        currentStart = idx
        searchPos = idx + q.length
        edit.setSelection(idx, idx + q.length)
        edit.bringPointIntoView(idx)
        edit.requestFocus()
    }

    private fun replaceOne() {
        val q = findInput.text.toString()
        if (q.isEmpty()) return
        val text = edit.text!!
        val ic = !findCase.isChecked
        val sel = edit.selectionStart
        if (sel >= 0 && edit.selectionEnd - sel == q.length && text.toString().regionMatches(sel, q, 0, q.length, ic)) {
            val repl = replaceInput.text.toString()
            text.replace(sel, sel + q.length, repl)
            searchPos = sel + repl.length
            currentStart = -1
            markMatches()
        }
        findNext(true)
    }

    private fun replaceAll() {
        val q = findInput.text.toString()
        if (q.isEmpty()) return
        val repl = replaceInput.text.toString()
        val ic = !findCase.isChecked
        val text = edit.text.toString()
        val newText = text.replace(q, repl, ic)
        if (newText != text) {
            edit.text!!.replace(0, edit.text!!.length, newText)
        }
        markMatches()
    }

    // ---------------------------------------------------------------- save / exit

    private fun tryExit() {
        if (saving) return
        if (!isDirty()) {
            finish()
            return
        }
        MaterialAlertDialogBuilder(this)
            .setMessage(R.string.unsaved_changes)
            .setPositiveButton(R.string.save) { _, _ -> save({ finish() }) }
            .setNegativeButton(R.string.discard) { _, _ -> finish() }
            .setNeutralButton(R.string.cancel, null)
            .show()
    }

    private fun save(after: (() -> Unit)? = null, overwrite: Boolean = false) {
        if (!loaded || saving) return
        saving = true
        val text = edit.text.toString()
        thread {
            val rt = rootTarget
            val changed = !overwrite && FileStamp.current(file, rt) != fileStamp
            val ok = !changed && try {
                if (rt != null && !RootFiles.allowed(prefs, rt, true)) {
                    false
                } else {
                    SafeWrite.replace(file) { it.write(text.toByteArray()) }
                    rt == null || RootFiles.writeBack(file, rt)
                }
            } catch (e: Exception) {
                false
            }
            val stamp = if (changed) fileStamp else FileStamp.current(file, rt)
            runOnUiThread {
                saving = false
                fileStamp = stamp
                if (changed) {
                    if (!isFinishing && !isDestroyed) FileStamp.askOverwrite(this) { save(after, true) }
                } else if (ok) {
                    saved = text
                    title = (if (isDirty()) "* " else "") + displayName
                    Toast.makeText(this, R.string.saved, Toast.LENGTH_SHORT).show()
                    after?.invoke()
                } else {
                    Toast.makeText(this, R.string.failed, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    // ---------------------------------------------------------------- menu

    private fun updateUndoState() {
        val m = menuRef ?: return
        m.findItem(R.id.action_undo)?.isEnabled = undo.canUndo
        m.findItem(R.id.action_redo)?.isEnabled = undo.canRedo
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        if (!::undo.isInitialized) return false
        menuInflater.inflate(R.menu.editor_menu, menu)
        menuRef = menu
        menu.findItem(R.id.action_wrap)?.isChecked = prefs.editorWrap
        menu.findItem(R.id.action_lines)?.isChecked = prefs.editorLines
        updateUndoState()
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_save -> save()
            R.id.action_undo -> undo.undo()
            R.id.action_redo -> undo.redo()
            R.id.action_find -> {
                if (findBar.visibility == View.VISIBLE) {
                    findBar.visibility = View.GONE
                    clearMatches()
                } else {
                    findBar.visibility = View.VISIBLE
                    findInput.requestFocus()
                    markMatches()
                }
            }
            R.id.action_goto -> askGoto()
            R.id.action_wrap -> {
                edit.wrap = !edit.wrap
                prefs.editorWrap = edit.wrap
                item.isChecked = edit.wrap
            }
            R.id.action_lines -> {
                edit.lineNumbers = !edit.lineNumbers
                prefs.editorLines = edit.lineNumbers
                item.isChecked = edit.lineNumbers
            }
            R.id.action_size_up -> changeSize(1)
            R.id.action_size_down -> changeSize(-1)
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    private fun changeSize(delta: Int) {
        val n = (prefs.editorSize + delta).coerceIn(0, SIZES.size - 1)
        prefs.editorSize = n
        edit.textSize = SIZES[n]
    }

    private fun askGoto() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = getString(R.string.line_number)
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
                val l = edit.layout ?: return@setPositiveButton
                val line = n.coerceIn(1, maxOf(1, edit.lineCount))
                val off = l.getLineStart(line - 1)
                edit.requestFocus()
                edit.setSelection(off)
                edit.bringPointIntoView(off)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    override fun onSupportNavigateUp(): Boolean {
        tryExit()
        return true
    }

    override fun onDestroy() {
        handler.removeCallbacks(highlightRunnable)
        if (rootTarget != null && !keepStaged && !saving) RootFiles.discard(this, file)
        super.onDestroy()
    }
}
