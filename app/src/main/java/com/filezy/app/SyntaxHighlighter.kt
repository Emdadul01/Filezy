package com.filezy.app

/** A small hand written tokenizer: keywords, strings, comments and numbers for common languages. */
object SyntaxHighlighter {

    class Span(val start: Int, val end: Int, val color: Int)

    class Lang(
        val keywords: Set<String>,
        val lineComments: List<String> = emptyList(),
        val blockStart: String? = null,
        val blockEnd: String? = null,
        val quotes: String = "\"'",
        val ignoreCase: Boolean = false,
        val kind: Int = 0 // 0 code, 1 markup (xml / html)
    )

    private val clike = setOf(
        "abstract", "as", "async", "await", "break", "case", "catch", "class", "const", "continue", "data", "default",
        "do", "else", "enum", "export", "extends", "extern", "false", "final", "finally", "for", "fun", "func", "function",
        "if", "implements", "import", "in", "inline", "interface", "internal", "is", "lateinit", "let", "mut", "namespace",
        "new", "null", "nil", "object", "open", "operator", "override", "package", "private", "protected", "public", "return",
        "sealed", "static", "struct", "super", "switch", "this", "throw", "throws", "trait", "true", "try", "typealias",
        "typeof", "undefined", "unsafe", "use", "using", "val", "var", "virtual", "void", "volatile", "when", "while",
        "yield", "int", "long", "float", "double", "boolean", "char", "string", "byte", "short", "bool", "echo", "defer",
        "go", "impl", "pub", "self", "where", "with"
    )
    private val python = setOf(
        "and", "as", "assert", "async", "await", "break", "class", "continue", "def", "del", "elif", "else", "except",
        "False", "finally", "for", "from", "global", "if", "import", "in", "is", "lambda", "None", "nonlocal", "not", "or",
        "pass", "raise", "return", "True", "try", "while", "with", "yield", "self", "print"
    )
    private val lua = setOf(
        "and", "break", "do", "else", "elseif", "end", "false", "for", "function", "goto", "if", "in", "local", "nil", "not",
        "or", "repeat", "return", "then", "true", "until", "while"
    )
    private val shell = setOf(
        "if", "then", "else", "elif", "fi", "for", "while", "do", "done", "case", "esac", "function", "in", "echo", "export",
        "local", "return", "exit", "set", "unset", "source", "alias", "cd", "true", "false"
    )
    private val sql = setOf(
        "select", "from", "where", "insert", "into", "values", "update", "set", "delete", "create", "table", "drop", "alter",
        "join", "left", "right", "inner", "outer", "on", "group", "by", "order", "having", "limit", "and", "or", "not", "null",
        "as", "distinct", "union", "index", "primary", "key", "foreign", "references", "default", "like", "in", "between"
    )
    private val literals = setOf("true", "false", "null", "yes", "no", "on", "off")

    fun langFor(ext: String): Lang? = when (ext.lowercase()) {
        "kt", "kts", "java", "js", "jsx", "ts", "tsx", "c", "cpp", "h", "hpp", "cs", "go", "rs", "swift", "dart", "php",
        "gradle", "vue", "smali" ->
            Lang(clike, listOf("//"), "/*", "*/", "\"'`")
        "py" -> Lang(python, listOf("#"))
        "lua" -> Lang(lua, listOf("--"), "--[[", "]]")
        "sh", "bash", "bat", "rc", "mk", "cmake", "pl", "r", "ps1" -> Lang(shell, listOf("#"))
        "sql" -> Lang(sql, listOf("--"), "/*", "*/", "'\"", true)
        "json" -> Lang(literals, emptyList(), null, null, "\"")
        "yml", "yaml", "toml", "ini", "conf", "cfg", "properties", "prop", "env" -> Lang(literals, listOf("#", ";"), null, null, "\"'")
        "css" -> Lang(emptySet(), emptyList(), "/*", "*/", "\"'")
        "xml", "html", "htm", "svg" -> Lang(emptySet(), emptyList(), "<!--", "-->", "\"'", false, 1)
        else -> null
    }

