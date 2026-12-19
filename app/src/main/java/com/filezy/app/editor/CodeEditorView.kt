package com.filezy.app.editor

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.util.AttributeSet
import android.util.TypedValue
import android.view.ActionMode
import android.view.GestureDetector
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.OverScroller
import android.widget.Toast
import com.filezy.app.R
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * A code editor view written from scratch (no EditText / Layout), so that opening a file costs nothing but splitting it
 * into lines and so that only the lines that are on screen are ever measured, highlighted or drawn.
 *
 *  - monospace font: the x position of a character in a plain ASCII line is simply `column * charWidth`
 *  - lines with tabs / non-ASCII text (Bengali, emoji, ...) are measured once and cached per line
 *  - the text model, undo, keyboard (IME) logic and highlighting live in plain Kotlin classes of this package
 */
class CodeEditorView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    View(context, attrs), TextStore.Listener {

    interface Host {
        /** The text changed (called after the edit is complete, so [EditorCore.undo] is up to date). */
        fun onDocumentChanged()

        /** Cursor or selection moved. */
        fun onCaretMoved()

        /** The user pinched to zoom. */
        fun onTextSizeChanged(sp: Float)

        /** A hardware shortcut that the host handles (see SHORTCUT_*). */
        fun onShortcut(id: Int)
    }

    val doc = TextStore()
    val core = EditorCore(doc)
    val highlighter = Highlighter(doc)
    var host: Host? = null

    var theme: EditorTheme = EditorTheme.LIGHT
        set(v) {
            field = v
            invalidate()
        }

    var readOnly: Boolean = false
        set(v) {
            field = v
            if (v) hideActionMode()
            restartInput()
        }

    var language: Language = Languages.PLAIN
        private set

    var showLineNumbers: Boolean = true
        set(v) {
            if (field == v) return
            field = v
            updateGutter()
            invalidate()
        }

    var wrapLines: Boolean = false
        set(v) {
            if (field == v) return
            val anchor = topAnchor()
            field = v
            sx = 0
            layoutGen++
            rowsValid = false
            restoreTopAnchor(anchor)
            invalidate()
        }

    var textSizeSp: Float = 13f
        set(v) {
            val nv = v.coerceIn(8f, 34f)
            if (nv == field && charW > 0f) return
            val anchor = topAnchor()
            field = nv
            applyFont()
            restoreTopAnchor(anchor)
            invalidate()
        }

    var findOptions: FindOptions? = null
        set(v) {
            field = v
            invalidate()
        }

    // ------------------------------------------------------------------ metrics

