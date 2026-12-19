package com.filezy.app.editor

/** Token kinds. The editor maps them to colors in [EditorTheme]. */
object K {
    const val PLAIN = 0
    const val KEYWORD = 1
    const val TYPE = 2
    const val FUNCTION = 3
    const val STRING = 4
    const val COMMENT = 5
    const val NUMBER = 6
    const val CONSTANT = 7
    const val ANNOTATION = 8
    const val PREPROC = 9
    const val TAG = 10
    const val ATTR = 11
    const val KEY = 12
    const val VARIABLE = 13
    const val BUILTIN = 14
    const val HEADING = 15
    const val LINK = 16
    const val ADDED = 17
    const val REMOVED = 18
    const val ERROR = 19
    const val WARN = 20
    const val INFO = 21
    const val DEBUG = 22
    const val REGISTER = 23
    const val LABEL = 24
    const val COUNT = 25
}

/** Growable list of (start, end, kind) triples. */
class TokenBuf {
    @JvmField var a = IntArray(96)
    @JvmField var n = 0 // number of ints used

    fun add(s: Int, e: Int, kind: Int) {
        if (e <= s || kind == K.PLAIN) return
        if (n + 3 > a.size) a = a.copyOf(a.size * 2)
        // merge with the previous token when they touch and have the same kind
        if (n >= 3 && a[n - 1] == kind && a[n - 2] == s) {
            a[n - 2] = e
            return
        }
        a[n] = s
        a[n + 1] = e
        a[n + 2] = kind
        n += 3
    }

    fun clear() {
        n = 0
    }

    fun toArray(): IntArray = a.copyOf(n)
}

/** Splits a line into colored tokens. Multi-line constructs are carried in an Int state from line to line. */
abstract class Lexer {
    /** Lexes [text] which starts in lexer state [state]; returns the state at the end of the line. [out] may be null. */
    abstract fun lex(text: String, state: Int, out: TokenBuf?): Int

    /** Lines longer than this are not tokenized (only their state is carried over cheaply). */
    open val maxLineLength: Int get() = 20000
}

internal fun isIdStart(c: Char): Boolean = c == '_' || c.isLetter()

internal fun isIdPart(c: Char): Boolean = c == '_' || c.isLetterOrDigit()

internal fun isDigit(c: Char): Boolean = c in '0'..'9'

internal fun isHex(c: Char): Boolean = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'

internal fun words(s: String): Set<String> {
    val set = HashSet<String>()
    for (w in s.split(' ', '\n')) if (w.isNotEmpty()) set.add(w)
    return set
}

/** Returns the end of a number starting at [i]. */
internal fun scanNumber(t: String, i: Int): Int {
    val n = t.length
    var j = i
    if (t[j] == '0' && j + 1 < n) {
        val x = t[j + 1]
        if (x == 'x' || x == 'X') {
            j += 2
            while (j < n && (isHex(t[j]) || t[j] == '_')) j++
            while (j < n && (t[j] == 'u' || t[j] == 'U' || t[j] == 'l' || t[j] == 'L')) j++
            return j
        }
        if (x == 'b' || x == 'B' || x == 'o' || x == 'O') {
            if (j + 2 < n && isDigit(t[j + 2])) {
                j += 2
                while (j < n && (isDigit(t[j]) || t[j] == '_')) j++
                while (j < n && (t[j] == 'u' || t[j] == 'U' || t[j] == 'l' || t[j] == 'L')) j++
                return j
            }
        }
    }
    while (j < n && (isDigit(t[j]) || t[j] == '_')) j++
    if (j + 1 < n && t[j] == '.' && isDigit(t[j + 1])) {
        j++
        while (j < n && (isDigit(t[j]) || t[j] == '_')) j++
    } else if (j < n && t[j] == '.' && !(j + 1 < n && (t[j + 1] == '.' || isIdStart(t[j + 1])))) {
        j++
    }
    if (j < n && (t[j] == 'e' || t[j] == 'E')) {
        var k = j + 1
        if (k < n && (t[k] == '+' || t[k] == '-')) k++
        if (k < n && isDigit(t[k])) {
            j = k
            while (j < n && isDigit(t[j])) j++
        }
    }
    // suffixes: f, L, u, ul, px, em ...
    while (j < n && (t[j].isLetter() || t[j] == '%')) {
        j++
        if (j < n && t[j] == '%') {
            j++
            break
        }
    }
    return j
}

