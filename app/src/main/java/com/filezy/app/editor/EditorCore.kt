package com.filezy.app.editor

/**
 * Editing logic that does not depend on any Android class: selection, typing, deleting, indenting, undo / redo and
 * the operations a software keyboard asks for (composing text, delete surrounding text, ...).
 */
class EditorCore(@JvmField val doc: TextStore) {

    @JvmField val undo = UndoManager()

    /** Selection anchor (fixed end) and cursor (moving end). Equal = a caret. */
    var anchor: Long = 0L
        private set
    var cursor: Long = 0L
        private set

    /** Composing region of the keyboard (underlined text), or -1. */
    var compStart: Long = -1L
        private set
    var compEnd: Long = -1L
        private set

    /** What the Tab key inserts. */
    var tabText: String = "    "

    var autoIndent: Boolean = true

    /** Decides whether a new line after this text (the part of the line before the cursor) gets an extra indent. */
    var indentAfter: (String) -> Boolean = { false }

    /** Line comment prefix of the current language, used by [toggleComment]. */
    var commentPrefix: String? = null

    var clock: () -> Long = { System.currentTimeMillis() }

    var onSelectionChanged: (() -> Unit)? = null

    private var goalCol = -1

    val hasSelection: Boolean get() = anchor != cursor
    val hasComposing: Boolean get() = compStart >= 0L && compEnd >= compStart
    val selStart: Long get() = if (anchor < cursor) anchor else cursor
    val selEnd: Long get() = if (anchor < cursor) cursor else anchor

    // ------------------------------------------------------------------ selection

    fun setSelection(a: Long, c: Long) {
        anchor = doc.clampPos(a)
        cursor = doc.clampPos(c)
        goalCol = -1
        onSelectionChanged?.invoke()
    }

    fun setCursor(p: Long, extend: Boolean = false) {
        val c = doc.clampPos(p)
        cursor = c
        if (!extend) anchor = c
        goalCol = -1
        onSelectionChanged?.invoke()
    }

    fun selectAll() {
        setSelection(0L, doc.end())
    }

    fun clearSelectionToCursor() {
        if (anchor != cursor) setSelection(cursor, cursor)
    }

    fun selectedText(): String = if (hasSelection) doc.getText(selStart, selEnd) else ""

    // ------------------------------------------------------------------ core edit primitive

    /**
     * Replaces [from, to) with [text]; the caret goes behind the inserted text unless [keepSel] is set.
     * Returns the end position of the inserted text.
     */
    private fun edit(from: Long, to: Long, text: String, mergeable: Boolean, keepSel: Boolean = false): Long {
        var a = doc.clampPos(from)
        var b = doc.clampPos(to)
        if (a > b) {
            val t = a
            a = b
            b = t
        }
        val norm = if (text.indexOf('\r') >= 0) text.replace("\r\n", "\n").replace('\r', '\n') else text
        val removed = if (a == b) "" else doc.getText(a, b)
        if (removed.isEmpty() && norm.isEmpty()) return a
        val beforeC = cursor
        val beforeA = anchor
        val end = doc.replace(a, b, norm)
        if (!keepSel) {
            anchor = end
            cursor = end
        } else {
            anchor = doc.clampPos(anchor)
            cursor = doc.clampPos(cursor)
        }
        goalCol = -1
        undo.record(a, removed, norm, beforeC, beforeA, cursor, anchor, clock(), mergeable)
        return end
    }

    private fun fire() {
        onSelectionChanged?.invoke()
    }

    // ------------------------------------------------------------------ typing

    /** Types [text] over the selection (hardware keyboard, paste, quick-symbol bar). */
    fun insertText(text: String, typed: Boolean = true) {
        compStart = -1L
        compEnd = -1L
        edit(selStart, selEnd, text, typed && !hasSelection)
        fire()
    }

    fun paste(text: String) {
        undo.breakMerge()
        insertText(text, false)
        undo.breakMerge()
    }

    fun backspace() {
        compStart = -1L
        compEnd = -1L
        if (hasSelection) {
            edit(selStart, selEnd, "", false)
            fire()
            return
        }
        val l = P.line(cursor)
        val c = P.col(cursor)
        if (c > 0) {
            val t = doc.text(l)
            var n = 1
            if (c >= 2 && Character.isLowSurrogate(t[c - 1]) && Character.isHighSurrogate(t[c - 2])) n = 2
            // delete a whole indent step when only whitespace is left of the caret
            if (n == 1 && t[c - 1] == ' ' && c >= tabText.length && tabText.isNotEmpty() && tabText[0] == ' ') {
                val unit = tabText.length
                if (c % unit == 0 && isBlank(t, 0, c)) n = unit
            }
            edit(P.of(l, c - n), cursor, "", true)
        } else if (l > 0) {
            edit(P.of(l - 1, doc.text(l - 1).length), cursor, "", true)
        }
        fire()
    }

