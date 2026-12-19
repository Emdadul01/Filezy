package com.filezy.app.editor

/** Position inside the document packed into one Long: (line shl 32) | column. Comparable with the normal operators. */
@Suppress("NOTHING_TO_INLINE")
object P {
    inline fun of(line: Int, col: Int): Long = (line.toLong() shl 32) or (col.toLong() and 0xFFFFFFFFL)
    inline fun line(p: Long): Int = (p ushr 32).toInt()
    inline fun col(p: Long): Int = (p and 0xFFFFFFFFL).toInt()
}

/**
 * One line of text plus everything that is cached for it (syntax tokens, layout hints).
 * The caches are dropped automatically when the text changes because [TextStore] resets them.
 */
class Line(@JvmField var text: String) {
    /** Lexer state at the start of this line (valid only while the store says so). */
    @JvmField var startState: Int = 0

    /** Lexer state after the last character of this line. */
    @JvmField var endState: Int = 0

    /** Flat triples: start, end, kind. Null = not tokenized yet. */
    @JvmField var tokens: IntArray? = null
    /** Number of ints used in [tokens] (3 per token). */
    @JvmField var tokenCount: Int = 0

    /** Bit 0: "simple" computed, bit 1: simple (printable ASCII only, no tab). */
    @JvmField var flags: Int = 0

    /** Wrap mode: start column of every visual row after the first. Null = one row / not computed. */
    @JvmField var rowStarts: IntArray? = null
    @JvmField var rowsKey: Long = -1L

    /** Anything the view wants to remember per line (checkpoints for wide lines). */
    @JvmField var aux: Any? = null

    /** True while this line is registered in the view's cache ring. */
    @JvmField var inRing: Boolean = false

    val length: Int get() = text.length

    fun isSimple(): Boolean {
        if (flags and 1 != 0) return flags and 2 != 0
        val t = text
        var simple = true
        for (i in 0 until t.length) {
            val c = t[i]
            if (c < ' ' || c > '~') {
                simple = false
                break
            }
        }
        flags = flags or 1 or (if (simple) 2 else 0)
        return simple
    }

    /** Forget syntax tokens (and everything the view derived from them). */
    fun resetTokens() {
        tokens = null
        tokenCount = 0
        aux = null
    }

    fun resetCaches() {
        resetTokens()
        flags = 0
        rowStarts = null
        rowsKey = -1L
    }
}

/**
 * The document: a list of lines. Every edit goes through [replace]. Offsets (needed by the keyboard / IME which
 * talks in absolute character offsets) are derived lazily from cached line starts, so typing is O(1) per edit.
 */
class TextStore {

    interface Listener {
        /** Lines [startLine, startLine + oldCount) were replaced by [newCount] lines. */
        fun onTextChanged(startLine: Int, oldCount: Int, newCount: Int)
    }

    @JvmField val lines = ArrayList<Line>()

    /** Total characters including one separator between lines. */
    var length: Int = 0
        private set

    var version: Int = 0
        private set

    var listener: Listener? = null

    private var starts = IntArray(256)
    private var startsValid = 1

    init {
        lines.add(Line(""))
    }

    val lineCount: Int get() = lines.size

    fun text(line: Int): String = lines[line].text

    /** Replaces the whole document (used when loading). No listener call. */
    fun load(texts: List<String>) {
        lines.clear()
        var total = 0
        if (texts.isEmpty()) {
            lines.add(Line(""))
        } else {
            lines.ensureCapacity(texts.size)
            for (t in texts) {
                lines.add(Line(t))
                total += t.length
            }
            total += texts.size - 1
        }
        length = total
        startsValid = 1
        version++
    }

    // ------------------------------------------------------------------ offsets

    private fun growStarts(need: Int) {
        if (need > starts.size) starts = starts.copyOf(maxOf(need, starts.size * 2))
    }

    /** Absolute offset of the first character of [line]. */
    fun lineStart(line: Int): Int {
        if (line < 0) return 0
        val l = minOf(line, lines.size - 1)
        if (l < startsValid) return starts[l]
        growStarts(l + 1)
        var i = startsValid
        var s = starts[i - 1] + lines[i - 1].text.length + 1
        while (i <= l) {
            starts[i] = s
            s += lines[i].text.length + 1
            i++
        }
        startsValid = i
        return starts[l]
    }

    fun offsetOf(pos: Long): Int = lineStart(P.line(pos)) + P.col(pos)

    fun offsetOf(line: Int, col: Int): Int = lineStart(line) + col