/** `[[`, `[=[`, `[==[` ... starting at [i]: returns the level (number of '=') or -1. */
internal fun longBracketLevel(t: String, i: Int): Int {
    if (i >= t.length || t[i] != '[') return -1
    var j = i + 1
    var level = 0
    while (j < t.length && t[j] == '=') {
        level++
        j++
    }
    return if (j < t.length && t[j] == '[') level else -1
}

internal fun longBracketClose(level: Int): String {
    val sb = StringBuilder("]")
    for (i in 0 until level) sb.append('=')
    sb.append(']')
    return sb.toString()
}

/** Configuration of the generic code lexer. */
class CodeSpec(
    val keywords: Set<String>,
    val types: Set<String> = emptySet(),
    val builtins: Set<String> = emptySet(),
    val constants: Set<String> = emptySet(),
    val lineComments: List<String> = emptyList(),
    val blockOpen: String? = null,
    val blockClose: String? = null,
    val quotes: String = "\"'",
    val tripleQuotes: String = "",          // quote characters that have a multi-line """ form
    val backtickMulti: Boolean = false,      // `...` may span lines (JS template, Go raw string)
    val luaLong: Boolean = false,            // [[ ]] strings and --[[ ]] comments
    val caseInsensitive: Boolean = false,
    val stringPrefixes: Boolean = false,     // python r"" b"" f""
    val decorators: Boolean = false,         // @Name
    val preproc: Boolean = false,            // #include / #define
    val dollarVars: Boolean = false,         // $name ${name}
    val atVars: Boolean = false,             // @name @@name (ruby)
    val typeHeuristic: Boolean = false,      // CamelCase -> type, ALL_CAPS -> constant
    val macroBang: Boolean = false,          // name! (rust)
    val declWords: Map<String, Int> = emptyMap(),
    val hashNeedsBoundary: Boolean = false,  // '#' starts a comment only after whitespace (shell)
    val remComment: Boolean = false,         // batch: REM
    val dollarInIdent: Boolean = false       // $ is part of identifiers (js, java)
)

/** One lexer for the whole C / Java / Python / Lua / shell / SQL ... family, driven by a [CodeSpec]. */
class CodeLexer(private val s: CodeSpec) : Lexer() {

    private val blockOpen = s.blockOpen
    private val blockClose = s.blockClose
    private val firstCharOfLineComments = s.lineComments.mapNotNull { it.firstOrNull() }.toSet()