    fun deleteForward() {
        compStart = -1L
        compEnd = -1L
        if (hasSelection) {
            edit(selStart, selEnd, "", false)
            fire()
            return
        }
        val l = P.line(cursor)
        val c = P.col(cursor)
        val t = doc.text(l)
        if (c < t.length) {
            var n = 1
            if (c + 1 < t.length && Character.isHighSurrogate(t[c]) && Character.isLowSurrogate(t[c + 1])) n = 2
            edit(cursor, P.of(l, c + n), "", true, true)
        } else if (l + 1 < doc.lineCount) {
            edit(cursor, P.of(l + 1, 0), "", true, true)
        }
        fire()
    }

    fun deleteWordBack() {
        if (hasSelection) {
            backspace()
            return
        }
        val l = P.line(cursor)
        val c = P.col(cursor)
        if (c == 0) {
            backspace()
            return
        }
        val t = doc.text(l)
        var i = c
        while (i > 0 && t[i - 1].isWhitespace()) i--
        if (i > 0) {
            val wordy = isWordChar(t[i - 1])
            while (i > 0 && !t[i - 1].isWhitespace() && isWordChar(t[i - 1]) == wordy) i--
        }
        compStart = -1L
        compEnd = -1L
        edit(P.of(l, i), cursor, "", false)
        fire()
    }

    fun newline() {
        compStart = -1L
        compEnd = -1L
        val from = selStart
        val to = selEnd
        if (!autoIndent) {
            edit(from, to, "\n", false)
            undo.breakMerge()
            fire()
            return
        }
        val line = doc.text(P.line(from))
        val before = line.substring(0, minOf(P.col(from), line.length))
        var ind = 0
        while (ind < before.length && (before[ind] == ' ' || before[ind] == '\t')) ind++
        var prefix = before.substring(0, ind)
        val trimmed = before.trimEnd()
        val extra = trimmed.isNotEmpty() && indentAfter(trimmed)
        if (extra) prefix += tabText
        val endLine = doc.text(P.line(to))
        val nextCh = endLine.getOrNull(P.col(to))
        val prevCh = trimmed.lastOrNull()
        val between = extra && prevCh != null && nextCh != null &&
            ((prevCh == '{' && nextCh == '}') || (prevCh == '(' && nextCh == ')') || (prevCh == '[' && nextCh == ']'))
        if (between) {
            val base = prefix.substring(0, prefix.length - tabText.length)
            edit(from, to, "\n" + prefix + "\n" + base, false)
            val caret = P.of(P.line(from) + 1, prefix.length)
            anchor = caret
            cursor = caret
        } else {
            edit(from, to, "\n" + prefix, false)
        }
        undo.breakMerge()
        fire()
    }

    fun tab(shift: Boolean) {
        compStart = -1L
        compEnd = -1L
        val multi = hasSelection && P.line(selStart) != P.line(selEnd)
        if (shift || multi) {
            changeIndent(!shift)
            return
        }
        edit(selStart, selEnd, tabText, !hasSelection)
        fire()
    }

    private fun changeIndent(indent: Boolean) {
        val sl = P.line(selStart)
        var el = P.line(selEnd)
        if (hasSelection && P.col(selEnd) == 0 && el > sl) el--
        val oldA = anchor
        val oldC = cursor
        val delta = IntArray(el - sl + 1)
        undo.beginGroup()
        for (i in sl..el) {
            val t = doc.text(i)
            if (indent) {
                if (t.isEmpty() && sl != el) continue
                edit(P.of(i, 0), P.of(i, 0), tabText, false)
                delta[i - sl] = tabText.length
            } else {
                var n = 0
                if (t.startsWith("\t")) {
                    n = 1
                } else {
                    val unit = maxOf(1, tabText.length)
                    while (n < unit && n < t.length && t[n] == ' ') n++
                }
                if (n > 0) {
                    edit(P.of(i, 0), P.of(i, n), "", false)
                    delta[i - sl] = -n
                }
            }
        }
        undo.endGroup()
        undo.breakMerge()
        fun shifted(p: Long): Long {
            val ln = P.line(p)
            val d = if (ln in sl..el) delta[ln - sl] else 0
            return doc.clampPos(P.of(ln, maxOf(0, P.col(p) + d)))
        }
        anchor = shifted(oldA)
        cursor = shifted(oldC)
        goalCol = -1
        fire()
    }

