package com.filezy.app.editor

/** JSON (and JSON with comments): keys, strings, numbers, true / false / null. */
class JsonLexer : Lexer() {
    override fun lex(text: String, state: Int, out: TokenBuf?): Int {
        val n = text.length
        var i = 0
        var st = state
        if (st == 1) {
            val e = text.indexOf("*/")
            if (e < 0) {
                out?.add(0, n, K.COMMENT)
                return 1
            }
            out?.add(0, e + 2, K.COMMENT)
            i = e + 2
            st = 0
        }
        while (i < n) {
            val c = text[i]
            when {
                c == '"' -> {
                    var j = i + 1
                    while (j < n) {
                        if (text[j] == '\\') {
                            j += 2
                            continue
                        }
                        if (text[j] == '"') {
                            j++
                            break
                        }
                        j++
                    }
                    if (j > n) j = n
                    var k = j
                    while (k < n && (text[k] == ' ' || text[k] == '\t')) k++
                    out?.add(i, j, if (k < n && text[k] == ':') K.KEY else K.STRING)
                    i = j
                }
                c == '/' && i + 1 < n && text[i + 1] == '/' -> {
                    out?.add(i, n, K.COMMENT)
                    return 0
                }
                c == '/' && i + 1 < n && text[i + 1] == '*' -> {
                    val e = text.indexOf("*/", i + 2)
                    if (e < 0) {
                        out?.add(i, n, K.COMMENT)
                        return 1
                    }
                    out?.add(i, e + 2, K.COMMENT)
                    i = e + 2
                }
                isDigit(c) || (c == '-' && i + 1 < n && isDigit(text[i + 1])) -> {
                    val e = scanNumber(text, if (c == '-') i + 1 else i)
                    out?.add(i, e, K.NUMBER)
                    i = e
                }
                isIdStart(c) -> {
                    var j = i + 1
                    while (j < n && isIdPart(text[j])) j++
                    val w = text.substring(i, j)
                    if (w == "true" || w == "false" || w == "null") out?.add(i, j, K.CONSTANT)
                    i = j
                }
                else -> i++
            }
        }
        return 0
    }
}