    override fun lex(text: String, state: Int, out: TokenBuf?): Int {
        val n = text.length
        var st = state
        var i = 0
        val mode = st and 0xF
        if (n > maxLineLength) {
            // too long to color: keep state tracking cheap by only looking for the closer of an open construct
            return longLine(text, st)
        }
        if (mode != MODE_NORMAL) {
            val end = continueMulti(text, mode, st ushr 4, out)
            if (end < 0) return st
            i = end
            st = MODE_NORMAL
        }
        var pendingDecl = 0
        var firstTokenOnLine = true
        while (i < n) {
            val c = text[i]
            if (c == ' ' || c == '\t') {
                i++
                continue
            }
            val wasFirst = firstTokenOnLine
            firstTokenOnLine = false

            // ---- block comment
            if (blockOpen != null && text.startsWith(blockOpen, i)) {
                val e = text.indexOf(blockClose!!, i + blockOpen.length)
                if (e < 0) {
                    out?.add(i, n, K.COMMENT)
                    return MODE_BLOCK
                }
                out?.add(i, e + blockClose.length, K.COMMENT)
                i = e + blockClose.length
                pendingDecl = 0
                continue
            }
            // ---- lua long comment / line comment
            if (s.luaLong && c == '-' && text.startsWith("--", i)) {
                val lvl = longBracketLevel(text, i + 2)
                if (lvl >= 0) {
                    val close = longBracketClose(lvl)
                    val e = text.indexOf(close, i + 4 + lvl)
                    if (e < 0) {
                        out?.add(i, n, K.COMMENT)
                        return MODE_LUA_COMMENT or (lvl shl 4)
                    }
                    out?.add(i, e + close.length, K.COMMENT)
                    i = e + close.length
                    continue
                }
            }
            if (firstCharOfLineComments.contains(c)) {
                var isComment = false
                for (lc in s.lineComments) {
                    if (text.startsWith(lc, i)) {
                        isComment = true
                        break
                    }
                }
                if (isComment && s.hashNeedsBoundary && c == '#') {
                    isComment = i == 0 || text[i - 1].isWhitespace() || text[i - 1] == ';' || text[i - 1] == '&' ||
                        text[i - 1] == '|' || text[i - 1] == '('
                }
                if (isComment && s.preproc && c == '#' && wasFirstNonSpace(text, i)) isComment = false
                if (isComment) {
                    out?.add(i, n, K.COMMENT)
                    return MODE_NORMAL
                }
            }
            // ---- preprocessor
            if (s.preproc && c == '#' && wasFirstNonSpace(text, i)) {
                var j = i + 1
                while (j < n && (text[j] == ' ' || text[j] == '\t')) j++
                val ws = j
                while (j < n && isIdPart(text[j])) j++
                out?.add(i, j, K.PREPROC)
                val word = text.substring(ws, j)
                i = j
                if (word == "include" || word == "import") {
                    while (i < n && (text[i] == ' ' || text[i] == '\t')) i++
                    if (i < n && text[i] == '<') {
                        val e = text.indexOf('>', i)
                        if (e > 0) {
                            out?.add(i, e + 1, K.STRING)
                            i = e + 1
                        }
                    }
                }
                continue
            }
            // ---- strings
            if (s.quotes.indexOf(c) >= 0) {
                val r = scanString(text, i, c, out)
                if (r < 0) return -r // entered a multi-line string: -(state)
                i = r
                pendingDecl = 0
                continue
            }
            if (c == '`' && s.backtickMulti) {
                val e = findUnescaped(text, i + 1, '`')
                if (e < 0) {
                    out?.add(i, n, K.STRING)
                    return MODE_BACKTICK
                }
                out?.add(i, e + 1, K.STRING)
                i = e + 1
                continue
            }
            if (s.luaLong && c == '[') {
                val lvl = longBracketLevel(text, i)
                if (lvl >= 0) {
                    val close = longBracketClose(lvl)
                    val e = text.indexOf(close, i + 2 + lvl)
                    if (e < 0) {
                        out?.add(i, n, K.STRING)
                        return MODE_LUA_STRING or (lvl shl 4)
                    }
                    out?.add(i, e + close.length, K.STRING)
                    i = e + close.length
                    continue
                }
            }
            // ---- numbers
            if (isDigit(c) || (c == '.' && i + 1 < n && isDigit(text[i + 1]) && (i == 0 || !isIdPart(text[i - 1])))) {
                val e = scanNumber(text, i)
                out?.add(i, e, K.NUMBER)
                i = e
                pendingDecl = 0
                continue
            }
            // ---- identifiers
            if (isIdStart(c) || (c == '$' && s.dollarInIdent)) {
                var j = i + 1
                while (j < n && (isIdPart(text[j]) || (text[j] == '$' && s.dollarInIdent))) j++
                // string prefix (python r"..", b"..", f"..")
                if (s.stringPrefixes && j < n && (text[j] == '"' || text[j] == '\'') && j - i <= 2 && isStringPrefix(text, i, j)) {
                    val r = scanString(text, j, text[j], out, i)
                    if (r < 0) return -r
                    i = r
                    continue
                }
                var kind = K.PLAIN
                val word = text.substring(i, j)
                val key = if (s.caseInsensitive) word.lowercase() else word
                if (s.remComment && wasFirst && key == "rem") {
                    out?.add(i, n, K.COMMENT)
                    return MODE_NORMAL
                }
                val decl = s.declWords[key]
                if (key in s.keywords) {
                    kind = K.KEYWORD
                } else if (key in s.constants) {
                    kind = K.CONSTANT
                } else if (key in s.types) {
                    kind = K.TYPE
                } else if (key in s.builtins) {
                    kind = K.BUILTIN
                } else if (pendingDecl != 0) {
                    kind = pendingDecl
                } else {
                    var k = j
                    while (k < n && (text[k] == ' ' || text[k] == '\t')) k++
                    if (k < n && text[k] == '(') {
                        kind = K.FUNCTION
                    } else if (s.macroBang && k < n && text[k] == '!' && (k + 1 >= n || text[k + 1] != '=')) {
                        kind = K.FUNCTION
                    } else if (s.typeHeuristic && word[0].isUpperCase()) {
                        kind = if (word.length > 1 && isAllCaps(word)) K.CONSTANT else K.TYPE
                    }
                }
                out?.add(i, j, kind)
                pendingDecl = if (decl != null && kind == K.KEYWORD) decl else 0
                i = j
                continue
            }
            // ---- decorators / variables
            if (c == '@' && i + 1 < n) {
                if (s.decorators && isIdStart(text[i + 1])) {
                    var j = i + 2
                    while (j < n && (isIdPart(text[j]) || text[j] == '.')) j++
                    out?.add(i, j, K.ANNOTATION)
                    i = j
                    continue
                }
                if (s.atVars && (isIdStart(text[i + 1]) || text[i + 1] == '@')) {
                    var j = i + 1
                    while (j < n && (text[j] == '@')) j++
                    while (j < n && isIdPart(text[j])) j++
                    out?.add(i, j, K.VARIABLE)
                    i = j
                    continue
                }
            }
            if (c == '$' && s.dollarVars && i + 1 < n) {
                val d = text[i + 1]
                if (isIdStart(d)) {
                    var j = i + 2
                    while (j < n && isIdPart(text[j])) j++
                    out?.add(i, j, K.VARIABLE)
                    i = j
                    continue
                }
                if (d == '{') {
                    val e = text.indexOf('}', i + 2)
                    val end = if (e < 0) n else e + 1
                    out?.add(i, end, K.VARIABLE)
                    i = end
                    continue
                }
                if (isDigit(d) || d == '@' || d == '#' || d == '?' || d == '!' || d == '*' || d == '$') {
                    out?.add(i, i + 2, K.VARIABLE)
                    i += 2
                    continue
                }
            }
            if (c == '%' && s.remComment) {
                // batch variables %name% / %1
                val e = text.indexOf('%', i + 1)
                if (e > i + 1 && e - i < 40) {
                    out?.add(i, e + 1, K.VARIABLE)
                    i = e + 1
                    continue
                }
                if (i + 1 < n && isDigit(text[i + 1])) {
                    out?.add(i, i + 2, K.VARIABLE)
                    i += 2
                    continue
                }
            }
            pendingDecl = 0
            i++
        }
        return MODE_NORMAL
    }

