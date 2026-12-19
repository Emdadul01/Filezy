package com.filezy.app.github

import java.io.File

/**
 * Everything that decides "this file / folder is NOT pushed": a .gitignore parser that follows git's own rules
 * (comments, "!" re-include, "dir/" only folders, "/anchored", "*", "?", "[abc]", "**"), the rule lists of the editor
 * (presets) and a check for files that look like secrets.
 */

/** One usable line of a .gitignore (or of Filezy's own rule box). */
class IgnoreRule(
    val raw: String,
    val negate: Boolean,
    private val dirOnly: Boolean,
    private val anchored: Boolean,
    private val regex: Regex,
    val source: String
) {
    /** [relFromBase] is the path below the folder that holds the rule file ("src/a.txt"). */
    fun matches(relFromBase: String, isDir: Boolean): Boolean {
        if (dirOnly && !isDir) return false
        val target = if (anchored) relFromBase else relFromBase.substringAfterLast('/')
        return regex.matches(target)
    }
}

/** The rules of one .gitignore file. [base] is its folder below the pushed folder: "" or "app/src/". */
class IgnoreFile(val base: String, val rules: List<IgnoreRule>)

object GitIgnore {

    /** Parses the text of a .gitignore. Broken lines are skipped. */
    fun parse(text: String, source: String): List<IgnoreRule> {
        var t = text
        if (t.startsWith("\uFEFF")) t = t.substring(1)
        val out = ArrayList<IgnoreRule>()
        for (line in t.split('\n')) {
            val r = parseLine(line.trimEnd('\r'), source)
            if (r != null) out.add(r)
        }
        return out
    }

    fun parseLine(line: String, source: String): IgnoreRule? {
        // trailing spaces do not count, unless escaped with a backslash
        var end = line.length
        while (end > 0 && line[end - 1] == ' ' && !(end >= 2 && line[end - 2] == '\\')) end--
        var s = line.substring(0, end)
        if (s.isEmpty() || s.startsWith("#")) return null
        var negate = false
        if (s.startsWith("!")) {
            negate = true
            s = s.substring(1)
        }
        var dirOnly = false
        if (s.endsWith("/")) {
            dirOnly = true
            s = s.trimEnd('/')
        }
        if (s.isEmpty()) return null
        val anchored = s.contains('/') // a slash at the start or in the middle ties the rule to its folder
        if (s.startsWith("/")) s = s.substring(1)
        if (s.isEmpty()) return null
        val re = try {
            Regex(globToRegex(s), RegexOption.DOT_MATCHES_ALL)
        } catch (e: IllegalArgumentException) {
            return null
        }
        return IgnoreRule(line, negate, dirOnly, anchored, re, source)
    }

    private fun esc(c: Char): String = if ("\\.[]{}()*+?^$|".indexOf(c) >= 0) "\\" + c else c.toString()

    private fun bracketEnd(p: String, open: Int): Int {
        var k = open + 1
        if (k < p.length && (p[k] == '!' || p[k] == '^')) k++
        if (k < p.length && p[k] == ']') k++ // a "]" right after "[" belongs to the set
        while (k < p.length) {
            if (p[k] == '\\' && k + 1 < p.length) {
                k += 2
                continue
            }
            if (p[k] == ']') return k
            k++
        }
        return -1
    }