    private val density = resources.displayMetrics.density
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE }
    private val fill = Paint()
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val handlePath = Path()
    private val tmpRect = RectF()

    private var charW = 0f
    private var lineH = 1
    private var baseline = 0f
    private var tabW = 0f
    private var fontGen = 0
    private var layoutGen = 0

    private var gutterW = 0
    private var textLeft = 0
    private var cols = 80
    private var maxCols = 0

    private fun dp(v: Float): Float = v * density

    // ------------------------------------------------------------------ scrolling

    private var sx = 0
    private var sy = 0
    private val scroller = OverScroller(context)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val minFling = ViewConfiguration.get(context).scaledMinimumFlingVelocity
    private val maxFling = ViewConfiguration.get(context).scaledMaximumFlingVelocity

    // wrap model
    private var firstRow = IntArray(2)
    private var rowsValid = false
    private var rowTotal = 1

    // lines recently drawn (token caches of older lines are dropped)
    private val ring = arrayOfNulls<Line>(RING)
    private var ringPos = 0

    // current row being drawn
    private var curBase = 0f

    // visible rows of the last frame (for the gutter)
    private var visLine = IntArray(64)
    private var visRow = IntArray(64)
    private var visY = IntArray(64)
    private var visCount = 0

    private val uiHandler = Handler(Looper.getMainLooper())

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        isClickable = true
        isLongClickable = false
        doc.listener = this
        core.onSelectionChanged = { selectionChanged() }
        core.clock = { SystemClock.uptimeMillis() }
        applyFont()
        updateGutter()
    }

    // ------------------------------------------------------------------ public API

    /** Replaces the document. Call on the UI thread; building [lines] can be done anywhere. */
    fun loadDocument(lines: List<String>, lang: Language, tab: String) {
        core.imeFinishComposing()
        hideActionMode()
        java.util.Arrays.fill(ring, null)
        doc.load(lines)
        core.undo.clear()
        core.tabText = tab
        core.setSelection(0L, 0L)
        core.undo.markClean()
        maxCols = 0
        val ls = doc.lines
        for (i in 0 until ls.size) {
            val n = ls[i].text.length
            if (n > maxCols) maxCols = n
        }
        sx = 0
        sy = 0
        scroller.forceFinished(true)
        layoutGen++
        rowsValid = false
        updateGutter()
        setLanguage(lang)
        restartInput()
        invalidate()
    }

    fun setLanguage(lang: Language) {
        language = lang
        highlighter.setLexer(lang.lexer)
        core.commentPrefix = lang.commentPrefix
        core.indentAfter = lang.indentAfter
        scheduleAdvance(0L)
        invalidate()
    }

    val cursorLine: Int get() = P.line(core.cursor)
    val cursorColumn: Int get() = P.col(core.cursor)

    fun fullText(eol: String): String = doc.fullText(eol)

    fun gotoLine(line1: Int) {
        val l = (line1 - 1).coerceIn(0, doc.lineCount - 1)
        core.setCursor(P.of(l, 0))
        val row = rowOfLine(l)
        sy = (row * lineH - height / 2 + lineH).coerceIn(0, maxSy())
        invalidate()
    }

    fun undo(): Boolean = !readOnly && core.undoStep().also { afterProgrammaticEdit() }
    fun redo(): Boolean = !readOnly && core.redoStep().also { afterProgrammaticEdit() }

    private fun afterProgrammaticEdit() {
        restartInput()
    }

    fun selectAll() {
        core.selectAll()
        showActionMode()
    }

    fun copy(): Boolean {
        if (!core.hasSelection) return false
        val len = doc.offsetOf(core.selEnd) - doc.offsetOf(core.selStart)
        if (len > MAX_CLIP) {
            Toast.makeText(context, R.string.editor_copy_too_big, Toast.LENGTH_SHORT).show()
            return false
        }
        return try {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("text", core.selectedText()))
            true
        } catch (e: Exception) {
            false
        }
    }

    fun cut() {
        if (readOnly) return
        if (copy()) core.insertText("", false)
    }

    fun paste() {
        if (readOnly) return
        try {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = cm.primaryClip ?: return
            if (clip.itemCount == 0) return
            val t = clip.getItemAt(0).coerceToText(context)?.toString() ?: return
            if (t.isNotEmpty()) core.paste(t)
        } catch (e: Exception) {
        }
    }

    /** Typing from the symbol bar. */
    fun insert(s: String) {
        if (readOnly) return
        core.insertText(s, true)
    }

    fun typeTab() {
        if (!readOnly) core.tab(false)
    }

    fun toggleComment() {
        if (!readOnly) core.toggleComment()
    }

    // ---- find / replace

    /** Selects the next / previous match. Returns false when there is none. */
    fun findNext(forward: Boolean): Boolean {
        val o = findOptions ?: return false
        if (!o.isValid) return false
        val r = if (forward) Finder.next(doc, core.selEnd, o) else Finder.previous(doc, core.selStart, o)
        if (r == null) return false
        core.setSelection(r[0], r[1])
        centerCaretIfOffscreen()
        return true
    }

    fun replaceCurrent(replacement: String): Boolean {
        val o = findOptions ?: return false
        if (readOnly || !o.isValid) return false
        if (core.hasSelection && P.line(core.selStart) == P.line(core.selEnd)) {
            val sel = core.selectedText()
            val line = doc.text(P.line(core.selStart))
            val m = Finder.matchInLine(line, P.col(core.selStart), o)
            if (m >= 0 && (m ushr 32).toInt() == P.col(core.selStart) && (m and 0xFFFFFFFFL).toInt() == P.col(core.selEnd)) {
                core.replaceRange(core.selStart, core.selEnd, Finder.replacementFor(sel, o, replacement))
            }
        }
        return findNext(true)
    }

    /** Replaces every match. Returns the number of replaced matches. */
    fun replaceAll(replacement: String): Int {
        val o = findOptions ?: return 0
        if (readOnly || !o.isValid) return 0
        val n = Finder.count(doc, o)
        if (n == 0) return 0
        val changes = ArrayList<Pair<Int, String>>()
        for (i in 0 until doc.lineCount) {
            val r = Finder.replaceInLine(doc.text(i), o, replacement)
            if (r != null) changes.add(Pair(i, r))
        }
        core.replaceLineTexts(changes)
        return n
    }

    // ------------------------------------------------------------------ fonts and gutter

    private fun applyFont() {
        text.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, textSizeSp, resources.displayMetrics)
        charW = text.measureText("0")
        val fm = text.fontMetrics
        val h = fm.descent - fm.ascent
        lineH = ceil(h * 1.15f).toInt().coerceAtLeast(1)
        baseline = (lineH - h) / 2f - fm.ascent
        tabW = charW * 4f
        fontGen++
        layoutGen++
        rowsValid = false
        ensureVisArrays()
        updateGutter()
    }

    private fun ensureVisArrays() {
        val need = (if (lineH > 0) height / lineH else 64) + 4
        if (visLine.size < need) {
            visLine = IntArray(need)
            visRow = IntArray(need)
            visY = IntArray(need)
        }
    }

    private fun updateGutter() {
        val digits = max(3, doc.lineCount.toString().length)
        val g = if (showLineNumbers) ceil(digits * charW + dp(16f)).toInt() else 0
        val tl = g + dp(8f).toInt()
        val rw = width - tl - dp(8f).toInt()
        val c = max(1, (rw / charW).toInt())
        if (g != gutterW || tl != textLeft || c != cols) {
            gutterW = g
            textLeft = tl
            cols = c
            layoutGen++
            rowsValid = false
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        ensureVisArrays()
        val anchor = topAnchor()
        updateGutter()
        restoreTopAnchor(anchor)
        if (h < oldh) post { ensureCaretVisible() }
    }

    // ------------------------------------------------------------------ layout model

    private fun arithRows(len: Int): Int = if (len <= cols) 1 else (len + cols - 1) / cols

    /** Rows of a line from what is known now (exact when measured). */
    private fun rowsOf(l: Line): Int {
        val rs = l.rowStarts
        if (l.rowsKey == layoutGen.toLong() && rs != null) return rs.size + 1
        return arithRows(l.text.length)
    }

    private fun ensureRows() {
        if (!wrapLines) {
            rowTotal = doc.lineCount
            return
        }
        if (rowsValid && firstRow.size >= doc.lineCount + 1) return
        val n = doc.lineCount
        if (firstRow.size < n + 1) firstRow = IntArray(max(n + 1, firstRow.size * 2))
        var acc = 0
        val ls = doc.lines
        for (i in 0 until n) {
            firstRow[i] = acc
            acc += rowsOf(ls[i])
        }
        firstRow[n] = acc
        rowTotal = acc
        rowsValid = true
    }

    /** Measures a line for wrapping. Returns true when its row count differs from what [firstRow] assumed. */
    private fun measure(l: Line, li: Int): Boolean {
        if (!wrapLines || l.rowsKey == layoutGen.toLong()) return false
        l.rowsKey = layoutGen.toLong()
        val n = l.text.length
        var newRows: Int
        val px = if (l.isSimple()) null else prefix(l)
        if (px == null) {
            l.rowStarts = null
            newRows = arithRows(n)
        } else {
            val rowW = (width - textLeft - dp(8f)).coerceAtLeast(charW)
            val starts = ArrayList<Int>()
            var start = 0
            while (true) {
                val limit = px[start] + rowW
                var lo = start
                var hi = n
                while (lo < hi) {
                    val mid = (lo + hi + 1) ushr 1
                    if (px[mid] <= limit) lo = mid else hi = mid - 1
                }
                var j = lo
                if (j <= start) j = start + 1
                if (j >= n) break
                if (Character.isLowSurrogate(l.text[j]) && j > start + 1) j--
                starts.add(j)
                start = j
            }
            l.rowStarts = if (starts.isEmpty()) NO_ROWS else starts.toIntArray()
            newRows = starts.size + 1
        }
        if (rowsValid && li + 1 < firstRow.size && firstRow[li + 1] - firstRow[li] != newRows) {
            rowsValid = false
            return true
        }
        return false
    }

    private fun rowStartCol(l: Line, r: Int): Int {
        if (r <= 0) return 0
        val rs = l.rowStarts
        if (rs != null && l.rowsKey == layoutGen.toLong()) {
            return if (r - 1 < rs.size) rs[r - 1] else l.text.length
        }
        return min(r * cols, l.text.length)
    }

    private fun rowOfCol(l: Line, col: Int): Int {
        val rs = l.rowStarts
        if (rs != null && l.rowsKey == layoutGen.toLong()) {
            var lo = 0
            var hi = rs.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (rs[mid] <= col) lo = mid + 1 else hi = mid
            }
            return lo
        }
        return min(col / cols, rowsOf(l) - 1)
    }

    private fun rowOfLine(line: Int): Int {
        if (!wrapLines) return line
        ensureRows()
        return firstRow[line.coerceIn(0, doc.lineCount)]
    }

    private fun lineOfRow(row: Int): Int {
        if (!wrapLines) return row.coerceIn(0, doc.lineCount - 1)
        ensureRows()
        var lo = 0
        var hi = doc.lineCount - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (firstRow[mid] <= row) lo = mid else hi = mid - 1
        }
        return lo
    }

    private fun totalRows(): Int {
        ensureRows()
        return rowTotal
    }

    /** x of a column inside the line (before the gutter / scroll offset). */
    private fun xAt(l: Line, col: Int): Float {
        if (l.isSimple()) return col * charW
        val px = prefix(l) ?: return col * charW
        return px[col.coerceIn(0, px.size - 1)]
    }

    private class XCache(@JvmField val gen: Int, @JvmField val px: FloatArray)

    private var widths = FloatArray(256)

    private fun prefix(l: Line): FloatArray? {
        val t = l.text
        val n = t.length
        if (n > 20000) return null
        val c = l.aux
        if (c is XCache && c.gen == fontGen) return c.px
        if (widths.size < n) widths = FloatArray(max(n, widths.size * 2))
        text.getTextWidths(t, 0, n, widths)
        val px = FloatArray(n + 1)
        var x = 0f
        for (i in 0 until n) {
            val ch = t[i]
            val w = when {
                ch == '\t' -> tabW
                ch < ' ' -> charW
                else -> widths[i]
            }
            x += w
            px[i + 1] = x
        }
        l.aux = XCache(fontGen, px)
        return px
    }

    private fun colAt(l: Line, x: Float): Int {
        val n = l.text.length
        if (x <= 0f) return 0
        if (l.isSimple()) return min(n, (x / charW + 0.5f).toInt())
        val px = prefix(l) ?: return min(n, (x / charW + 0.5f).toInt())
        if (x >= px[n]) return n
        var lo = 0
        var hi = n
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (px[mid] <= x) lo = mid else hi = mid - 1
        }
        var i = lo
        if (i < n && x - px[i] > (px[i + 1] - px[i]) / 2f) i++
        if (i in 1 until n && Character.isLowSurrogate(l.text[i]) && Character.isHighSurrogate(l.text[i - 1])) i--
        return i
    }

    private fun touch(l: Line) {
        if (l.inRing) return
        val old = ring[ringPos]
        if (old != null) {
            old.inRing = false
            old.resetTokens()
        }
        ring[ringPos] = l
        l.inRing = true
        ringPos = (ringPos + 1) % RING
    }

    // ---- scroll bounds

    private fun maxSy(): Int {
        val total = totalRows().toLong() * lineH + lineH * 2L
        return max(0L, min(Int.MAX_VALUE.toLong(), total - height)).toInt()
    }

    private fun maxSx(): Int {
        if (wrapLines) return 0
        val content = maxCols * charW + 2 * dp(8f)
        return max(0f, ceil(content - (width - gutterW))).toInt()
    }

    private fun clampScroll() {
        sx = sx.coerceIn(0, maxSx())
        sy = sy.coerceIn(0, maxSy())
    }

    /** Remembers which line is at the top of the view so it stays there when the layout changes. */
    private fun topAnchor(): Long {
        if (lineH <= 0 || doc.lineCount == 0) return 0L
        val row = sy / lineH
        val li = lineOfRow(row)
        val rowInLine = row - rowOfLine(li)
        return P.of(li, rowInLine)
    }

    private fun restoreTopAnchor(a: Long) {
        val li = min(P.line(a), doc.lineCount - 1)
        val r = rowOfLine(li) + P.col(a)
        sy = (r.toLong() * lineH).coerceIn(0L, maxSy().toLong()).toInt()
        sx = sx.coerceIn(0, maxSx())
    }

    // ------------------------------------------------------------------ document changes

    private var notifyPosted = false
    private val notifyRunnable = Runnable {
        notifyPosted = false
        host?.onDocumentChanged()
        flushIme()
    }

    override fun onTextChanged(startLine: Int, oldCount: Int, newCount: Int) {
        highlighter.onTextChanged(startLine, oldCount, newCount)
        val ls = doc.lines
        for (i in startLine until min(startLine + newCount, ls.size)) {
            val n = ls[i].text.length
            if (n > maxCols) maxCols = n
        }
        if (wrapLines) {
            if (oldCount == 1 && newCount == 1 && rowsValid && startLine + 1 < firstRow.size) {
                measure(ls[startLine], startLine)
            } else {
                rowsValid = false
            }
        }
        caretHandleVisible = false
        if (oldCount != newCount) updateGutter()
        if (!notifyPosted) {
            notifyPosted = true
            post(notifyRunnable)
        }
        invalidate()
    }

    // ------------------------------------------------------------------ highlight scheduling

    private var advancePosted = false
    private val advanceRunnable = Runnable {
        advancePosted = false
        if (!highlighter.advance(4_000_000L)) scheduleAdvance(12L)
    }

    private fun scheduleAdvance(delay: Long) {
        if (advancePosted || !highlighter.pending) return
        advancePosted = true
        uiHandler.postDelayed(advanceRunnable, delay)
    }

    // ------------------------------------------------------------------ caret

    private var caretOn = true
    private var blinkRunning = false
    private val blinkRunnable = object : Runnable {
        override fun run() {
            if (!blinkRunning) return
            caretOn = !caretOn
            invalidate()
            uiHandler.postDelayed(this, 530L)
        }
    }

    private fun restartBlink() {
        uiHandler.removeCallbacks(blinkRunnable)
        caretOn = true
        blinkRunning = isFocused && !core.hasSelection
        if (blinkRunning) uiHandler.postDelayed(blinkRunnable, 530L)
    }

    private var suppressReveal = false
    private var caretHandleVisible = false

    private fun selectionChanged() {
        restartBlink()
        if (!suppressReveal) ensureCaretVisible()
        imeDirty = true
        if (batchDepth == 0) scheduleImeFlush()
        if (!core.hasSelection) {
            if (!caretHandleVisible) hideActionMode()
        } else {
            actionMode?.invalidateContentRect()
        }
        host?.onCaretMoved()
        invalidate()
    }

    private fun caretRowOf(pos: Long): Int {
        val li = P.line(pos)
        if (!wrapLines) return li
        val l = doc.lines[li]
        measure(l, li)
        ensureRows()
        return firstRow[li] + rowOfCol(l, P.col(pos))
    }

    /** x of [pos] relative to the start of the text area (before scroll). */
    private fun caretX(pos: Long): Float {
        val li = P.line(pos)
        val l = doc.lines[li]
        val col = P.col(pos)
        if (!wrapLines) return xAt(l, col)
        val r = rowOfCol(l, col)
        return xAt(l, col) - xAt(l, rowStartCol(l, r))
    }

    fun ensureCaretVisible() {
        if (width <= 0 || height <= 0) return
        val pos = core.cursor
        val row = caretRowOf(pos)
        val top = row.toLong() * lineH
        var ny = sy
        val margin = lineH
        if (top - margin < sy) ny = (top - margin).coerceAtLeast(0L).toInt()
        else if (top + lineH + margin > sy + height) ny = (top + lineH + margin - height).toInt()
        var nx = sx
        if (!wrapLines) {
            val x = caretX(pos) + dp(8f)
            val viewport = width - gutterW
            if (x - dp(24f) < sx) nx = (x - dp(24f)).toInt()
            else if (x + dp(24f) > sx + viewport) nx = (x + dp(24f) - viewport).toInt()
        }
        sy = ny
        sx = nx
        clampScroll()
    }

    private fun centerCaretIfOffscreen() {
        val row = caretRowOf(core.cursor)
        val top = row.toLong() * lineH
        if (top < sy || top + lineH > sy + height) {
            sy = (top - height / 2 + lineH).coerceIn(0L, maxSy().toLong()).toInt()
        }
        ensureCaretVisible()
        invalidate()
    }

    // ------------------------------------------------------------------ drawing

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            sx = scroller.currX
            sy = scroller.currY
            clampScroll()
            onScrolled()
            postInvalidateOnAnimation()
        }
    }

    private fun onScrolled() {
        thumbUntil = SystemClock.uptimeMillis() + 1200L
        actionMode?.hide(ViewConfiguration.getDefaultActionModeHideDuration().toLong())
    }

    /** Makes the visible lines exact in wrap mode (they may wrap differently than estimated). */
    private fun refineVisible() {
        if (!wrapLines) return
        for (pass in 0 until 3) {
            ensureRows()
            val topRow = sy / lineH
            val li0 = lineOfRow(topRow)
            val offset = sy - firstRow[li0] * lineH
            val bottomRow = (sy + height) / lineH
            var li = li0
            var changed = false
            while (li < doc.lineCount && firstRow[li] <= bottomRow) {
                if (measure(doc.lines[li], li)) {
                    changed = true
                    break
                }
                li++
            }
            if (!changed) return
            ensureRows()
            sy = (firstRow[li0] * lineH + offset).coerceIn(0, maxSy())
        }
    }

    override fun onDraw(c: Canvas) {
        val w = width
        val h = height
        c.drawColor(theme.background)
        if (w <= 0 || h <= 0) return
        clampScroll()
        refineVisible()
        ensureVisArrays()

        val topRow = max(0, sy / lineH)
        var li: Int
        var r: Int
        if (wrapLines) {
            li = lineOfRow(topRow)
            r = topRow - firstRow[li]
        } else {
            li = min(topRow, doc.lineCount - 1)
            r = 0
        }
        var y = topRow * lineH - sy
        visCount = 0

        // gutter background first, text is clipped to the text area afterwards
        if (gutterW > 0) {
            fill.color = theme.gutterBackground
            c.drawRect(0f, 0f, gutterW.toFloat(), h.toFloat(), fill)
        }
        c.save()
        c.clipRect(gutterW, 0, w, h)
        val curLine = P.line(core.cursor)
        val find = findOptions
        while (y < h && li < doc.lineCount) {
            val l = doc.lines[li]
            val rows = if (wrapLines) rowsOf(l) else 1
            var rr = r
            while (rr < rows && y < h) {
                drawRow(c, l, li, rr, rows, y, curLine, find)
                if (visCount < visLine.size) {
                    visLine[visCount] = li
                    visRow[visCount] = rr
                    visY[visCount] = y
                    visCount++
                }
                y += lineH
                rr++
            }
            li++
            r = 0
        }
        c.restore()

        drawCaret(c)

        // gutter numbers
        if (gutterW > 0) {
            fill.color = theme.gutterText
            val oldColor = text.color
            for (i in 0 until visCount) {
                if (visRow[i] != 0) continue
                val line = visLine[i]
                text.color = if (line == curLine) theme.gutterTextCurrent else theme.gutterText
                val s = (line + 1).toString()
                val x = gutterW - dp(8f) - s.length * charW
                c.drawText(s, x, visY[i] + baseline, text)
            }
            text.color = oldColor
            fill.color = theme.gutterText and 0x00FFFFFF or 0x33000000
            c.drawRect(gutterW - 1f, 0f, gutterW.toFloat(), h.toFloat(), fill)
        }

        drawHandles(c)
        drawFastScroller(c)
    }

    private fun drawRow(c: Canvas, l: Line, li: Int, rr: Int, rows: Int, y: Int, curLine: Int, find: FindOptions?) {
        val t = l.text
        val len = t.length
        val c0 = if (wrapLines) rowStartCol(l, rr) else 0
        val c1 = if (rr + 1 < rows) rowStartCol(l, rr + 1) else len
        val base = if (wrapLines) xAt(l, c0) else 0f
        curBase = base
        val ox = (textLeft - sx).toFloat()
        val top = y.toFloat()
        val bottom = (y + lineH).toFloat()
        val w = width

        if (li == curLine && !core.hasSelection) {
            fill.color = theme.currentLine
            c.drawRect(gutterW.toFloat(), top, w.toFloat(), bottom, fill)
        }

        // visible column window (only matters for very long lines)
        var a = c0
        var b = c1
        if (c1 - c0 > 300) {
            a = max(c0, colAt(l, base + (gutterW - ox)) - 2)
            b = min(c1, colAt(l, base + (w - ox)) + 2)
        }

        // find matches
        if (find != null && find.isValid) {
            fill.color = theme.match
            var from = a
            var count = 0
            while (from <= b && count < 300) {
                val m = Finder.matchInLine(t, from, find)
                if (m < 0) break
                val ms = (m ushr 32).toInt()
                val me = (m and 0xFFFFFFFFL).toInt()
                if (ms >= b) break
                val s = max(ms, c0)
                val e = min(me, c1)
                if (e > s) c.drawRect(ox + xAt(l, s) - base, top, ox + xAt(l, e) - base, bottom, fill)
                from = if (me > ms) me else me + 1
                count++
            }
        }

        // selection
        if (core.hasSelection) {
            val s0 = core.selStart
            val e0 = core.selEnd
            val sl = P.line(s0)
            val el = P.line(e0)
            if (li in sl..el) {
                val sc = if (li == sl) P.col(s0) else 0
                val ec = if (li == el) P.col(e0) else len
                val s = max(sc, c0)
                val e = min(ec, c1)
                val lastRow = rr == rows - 1
                val nl = li < el && lastRow
                if (e > s || nl) {
                    var x0 = ox + xAt(l, s) - base
                    var x1 = ox + xAt(l, max(e, s)) - base
                    if (nl && ec >= c1) x1 += charW * 0.5f
                    if (x1 > x0) {
                        fill.color = theme.selection
                        c.drawRect(x0, top, x1, bottom, fill)
                    }
                }
            }
        }

        // text
        if (b > a) drawText(c, l, li, a, b, ox, y + baseline)

        // composing underline
        if (core.hasComposing) {
            val cs = core.compStart
            val ce = core.compEnd
            if (li in P.line(cs)..P.line(ce)) {
                val sc = if (li == P.line(cs)) P.col(cs) else 0
                val ec = if (li == P.line(ce)) P.col(ce) else len
                val s = max(sc, c0)
                val e = min(ec, c1)
                if (e > s) {
                    fill.color = theme.text
                    c.drawRect(ox + xAt(l, s) - base, bottom - dp(1.5f), ox + xAt(l, e) - base, bottom - dp(0.5f), fill)
                }
            }
        }
    }

    private fun drawText(c: Canvas, l: Line, li: Int, a: Int, b: Int, ox: Float, y: Float) {
        touch(l)
        val ln = highlighter.tokens(li)
        val toks = ln?.tokens
        if (toks == null || ln.tokenCount == 0) {
            drawSeg(c, l, a, b, ox, y, theme.text)
            return
        }
        var pos = a
        var i = 0
        val n = toks.size - toks.size % 3
        val colors = theme.token
        while (i < n && pos < b) {
            val ts = toks[i]
            val te = toks[i + 1]
            val kind = toks[i + 2]
            i += 3
            if (te <= pos) continue
            if (ts >= b) break
            val s = max(ts, a)
            val e = min(te, b)
            if (s > pos) drawSeg(c, l, pos, s, ox, y, theme.text)
            drawSeg(c, l, s, e, ox, y, colors[kind])
            pos = e
        }
        if (pos < b) drawSeg(c, l, pos, b, ox, y, theme.text)
    }

    private fun drawSeg(c: Canvas, l: Line, s: Int, e: Int, ox: Float, y: Float, color: Int) {
        if (e <= s) return
        text.color = color
        val t = l.text
        if (l.isSimple()) {
            c.drawText(t, s, e, ox + s * charW - curBase, y, text)
            return
        }
        var i = s
        while (i < e) {
            var j = i
            while (j < e && t[j] >= ' ') j++
            if (j > i) c.drawText(t, i, j, ox + xAt(l, i) - curBase, y, text)
            i = j + 1
        }
    }

    private fun drawCaret(c: Canvas) {
        if (core.hasSelection || !caretOn || !isFocused) return
        val pos = core.cursor
        val row = caretRowOf(pos)
        val y = (row.toLong() * lineH - sy).toInt()
        if (y + lineH < 0 || y > height) return
        val x = textLeft - sx + caretX(pos)
        if (x < gutterW - 1 || x > width) return
        fill.color = theme.caret
        c.drawRect(x, y.toFloat() + dp(1f), x + max(dp(1.6f), 2f), (y + lineH).toFloat() - dp(1f), fill)
    }

    // ---- handles

    private val handleR get() = dp(10f)

    private fun posToScreen(pos: Long, out: FloatArray) {
        val row = caretRowOf(pos)
        out[0] = textLeft - sx + caretX(pos)
        out[1] = (row.toLong() * lineH - sy + lineH).toFloat()
    }

    private val hp = FloatArray(2)

    private fun drawHandles(c: Canvas) {
        if (!isFocused) return
        handlePaint.color = theme.handle
        if (core.hasSelection) {
            posToScreen(core.selStart, hp)
            drawHandle(c, hp[0], hp[1], -1)
            posToScreen(core.selEnd, hp)
            drawHandle(c, hp[0], hp[1], 1)
        } else if (caretHandleVisible) {
            posToScreen(core.cursor, hp)
            drawHandle(c, hp[0], hp[1], 0)
        }
    }

    private fun drawHandle(c: Canvas, x: Float, y: Float, kind: Int) {
        if (y < -lineH || y > height + lineH * 2) return
        val r = handleR
        val cx = if (kind < 0) x - r else if (kind > 0) x + r else x
        val cy = y + r
        handlePath.reset()
        handlePath.addCircle(cx, cy, r, Path.Direction.CW)
        when {
            kind < 0 -> handlePath.addRect(cx, cy - r, cx + r, cy, Path.Direction.CW)
            kind > 0 -> handlePath.addRect(cx - r, cy - r, cx, cy, Path.Direction.CW)
            else -> {
                handlePath.moveTo(x, y)
                handlePath.lineTo(x - r * 0.7f, cy - r * 0.7f)
                handlePath.lineTo(x + r * 0.7f, cy - r * 0.7f)
                handlePath.close()
            }
        }
        c.drawPath(handlePath, handlePaint)
    }

    // ---- fast scroller

    private var thumbUntil = 0L
    private var fastDragging = false

    private fun thumbRect(out: RectF): Boolean {
        val maxScroll = maxSy()
        if (maxScroll <= 0) return false
        val total = totalRows().toLong() * lineH + lineH * 2L
        val th = max(dp(40f), height * height.toFloat() / total).coerceAtMost(height.toFloat())
        val top = (height - th) * (sy.toFloat() / maxScroll)
        val wd = dp(4f)
        val right = width - dp(2f)
        out.set(right - wd, top, right, top + th)
        return true
    }

    private fun drawFastScroller(c: Canvas) {
        val now = SystemClock.uptimeMillis()
        if (!fastDragging && now > thumbUntil) return
        if (!thumbRect(tmpRect)) return
        fill.color = theme.scrollThumb
        val wide = if (fastDragging) dp(6f) else 0f
        tmpRect.left -= wide
        c.drawRoundRect(tmpRect, dp(3f), dp(3f), fill)
        if (fastDragging) {
            val line = lineOfRow(min(max(0, sy / lineH), rowTotal - 1)) + 1
            val s = "Ln $line"
            val tw = text.measureText(s)
            val bx2 = tmpRect.left - dp(10f)
            val bx1 = bx2 - tw - dp(20f)
            val cy = tmpRect.centerY().coerceIn(dp(20f), height - dp(20f))
            val rect = RectF(bx1, cy - dp(16f), bx2, cy + dp(16f))
            fill.color = 0xE6303134.toInt()
            c.drawRoundRect(rect, dp(8f), dp(8f), fill)
            val old = text.color
            text.color = 0xFFFFFFFF.toInt()
            c.drawText(s, bx1 + dp(10f), cy + (baseline - lineH / 2f), text)
            text.color = old
        } else {
            postInvalidateDelayed(120L)
        }
    }

    // ------------------------------------------------------------------ hit testing

    private fun posAt(px: Float, py: Float): Long {
        ensureRows()
        val cy = (py + sy).toLong()
        var row = (cy / lineH).toInt().coerceIn(0, max(0, totalRows() - 1))
        var li = lineOfRow(row)
        var l = doc.lines[li]
        if (wrapLines && measure(l, li)) {
            ensureRows()
            row = (cy / lineH).toInt().coerceIn(0, max(0, totalRows() - 1))
            li = lineOfRow(row)
            l = doc.lines[li]
        }
        val rr = if (wrapLines) row - firstRow[li] else 0
        val rows = if (wrapLines) rowsOf(l) else 1
        val c0 = if (wrapLines) rowStartCol(l, rr) else 0
        val c1 = if (rr + 1 < rows) rowStartCol(l, rr + 1) else l.text.length
        val base = if (wrapLines) xAt(l, c0) else 0f
        var col = colAt(l, base + (px + sx - textLeft))
        if (col < c0) col = c0
        if (col > c1) col = c1
        if (rr + 1 < rows && col == c1 && col > c0) col = c1 - 1
        return P.of(li, col)
    }

    // ------------------------------------------------------------------ touch

    private var scaling = false
    private var scaleBase = 13f
    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(d: ScaleGestureDetector): Boolean {
            scaling = true
            scaleBase = textSizeSp
            return true
        }

        override fun onScale(d: ScaleGestureDetector): Boolean {
            textSizeSp = scaleBase * d.scaleFactor
            return true
        }

        override fun onScaleEnd(d: ScaleGestureDetector) {
            scaling = false
            host?.onTextSizeChanged(textSizeSp)
        }
    })

    private var lastTapTime = 0L
    private var lastTapX = 0f
    private var lastTapY = 0f
    private var tapCount = 0

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            scroller.forceFinished(true)
            return true
        }

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            handleTap(e)
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            if (dragMode != DRAG_NONE) return
            val p = posAt(e.x, e.y)
            suppressReveal = true
            core.selectWordAt(p)
            suppressReveal = false
            val r = core.wordRangeAt(p)
            wordStart = r[0]
            wordEnd = r[1]
            dragMode = DRAG_SELECT
            lastX = e.x
            lastY = e.y
            postOnAnimation(autoScroll)
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            showActionMode()
            invalidate()
        }
    }).apply { setIsLongpressEnabled(true) }

    private fun handleTap(e: MotionEvent) {
        requestFocus()
        val now = SystemClock.uptimeMillis()
        val near = abs(e.x - lastTapX) < dp(30f) && abs(e.y - lastTapY) < dp(30f)
        tapCount = if (now - lastTapTime < ViewConfiguration.getDoubleTapTimeout() && near) tapCount + 1 else 1
        lastTapTime = now
        lastTapX = e.x
        lastTapY = e.y
        val p = posAt(e.x, e.y)
        suppressReveal = true
        try {
            when {
                tapCount == 2 -> {
                    core.selectWordAt(p)
                    caretHandleVisible = false
                    showActionMode()
                }
                tapCount >= 3 -> {
                    core.selectLineAt(p)
                    tapCount = 0
                    showActionMode()
                }
                else -> {
                    val sameCaret = !core.hasSelection && p == core.cursor && caretHandleVisible
                    core.setCursor(p)
                    hideActionMode()
                    if (sameCaret) showActionMode() else caretHandleVisible = !readOnly
                }
            }
        } finally {
            suppressReveal = false
        }
        showKeyboard()
        invalidate()
    }

    private var dragMode = DRAG_NONE
    private var dragFixed = 0L
    private var dragKind = 0
    private var wordStart = 0L
    private var wordEnd = 0L
    private var lastX = 0f
    private var lastY = 0f
    private var fastGrab = 0f
    private var downX = 0f
    private var downY = 0f
    private var panX = 0f
    private var panY = 0f
    private var panning = false
    private var velocity: VelocityTracker? = null

    private val autoScroll = object : Runnable {
        override fun run() {
            if (dragMode != DRAG_HANDLE && dragMode != DRAG_SELECT) return
            val edge = dp(48f)
            var dy = 0
            if (lastY < edge) dy = -((edge - lastY) / edge * dp(16f)).toInt() - 1
            else if (lastY > height - edge) dy = ((lastY - (height - edge)) / edge * dp(16f)).toInt() + 1
            var dx = 0
            if (!wrapLines) {
                if (lastX < gutterW + edge) dx = -((gutterW + edge - lastX) / edge * dp(12f)).toInt() - 1
                else if (lastX > width - edge) dx = ((lastX - (width - edge)) / edge * dp(12f)).toInt() + 1
            }
            if (dx != 0 || dy != 0) {
                sx = (sx + dx).coerceIn(0, maxSx())
                sy = (sy + dy).coerceIn(0, maxSy())
                applyDrag()
                invalidate()
            }
            postOnAnimation(this)
        }
    }

    private fun applyDrag() {
        suppressReveal = true
        try {
            when (dragMode) {
                DRAG_HANDLE -> {
                    val r = handleR
                    val tx = when (dragKind) {
                        -1 -> lastX + r
                        1 -> lastX - r
                        else -> lastX
                    }
                    val ty = lastY - r - lineH / 2f
                    val p = posAt(tx, ty)
                    if (dragKind == 0) core.setCursor(p) else core.setSelection(dragFixed, p)
                }
                DRAG_SELECT -> {
                    val p = posAt(lastX, lastY)
                    if (p < wordStart) core.setSelection(wordEnd, p) else core.setSelection(wordStart, if (p > wordEnd) p else wordEnd)
                }
            }
        } finally {
            suppressReveal = false
        }
    }

    private fun hitHandle(x: Float, y: Float): Int {
        // returns -1 / 1 / 0 for the handle under the finger, 2 for none
        val r = handleR
        val reach = r * 2.1f
        var best = 2
        var bestD = Float.MAX_VALUE
        fun test(pos: Long, kind: Int) {
            posToScreen(pos, hp)
            val cx = if (kind < 0) hp[0] - r else if (kind > 0) hp[0] + r else hp[0]
            val cy = hp[1] + r
            val d = abs(x - cx) + abs(y - cy)
            if (d < reach && d < bestD) {
                best = kind
                bestD = d
            }
        }
        if (core.hasSelection) {
            test(core.selStart, -1)
            test(core.selEnd, 1)
        } else if (caretHandleVisible && isFocused) {
            test(core.cursor, 0)
        }
        return best
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(e)
        if (scaling || scaleDetector.isInProgress) {
            dragMode = DRAG_NONE
            return true
        }
        val action = e.actionMasked
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                dragMode = DRAG_NONE
                lastX = e.x
                lastY = e.y
                downX = e.x
                downY = e.y
                panning = false
                velocity?.recycle()
                velocity = VelocityTracker.obtain()
                velocity?.addMovement(e)
                // fast scroller
                if (thumbRect(tmpRect) && e.x > width - dp(28f) && SystemClock.uptimeMillis() < thumbUntil + 600L) {
                    fastDragging = true
                    dragMode = DRAG_FAST
                    scroller.forceFinished(true)
                    fastGrab = if (e.y >= tmpRect.top && e.y <= tmpRect.bottom) e.y - tmpRect.top else tmpRect.height() / 2f
                    scrollToThumb(e.y)
                    return true
                }
                val hk = hitHandle(e.x, e.y)
                if (hk != 2) {
                    dragMode = DRAG_HANDLE
                    dragKind = hk
                    dragFixed = if (hk < 0) core.selEnd else core.selStart
                    scroller.forceFinished(true)
                    hideActionMode()
                    postOnAnimation(autoScroll)
                    return true
                }
            }
            MotionEvent.ACTION_MOVE -> {
                lastX = e.x
                lastY = e.y
                when (dragMode) {
                    DRAG_FAST -> {
                        scrollToThumb(e.y)
                        return true
                    }
                    DRAG_HANDLE, DRAG_SELECT -> {
                        applyDrag()
                        return true
                    }
                    else -> {
                        velocity?.addMovement(e)
                        if (!panning && (abs(e.x - downX) > touchSlop || abs(e.y - downY) > touchSlop)) {
                            panning = true
                            panX = e.x
                            panY = e.y
                        }
                        if (panning) {
                            sx = (sx - (e.x - panX).toInt()).coerceIn(0, maxSx())
                            sy = (sy - (e.y - panY).toInt()).coerceIn(0, maxSy())
                            panX = e.x
                            panY = e.y
                            onScrolled()
                            invalidate()
                        }
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val was = dragMode
                dragMode = DRAG_NONE
                uiHandler.removeCallbacks(autoScroll)
                removeCallbacks(autoScroll)
                if (fastDragging) {
                    fastDragging = false
                    thumbUntil = SystemClock.uptimeMillis() + 1000L
                    invalidate()
                }
                if (was == DRAG_HANDLE || was == DRAG_SELECT) {
                    if (action == MotionEvent.ACTION_UP) showActionMode()
                    return true
                }
                if (was == DRAG_FAST) return true
                val vt = velocity
                if (vt != null) {
                    vt.addMovement(e)
                    if (panning && action == MotionEvent.ACTION_UP) {
                        vt.computeCurrentVelocity(1000, maxFling.toFloat())
                        val vx = vt.xVelocity
                        val vy = vt.yVelocity
                        val fx = if (abs(vx) > abs(vy) * 1.5f) -vx.toInt() else 0
                        val fy = if (abs(vy) > abs(vx) * 0.6f) -vy.toInt() else 0
                        if (abs(fx) >= minFling || abs(fy) >= minFling) {
                            scroller.fling(sx, sy, fx, fy, 0, maxSx(), 0, maxSy())
                            postInvalidateOnAnimation()
                        }
                    }
                    vt.recycle()
                    velocity = null
                }
                panning = false
            }
        }
        return gestures.onTouchEvent(e) || true
    }

    private fun scrollToThumb(y: Float) {
        val th = tmpRect.height()
        val frac = ((y - fastGrab) / max(1f, height - th)).coerceIn(0f, 1f)
        sy = (frac * maxSy()).toInt()
        thumbUntil = SystemClock.uptimeMillis() + 1200L
        invalidate()
    }

    // ------------------------------------------------------------------ action mode

    private var actionMode: ActionMode? = null

    private val amCallback = object : ActionMode.Callback2() {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
            menu.add(0, ID_CUT, 0, android.R.string.cut).setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
            menu.add(0, ID_COPY, 1, android.R.string.copy).setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
            menu.add(0, ID_PASTE, 2, android.R.string.paste).setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
            menu.add(0, ID_SELECT_ALL, 3, android.R.string.selectAll).setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
            return true
        }

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
            val sel = core.hasSelection
            menu.findItem(ID_CUT)?.isVisible = sel && !readOnly
            menu.findItem(ID_COPY)?.isVisible = sel
            menu.findItem(ID_PASTE)?.isVisible = !readOnly
            return true
        }

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
            when (item.itemId) {
                ID_CUT -> {
                    cut()
                    mode.finish()
                }
                ID_COPY -> {
                    copy()
                    mode.finish()
                }
                ID_PASTE -> {
                    paste()
                    mode.finish()
                }
                ID_SELECT_ALL -> {
                    core.selectAll()
                    mode.invalidate()
                    mode.invalidateContentRect()
                }
            }
            return true
        }

        override fun onDestroyActionMode(mode: ActionMode) {
            if (actionMode === mode) actionMode = null
        }

        override fun onGetContentRect(mode: ActionMode, view: View, outRect: Rect) {
            val a = FloatArray(2)
            val b = FloatArray(2)
            posToScreen(core.selStart, a)
            posToScreen(core.selEnd, b)
            val top = min(a[1], b[1]) - lineH
            val bottom = max(a[1], b[1])
            val multiLine = abs(a[1] - b[1]) > 1f
            val left = if (multiLine) gutterW.toFloat() else min(a[0], b[0])
            val right = if (multiLine) width.toFloat() else max(a[0], b[0])
            outRect.set(left.toInt(), top.toInt().coerceAtLeast(0), max(right, left + 1f).toInt(), bottom.toInt().coerceAtMost(height))
        }
    }

    private fun showActionMode() {
        if (!isAttachedToWindow || !isFocused) return
        val m = actionMode
        if (m != null) {
            m.invalidate()
            m.invalidateContentRect()
            return
        }
        actionMode = startActionMode(amCallback, ActionMode.TYPE_FLOATING)
    }

    private fun hideActionMode() {
        actionMode?.finish()
        actionMode = null
    }

    // ------------------------------------------------------------------ keyboard (hardware + keys sent by the IME)

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (handleKey(keyCode, event)) return true
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_FORWARD_DEL, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_TAB -> return true
        }
        return super.onKeyUp(keyCode, event)
    }

    override fun onKeyMultiple(keyCode: Int, repeatCount: Int, event: KeyEvent): Boolean {
        val s = event.characters
        if (!s.isNullOrEmpty() && !readOnly) {
            core.insertText(s, true)
            return true
        }
        return super.onKeyMultiple(keyCode, repeatCount, event)
    }

    fun handleKey(keyCode: Int, event: KeyEvent): Boolean {
        val ctrl = event.isCtrlPressed || event.isMetaPressed
        val shift = event.isShiftPressed
        val page = max(1, height / lineH - 2)
        if (event.isAltPressed && !ctrl && (keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN)) {
            if (readOnly) return false
            core.moveLines(keyCode == KeyEvent.KEYCODE_DPAD_UP)
            return true
        }
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> if (ctrl) core.moveWord(false, shift) else core.moveLeft(shift)
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (ctrl) core.moveWord(true, shift) else core.moveRight(shift)
            KeyEvent.KEYCODE_DPAD_UP -> core.moveVertical(-1, shift)
            KeyEvent.KEYCODE_DPAD_DOWN -> core.moveVertical(1, shift)
            KeyEvent.KEYCODE_PAGE_UP -> core.moveVertical(-page, shift)
            KeyEvent.KEYCODE_PAGE_DOWN -> core.moveVertical(page, shift)
            KeyEvent.KEYCODE_MOVE_HOME -> if (ctrl) core.docStart(shift) else core.home(shift)
            KeyEvent.KEYCODE_MOVE_END -> if (ctrl) core.docEnd(shift) else core.end(shift)
            KeyEvent.KEYCODE_DEL -> {
                if (readOnly) return false
                if (ctrl) core.deleteWordBack() else core.backspace()
            }
            KeyEvent.KEYCODE_FORWARD_DEL -> {
                if (readOnly) return false
                core.deleteForward()
            }
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (readOnly) return false
                core.newline()
            }
            KeyEvent.KEYCODE_TAB -> {
                if (readOnly) return false
                core.tab(shift)
            }
            else -> {
                if (ctrl) {
                    when (keyCode) {
                        KeyEvent.KEYCODE_A -> selectAll()
                        KeyEvent.KEYCODE_C -> copy()
                        KeyEvent.KEYCODE_X -> cut()
                        KeyEvent.KEYCODE_V -> paste()
                        KeyEvent.KEYCODE_Z -> if (shift) redo() else undo()
                        KeyEvent.KEYCODE_Y -> redo()
                        KeyEvent.KEYCODE_D -> if (!readOnly) core.duplicateLines()
                        KeyEvent.KEYCODE_K -> if (!readOnly) core.deleteLines()
                        KeyEvent.KEYCODE_SLASH -> toggleComment()
                        KeyEvent.KEYCODE_S -> host?.onShortcut(SHORTCUT_SAVE)
                        KeyEvent.KEYCODE_F -> host?.onShortcut(SHORTCUT_FIND)
                        KeyEvent.KEYCODE_G -> host?.onShortcut(SHORTCUT_GOTO)
                        else -> return false
                    }
                    return true
                }
                if (readOnly) return false
                val u = event.unicodeChar
                if (u <= 0 || (u and KeyCharacterMap.COMBINING_ACCENT) != 0) return false
                core.insertText(String(Character.toChars(u and KeyCharacterMap.COMBINING_ACCENT_MASK)), true)
                return true
            }
        }
        return true
    }

    // ------------------------------------------------------------------ input method

    private var batchDepth = 0
    private var imeDirty = false
    private var imeFlushPosted = false
    private val imeFlushRunnable = Runnable {
        imeFlushPosted = false
        if (batchDepth == 0) flushIme()
    }

    private fun scheduleImeFlush() {
        if (imeFlushPosted) return
        imeFlushPosted = true
        post(imeFlushRunnable)
    }

    private fun imm(): InputMethodManager? = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager

    private fun flushIme() {
        if (!imeDirty) return
        imeDirty = false
        if (!isFocused) return
        val m = imm() ?: return
        m.updateSelection(this, core.selStartOffset(), core.selEndOffset(), core.compStartOffset(), core.compEndOffset())
    }

    private fun restartInput() {
        if (!isFocused) return
        imm()?.restartInput(this)
    }

    private fun showKeyboard() {
        if (readOnly) return
        imm()?.showSoftInput(this, 0)
    }

    override fun onCheckIsTextEditor(): Boolean = !readOnly

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        if (readOnly) return null
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_ACTION_NONE
        outAttrs.initialSelStart = core.selStartOffset()
        outAttrs.initialSelEnd = core.selEndOffset()
        outAttrs.initialCapsMode = 0
        batchDepth = 0
        return EditorInputConnection()
    }

    private inner class EditorInputConnection : BaseInputConnection(this, false) {

        private fun done() {
            if (batchDepth == 0) flushIme()
        }

        override fun beginBatchEdit(): Boolean {
            batchDepth++
            return true
        }

        override fun endBatchEdit(): Boolean {
            if (batchDepth > 0) batchDepth--
            if (batchDepth == 0) flushIme()
            return batchDepth > 0
        }

        override fun commitText(t: CharSequence, newCursorPosition: Int): Boolean {
            if (readOnly) return false
            if (t.length == 1 && t[0] == '\n' && !core.hasComposing) core.newline()
            else core.imeCommitText(t, newCursorPosition)
            done()
            return true
        }

        override fun setComposingText(t: CharSequence, newCursorPosition: Int): Boolean {
            if (readOnly) return false
            core.imeSetComposingText(t, newCursorPosition)
            done()
            return true
        }

        override fun setComposingRegion(start: Int, end: Int): Boolean {
            core.imeSetComposingRegion(start, end)
            done()
            return true
        }

        override fun finishComposingText(): Boolean {
            core.imeFinishComposing()
            invalidate()
            done()
            return true
        }

        override fun deleteSurroundingText(before: Int, after: Int): Boolean {
            if (readOnly) return false
            core.imeDeleteSurrounding(before, after)
            done()
            return true
        }

        override fun deleteSurroundingTextInCodePoints(before: Int, after: Int): Boolean {
            if (readOnly) return false
            core.imeDeleteSurroundingInCodePoints(before, after)
            done()
            return true
        }

        override fun setSelection(start: Int, end: Int): Boolean {
            core.imeSetSelection(start, end)
            done()
            return true
        }

        override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence = core.imeTextBefore(n)

        override fun getTextAfterCursor(n: Int, flags: Int): CharSequence = core.imeTextAfter(n)

        override fun getSelectedText(flags: Int): CharSequence? =
            if (core.hasSelection && doc.offsetOf(core.selEnd) - doc.offsetOf(core.selStart) < 100_000) core.selectedText() else null

        override fun getCursorCapsMode(reqModes: Int): Int = 0

        // Android 12+ keyboards ask for the text around the cursor with this call instead of getTextBefore/AfterCursor
        override fun getSurroundingText(beforeLength: Int, afterLength: Int, flags: Int): android.view.inputmethod.SurroundingText? {
            val before = core.imeTextBefore(beforeLength.coerceAtLeast(0))
            val after = core.imeTextAfter(afterLength.coerceAtLeast(0))
            val selLen = doc.offsetOf(core.selEnd) - doc.offsetOf(core.selStart)
            val sel = if (core.hasSelection && selLen < 100_000) core.selectedText() else ""
            val offset = core.selStartOffset() - before.length
            return android.view.inputmethod.SurroundingText(before + sel + after, before.length, before.length + sel.length, offset)
        }

        override fun getExtractedText(request: android.view.inputmethod.ExtractedTextRequest?, flags: Int): android.view.inputmethod.ExtractedText? = null

        override fun performEditorAction(actionCode: Int): Boolean {
            if (readOnly) return false
            core.newline()
            done()
            return true
        }

        override fun performContextMenuAction(id: Int): Boolean {
            when (id) {
                android.R.id.selectAll -> selectAll()
                android.R.id.cut -> cut()
                android.R.id.copy -> copy()
                android.R.id.paste -> paste()
                else -> return false
            }
            return true
        }

        override fun sendKeyEvent(event: KeyEvent): Boolean {
            if (event.action == KeyEvent.ACTION_DOWN) handleKey(event.keyCode, event)
            return true
        }

        override fun clearMetaKeyStates(states: Int): Boolean = true

        override fun requestCursorUpdates(cursorUpdateMode: Int): Boolean = false
    }

    // ------------------------------------------------------------------ lifecycle

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        restartBlink()
        if (!gainFocus) {
            caretHandleVisible = false
            hideActionMode()
        }
        invalidate()
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus) hideActionMode()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        scheduleAdvance(0L)
        restartBlink()
    }

    override fun onDetachedFromWindow() {
        uiHandler.removeCallbacks(blinkRunnable)
        uiHandler.removeCallbacks(advanceRunnable)
        advancePosted = false
        blinkRunning = false
        hideActionMode()
        super.onDetachedFromWindow()
    }

    companion object {
        const val SHORTCUT_SAVE = 1
        const val SHORTCUT_FIND = 2
        const val SHORTCUT_GOTO = 3

        private const val RING = 3000
        private const val MAX_CLIP = 900_000
        private val NO_ROWS = IntArray(0)

        private const val DRAG_NONE = 0
        private const val DRAG_HANDLE = 1
        private const val DRAG_SELECT = 2
        private const val DRAG_FAST = 3

        private const val ID_CUT = 1
        private const val ID_COPY = 2
        private const val ID_PASTE = 3
        private const val ID_SELECT_ALL = 4
    }
}