    private fun wasFirstNonSpace(text: String, i: Int): Boolean {
        var k = i - 1
        while (k >= 0) {
            if (text[k] != ' ' && text[k] != '\t') return false
            k--
        }
        return true
    }

    private fun isAllCaps(w: String): Boolean {
        var hasLetter = false
        for (ch in w) {
            if (ch.isLowerCase()) return false
            if (ch.isLetter()) hasLetter = true
        }
        return hasLetter
    }

    private fun isStringPrefix(t: String, a: Int, b: Int): Boolean {
        val p = t.substring(a, b).lowercase()
        return p == "r" || p == "u" || p == "b" || p == "f" || p == "br" || p == "rb" || p == "fr" || p == "rf" || p == "ur"
    }

    /**
     * Scans a string whose quote character is at [q]. Emits the token starting at [tokStart] and returns the index after it,
     * or the negated state when a multi-line string continues on the next line.
     */
    private fun scanString(text: String, q: Int, quote: Char, out: TokenBuf?, tokStart: Int = q): Int {
        val n = text.length
        if (s.tripleQuotes.indexOf(quote) >= 0 && q + 2 < n && text[q + 1] == quote && text[q + 2] == quote) {
            val e = findTriple(text, q + 3, quote)
            if (e < 0) {
                out?.add(tokStart, n, K.STRING)
                return -(if (quote == '"') MODE_TRIPLE_DQ else MODE_TRIPLE_SQ)
            }
            out?.add(tokStart, e + 3, K.STRING)
            return e + 3
        }
        var j = q + 1
        while (j < n) {
            val ch = text[j]
            if (ch == '\\') {
                j += 2
                continue
            }
            if (ch == quote) {
                j++
                out?.add(tokStart, j, K.STRING)
                return j
            }
            j++
        }
        out?.add(tokStart, n, K.STRING)
        return n
    }