    /** Turns a git glob (without leading "/" and trailing "/") into a regular expression. */
    fun globToRegex(p: String): String {
        val sb = StringBuilder()
        val n = p.length
        var i = 0
        while (i < n) {
            val c = p[i]
            when (c) {
                '\\' -> {
                    if (i + 1 < n) {
                        sb.append(esc(p[i + 1]))
                        i += 2
                    } else {
                        sb.append("\\\\")
                        i++
                    }
                }
                '*' -> {
                    var j = i
                    while (j < n && p[j] == '*') j++
                    if (j - i >= 2) {
                        val atStart = i == 0 || p[i - 1] == '/'
                        val atEnd = j == n || p[j] == '/'
                        if (atStart && atEnd) {
                            if (j == n) {
                                // "**" alone, or a trailing "/**": everything (inside)
                                sb.append(if (i == 0) ".*" else ".+")
                                i = j
                            } else {
                                // "**/" at the start or "/**/" in the middle: any number of folders, also none
                                sb.append("(?:.*/)?")
                                i = j + 1
                            }
                        } else {
                            sb.append("[^/]*")
                            i = j
                        }
                    } else {
                        sb.append("[^/]*")
                        i = j
                    }
                }
                '?' -> {
                    sb.append("[^/]")
                    i++
                }
                '[' -> {
                    val close = bracketEnd(p, i)
                    if (close < 0) {
                        sb.append("\\[")
                        i++
                    } else {
                        var from = i + 1
                        var neg = false
                        if (p[from] == '!' || p[from] == '^') {
                            neg = true
                            from++
                        }
                        sb.append(if (neg) "[^" else "[")
                        var k = from
                        while (k < close) {
                            val ch = p[k]
                            if (ch == '\\' && k + 1 < close) {
                                sb.append('\\').append(p[k + 1])
                                k += 2
                                continue
                            }
                            if (ch == '[' || ch == ']' || ch == '&' || ch == '^' || ch == '\\') sb.append('\\')
                            sb.append(ch)
                            k++
                        }
                        // a negated set never matches a slash
                        sb.append(if (neg) "&&[^/]]" else "]")
                        i = close + 1
                    }
                }
                else -> {
                    sb.append(esc(c))
                    i++
                }
            }
        }
        return sb.toString()
    }

    /** A rule line that matches exactly this path below the pushed folder (special characters escaped). */
    fun ruleFor(rel: String, isDir: Boolean): String {
        val sb = StringBuilder("/")
        for (c in rel) {
            if (c == '\\' || c == '*' || c == '?' || c == '[' || c == ']') sb.append('\\')
            sb.append(c)
        }
        if (sb.endsWith(" ")) {
            sb.setLength(sb.length - 1)
            sb.append("\\ ")
        }
        if (isDir) sb.append('/')
        return sb.toString()
    }

    // ---------------------------------------------------------------- built-in lists

    private val JUNK = listOf(
        ".DS_Store", "Thumbs.db", "desktop.ini", "._*", ".Spotlight-V100/", ".Trashes/", "\$RECYCLE.BIN/",
        ".thumbnails/", ".trashed-*"
    ).joinToString("\n")

    val JUNK_RULES: List<IgnoreRule> by lazy { parse(JUNK, "Filezy: system junk") }

    /** Ready-made rule blocks for the editor (label to text). */
    val PRESETS: LinkedHashMap<String, String> by lazy {
        val m = LinkedHashMap<String, String>()
        m["Android / Gradle"] = """# Android / Gradle
.gradle/
build/
app/build/
local.properties
*.iml
.idea/
.cxx/
.externalNativeBuild/
captures/
*.apk
*.aab
*.ap_
*.dex
"""
        m["Node.js"] = """# Node.js
node_modules/
npm-debug.log*
yarn-error.log*
dist/
.next/
.env
.env.*
!.env.example
coverage/
"""
        m["Python"] = """# Python
__pycache__/
*.py[cod]
.venv/
venv/
.env
*.egg-info/
.pytest_cache/
.mypy_cache/
build/
dist/
"""
        m["Java / Maven"] = """# Java / Maven
target/
*.class
*.jar
*.war
.classpath
.project
.settings/
out/
"""
        m["Logs & temp"] = """# Logs and temporary files
*.log
*.tmp
*.temp
*.bak
*.swp
*~
.cache/
"""
        m["Secrets & keys"] = """# Secrets and keys
.env
.env.*
!.env.example
*.pem
*.key
*.p12
*.pfx
*.jks
*.keystore
id_rsa
id_ed25519
credentials.json
secrets.json
keystore.properties
"""
        m["OS & editor files"] = """# System and editor files
.DS_Store
Thumbs.db
desktop.ini
.idea/
.vscode/
*.iml
"""
        m
    }
}

/** What the scanner should leave out. */
class IgnoreConfig(val useGitignore: Boolean, val skipJunk: Boolean, val userRules: String) {

    fun matcher(): IgnoreMatcher = IgnoreMatcher(
        GitIgnore.parse(userRules, "Filezy rules"),
        if (skipJunk) GitIgnore.JUNK_RULES else emptyList(),
        useGitignore
    )