/** XML / HTML / SVG / Android layouts. State: 0 text, 1 comment, 2 inside a tag, 3 dq value, 4 sq value, 5 CDATA, 6 <? ?>, 7 <!DOCTYPE>. */
class MarkupLexer : Lexer() {
    override fun lex(text: String, state: Int, out: TokenBuf?): Int {
        val n = text.length
        var i = 0
        var st = state
        while (i < n) {
            when (st) {
                0 -> {
                    val lt = text.indexOf('<', i)
                    if (lt < 0) {
                        entities(text, i, n, out)
                        return 0
                    }
                    entities(text, i, lt, out)
                    i = lt
                    if (text.startsWith("<!--", i)) {
                        st = 1
                        // fall into comment handling below
                        val e = text.indexOf("-->", i + 4)
                        if (e < 0) {
                            out?.add(i, n, K.COMMENT)
                            return 1
                        }
                        out?.add(i, e + 3, K.COMMENT)
                        i = e + 3
                        st = 0
                    } else if (text.startsWith("<![CDATA[", i)) {
                        val e = text.indexOf("]]>", i + 9)
                        if (e < 0) {
                            out?.add(i, n, K.STRING)
                            return 5
                        }
                        out?.add(i, e + 3, K.STRING)
                        i = e + 3
                    } else if (text.startsWith("<?", i)) {
                        val e = text.indexOf("?>", i + 2)
                        if (e < 0) {
                            out?.add(i, n, K.PREPROC)
                            return 6
                        }
                        out?.add(i, e + 2, K.PREPROC)
                        i = e + 2
                    } else if (text.startsWith("<!", i)) {
                        val e = text.indexOf('>', i + 2)
                        if (e < 0) {
                            out?.add(i, n, K.PREPROC)
                            return 7
                        }
                        out?.add(i, e + 1, K.PREPROC)
                        i = e + 1
                    } else {
                        // tag start: '<' or '</' followed by the name
                        var j = i + 1
                        if (j < n && text[j] == '/') j++
                        val nameStart = j
                        while (j < n && (isIdPart(text[j]) || text[j] == ':' || text[j] == '-' || text[j] == '.')) j++
                        if (j == nameStart) {
                            // a lone '<' in text
                            i++
                        } else {
                            out?.add(i, j, K.TAG)
                            i = j
                            st = 2
                        }
                    }
                }
                1 -> {
                    val e = text.indexOf("-->", i)
                    if (e < 0) {
                        out?.add(i, n, K.COMMENT)
                        return 1
                    }
                    out?.add(i, e + 3, K.COMMENT)
                    i = e + 3
                    st = 0
                }
                5 -> {
                    val e = text.indexOf("]]>", i)
                    if (e < 0) {
                        out?.add(i, n, K.STRING)
                        return 5
                    }
                    out?.add(i, e + 3, K.STRING)
                    i = e + 3
                    st = 0
                }
                6 -> {
                    val e = text.indexOf("?>", i)
                    if (e < 0) {
                        out?.add(i, n, K.PREPROC)
                        return 6
                    }
                    out?.add(i, e + 2, K.PREPROC)
                    i = e + 2
                    st = 0
                }
                7 -> {
                    val e = text.indexOf('>', i)
                    if (e < 0) {
                        out?.add(i, n, K.PREPROC)
                        return 7
                    }
                    out?.add(i, e + 1, K.PREPROC)
                    i = e + 1
                    st = 0
                }
                3, 4 -> {
                    val q = if (st == 3) '"' else '\''
                    val e = text.indexOf(q, i)
                    if (e < 0) {
                        out?.add(i, n, K.STRING)
                        return st
                    }
                    out?.add(i, e + 1, K.STRING)
                    i = e + 1
                    st = 2
                }
                else -> { // 2: inside a tag
                    val c = text[i]
                    when {
                        c == ' ' || c == '\t' -> i++
                        c == '>' -> {
                            out?.add(i, i + 1, K.TAG)
                            i++
                            st = 0
                        }
                        c == '/' && i + 1 < n && text[i + 1] == '>' -> {
                            out?.add(i, i + 2, K.TAG)
                            i += 2
                            st = 0
                        }
                        c == '"' || c == '\'' -> {
                            val e = text.indexOf(c, i + 1)
                            if (e < 0) {
                                out?.add(i, n, K.STRING)
                                return if (c == '"') 3 else 4
                            }
                            out?.add(i, e + 1, K.STRING)
                            i = e + 1
                        }
                        isIdStart(c) || c == ':' || c == '@' || c == '#' || c == '[' || c == '(' || c == '*' -> {
                            var j = i + 1
                            while (j < n && !text[j].isWhitespace() && text[j] != '=' && text[j] != '>' && text[j] != '/' &&
                                text[j] != '"' && text[j] != '\''
                            ) j++
                            out?.add(i, j, K.ATTR)
                            i = j
                        }
                        else -> i++
                    }
                }
            }
        }
        return st
    }

    private fun entities(t: String, from: Int, to: Int, out: TokenBuf?) {
        if (out == null) return
        var i = t.indexOf('&', from)
        while (i in from until to) {
            val e = t.indexOf(';', i)
            if (e in (i + 2)..(i + 10) && e < to) {
                out.add(i, e + 1, K.CONSTANT)
                i = t.indexOf('&', e + 1)
            } else {
                i = t.indexOf('&', i + 1)
            }
        }
    }
}