    fun deleteLines() {
        compStart = -1L
        compEnd = -1L
        val sl = P.line(selStart)
        var el = P.line(selEnd)
        if (hasSelection && P.col(selEnd) == 0 && el > sl) el--
        val from: Long
        val to: Long
        if (el + 1 < doc.lineCount) {
            from = P.of(sl, 0)
            to = P.of(el + 1, 0)
        } else if (sl > 0) {
            from = P.of(sl - 1, doc.text(sl - 1).length)
            to = P.of(el, doc.text(el).length)
        } else {
            from = P.of(0, 0)
            to = P.of(el, doc.text(el).length)
        }
        edit(from, to, "", false)
        val l = minOf(sl, doc.lineCount - 1)
        val p = P.of(l, 0)
        anchor = p
        cursor = p
        undo.breakMerge()
        fire()
    }

    fun duplicateLines() {
        compStart = -1L
        compEnd = -1L
        val sl = P.line(selStart)
        var el = P.line(selEnd)
        if (hasSelection && P.col(selEnd) == 0 && el > sl) el--
        val sb = StringBuilder()
        for (i in sl..el) sb.append('\n').append(doc.text(i))
        val oldA = anchor
        val oldC = cursor
        val n = el - sl + 1
        edit(P.of(el, doc.text(el).length), P.of(el, doc.text(el).length), sb.toString(), false)
        anchor = doc.clampPos(P.of(P.line(oldA) + n, P.col(oldA)))
        cursor = doc.clampPos(P.of(P.line(oldC) + n, P.col(oldC)))
        undo.breakMerge()
        fire()
    }

    fun moveLines(up: Boolean) {
        compStart = -1L
        compEnd = -1L
        val sl = P.line(selStart)
        var el = P.line(selEnd)
        if (hasSelection && P.col(selEnd) == 0 && el > sl) el--
        if (up && sl == 0) return
        if (!up && el + 1 >= doc.lineCount) return
        val oldA = anchor
        val oldC = cursor
        undo.beginGroup()
        if (up) {
            val moved = doc.getText(P.of(sl, 0), P.of(el, doc.text(el).length))
            val above = doc.text(sl - 1)
            edit(P.of(sl - 1, 0), P.of(el, doc.text(el).length), moved + "\n" + above, false)
        } else {
            val moved = doc.getText(P.of(sl, 0), P.of(el, doc.text(el).length))
            val below = doc.text(el + 1)
            edit(P.of(sl, 0), P.of(el + 1, below.length), below + "\n" + moved, false)
        }
        undo.endGroup()
        undo.breakMerge()
        val d = if (up) -1 else 1
        anchor = doc.clampPos(P.of(P.line(oldA) + d, P.col(oldA)))
        cursor = doc.clampPos(P.of(P.line(oldC) + d, P.col(oldC)))
        fire()
    }

    /** Adds or removes the line comment prefix on the selected lines. */
    fun toggleComment() {
        val prefix = commentPrefix ?: return
        compStart = -1L
        compEnd = -1L
        val sl = P.line(selStart)
        var el = P.line(selEnd)
        if (hasSelection && P.col(selEnd) == 0 && el > sl) el--
        var allCommented = true
        var any = false
        var minIndent = Int.MAX_VALUE
        for (i in sl..el) {
            val t = doc.text(i)
            if (t.isBlank()) continue
            any = true
            var k = 0
            while (k < t.length && (t[k] == ' ' || t[k] == '\t')) k++
            minIndent = minOf(minIndent, k)
            if (!t.startsWith(prefix, k)) allCommented = false
        }
        if (!any) return
        val oldA = anchor
        val oldC = cursor
        undo.beginGroup()
        for (i in sl..el) {
            val t = doc.text(i)
            if (t.isBlank()) continue
            if (allCommented) {
                var k = 0
                while (k < t.length && (t[k] == ' ' || t[k] == '\t')) k++
                var n = prefix.length
                if (t.startsWith(" ", k + n)) n++
                edit(P.of(i, k), P.of(i, k + n), "", false)
            } else {
                edit(P.of(i, minIndent), P.of(i, minIndent), "$prefix ", false)
            }
        }
        undo.endGroup()
        undo.breakMerge()
        anchor = doc.clampPos(oldA)
        cursor = doc.clampPos(oldC)
        fire()
    }

