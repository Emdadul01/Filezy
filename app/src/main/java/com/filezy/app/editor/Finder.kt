package com.filezy.app.editor

import java.util.regex.Matcher
import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException

/** What to search for. Matches never span lines. */
class FindOptions(
    val query: String,
    val caseSensitive: Boolean = false,
    val regex: Boolean = false,
    val wholeWord: Boolean = false
) {
    private var compiled: Pattern? = null
    private var failed = false

    /** Compiled pattern (regex mode only); null when the expression is invalid. */
    val pattern: Pattern?
        get() {
            if (!regex || failed) return null
            if (compiled == null) {
                try {
                    var flags = 0
                    if (!caseSensitive) flags = flags or Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE
                    compiled = Pattern.compile(if (wholeWord) "\\b(?:$query)\\b" else query, flags)
                } catch (e: PatternSyntaxException) {
                    failed = true
                }
            }
            return compiled
        }

    val isValid: Boolean get() = query.isNotEmpty() && (!regex || pattern != null)
}

object Finder {

    /** Finds the next match in [line] at or after [from]. Returns start in the high 32 bits and end in the low 32 bits, or -1. */
    fun matchInLine(line: String, from: Int, o: FindOptions): Long {
        if (!o.isValid || from > line.length) return -1L
        val p = o.pattern
        if (p != null) {
            val m = p.matcher(line)
            var start = from
            while (start <= line.length && m.find(start)) {
                if (m.end() > m.start()) return (m.start().toLong() shl 32) or m.end().toLong()
                start = m.end() + 1 // skip empty matches
            }
            return -1L
        }
        val q = o.query
        var i = line.indexOf(q, from, !o.caseSensitive)
        while (i >= 0) {
            if (!o.wholeWord || isWholeWord(line, i, i + q.length)) return (i.toLong() shl 32) or (i + q.length).toLong()
            i = line.indexOf(q, i + 1, !o.caseSensitive)
        }
        return -1L
    }

    private fun isWholeWord(line: String, s: Int, e: Int): Boolean {
        if (s > 0 && EditorCore.isWordChar(line[s - 1])) return false
        if (e < line.length && EditorCore.isWordChar(line[e])) return false
        return true
    }

    /** Last match in [line] that ends at or before [before] (exclusive end limit). */
    fun lastMatchInLine(line: String, before: Int, o: FindOptions): Long {
        var best = -1L
        var from = 0
        while (true) {
            val m = matchInLine(line, from, o)
            if (m < 0) break
            val e = (m and 0xFFFFFFFFL).toInt()
            if (e > before) break
            best = m
            from = (m ushr 32).toInt() + 1
        }
        return best
    }

    /** Next match after [from] (document order); wraps around the document. Returns {start, end} positions or null. */
    fun next(doc: TextStore, from: Long, o: FindOptions, wrap: Boolean = true): LongArray? {
        if (!o.isValid) return null
        val sl = P.line(from)
        var l = sl
        var col = P.col(from)
        while (true) {
            if (l >= doc.lineCount) break
            val m = matchInLine(doc.text(l), col, o)
            if (m >= 0) return longArrayOf(P.of(l, (m ushr 32).toInt()), P.of(l, (m and 0xFFFFFFFFL).toInt()))
            l++
            col = 0
        }
        if (!wrap) return null
        l = 0
        while (l <= sl && l < doc.lineCount) {
            val m = matchInLine(doc.text(l), 0, o)
            if (m >= 0) {
                val s = (m ushr 32).toInt()
                if (l < sl || s <= P.col(from)) return longArrayOf(P.of(l, s), P.of(l, (m and 0xFFFFFFFFL).toInt()))
            }
            l++
        }
        return null
    }

    /** Previous match that ends at or before [from]; wraps around. */
    fun previous(doc: TextStore, from: Long, o: FindOptions, wrap: Boolean = true): LongArray? {
        if (!o.isValid) return null
        var l = P.line(from)
        var limit = P.col(from)
        while (l >= 0) {
            val m = lastMatchInLine(doc.text(l), limit, o)
            if (m >= 0) return longArrayOf(P.of(l, (m ushr 32).toInt()), P.of(l, (m and 0xFFFFFFFFL).toInt()))
            l--
            if (l >= 0) limit = doc.text(l).length
        }
        if (!wrap) return null
        l = doc.lineCount - 1
        while (l >= P.line(from)) {
            val m = lastMatchInLine(doc.text(l), doc.text(l).length, o)
            if (m >= 0) return longArrayOf(P.of(l, (m ushr 32).toInt()), P.of(l, (m and 0xFFFFFFFFL).toInt()))
            l--
        }
        return null
    }

    /** Number of matches (stops counting at [limit]). */
    fun count(doc: TextStore, o: FindOptions, limit: Int = 100000): Int {
        if (!o.isValid) return 0
        var n = 0
        for (i in 0 until doc.lineCount) {
            var from = 0
            val t = doc.text(i)
            while (true) {
                val m = matchInLine(t, from, o)
                if (m < 0) break
                n++
                if (n >= limit) return n
                from = (m and 0xFFFFFFFFL).toInt()
            }
        }
        return n
    }

    /** Replaces matches in one line. Returns the new text or null when nothing matched. */
    fun replaceInLine(line: String, o: FindOptions, replacement: String): String? {
        if (!o.isValid) return null
        val p = o.pattern
        if (p != null) {
            val m: Matcher = p.matcher(line)
            if (!m.find()) return null
            return try {
                m.reset()
                m.replaceAll(replacement)
            } catch (e: Exception) {
                null
            }
        }
        var m = matchInLine(line, 0, o)
        if (m < 0) return null
        val sb = StringBuilder()
        var last = 0
        while (m >= 0) {
            val s = (m ushr 32).toInt()
            val e = (m and 0xFFFFFFFFL).toInt()
            sb.append(line, last, s).append(replacement)
            last = e
            m = matchInLine(line, e, o)
        }
        sb.append(line, last, line.length)
        return sb.toString()
    }

    /** Replacement text for a single [matched] string (regex groups are expanded). */
    fun replacementFor(matched: String, o: FindOptions, replacement: String): String {
        val p = o.pattern ?: return replacement
        return try {
            val m = p.matcher(matched)
            if (m.find()) m.replaceFirst(replacement) else replacement
        } catch (e: Exception) {
            replacement
        }
    }
}