/** INI / properties / TOML / YAML / .env / conf: sections, keys, values. */
class KeyValueLexer(
    private val comments: String = "#;",
    private val yaml: Boolean = false,
    private val sections: Boolean = true,
    private val colonSeparator: Boolean = false
) : Lexer() {

    override fun lex(text: String, state: Int, out: TokenBuf?): Int {
        val n = text.length
        var i = 0
        while (i < n && (text[i] == ' ' || text[i] == '\t')) i++
        if (i >= n) return 0
        val c = text[i]
        if (comments.indexOf(c) >= 0) {
            out?.add(i, n, K.COMMENT)
            return 0
        }
        if (yaml) {
            if (text.startsWith("---", i) || text.startsWith("...", i)) {
                out?.add(i, n, K.PREPROC)
                return 0
            }
            while (i < n && text[i] == '-' && i + 1 < n && text[i + 1] == ' ') {
                i += 2
                while (i < n && text[i] == ' ') i++
            }
            if (i >= n) return 0
        }
        if (sections && c == '[') {
            val e = text.indexOf(']', i)
            if (e > 0) {
                out?.add(i, e + 1, K.HEADING)
                lexValue(text, e + 1, out)
                return 0
            }
        }
        // find the separator
        var j = i
        var sepAt = -1
        var inQuote = 0.toChar()
        while (j < n) {
            val ch = text[j]
            if (inQuote != 0.toChar()) {
                if (ch == inQuote) inQuote = 0.toChar()
            } else if ((j == i) && (ch == '"' || ch == '\'')) {
                inQuote = ch
            } else if (ch == '=' && !yaml) {
                sepAt = j
                break
            } else if (ch == ':' && (yaml || colonSeparator) && (j + 1 >= n || text[j + 1] == ' ' || text[j + 1] == '\t')) {
                sepAt = j
                break
            }
            j++
        }
        if (sepAt < 0) {
            lexValue(text, i, out)
            return 0
        }
        var keyEnd = sepAt
        while (keyEnd > i && (text[keyEnd - 1] == ' ' || text[keyEnd - 1] == '\t')) keyEnd--
        out?.add(i, keyEnd, K.KEY)
        lexValue(text, sepAt + 1, out)
        return 0
    }

    private fun lexValue(text: String, from: Int, out: TokenBuf?) {
        if (out == null) return
        val n = text.length
        var i = from
        while (i < n) {
            val c = text[i]
            when {
                c == '"' || c == '\'' -> {
                    var j = i + 1
                    while (j < n) {
                        if (text[j] == '\\' && c == '"') {
                            j += 2
                            continue
                        }
                        if (text[j] == c) {
                            j++
                            break
                        }
                        j++
                    }
                    if (j > n) j = n
                    out.add(i, j, K.STRING)
                    i = j
                }
                (c == '#' || c == ';') && comments.indexOf(c) >= 0 && (i == 0 || text[i - 1] == ' ' || text[i - 1] == '\t') -> {
                    out.add(i, n, K.COMMENT)
                    return
                }
                c == '$' && i + 1 < n && (text[i + 1] == '{' || isIdStart(text[i + 1])) -> {
                    var j = i + 1
                    if (text[j] == '{') {
                        val e = text.indexOf('}', j)
                        j = if (e < 0) n else e + 1
                    } else {
                        while (j < n && isIdPart(text[j])) j++
                    }
                    out.add(i, j, K.VARIABLE)
                    i = j
                }
                (c == '&' || c == '*' || c == '!') && yaml && i + 1 < n && isIdStart(text[i + 1]) -> {
                    var j = i + 1
                    while (j < n && (isIdPart(text[j]) || text[j] == '-')) j++
                    out.add(i, j, K.ANNOTATION)
                    i = j
                }
                isDigit(c) || (c == '-' && i + 1 < n && isDigit(text[i + 1]) && (i == 0 || !isIdPart(text[i - 1]))) -> {
                    if (i > 0 && isIdPart(text[i - 1])) {
                        i++
                    } else {
                        val start = i
                        var e = scanNumber(text, if (c == '-') i + 1 else i)
                        // a value like 1.2.3 or 12abc is not a number
                        if (e < n && (isIdPart(text[e]) || text[e] == '.' || text[e] == '-' || text[e] == ':' || text[e] == '/')) {
                            while (e < n && !text[e].isWhitespace() && text[e] != ',' && text[e] != ']' && text[e] != '}') e++
                        } else {
                            out.add(start, e, K.NUMBER)
                        }
                        i = e
                    }
                }
                isIdStart(c) -> {
                    var j = i + 1
                    while (j < n && (isIdPart(text[j]) || text[j] == '-' || text[j] == '.')) j++
                    val w = text.substring(i, j).lowercase()
                    if ((i == 0 || !isIdPart(text[i - 1])) && (w == "true" || w == "false" || w == "null" || w == "yes" || w == "no" ||
                            w == "on" || w == "off" || w == "none" || w == "~")
                    ) {
                        out.add(i, j, K.CONSTANT)
                    }
                    i = j
                }
                else -> i++
            }
        }
    }
}