    // ------------------------------------------------------------------ programmatic edits

    /** Replaces a range and selects the inserted text's end (find & replace, quick actions). */
    fun replaceRange(from: Long, to: Long, text: String) {
        compStart = -1L
        compEnd = -1L
        undo.breakMerge()
        edit(from, to, text, false)
        undo.breakMerge()
        fire()
    }

    /** Replaces the text of several lines in one undo step. [changes] maps line index to its new text. */
    fun replaceLineTexts(changes: List<Pair<Int, String>>) {
        if (changes.isEmpty()) return
        compStart = -1L
        compEnd = -1L
        val oldA = anchor
        val oldC = cursor
        undo.breakMerge()
        undo.beginGroup()
        // bottom to top so that replacements containing line breaks do not shift the lines still to do
        for ((line, text) in changes.sortedByDescending { it.first }) {
            if (line >= doc.lineCount) continue
            edit(P.of(line, 0), P.of(line, doc.text(line).length), text, false)
        }
        undo.endGroup()
        undo.breakMerge()
        anchor = doc.clampPos(oldA)
        cursor = doc.clampPos(oldC)
        fire()
    }

    // ------------------------------------------------------------------ undo / redo

    private fun posAfter(start: Long, text: String): Long = TextStore.advance(start, text)

    fun undoStep(): Boolean {
        val edits = undo.popUndo()
        if (edits.isEmpty()) return false
        compStart = -1L
        compEnd = -1L
        for (e in edits) {
            val end = posAfter(e.start, e.added)
            doc.replace(e.start, end, e.removed)
            val a = doc.clampPos(e.selBeforeAnchor)
            val c = doc.clampPos(e.selBefore)
            anchor = a
            cursor = c
        }
        goalCol = -1
        fire()
        return true
    }

    fun redoStep(): Boolean {
        val edits = undo.popRedo()
        if (edits.isEmpty()) return false
        compStart = -1L
        compEnd = -1L
        for (e in edits) {
            val end = posAfter(e.start, e.removed)
            doc.replace(e.start, end, e.added)
            anchor = doc.clampPos(e.selAfterAnchor)
            cursor = doc.clampPos(e.selAfter)
        }
        goalCol = -1
        fire()
        return true
    }

    // ------------------------------------------------------------------ movement

    fun moveLeft(extend: Boolean) {
        if (!extend && hasSelection) {
            setCursor(selStart)
            return
        }
        val l = P.line(cursor)
        val c = P.col(cursor)
        val np = if (c > 0) {
            val t = doc.text(l)
            var n = 1
            if (c >= 2 && Character.isLowSurrogate(t[c - 1]) && Character.isHighSurrogate(t[c - 2])) n = 2
            P.of(l, c - n)
        } else if (l > 0) {
            P.of(l - 1, doc.text(l - 1).length)
        } else {
            cursor
        }
        setCursor(np, extend)
    }

    fun moveRight(extend: Boolean) {
        if (!extend && hasSelection) {
            setCursor(selEnd)
            return
        }
        val l = P.line(cursor)
        val c = P.col(cursor)
        val t = doc.text(l)
        val np = if (c < t.length) {
            var n = 1
            if (c + 1 < t.length && Character.isHighSurrogate(t[c]) && Character.isLowSurrogate(t[c + 1])) n = 2
            P.of(l, c + n)
        } else if (l + 1 < doc.lineCount) {
            P.of(l + 1, 0)
        } else {
            cursor
        }
        setCursor(np, extend)
    }

    fun moveWord(forward: Boolean, extend: Boolean) {
        val l = P.line(cursor)
        var c = P.col(cursor)
        val t = doc.text(l)
        if (forward) {
            if (c >= t.length) {
                if (l + 1 < doc.lineCount) setCursor(P.of(l + 1, 0), extend)
                return
            }
            while (c < t.length && t[c].isWhitespace()) c++
            if (c < t.length) {
                val wordy = isWordChar(t[c])
                while (c < t.length && !t[c].isWhitespace() && isWordChar(t[c]) == wordy) c++
            }
        } else {
            if (c == 0) {
                if (l > 0) setCursor(P.of(l - 1, doc.text(l - 1).length), extend)
                return
            }
            while (c > 0 && t[c - 1].isWhitespace()) c--
            if (c > 0) {
                val wordy = isWordChar(t[c - 1])
                while (c > 0 && !t[c - 1].isWhitespace() && isWordChar(t[c - 1]) == wordy) c--
            }
        }
        setCursor(P.of(l, c), extend)
    }