    /** Position of an absolute offset (clamped to the document). */
    fun posOf(offset: Int): Long {
        val off = offset.coerceIn(0, length)
        // grow the valid prefix until it covers the offset (cheap near the area that was touched last)
        var l = startsValid - 1
        if (off >= starts[l]) {
            while (l + 1 < lines.size) {
                val next = lineStart(l + 1)
                if (next > off) break
                l++
            }
            return P.of(l, off - starts[l])
        }
        var lo = 0
        var hi = l
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (starts[mid] <= off) lo = mid else hi = mid - 1
        }
        return P.of(lo, off - starts[lo])
    }

    // ------------------------------------------------------------------ reading

    fun clampPos(p: Long): Long {
        var l = P.line(p)
        var c = P.col(p)
        if (l < 0) return 0L
        if (l >= lines.size) return end()
        val len = lines[l].text.length
        if (c < 0) c = 0
        if (c > len) c = len
        return P.of(l, c)
    }

    fun end(): Long = P.of(lines.size - 1, lines[lines.size - 1].text.length)

    fun getText(from: Long, to: Long): String {
        var a = from
        var b = to
        if (a > b) {
            val t = a
            a = b
            b = t
        }
        val sl = P.line(a)
        val el = P.line(b)
        val sc = P.col(a)
        val ec = P.col(b)
        if (sl == el) return lines[sl].text.substring(sc, ec)
        val sb = StringBuilder()
        sb.append(lines[sl].text, sc, lines[sl].text.length)
        for (i in sl + 1 until el) sb.append('\n').append(lines[i].text)
        sb.append('\n').append(lines[el].text, 0, ec)
        return sb.toString()
    }

    /** The whole document with the given line separator. */
    fun fullText(eol: String): String {
        val sb = StringBuilder(length + 16)
        for (i in 0 until lines.size) {
            if (i > 0) sb.append(eol)
            sb.append(lines[i].text)
        }
        return sb.toString()
    }

    // ------------------------------------------------------------------ writing

    /**
     * Replaces the range [from, to) with [text] and returns the position right after the inserted text.
     * Line breaks in [text] ("\n", "\r\n", "\r") all become one line break.
     */
    fun replace(from: Long, to: Long, text: String): Long {
        var a = clampPos(from)
        var b = clampPos(to)
        if (a > b) {
            val t = a
            a = b
            b = t
        }
        val sl = P.line(a)
        val el = P.line(b)
        val sc = P.col(a)
        val ec = P.col(b)
        val src = if (text.indexOf('\r') >= 0) text.replace("\r\n", "\n").replace('\r', '\n') else text

        // removed length for the running total
        var removed = 0
        if (sl == el) {
            removed = ec - sc
        } else {
            removed = lines[sl].text.length - sc + 1
            for (i in sl + 1 until el) removed += lines[i].text.length + 1
            removed += ec
        }
        val added = src.length

        val first = lines[sl]
        val head = first.text.substring(0, sc)
        val tail = lines[el].text.substring(ec)

        val oldCount = el - sl + 1
        val endPos: Long
        val newCount: Int

        if (src.indexOf('\n') < 0) {
            // one resulting line
            val nt = if (head.isEmpty() && tail.isEmpty()) src else head + src + tail
            first.text = nt
            first.resetCaches()
            if (el > sl) {
                lines.subList(sl + 1, el + 1).clear()
            }
            newCount = 1
            endPos = P.of(sl, head.length + src.length)
        } else {
            val parts = splitLines(src)
            newCount = parts.size
            first.text = head + parts[0]
            first.resetCaches()
            if (el > sl) {
                lines.subList(sl + 1, el + 1).clear()
            }
            val fresh = ArrayList<Line>(parts.size - 1)
            for (i in 1 until parts.size) {
                val t = if (i == parts.size - 1) parts[i] + tail else parts[i]
                fresh.add(Line(t))
            }
            lines.addAll(sl + 1, fresh)
            endPos = P.of(sl + parts.size - 1, parts[parts.size - 1].length)
        }

        length += added - removed
        if (startsValid > sl + 1) startsValid = sl + 1
        version++
        listener?.onTextChanged(sl, oldCount, newCount)
        return endPos
    }

    companion object {
        fun splitLines(s: String): List<String> {
            val out = ArrayList<String>()
            var i = 0
            while (true) {
                val j = s.indexOf('\n', i)
                if (j < 0) {
                    out.add(s.substring(i))
                    break
                }
                out.add(s.substring(i, j))
                i = j + 1
            }
            return out
        }

        /** Position after inserting [text] at [start] (text already normalised to "\n" breaks). */
        fun advance(start: Long, text: String): Long {
            var nl = 0
            var last = -1
            var i = text.indexOf('\n')
            while (i >= 0) {
                nl++
                last = i
                i = text.indexOf('\n', i + 1)
            }
            return if (nl == 0) P.of(P.line(start), P.col(start) + text.length)
            else P.of(P.line(start) + nl, text.length - last - 1)
        }
    }
}