/** CSS / SCSS / LESS. State: low bit 1 = inside a comment, upper bits = brace depth. */
class CssLexer : Lexer() {
    override fun lex(text: String, state: Int, out: TokenBuf?): Int {
        val n = text.length
        var i = 0
        var depth = state ushr 1
        if (state and 1 != 0) {
            val e = text.indexOf("*/")
            if (e < 0) {
                out?.add(0, n, K.COMMENT)
                return state
            }
            out?.add(0, e + 2, K.COMMENT)
            i = e + 2
        }
        var afterColon = false
        while (i < n) {
            val c = text[i]
            when {
                c == ' ' || c == '\t' -> i++
                c == '/' && i + 1 < n && text[i + 1] == '*' -> {
                    val e = text.indexOf("*/", i + 2)
                    if (e < 0) {
                        out?.add(i, n, K.COMMENT)
                        return (depth shl 1) or 1
                    }
                    out?.add(i, e + 2, K.COMMENT)
                    i = e + 2
                }
                c == '/' && i + 1 < n && text[i + 1] == '/' -> {
                    out?.add(i, n, K.COMMENT)
                    return depth shl 1
                }
                c == '{' -> {
                    depth++
                    afterColon = false
                    i++
                }
                c == '}' -> {
                    if (depth > 0) depth--
                    afterColon = false
                    i++
                }
                c == ';' -> {
                    afterColon = false
                    i++
                }
                c == '"' || c == '\'' -> {
                    var j = i + 1
                    while (j < n) {
                        if (text[j] == '\\') {
                            j += 2
                            continue
                        }
                        if (text[j] == c) {
                            j++
                            break
                        }
                        j++
                    }
                    if (j > n) j = n
                    out?.add(i, j, K.STRING)
                    i = j
                }
                c == '@' -> {
                    var j = i + 1
                    while (j < n && (isIdPart(text[j]) || text[j] == '-')) j++
                    out?.add(i, j, K.KEYWORD)
                    i = j
                }
                c == '#' && i + 1 < n && isHex(text[i + 1]) && afterColon -> {
                    var j = i + 1
                    while (j < n && isHex(text[j])) j++
                    out?.add(i, j, K.NUMBER)
                    i = j
                }
                c == '!' && text.startsWith("!important", i) -> {
                    out?.add(i, i + 10, K.KEYWORD)
                    i += 10
                }
                isDigit(c) || (c == '.' && i + 1 < n && isDigit(text[i + 1]) && afterColon) || (c == '-' && i + 1 < n && isDigit(text[i + 1]) && afterColon) -> {
                    val e = scanNumber(text, if (c == '-') i + 1 else i)
                    if (afterColon || depth > 0) out?.add(i, e, K.NUMBER)
                    i = e
                }
                isIdStart(c) || c == '-' || c == '.' || c == '#' || c == '&' || c == '$' -> {
                    var j = i + 1
                    while (j < n && (isIdPart(text[j]) || text[j] == '-')) j++
                    var k = j
                    while (k < n && (text[k] == ' ' || text[k] == '\t')) k++
                    val word = text.substring(i, j)
                    if (k < n && text[k] == '(' && !(c == '.' || c == '#')) {
                        out?.add(i, j, K.FUNCTION)
                    } else if (depth > 0 && !afterColon && k < n && text[k] == ':' && (k + 1 >= n || text[k + 1] != ':') &&
                        !(k + 1 < n && isIdStart(text[k + 1]) && word.isEmpty())
                    ) {
                        // property name inside a rule block
                        if (looksLikeProperty(text, k)) {
                            out?.add(i, j, K.KEY)
                            afterColon = true
                            i = k + 1
                            continue
                        }
                        out?.add(i, j, K.TAG)
                    } else if (c == '.' || c == '#') {
                        out?.add(i, j, K.TYPE)
                    } else if (depth == 0 || !afterColon) {
                        if (afterColon) {
                            // value keyword
                        } else {
                            out?.add(i, j, K.TAG)
                        }
                    } else if (afterColon && (word == "auto" || word == "none" || word == "inherit" || word == "initial" || word == "transparent")) {
                        out?.add(i, j, K.CONSTANT)
                    }
                    i = j
                }
                else -> i++
            }
        }
        return depth shl 1
    }