    class Colors(val keyword: Int, val string: Int, val comment: Int, val number: Int, val tag: Int)

    fun colors(dark: Boolean): Colors = if (dark) {
        Colors(0xFFE08A3C.toInt(), 0xFF8BB16E.toInt(), 0xFF8A8F98.toInt(), 0xFF6CA7D8.toInt(), 0xFFE8BF6A.toInt())
    } else {
        Colors(0xFF0033B3.toInt(), 0xFF067D17.toInt(), 0xFF808080.toInt(), 0xFF1750EB.toInt(), 0xFF871094.toInt())
    }

    fun highlight(text: String, lang: Lang, dark: Boolean, maxSpans: Int = 60000): List<Span> {
        val c = colors(dark)
        val out = ArrayList<Span>()
        val n = text.length
        var i = 0
        val bs = lang.blockStart
        val be = lang.blockEnd

        fun add(s: Int, e: Int, color: Int) {
            if (e > s && out.size < maxSpans) out.add(Span(s, e, color))
        }

        if (lang.kind == 1) {
            while (i < n && out.size < maxSpans) {
                if (bs != null && be != null && text.startsWith(bs, i)) {
                    val e = text.indexOf(be, i + bs.length)
                    val end = if (e < 0) n else e + be.length
                    add(i, end, c.comment)
                    i = end
                } else if (text[i] == '<') {
                    var j = i + 1
                    var segStart = i
                    var quote = 0.toChar()
                    while (j < n) {
                        val ch = text[j]
                        if (quote != 0.toChar()) {
                            if (ch == quote) {
                                add(segStart, j + 1, c.string)
                                segStart = j + 1
                                quote = 0.toChar()
                            }
                        } else if (ch == '"' || ch == '\'') {
                            add(segStart, j, c.tag)
                            segStart = j
                            quote = ch
                        } else if (ch == '>') {
                            break
                        }
                        j++
                    }
                    val end = minOf(j + 1, n)
                    if (quote == 0.toChar()) add(segStart, end, c.tag)
                    i = end
                } else {
                    i++
                }
            }
            return out
        }

        while (i < n && out.size < maxSpans) {
            val ch = text[i]
            if (bs != null && be != null && text.startsWith(bs, i)) {
                val e = text.indexOf(be, i + bs.length)
                val end = if (e < 0) n else e + be.length
                add(i, end, c.comment)
                i = end
                continue
            }
            var lineComment = false
            for (lc in lang.lineComments) {
                if (text.startsWith(lc, i)) {
                    lineComment = true
                    break
                }
            }
            if (lineComment) {
                var e = text.indexOf('\n', i)
                if (e < 0) e = n
                add(i, e, c.comment)
                i = e
                continue
            }
            if (lang.quotes.indexOf(ch) >= 0) {
                var j = i + 1
                val multiline = ch == '`'
                while (j < n) {
                    val cj = text[j]
                    if (cj == '\\') {
                        j += 2
                        continue
                    }
                    if (cj == ch) {
                        j++
                        break
                    }
                    if (cj == '\n' && !multiline) break
                    j++
                }
                val end = minOf(j, n)
                add(i, end, c.string)
                i = end
                continue
            }
            if (ch.isDigit()) {
                var j = i + 1
                while (j < n && (text[j].isLetterOrDigit() || text[j] == '.' || text[j] == '_')) j++
                add(i, j, c.number)
                i = j
                continue
            }
            if (ch.isLetter() || ch == '_') {
                var j = i + 1
                while (j < n && (text[j].isLetterOrDigit() || text[j] == '_')) j++
                val word = text.substring(i, j)
                val key = if (lang.ignoreCase) word.lowercase() else word
                if (key in lang.keywords) add(i, j, c.keyword)
                i = j
                continue
            }
            i++
        }
        return out
    }
}
