package com.filezy.app.editor

/**
 * Keeps the lexer state of every line up to date and hands out tokens for the lines that are on screen.
 *
 * Only lines that are drawn are tokenized. The state at the start of a line (inside a block comment, inside a triple
 * quoted string, ...) is computed lazily from the top of the file and then refreshed in small slices by [advance], so
 * opening a big file never waits for the highlighter. After an edit, lexing stops as soon as the state of a following
 * line is unchanged, so typing costs about one line.
 */
class Highlighter(private val doc: TextStore) : TextStore.Listener {

    var lexer: Lexer? = null
        private set

    /** Lines [0, validUpTo] have a correct [Line.startState]. */
    private var validUpTo = 0
    private val buf = TokenBuf()

    /** True while [advance] still has work to do. */
    val pending: Boolean get() = lexer != null && validUpTo < doc.lineCount - 1

    fun setLexer(l: Lexer?) {
        lexer = l
        invalidateAll()
    }

    fun invalidateAll() {
        validUpTo = 0
        val lines = doc.lines
        for (i in 0 until lines.size) {
            val ln = lines[i]
            ln.resetTokens()
            ln.startState = 0
        }
    }

    override fun onTextChanged(startLine: Int, oldCount: Int, newCount: Int) {
        val lx = lexer ?: return
        val lines = doc.lines
        if (startLine > validUpTo) {
            // below the computed area: nothing is cached there that depends on this edit
            return
        }
        val oldHorizon = validUpTo
        val firstOldAfter = startLine + newCount
        val newHorizon = if (oldHorizon >= startLine + oldCount) oldHorizon + (newCount - oldCount) else -1
        var k = startLine
        validUpTo = startLine
        var steps = 0
        while (k < lines.size) {
            val end = lexLine(lx, k, true)
            if (k + 1 >= lines.size) {
                validUpTo = k
                break
            }
            val next = lines[k + 1]
            val oldLine = k + 1 >= firstOldAfter
            if (oldLine && newHorizon >= k + 1 && next.startState == end) {
                validUpTo = newHorizon
                break
            }
            if (!oldLine || next.startState != end) {
                next.startState = end
                next.resetTokens()
            }
            k++
            validUpTo = k
            if (++steps > MAX_SYNC_LINES) break
        }
    }

    private fun lexLine(lx: Lexer, i: Int, keepTokens: Boolean): Int {
        val line = doc.lines[i]
        val end: Int
        if (keepTokens) {
            buf.clear()
            end = lx.lex(line.text, line.startState, buf)
            line.tokens = if (buf.n == 0) EMPTY else buf.toArray()
            line.tokenCount = buf.n
        } else {
            end = lx.lex(line.text, line.startState, null)
        }
        line.endState = end
        return end
    }

    /** Makes the start state of [line] valid (lexing the lines above it if needed). */
    fun ensureState(line: Int) {
        val lx = lexer ?: return
        val lines = doc.lines
        val target = minOf(line, lines.size - 1)
        while (validUpTo < target) {
            val end = lexLine(lx, validUpTo, false)
            val next = lines[validUpTo + 1]
            if (next.startState != end) {
                next.startState = end
                next.resetTokens()
            }
            validUpTo++
        }
    }

    /** Tokens of [lineIndex] (flat start / end / kind triples) or null when there is no lexer. */
    fun tokens(lineIndex: Int): Line? {
        val lx = lexer ?: return null
        ensureState(lineIndex)
        val line = doc.lines[lineIndex]
        if (line.tokens == null) lexLine(lx, lineIndex, true)
        return line
    }

    /** Continues lexing from the first unknown line for about [budgetNanos]. Returns true when everything is up to date. */
    fun advance(budgetNanos: Long): Boolean {
        val lx = lexer ?: return true
        val lines = doc.lines
        val t0 = System.nanoTime()
        var count = 0
        while (validUpTo < lines.size - 1) {
            val end = lexLine(lx, validUpTo, false)
            val next = lines[validUpTo + 1]
            if (next.startState != end) {
                next.startState = end
                next.resetTokens()
            }
            validUpTo++
            if (++count and 63 == 0 && System.nanoTime() - t0 > budgetNanos) return false
        }
        return true
    }

    companion object {
        private const val MAX_SYNC_LINES = 400
        private val EMPTY = IntArray(0)
    }
}