    /** `a:hover {` has a colon too: it is a property only when a ';' or '}' follows on the line or nothing opens a block. */
    private fun looksLikeProperty(t: String, colon: Int): Boolean {
        val brace = t.indexOf('{', colon)
        val semi = t.indexOf(';', colon)
        if (brace < 0) return true
        return semi in colon until brace
    }
}

/** Markdown: headings, fences, quotes, lists, inline code, links, emphasis. State: 0 normal, 1 inside ``` fence, 2 inside ~~~ fence. */
class MarkdownLexer : Lexer() {
    override fun lex(text: String, state: Int, out: TokenBuf?): Int {
        val n = text.length
        var i = 0
        while (i < n && text[i] == ' ') i++
        val trimmed = text.substring(i)
        if (state == 1 || state == 2) {
            val fence = if (state == 1) "```" else "~~~"
            if (trimmed.startsWith(fence)) {
                out?.add(0, n, K.COMMENT)
                return 0
            }
            out?.add(0, n, K.STRING)
            return state
        }
        if (trimmed.startsWith("```")) {
            out?.add(0, n, K.COMMENT)
            return 1
        }
        if (trimmed.startsWith("~~~")) {
            out?.add(0, n, K.COMMENT)
            return 2
        }
        if (trimmed.startsWith("#")) {
            var h = 0
            while (h < trimmed.length && trimmed[h] == '#') h++
            if (h <= 6 && (h >= trimmed.length || trimmed[h] == ' ')) {
                out?.add(0, n, K.HEADING)
                return 0
            }
        }
        if (trimmed.startsWith(">")) {
            out?.add(i, n, K.COMMENT)
            return 0
        }
        if (trimmed.length >= 3 && (trimmed.all { it == '-' || it == ' ' } || trimmed.all { it == '*' || it == ' ' } || trimmed.all { it == '_' })) {
            out?.add(0, n, K.COMMENT)
            return 0
        }
        // list markers
        var j = i
        if (j < n && (text[j] == '-' || text[j] == '*' || text[j] == '+') && j + 1 < n && text[j + 1] == ' ') {
            out?.add(j, j + 1, K.KEYWORD)
            j += 2
        } else {
            var k = j
            while (k < n && isDigit(text[k])) k++
            if (k > j && k + 1 < n && text[k] == '.' && text[k + 1] == ' ') {
                out?.add(j, k + 1, K.KEYWORD)
                j = k + 2
            }
        }
        inline(text, j, out)
        return 0
    }