    fun moveVertical(delta: Int, extend: Boolean) {
        val l = P.line(cursor)
        if (goalCol < 0) goalCol = P.col(cursor)
        val keep = goalCol
        val nl = (l + delta).coerceIn(0, doc.lineCount - 1)
        cursor = P.of(nl, minOf(keep, doc.text(nl).length))
        if (!extend) anchor = cursor
        goalCol = keep
        fire()
    }

    /** Smart home: first press goes to the first non-blank character, second press to column 0. */
    fun home(extend: Boolean) {
        val l = P.line(cursor)
        val t = doc.text(l)
        var k = 0
        while (k < t.length && (t[k] == ' ' || t[k] == '\t')) k++
        setCursor(P.of(l, if (P.col(cursor) == k) 0 else k), extend)
    }

    fun end(extend: Boolean) {
        val l = P.line(cursor)
        setCursor(P.of(l, doc.text(l).length), extend)
    }

    fun docStart(extend: Boolean) = setCursor(0L, extend)

    fun docEnd(extend: Boolean) = setCursor(doc.end(), extend)

    // ------------------------------------------------------------------ words

    fun wordRangeAt(p: Long): LongArray {
        val l = P.line(p)
        val t = doc.text(l)
        var c = P.col(p).coerceIn(0, t.length)
        if (t.isEmpty()) return longArrayOf(P.of(l, 0), P.of(l, 0))
        if (c == t.length) c--
        if (!isWordChar(t[c]) && c > 0 && isWordChar(t[c - 1])) c--
        if (isWordChar(t[c])) {
            var s = c
            var e = c + 1
            while (s > 0 && isWordChar(t[s - 1])) s--
            while (e < t.length && isWordChar(t[e])) e++
            return longArrayOf(P.of(l, s), P.of(l, e))
        }
        if (t[c].isWhitespace()) {
            var s = c
            var e = c + 1
            while (s > 0 && t[s - 1].isWhitespace()) s--
            while (e < t.length && t[e].isWhitespace()) e++
            return longArrayOf(P.of(l, s), P.of(l, e))
        }
        return longArrayOf(P.of(l, c), P.of(l, c + 1))
    }

    fun selectWordAt(p: Long) {
        val r = wordRangeAt(p)
        setSelection(r[0], r[1])
    }

    fun selectLineAt(p: Long) {
        val l = P.line(p)
        val end = if (l + 1 < doc.lineCount) P.of(l + 1, 0) else P.of(l, doc.text(l).length)
        setSelection(P.of(l, 0), end)
    }

    // ------------------------------------------------------------------ software keyboard (offsets are absolute)

    fun selStartOffset(): Int = doc.offsetOf(selStart)

    fun selEndOffset(): Int = doc.offsetOf(selEnd)

    fun compStartOffset(): Int = if (hasComposing) doc.offsetOf(compStart) else -1

    fun compEndOffset(): Int = if (hasComposing) doc.offsetOf(compEnd) else -1

    private fun placeCursorAfterIme(startOff: Int, endOff: Int, newCursorPosition: Int) {
        var c = if (newCursorPosition > 0) endOff + newCursorPosition - 1 else startOff + newCursorPosition
        c = c.coerceIn(0, doc.length)
        val p = doc.posOf(c)
        anchor = p
        cursor = p
        goalCol = -1
    }

    private fun imeReplace(text: CharSequence, newCursorPosition: Int, composing: Boolean) {
        val from: Long
        val to: Long
        if (hasComposing) {
            from = compStart
            to = compEnd
        } else {
            from = selStart
            to = selEnd
        }
        val s = text.toString()
        val startOff = doc.offsetOf(doc.clampPos(minOf(from, to)))
        val end = edit(from, to, s, true)
        val endOff = doc.offsetOf(end)
        if (composing && endOff > startOff) {
            compStart = doc.posOf(startOff)
            compEnd = end
        } else {
            compStart = -1L
            compEnd = -1L
        }
        placeCursorAfterIme(startOff, endOff, newCursorPosition)
        fire()
    }

    fun imeCommitText(text: CharSequence, newCursorPosition: Int) = imeReplace(text, newCursorPosition, false)

