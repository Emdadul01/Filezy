package com.filezy.app.editor

/**
 * Undo / redo history made of small text replacements. Typing, backspacing and keyboard composing are merged
 * into single steps, and several edits can be grouped (replace all, indent selection, ...).
 */
class UndoManager {

    class Edit(
        @JvmField val start: Long,
        @JvmField val removed: String,
        @JvmField val added: String,
        @JvmField val selBefore: Long,
        @JvmField val selBeforeAnchor: Long,
        @JvmField var selAfter: Long,
        @JvmField var selAfterAnchor: Long,
        @JvmField var time: Long,
        @JvmField val group: Int
    ) {
        /** Set when no further typing may be merged into this step. */
        @JvmField var sealed: Boolean = false

        val size: Int get() = removed.length + added.length
    }

    private val undoStack = ArrayList<Edit>()
    private val redoStack = ArrayList<Edit>()
    private var chars = 0L
    private var nextGroup = 1
    private var openGroup = 0

    /** Number of edits (group counted per edit) applied since the document was loaded or last marked clean. */
    private var cleanDepth = 0
    private var cleanLost = false

    var onChanged: (() -> Unit)? = null

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    /** True when the document equals the state at the last [markClean]. */
    val isClean: Boolean get() = !cleanLost && undoStack.size == cleanDepth

    fun markClean() {
        cleanDepth = undoStack.size
        cleanLost = false
        breakMerge()
    }

    fun clear() {
        undoStack.clear()
        redoStack.clear()
        chars = 0
        cleanDepth = 0
        cleanLost = false
        onChanged?.invoke()
    }

    fun beginGroup() {
        if (openGroup == 0) openGroup = nextGroup++
    }

    fun endGroup() {
        openGroup = 0
    }

    /** Breaks merging so that the next edit starts a new undo step. */
    fun breakMerge() {
        val last = undoStack.lastOrNull() ?: return
        last.sealed = true
    }

    fun record(
        start: Long,
        removed: String,
        added: String,
        selBeforeCursor: Long,
        selBeforeAnchor: Long,
        selAfterCursor: Long,
        selAfterAnchor: Long,
        now: Long,
        mergeable: Boolean
    ) {
        if (removed.isEmpty() && added.isEmpty()) return
        if (redoStack.isNotEmpty()) {
            if (cleanDepth > undoStack.size) cleanLost = true
            redoStack.clear()
        }
        val last = undoStack.lastOrNull()
        if (last != null && mergeable && !last.sealed && openGroup == 0 && last.group == 0 && now - last.time < MERGE_MS) {
            // typing: insertion right after the previous insertion
            if (last.removed.isEmpty() && removed.isEmpty() && added.indexOf('\n') < 0 &&
                TextStore.advance(last.start, last.added) == start
            ) {
                replaceLast(Edit(last.start, "", last.added + added, last.selBefore, last.selBeforeAnchor, selAfterCursor, selAfterAnchor, now, 0), last)
                return
            }
            // composing / replacing exactly what the previous edit inserted
            if (last.added.isNotEmpty() && start == last.start && removed == last.added) {
                val merged = Edit(last.start, last.removed, added, last.selBefore, last.selBeforeAnchor, selAfterCursor, selAfterAnchor, now, 0)
                if (merged.removed.isEmpty() && merged.added.isEmpty()) {
                    popLast(last)
                } else {
                    replaceLast(merged, last)
                }
                return
            }
            // backspace: deletion right before the previous deletion
            if (last.added.isEmpty() && added.isEmpty() && removed.indexOf('\n') < 0 && last.removed.indexOf('\n') < 0 &&
                P.line(start) == P.line(last.start) && TextStore.advance(start, removed) == last.start
            ) {
                replaceLast(Edit(start, removed + last.removed, "", last.selBefore, last.selBeforeAnchor, selAfterCursor, selAfterAnchor, now, 0), last)
                return
            }
            // forward delete: deletion at the same place
            if (last.added.isEmpty() && added.isEmpty() && start == last.start && removed.indexOf('\n') < 0 && last.removed.indexOf('\n') < 0) {
                replaceLast(Edit(start, last.removed + removed, "", last.selBefore, last.selBeforeAnchor, selAfterCursor, selAfterAnchor, now, 0), last)
                return
            }
        }
        val e = Edit(start, removed, added, selBeforeCursor, selBeforeAnchor, selAfterCursor, selAfterAnchor, now, openGroup)
        undoStack.add(e)
        chars += e.size
        trim()
        onChanged?.invoke()
    }

    private fun replaceLast(n: Edit, old: Edit) {
        undoStack[undoStack.size - 1] = n
        chars += n.size - old.size
        onChanged?.invoke()
    }

    private fun popLast(old: Edit) {
        undoStack.removeAt(undoStack.size - 1)
        chars -= old.size
        if (cleanDepth > undoStack.size) cleanLost = true
        onChanged?.invoke()
    }

    private fun trim() {
        while (undoStack.size > 1 && (undoStack.size > MAX_STEPS || chars > MAX_CHARS)) {
            val e = undoStack.removeAt(0)
            chars -= e.size
            if (cleanDepth > 0) cleanDepth-- else cleanLost = true
        }
    }

    /** Pops the edits of the next undo step (newest first) or an empty list. */
    fun popUndo(): List<Edit> {
        if (undoStack.isEmpty()) return emptyList()
        val out = ArrayList<Edit>()
        val top = undoStack.removeAt(undoStack.size - 1)
        out.add(top)
        if (top.group != 0) {
            while (undoStack.isNotEmpty() && undoStack[undoStack.size - 1].group == top.group) {
                out.add(undoStack.removeAt(undoStack.size - 1))
            }
        }
        for (e in out) {
            chars -= e.size
            redoStack.add(e)
        }
        breakMerge()
        onChanged?.invoke()
        return out
    }

    /** Pops the edits of the next redo step (oldest first). */
    fun popRedo(): List<Edit> {
        if (redoStack.isEmpty()) return emptyList()
        val out = ArrayList<Edit>()
        val top = redoStack.removeAt(redoStack.size - 1)
        out.add(top)
        if (top.group != 0) {
            while (redoStack.isNotEmpty() && redoStack[redoStack.size - 1].group == top.group) {
                out.add(redoStack.removeAt(redoStack.size - 1))
            }
        }
        for (e in out) {
            chars += e.size
            undoStack.add(e)
            e.sealed = true
        }
        onChanged?.invoke()
        return out
    }

    companion object {
        private const val MERGE_MS = 1500L
        private const val MAX_STEPS = 5000
        private const val MAX_CHARS = 6_000_000L
    }
}