    private fun inline(t: String, from: Int, out: TokenBuf?) {
        if (out == null) return
        val n = t.length
        var i = from
        while (i < n) {
            val c = t[i]
            when {
                c == '`' -> {
                    val e = t.indexOf('`', i + 1)
                    if (e > 0) {
                        out.add(i, e + 1, K.STRING)
                        i = e + 1
                    } else {
                        i++
                    }
                }
                c == '[' -> {
                    val close = t.indexOf("](", i + 1)
                    if (close > 0) {
                        val e = t.indexOf(')', close + 2)
                        if (e > 0) {
                            out.add(i, close + 1, K.FUNCTION)
                            out.add(close + 1, e + 1, K.LINK)
                            i = e + 1
                            continue
                        }
                    }
                    i++
                }
                (c == '*' || c == '_') && i + 1 < n && t[i + 1] == c -> {
                    val e = t.indexOf("$c$c", i + 2)
                    if (e > 0) {
                        out.add(i, e + 2, K.TYPE)
                        i = e + 2
                    } else {
                        i += 2
                    }
                }
                c == '<' && t.indexOf('>', i) > 0 && i + 1 < n && (isIdStart(t[i + 1]) || t[i + 1] == '/') -> {
                    val e = t.indexOf('>', i)
                    out.add(i, e + 1, K.TAG)
                    i = e + 1
                }
                c == 'h' && (t.startsWith("http://", i) || t.startsWith("https://", i)) -> {
                    var j = i
                    while (j < n && !t[j].isWhitespace() && t[j] != ')' && t[j] != '>') j++
                    out.add(i, j, K.LINK)
                    i = j
                }
                else -> i++
            }
        }
    }
}

/** Unified diff / patch. */
class DiffLexer : Lexer() {
    override fun lex(text: String, state: Int, out: TokenBuf?): Int {
        val n = text.length
        if (n == 0 || out == null) return 0
        when {
            text.startsWith("+++") || text.startsWith("---") -> out.add(0, n, K.KEYWORD)
            text.startsWith("diff ") || text.startsWith("index ") || text.startsWith("new file") || text.startsWith("deleted file") ||
                text.startsWith("similarity ") || text.startsWith("rename ") -> out.add(0, n, K.KEYWORD)
            text.startsWith("@@") -> {
                val e = text.indexOf("@@", 2)
                if (e > 0) {
                    out.add(0, e + 2, K.PREPROC)
                    out.add(e + 2, n, K.FUNCTION)
                } else {
                    out.add(0, n, K.PREPROC)
                }
            }
            text[0] == '+' -> out.add(0, n, K.ADDED)
            text[0] == '-' -> out.add(0, n, K.REMOVED)
            text[0] == '!' -> out.add(0, n, K.WARN)
        }
        return 0
    }
}