    /**
     * The rule that keeps [rel] (a path below [root]) out, or null when it would be pushed. Used by the picker screen.
     * A folder above [rel] that is left out hides everything in it.
     */
    fun verdict(root: File, rel: String, isDir: Boolean): IgnoreRule? =
        verdicts(root, rel.substringBeforeLast('/', ""), listOf(Pair(rel.substringAfterLast('/'), isDir)))[0]

    /**
     * Like [verdict] for all entries (name, is folder) of one folder ([relDir] is "" or "a/b"); the .gitignore files on the way
     * are read only once.
     */
    fun verdicts(root: File, relDir: String, entries: List<Pair<String, Boolean>>): List<IgnoreRule?> {
        val m = matcher()
        val chain = ArrayList<IgnoreFile>()
        var dir = root
        var base = ""
        m.load(dir, base)?.let { chain.add(it) }
        if (relDir.isNotEmpty()) {
            for (part in relDir.split('/')) {
                base += "$part/"
                val above = m.decide(base.trimEnd('/'), true, chain)
                if (above != null && !above.negate) return entries.map { above }
                dir = File(dir, part)
                m.load(dir, base)?.let { chain.add(it) }
            }
        }
        return entries.map { (name, isDir) ->
            val r = m.decide(base + name, isDir, chain)
            if (r != null && !r.negate) r else null
        }
    }

    companion object {
        val NONE = IgnoreConfig(false, false, "")
    }
}

/** Applies the rule lists. Order of power: Filezy's own rules, then .gitignore files (deepest first), then the junk list. */
class IgnoreMatcher(
    private val user: List<IgnoreRule>,
    private val defaults: List<IgnoreRule>,
    private val useGitignore: Boolean
) {

    /** The .gitignore in [dir] ([base] is its path below the pushed folder), or null. */
    fun load(dir: File, base: String): IgnoreFile? {
        if (!useGitignore) return null
        val f = File(dir, ".gitignore")
        if (!f.isFile || !f.canRead() || f.length() > 1024 * 1024) return null
        val text = try {
            f.readText(Charsets.UTF_8)
        } catch (e: java.io.IOException) {
            return null
        }
        val rules = GitIgnore.parse(text, base + ".gitignore")
        return if (rules.isEmpty()) null else IgnoreFile(base, rules)
    }

    /** The deciding rule for [rel] (path below the pushed folder) or null when no rule matches. A rule with [IgnoreRule.negate] means "keep it". */
    fun decide(rel: String, isDir: Boolean, chain: List<IgnoreFile>): IgnoreRule? {
        for (i in user.indices.reversed()) {
            if (user[i].matches(rel, isDir)) return user[i]
        }
        for (c in chain.indices.reversed()) {
            val f = chain[c]
            if (!rel.startsWith(f.base)) continue
            val sub = rel.substring(f.base.length)
            for (i in f.rules.indices.reversed()) {
                if (f.rules[i].matches(sub, isDir)) return f.rules[i]
            }
        }
        for (i in defaults.indices.reversed()) {
            if (defaults[i].matches(rel, isDir)) return defaults[i]
        }
        return null
    }
}

/** File names that usually hold passwords, tokens or signing keys. Only a warning, the person decides. */
object SensitiveFiles {
    private val exact = setOf(
        ".env", "id_rsa", "id_dsa", "id_ecdsa", "id_ed25519", ".npmrc", ".netrc", ".htpasswd", ".git-credentials",
        "credentials.json", "secrets.json", "keystore.properties", "signing.properties", "local.properties"
    )
    private val ext = setOf("jks", "keystore", "p12", "pfx", "pem", "key", "ppk", "kdbx")

    fun isSensitive(fileName: String): Boolean {
        val n = fileName.lowercase()
        if (n in exact) return true
        if (n.startsWith(".env.") && !(n.endsWith(".example") || n.endsWith(".sample") || n.endsWith(".template") || n.endsWith(".dist"))) return true
        if (n.startsWith("service-account") && n.endsWith(".json")) return true
        val dot = n.lastIndexOf('.')
        return dot > 0 && n.substring(dot + 1) in ext
    }
}