    fun imeSetComposingText(text: CharSequence, newCursorPosition: Int) = imeReplace(text, newCursorPosition, true)

    fun imeFinishComposing() {
        if (hasComposing) {
            compStart = -1L
            compEnd = -1L
            fire()
        }
    }

    fun imeSetComposingRegion(start: Int, end: Int) {
        var a = start.coerceIn(0, doc.length)
        var b = end.coerceIn(0, doc.length)
        if (a > b) {
            val t = a
            a = b
            b = t
        }
        if (a == b) {
            compStart = -1L
            compEnd = -1L
        } else {
            compStart = doc.posOf(a)
            compEnd = doc.posOf(b)
        }
        fire()
    }

    fun imeSetSelection(start: Int, end: Int) {
        val a = doc.posOf(start.coerceIn(0, doc.length))
        val b = doc.posOf(end.coerceIn(0, doc.length))
        anchor = a
        cursor = b
        goalCol = -1
        fire()
    }

    fun imeDeleteSurrounding(before: Int, after: Int) {
        val s = selStartOffset()
        val e = selEndOffset()
        val cs = compStartOffset()
        val ce = compEndOffset()
        val delAfterEnd = minOf(doc.length, e + maxOf(0, after))
        val delBeforeStart = maxOf(0, s - maxOf(0, before))
        if (delAfterEnd > e) {
            edit(doc.posOf(e), doc.posOf(delAfterEnd), "", true, true)
        }
        if (delBeforeStart < s) {
            edit(doc.posOf(delBeforeStart), doc.posOf(s), "", true, true)
        }
        val removedBefore = s - delBeforeStart
        anchor = doc.posOf(s - removedBefore)
        cursor = doc.posOf(e - removedBefore)
        if (cs >= 0) {
            // map the composing region through the two deletions
            fun map(o: Int, ds: Int, de: Int): Int = if (o <= ds) o else if (o >= de) o - (de - ds) else ds
            var ns = map(cs, e, delAfterEnd)
            var ne = map(ce, e, delAfterEnd)
            ns = map(ns, delBeforeStart, s)
            ne = map(ne, delBeforeStart, s)
            if (ne > ns) {
                compStart = doc.posOf(ns)
                compEnd = doc.posOf(ne)
            } else {
                compStart = -1L
                compEnd = -1L
            }
        }
        goalCol = -1
        fire()
    }

    fun imeDeleteSurroundingInCodePoints(before: Int, after: Int) {
        val s = selStartOffset()
        val e = selEndOffset()
        var b = 0
        var i = s
        var cnt = 0
        while (cnt < before && i > 0) {
            val p = doc.posOf(i)
            val t = doc.text(P.line(p))
            val c = P.col(p)
            if (c == 0) {
                i -= 1
                b += 1
            } else {
                val n = if (c >= 2 && Character.isLowSurrogate(t[c - 1]) && Character.isHighSurrogate(t[c - 2])) 2 else 1
                i -= n
                b += n
            }
            cnt++
        }
        var a = 0
        i = e
        cnt = 0
        while (cnt < after && i < doc.length) {
            val p = doc.posOf(i)
            val t = doc.text(P.line(p))
            val c = P.col(p)
            if (c >= t.length) {
                i += 1
                a += 1
            } else {
                val n = if (c + 1 < t.length && Character.isHighSurrogate(t[c]) && Character.isLowSurrogate(t[c + 1])) 2 else 1
                i += n
                a += n
            }
            cnt++
        }
        imeDeleteSurrounding(b, a)
    }

    fun imeTextBefore(n: Int): String {
        val s = selStartOffset()
        val from = maxOf(0, s - maxOf(0, n))
        return doc.getText(doc.posOf(from), doc.posOf(s))
    }

    fun imeTextAfter(n: Int): String {
        val e = selEndOffset()
        val to = minOf(doc.length, e + maxOf(0, n))
        return doc.getText(doc.posOf(e), doc.posOf(to))
    }

    companion object {
        fun isWordChar(ch: Char): Boolean {
            if (ch == '_' || Character.isLetterOrDigit(ch)) return true
            val t = Character.getType(ch)
            return t == Character.NON_SPACING_MARK.toInt() || t == Character.COMBINING_SPACING_MARK.toInt()
        }

        private fun isBlank(t: String, from: Int, to: Int): Boolean {
            for (i in from until to) if (t[i] != ' ' && t[i] != '\t') return false
            return true
        }
    }
}
