package com.filezy.app

/** A small Markdown to HTML converter (headings, emphasis, code, lists, quotes, tables, links). */
object MarkdownConverter {

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private fun inline(raw: String): String {
        var s = esc(raw)
        val codes = ArrayList<String>()
        s = Regex("`([^`]+)`").replace(s) { m ->
            codes.add("<code>" + m.groupValues[1] + "</code>")
            "\u0000" + (codes.size - 1) + "\u0000"
        }
        s = Regex("!\\[([^\\]]*)\\]\\(([^)]+)\\)").replace(s) { m -> "<em>" + m.groupValues[1] + "</em>" }
        s = Regex("\\[([^\\]]+)\\]\\(([^)\\s]+)[^)]*\\)").replace(s) { m ->
            "<a href=\"" + m.groupValues[2] + "\">" + m.groupValues[1] + "</a>"
        }
        s = Regex("\\*\\*(.+?)\\*\\*").replace(s, "<strong>\$1</strong>")
        s = Regex("__(.+?)__").replace(s, "<strong>\$1</strong>")
        s = Regex("(?<![*\\w])\\*(?!\\s)(.+?)(?<!\\s)\\*(?!\\*)").replace(s, "<em>\$1</em>")
        s = Regex("(?<![_\\w])_(?!\\s)(.+?)(?<!\\s)_(?![_\\w])").replace(s, "<em>\$1</em>")
        s = Regex("~~(.+?)~~").replace(s, "<del>\$1</del>")
        s = Regex("\u0000(\\d+)\u0000").replace(s) { m -> codes[m.groupValues[1].toInt()] }
        return s
    }

    private fun cells(line: String): List<String> {
        var t = line.trim()
        if (t.startsWith("|")) t = t.substring(1)
        if (t.endsWith("|")) t = t.substring(0, t.length - 1)
        return t.split("|").map { it.trim() }
    }

    fun toHtml(md: String, dark: Boolean): String {
        val lines = md.replace("\r\n", "\n").split("\n")
        val out = StringBuilder()
        val para = StringBuilder()
        var listType: String? = null

        fun closeList() {
            val t = listType
            if (t != null) {
                out.append("</").append(t).append(">")
                listType = null
            }
        }

        fun flushPara() {
            if (para.isNotEmpty()) {
                out.append("<p>").append(inline(para.toString().trim())).append("</p>")
                para.setLength(0)
            }
        }

        val sepRegex = Regex("^\\s*\\|?\\s*:?-{2,}:?\\s*(\\|\\s*:?-{2,}:?\\s*)*\\|?\\s*$")
        val hrRegex = Regex("^([-*_])(\\s*\\1){2,}$")
        val headRegex = Regex("^(#{1,6})\\s+(.*)$")
        val ulRegex = Regex("^[-*+]\\s+(.*)$")
        val olRegex = Regex("^\\d+[.)]\\s+(.*)$")

        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val t = line.trim()
            if (t.startsWith("```")) {
                flushPara()
                closeList()
                val code = StringBuilder()
                i++
                while (i < lines.size && !lines[i].trim().startsWith("```")) {
                    code.append(lines[i]).append('\n')
                    i++
                }
                out.append("<pre><code>").append(esc(code.toString())).append("</code></pre>")
            } else if (t.isEmpty()) {
                flushPara()
                closeList()
            } else if (headRegex.matches(t)) {
                flushPara()
                closeList()
                val m = headRegex.find(t)!!
                val level = m.groupValues[1].length
                out.append("<h").append(level).append(">").append(inline(m.groupValues[2])).append("</h").append(level).append(">")
            } else if (hrRegex.matches(t)) {
                flushPara()
                closeList()
                out.append("<hr>")
            } else if (t.startsWith(">")) {
                flushPara()
                closeList()
                val q = StringBuilder()
                while (i < lines.size && lines[i].trim().startsWith(">")) {
                    q.append(lines[i].trim().removePrefix(">").trim()).append(' ')
                    i++
                }
                i--
                out.append("<blockquote>").append(inline(q.toString().trim())).append("</blockquote>")
            } else if (t.contains("|") && i + 1 < lines.size && sepRegex.matches(lines[i + 1])) {
                flushPara()
                closeList()
                out.append("<table><tr>")
                cells(t).forEach { out.append("<th>").append(inline(it)).append("</th>") }
                out.append("</tr>")
                i += 2
                while (i < lines.size && lines[i].contains("|") && lines[i].isNotBlank()) {
                    out.append("<tr>")
                    cells(lines[i]).forEach { out.append("<td>").append(inline(it)).append("</td>") }
                    out.append("</tr>")
                    i++
                }
                i--
                out.append("</table>")
            } else if (ulRegex.matches(t) || olRegex.matches(t)) {
                flushPara()
                val ordered = olRegex.matches(t)
                val want = if (ordered) "ol" else "ul"
                if (listType != want) {
                    closeList()
                    out.append("<").append(want).append(">")
                    listType = want
                }
                val text = if (ordered) olRegex.find(t)!!.groupValues[1] else ulRegex.find(t)!!.groupValues[1]
                out.append("<li>").append(inline(text)).append("</li>")
            } else {
                closeList()
                para.append(t).append(if (line.endsWith("  ")) "<br>" else " ")
            }
            i++
        }
        flushPara()
        closeList()

        val bg = if (dark) "#1D242C" else "#FFFFFF"
        val fg = if (dark) "#E8ECF0" else "#1B1F23"
        val codeBg = if (dark) "#2B3540" else "#F0F2F5"
        val link = if (dark) "#8DB8F2" else "#0B5FD0"
        val border = if (dark) "#3C4856" else "#D0D7DE"
        return "<html><head><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"><style>" +
            "body{background:$bg;color:$fg;font-family:sans-serif;font-size:16px;line-height:1.55;padding:14px;word-wrap:break-word;}" +
            "a{color:$link;}code{background:$codeBg;padding:2px 5px;border-radius:4px;font-size:14px;}" +
            "pre{background:$codeBg;padding:10px;border-radius:6px;overflow-x:auto;}pre code{padding:0;background:none;}" +
            "blockquote{border-left:4px solid $border;margin:8px 0;padding:2px 12px;opacity:.85;}" +
            "table{border-collapse:collapse;}th,td{border:1px solid $border;padding:6px 10px;}" +
            "h1,h2{border-bottom:1px solid $border;padding-bottom:4px;}hr{border:0;border-top:1px solid $border;}" +
            "</style></head><body>" + out.toString() + "</body></html>"
    }
}
