package com.filezy.app

/** Offline basic check: strings, comments, brackets, Lua blocks, Python indent/colon. */
object SyntaxCheck {
    fun check(src: String, lua: Boolean): String? {
        val code = StringBuilder()
        var i = 0
        var line = 1
        fun at(s: String) = src.startsWith(s, i)
        while (i < src.length) {
            val c = src[i]
            val long = if (lua) Regex("(--)?\\[(=*)\\[").matchAt(src, i) else null
            if (long != null || (!lua && (at("\"\"\"") || at("'''")))) {
                val open = long?.value?.length ?: 3
                val close = if (long != null) "]" + long.groupValues[2] + "]" else src.substring(i, i + 3)
                val end = src.indexOf(close, i + open)
                if (end < 0) return "Line $line: string/comment bondho hoy nai ($close)"
                val n = src.substring(i, end).count { it == '\n' }
                line += n
                code.append('0').append("\\\n".repeat(n))
                i = end + close.length
            } else if ((lua && at("--")) || (!lua && c == '#')) {
                while (i < src.length && src[i] != '\n') i++
            } else if (c == '"' || c == '\'' || (lua && c == '`')) {
                var j = i + 1
                while (j < src.length && src[j] != c && src[j] != '\n') j += if (src[j] == '\\') 2 else 1
                if (j >= src.length || src[j] != c) return "Line $line: string er $c bondho hoy nai"
                code.append('0')
                i = j + 1
            } else {
                if (c == '\n') line++
                code.append(c)
                i++
            }
        }
        val stack = ArrayList<Pair<String, Int>>()
        val indents = arrayListOf(0)
        var depth = 0
        var needIndent = false
        var start = ""
        var startLine = 0
        var prev = ""
        code.split('\n').forEachIndexed { idx, raw ->
            val n = idx + 1
            val t = raw.trimEnd().removeSuffix("\\").trim()
            if (!lua && depth == 0 && start.isEmpty() && t.isNotEmpty()) {
                val ind = raw.takeWhile { it == ' ' || it == '\t' }.replace("\t", "        ").length
                if (needIndent) {
                    if (ind <= indents.last()) return "Line $n: ':' er porer line e indent lagbe"
                    indents.add(ind)
                    needIndent = false
                } else {
                    if (ind > indents.last()) return "Line $n: extra indent"
                    while (ind < indents.last()) indents.removeAt(indents.lastIndex)
                    if (ind != indents.last()) return "Line $n: indent mile na"
                }
                start = t
                startLine = n
            }
            for (m in Regex("[A-Za-z_]\\w*|[()\\[\\]{}]|[=,]").findAll(raw)) {
                val w = m.value
                if (w in listOf("(", "[", "{")) {
                    stack.add(w to n); depth++
                } else if (w in listOf(")", "]", "}")) {
                    val o = mapOf(")" to "(", "]" to "[", "}" to "{")[w]
                    if (stack.lastOrNull()?.first != o) return "Line $n: extra ba vul '$w'"
                    stack.removeAt(stack.lastIndex); depth--
                } else if (lua) {
                    val ifExpr = w == "if" && prev in listOf("=", ",", "(", "{", "return", "and", "or")
                    if (w in listOf("function", "do", "repeat") || (w == "if" && !ifExpr)) stack.add(w to n)
                    if (w == "end" || w == "until") {
                        val top = stack.lastOrNull()?.first
                        val ok = if (w == "until") top == "repeat" else top in listOf("function", "do", "if")
                        if (!ok) return "Line $n: extra '$w'"
                        stack.removeAt(stack.lastIndex)
                    }
                }
                prev = w
            }
            if (!lua && depth == 0 && start.isNotEmpty() && !raw.trimEnd().endsWith("\\")) {
                val header = Regex("^(if|elif|else|for|while|def|class|try|except|finally|with)\\b").containsMatchIn(start)
                if (header && !t.contains(':')) return "Line $startLine: ':' nai"
                needIndent = t.endsWith(":")
                start = ""
            }
        }
        stack.lastOrNull()?.let { return "Line ${it.second}: '${it.first}' bondho hoy nai" }
        if (needIndent) return "Sheshe ':' er por kono code nai"
        return null
    }
}