/** Log files (logcat, java.util.logging, timestamped app logs). Stateless. */
class LogLexer : Lexer() {
    override fun lex(text: String, state: Int, out: TokenBuf?): Int {
        if (out == null) return 0
        val n = text.length
        if (n == 0) return 0
        var i = 0
        // leading timestamp: digits and - : . / T , [ ] and spaces between date and time
        var j = 0
        if (text[0] == '[' || isDigit(text[0])) {
            var k = 0
            if (text[0] == '[') k = 1
            val s = k
            var digits = 0
            while (k < n && (isDigit(text[k]) || text[k] == '-' || text[k] == ':' || text[k] == '.' || text[k] == '/' ||
                    text[k] == 'T' || text[k] == ',' || text[k] == 'Z' || text[k] == '+' || (text[k] == ' ' && k + 1 < n && isDigit(text[k + 1])))
            ) {
                if (isDigit(text[k])) digits++
                k++
            }
            if (digits >= 6) {
                if (k < n && text[k] == ']') k++
                out.add(0, k, K.NUMBER)
                j = k
            }
        }
        i = j
        while (i < n) {
            val c = text[i]
            when {
                c == '"' || c == '\'' -> {
                    val e = text.indexOf(c, i + 1)
                    if (e > i && c == '"') {
                        out.add(i, e + 1, K.STRING)
                        i = e + 1
                    } else {
                        i++
                    }
                }
                c == '[' -> {
                    val e = text.indexOf(']', i + 1)
                    if (e > i && e - i < 60) {
                        out.add(i, e + 1, levelKind(text, i + 1, e) ?: K.TYPE)
                        i = e + 1
                    } else {
                        i++
                    }
                }
                isDigit(c) && (i == 0 || !isIdPart(text[i - 1])) -> {
                    var e = i
                    if (c == '0' && i + 1 < n && (text[i + 1] == 'x' || text[i + 1] == 'X')) {
                        e = i + 2
                        while (e < n && isHex(text[e])) e++
                    } else {
                        while (e < n && (isDigit(text[e]) || text[e] == '.')) e++
                    }
                    if (e < n && isIdPart(text[e])) {
                        while (e < n && isIdPart(text[e])) e++
                    } else {
                        out.add(i, e, K.NUMBER)
                    }
                    i = e
                }
                isIdStart(c) -> {
                    var e = i + 1
                    while (e < n && (isIdPart(text[e]) || text[e] == '.' || text[e] == '$')) e++
                    var word = text.substring(i, e)
                    val lk = levelKind(text, i, e)
                    if (lk != null && (i == 0 || !isIdPart(text[i - 1]))) {
                        out.add(i, e, lk)
                    } else if (e < n && text[e] == '=' && i > 0 && !isIdPart(text[i - 1])) {
                        out.add(i, e, K.ATTR)
                    } else if (word.endsWith("Exception") || word.endsWith("Error") || word == "Caused" || word == "FATAL") {
                        out.add(i, e, K.ERROR)
                    } else if (e < n && text[e] == ':' && i + 1 < n && i < 40 && (i == 0 || text[i - 1] == ' ' || text[i - 1] == '/')) {
                        out.add(i, e, K.TYPE)
                    }
                    i = e
                }
                c == '/' && i + 1 < n && isIdStart(text[i + 1]) && i < 3 -> {
                    // logcat "E/Tag(  123):"
                    var e = i + 1
                    while (e < n && (isIdPart(text[e]) || text[e] == '.')) e++
                    val lk = if (i > 0) levelKind(text, i - 1, i) else null
                    out.add(i - 1, e, lk ?: K.TYPE)
                    i = e
                }
                else -> i++
            }
        }
        return 0
    }

    private fun levelKind(t: String, a: Int, b: Int): Int? {
        val len = b - a
        if (len == 1) {
            return when (t[a]) {
                'E', 'F' -> if (a + 1 < t.length && t[a + 1] == '/') K.ERROR else null
                'W' -> if (a + 1 < t.length && t[a + 1] == '/') K.WARN else null
                'I' -> if (a + 1 < t.length && t[a + 1] == '/') K.INFO else null
                'D', 'V' -> if (a + 1 < t.length && t[a + 1] == '/') K.DEBUG else null
                else -> null
            }
        }
        if (len < 3 || len > 9) return null
        return when (t.substring(a, b).uppercase()) {
            "ERROR", "FATAL", "SEVERE", "CRITICAL", "CRIT", "EXCEPTION", "FAIL", "FAILED", "PANIC" -> K.ERROR
            "WARN", "WARNING" -> K.WARN
            "INFO", "NOTICE", "OK", "SUCCESS" -> K.INFO
            "DEBUG", "TRACE", "VERBOSE", "FINE", "FINER", "FINEST" -> K.DEBUG
            else -> null
        }
    }
}

/** Smali (Dalvik assembly) as produced by apktool / baksmali. Stateless. */
class SmaliLexer : Lexer() {
    private val modifiers = words(
        "public private protected static final abstract native synchronized bridge synthetic varargs constructor " +
            "declared-synchronized transient volatile interface enum annotation strict"
    )

