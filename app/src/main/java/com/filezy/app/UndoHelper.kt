package com.filezy.app

import android.text.Editable
import android.text.TextWatcher
import android.widget.EditText

/** Undo / redo for an EditText (the platform one is too limited). */
class UndoHelper(private val edit: EditText) {

    private class Change(val start: Int, val removed: String, val added: String, val time: Long)

    private val undoStack = ArrayList<Change>()
    private val redoStack = ArrayList<Change>()
    private var applying = false
    private var pendingStart = 0
    private var pendingRemoved = ""
    var onChanged: (() -> Unit)? = null

    private val watcher = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {
            if (applying) return
            pendingStart = start
            pendingRemoved = s.subSequence(start, start + count).toString()
        }

        override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
            if (applying) return
            val added = s.subSequence(start, start + count).toString()
            record(Change(pendingStart, pendingRemoved, added, System.currentTimeMillis()))
        }

        override fun afterTextChanged(s: Editable) {}
    }

    fun attach() {
        edit.addTextChangedListener(watcher)
    }

    fun clear() {
        undoStack.clear()
        redoStack.clear()
        onChanged?.invoke()
    }

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    private fun record(c: Change) {
        redoStack.clear()
        val last = undoStack.lastOrNull()
        if (last != null && c.time - last.time < 1000) {
            // typing: merge adjacent insertions
            if (last.removed.isEmpty() && c.removed.isEmpty() && last.start + last.added.length == c.start &&
                !c.added.contains('\n')
            ) {
                undoStack[undoStack.size - 1] = Change(last.start, "", last.added + c.added, c.time)
                onChanged?.invoke()
                return
            }
            // backspace: merge adjacent deletions
            if (last.added.isEmpty() && c.added.isEmpty() && c.start + c.removed.length == last.start) {
                undoStack[undoStack.size - 1] = Change(c.start, c.removed + last.removed, "", c.time)
                onChanged?.invoke()
                return
            }
        }
        undoStack.add(c)
        if (undoStack.size > 400) undoStack.removeAt(0)
        onChanged?.invoke()
    }

    fun undo() {
        if (undoStack.isEmpty()) return
        val c = undoStack.removeAt(undoStack.size - 1)
        applying = true
        edit.text.replace(c.start, c.start + c.added.length, c.removed)
        edit.setSelection((c.start + c.removed.length).coerceIn(0, edit.text.length))
        applying = false
        redoStack.add(c)
        onChanged?.invoke()
    }

    fun redo() {
        if (redoStack.isEmpty()) return
        val c = redoStack.removeAt(redoStack.size - 1)
        applying = true
        edit.text.replace(c.start, c.start + c.removed.length, c.added)
        edit.setSelection((c.start + c.added.length).coerceIn(0, edit.text.length))
        applying = false
        undoStack.add(c)
        onChanged?.invoke()
    }
}