    private fun findUnescaped(text: String, from: Int, ch: Char): Int {
        var j = from
        while (j < text.length) {
            val c = text[j]
            if (c == '\\') {
                j += 2
                continue
            }
            if (c == ch) return j
            j++
        }
        return -1
    }

    private fun findTriple(text: String, from: Int, quote: Char): Int {
        var j = from
        val n = text.length
        while (j < n) {
            val c = text[j]
            if (c == '\\') {
                j += 2
                continue
            }
            if (c == quote && j + 2 < n && text[j + 1] == quote && text[j + 2] == quote) return j
            j++
        }
        return -1
    }

    /** Continues a construct that was open at the start of the line; returns the index to go on from or -1 if it stays open. */
    private fun continueMulti(text: String, mode: Int, level: Int, out: TokenBuf?): Int {
        val n = text.length
        when (mode) {
            MODE_BLOCK -> {
                val e = text.indexOf(blockClose ?: "*/", 0)
                if (e < 0) {
                    out?.add(0, n, K.COMMENT)
                    return -1
                }
                out?.add(0, e + (blockClose?.length ?: 2), K.COMMENT)
                return e + (blockClose?.length ?: 2)
            }
            MODE_TRIPLE_DQ, MODE_TRIPLE_SQ -> {
                val q = if (mode == MODE_TRIPLE_DQ) '"' else '\''
                val e = findTriple(text, 0, q)
                if (e < 0) {
                    out?.add(0, n, K.STRING)
                    return -1
                }
                out?.add(0, e + 3, K.STRING)
                return e + 3
            }
            MODE_BACKTICK -> {
                val e = findUnescaped(text, 0, '`')
                if (e < 0) {
                    out?.add(0, n, K.STRING)
                    return -1
                }
                out?.add(0, e + 1, K.STRING)
                return e + 1
            }
            MODE_LUA_STRING, MODE_LUA_COMMENT -> {
                val close = longBracketClose(level)
                val kind = if (mode == MODE_LUA_STRING) K.STRING else K.COMMENT
                val e = text.indexOf(close, 0)
                if (e < 0) {
                    out?.add(0, n, kind)
                    return -1
                }
                out?.add(0, e + close.length, kind)
                return e + close.length
            }
        }
        return 0
    }

    private fun longLine(text: String, st: Int): Int {
        // only enough work to know whether a multi-line construct is still open at the end of the line
        val mode = st and 0xF
        return when (mode) {
            MODE_BLOCK -> if (text.indexOf(blockClose ?: "*/") >= 0) MODE_NORMAL else st
            else -> st
        }
    }

    companion object {
        const val MODE_NORMAL = 0
        const val MODE_BLOCK = 1
        const val MODE_TRIPLE_DQ = 2
        const val MODE_TRIPLE_SQ = 3
        const val MODE_BACKTICK = 4
        const val MODE_LUA_STRING = 5
        const val MODE_LUA_COMMENT = 6
    }
}