    override fun lex(text: String, state: Int, out: TokenBuf?): Int {
        if (out == null) return 0
        val n = text.length
        var i = 0
        while (i < n && (text[i] == ' ' || text[i] == '\t')) i++
        if (i >= n) return 0
        var first = true
        if (text[i] == '#') {
            out.add(i, n, K.COMMENT)
            return 0
        }
        if (text[i] == '.') {
            var j = i + 1
            while (j < n && (isIdPart(text[j]) || text[j] == '-')) j++
            out.add(i, j, K.KEYWORD)
            i = j
            first = false
        } else if (text[i] == ':') {
            var j = i + 1
            while (j < n && !text[j].isWhitespace()) j++
            out.add(i, j, K.LABEL)
            i = j
            first = false
        } else if (isIdStart(text[i])) {
            var j = i + 1
            while (j < n && (isIdPart(text[j]) || text[j] == '-' || text[j] == '/')) j++
            out.add(i, j, K.KEYWORD)
            i = j
            first = false
        }
        while (i < n) {
            val c = text[i]
            when {
                c == '#' && (i == 0 || text[i - 1] == ' ') -> {
                    out.add(i, n, K.COMMENT)
                    return 0
                }
                c == '"' -> {
                    var j = i + 1
                    while (j < n) {
                        if (text[j] == '\\') {
                            j += 2
                            continue
                        }
                        if (text[j] == '"') {
                            j++
                            break
                        }
                        j++
                    }
                    if (j > n) j = n
                    out.add(i, j, K.STRING)
                    i = j
                }
                c == '\'' -> {
                    val e = text.indexOf('\'', i + 1 + (if (i + 1 < n && text[i + 1] == '\\') 1 else 0))
                    val end = if (e < 0) n else e + 1
                    out.add(i, end, K.STRING)
                    i = end
                }
                c == ':' -> {
                    var j = i + 1
                    while (j < n && !text[j].isWhitespace() && text[j] != ',' && text[j] != '}') j++
                    out.add(i, j, K.LABEL)
                    i = j
                }
                (c == 'L' || c == '[') && (i == 0 || !isIdPart(text[i - 1])) -> {
                    var j = i
                    while (j < n && text[j] == '[') j++
                    if (j < n && text[j] == 'L') {
                        val e = text.indexOf(';', j)
                        if (e > 0) {
                            out.add(i, e + 1, K.TYPE)
                            i = e + 1
                        } else {
                            i++
                        }
                    } else if (j < n && j > i && "ZBSCIJFD".indexOf(text[j]) >= 0) {
                        out.add(i, j + 1, K.TYPE)
                        i = j + 1
                    } else {
                        // plain identifier like "LABEL"
                        var k = i + 1
                        while (k < n && isIdPart(text[k])) k++
                        i = k
                    }
                }
                c == '-' && i + 1 < n && text[i + 1] == '>' -> {
                    var j = i + 2
                    while (j < n && (isIdPart(text[j]) || text[j] == '<' || text[j] == '>' || text[j] == '$')) j++
                    out.add(i + 2, j, K.FUNCTION)
                    i = j
                }
                (c == 'v' || c == 'p') && i + 1 < n && isDigit(text[i + 1]) && (i == 0 || !isIdPart(text[i - 1])) -> {
                    var j = i + 1
                    while (j < n && isDigit(text[j])) j++
                    if (j < n && isIdPart(text[j])) {
                        i = j
                    } else {
                        out.add(i, j, K.REGISTER)
                        i = j
                    }
                }
                isDigit(c) || (c == '-' && i + 1 < n && (isDigit(text[i + 1]) || text[i + 1] == '0')) -> {
                    var j = i + 1
                    while (j < n && (isHex(text[j]) || text[j] == 'x' || text[j] == 'X' || text[j] == '.' || text[j] == 'L' || text[j] == 'f' || text[j] == 't' || text[j] == 's')) j++
                    out.add(i, j, K.NUMBER)
                    i = j
                }
                isIdStart(c) -> {
                    var j = i + 1
                    while (j < n && (isIdPart(text[j]) || text[j] == '-' || text[j] == '$')) j++
                    val w = text.substring(i, j)
                    if (w in modifiers) out.add(i, j, K.KEYWORD)
                    else if (w == "true" || w == "false" || w == "null") out.add(i, j, K.CONSTANT)
                    i = j
                }
                else -> i++
            }
        }
        if (first) return 0
        return 0
    }
}
