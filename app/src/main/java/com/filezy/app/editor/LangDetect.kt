package com.filezy.app.editor

/**
 * Finds out which language a file is written in. The file name wins when it is meaningful (main.py, build.gradle,
 * AndroidManifest.xml ...); otherwise the first lines of the content are scored against hand-tuned feature lists, so a
 * ".txt" that holds a Lua script is still highlighted as Lua.
 */
object LangDetect {

    class Result(val language: Language, val byContent: Boolean, val score: Double)

    private class Feat(val lang: String, val hint: String?, val re: Regex, val weight: Double, val cap: Int)

    private val feats = ArrayList<Feat>()

    private fun f(lang: String, hint: String?, pattern: String, w: Double, cap: Int = 6, ci: Boolean = false) {
        val re = if (ci) Regex(pattern, RegexOption.IGNORE_CASE) else Regex(pattern)
        feats.add(Feat(lang, if (ci) hint?.lowercase() else hint, re, w, cap))
    }

    init {
        // ---------------- Python
        f("python", "def ", "^\\s*(async\\s+)?def\\s+\\w+\\s*\\(.*\\)\\s*(->\\s*[^:]+)?:\\s*(#.*)?$", 4.0, 8)
        f("python", "class ", "^\\s*class\\s+\\w+(\\(.*\\))?\\s*:\\s*(#.*)?$", 4.0, 4)
        f("python", "import ", "^\\s*from\\s+[\\w.]+\\s+import\\s+", 4.0, 4)
        f("python", "import ", "^\\s*import\\s+[\\w.]+(\\s+as\\s+\\w+)?(\\s*,\\s*[\\w.]+)*\\s*$", 1.5, 4)
        f("python", null, "^\\s*(elif\\b.*:|else\\s*:|try\\s*:|except\\b.*:|finally\\s*:)\\s*(#.*)?$", 3.0, 8)
        f("python", null, "^\\s*(if|while|for|with)\\b[^{;]*:\\s*(#.*)?$", 2.0, 8)
        f("python", "self.", "\\bself\\.\\w+", 1.0, 8)
        f("python", "__", "__name__\\s*==|__init__|__main__|__all__", 5.0, 2)
        f("python", "print", "^\\s*print\\s*\\(", 1.0, 4)
        f("python", "print", "^\\s*print\\s+[\"'\\w]", 1.5, 3)
        f("python", "\"\"\"", "\"\"\"|'''", 1.5, 4)
        f("python", null, "\\b(None|True|False)\\b", 0.8, 6)
        f("python", "lambda", "\\blambda\\b[^:]*:", 2.0, 3)
        f("python", "range(", "\\bin\\s+range\\(", 3.0, 3)
        f("python", "@", "^\\s*@\\w+(\\.\\w+)*(\\(.*\\))?\\s*$", 0.7, 3)
        f("python", ":", "^\\s*(return|yield|raise|pass|break|continue)\\b", 0.4, 6)
        f("python", "len(", "\\blen\\(|\\bisinstance\\(|\\.append\\(|\\.format\\(|\\bos\\.path\\b", 1.0, 6)

        // ---------------- Lua
        f("lua", "local ", "^\\s*local\\s+\\w+", 3.0, 8)
        f("lua", "local", "\\blocal\\s+function\\b", 4.0, 3)
        f("lua", "function", "\\bfunction\\s*[\\w.:]*\\s*\\(", 1.2, 6)
        f("lua", "end", "^\\s*end\\s*[,)]*\\s*(--.*)?$", 1.3, 10)
        f("lua", "then", "\\bthen\\s*(--.*)?$", 3.0, 6)
        f("lua", "elseif", "\\belseif\\b", 4.0, 3)
        f("lua", "nil", "\\bnil\\b", 1.0, 5)
        f("lua", "~=", "~=", 3.0, 3)
        f("lua", "--", "^\\s*--", 1.0, 5)
        f("lua", "do", "\\bdo\\s*(--.*)?$", 1.0, 4)
        f("lua", "gg.", "\\bgg\\.\\w+", 5.0, 4)
        f("lua", "pairs(", "\\b(i?pairs)\\s*\\(", 3.0, 3)
        f("lua", "..", "\\s\\.\\.\\s", 2.0, 4)
        f("lua", "require", "\\brequire\\s*\\(?\\s*[\"']", 0.8, 3)
        f("lua", "function", "\\bfunction\\b.*\\bend\\b", 2.0, 3)
        f("lua", "repeat", "^\\s*repeat\\b|^\\s*until\\b", 3.0, 3)
        f("lua", "do", "^\\s*(for|while)\\b[^;{]*\\bdo\\s*(--.*)?$", 3.0, 4)
        f("lua", "function", "^\\s*(local\\s+)?function\\s+[\\w.:]+\\s*\\([^)]*\\)\\s*(--.*)?$", 3.0, 4)
        f("lua", "table.", "\\b(table|string|math|os|io)\\.\\w+\\s*\\(", 1.5, 5)

        // ---------------- Ruby (shares end / do / nil with Lua)
        f("ruby", "def ", "^\\s*def\\s+[\\w.?!]+\\s*(\\(.*\\))?\\s*$", 4.0, 6)
        f("ruby", "puts", "\\bputs\\b", 3.0, 3)
        f("ruby", "attr_", "\\battr_(accessor|reader|writer)\\b", 5.0, 2)
        f("ruby", "do |", "\\bdo\\s*\\|\\w+(,\\s*\\w+)*\\|", 4.0, 3)
        f("ruby", "=>", ":\\w+\\s*=>", 3.0, 3)
        f("ruby", "elsif", "\\belsif\\b", 4.0, 2)
        f("ruby", "unless", "\\bunless\\b", 3.0, 2)
        f("ruby", "#{", "#\\{[^}]*\\}", 2.0, 3)
        f("ruby", "end", "^\\s*end\\s*$", 1.0, 8)
        f("ruby", "class ", "^\\s*(class|module)\\s+[A-Z]\\w*(\\s*<\\s*[\\w:]+)?\\s*$", 4.0, 3)
        f("ruby", "require", "^\\s*require(_relative)?\\s+['\"]", 2.0, 3)
        f("ruby", "@", "@\\w+\\s*=", 1.0, 3)

        // ---------------- Java
        f("java", "package ", "^\\s*package\\s+[\\w.]+\\s*;", 5.0, 1)
        f("java", "import ", "^\\s*import\\s+(static\\s+)?[\\w.*]+\\s*;", 4.0, 3)
        f("java", "public", "\\b(public|private|protected)\\s+(static\\s+)?(final\\s+)?(abstract\\s+)?(class|interface|enum)\\s+\\w+", 4.0, 3)
        f("java", "public", "\\b(public|private|protected)\\s+(static\\s+)?(final\\s+)?[\\w<>\\[\\],.? ]+\\s+\\w+\\s*\\([^)]*\\)\\s*(throws\\s+[\\w., ]+)?\\s*\\{?\\s*$", 3.0, 6)
        f("java", "System.", "\\bSystem\\.(out|err)\\.print", 5.0, 3)
        f("java", "@Override", "@Override\\b", 4.0, 2)
        f("java", "new ", "\\bnew\\s+[A-Z]\\w*(<[^>]*>)?\\s*\\(", 1.5, 4)
        f("java", "String", "\\bString\\b", 0.8, 4)
        f("java", "void", "\\bvoid\\b", 0.8, 4)
        f("java", "throws", "\\bthrows\\s+\\w+", 2.0, 2)
        f("java", "static void main", "static\\s+void\\s+main", 6.0, 1)
        f("java", "@", "@(Nullable|NonNull|SuppressWarnings|Deprecated|Test|Inject|Autowired)\\b", 2.0, 3)
        f("java", "ArrayList", "\\b(ArrayList|HashMap|HashSet|LinkedList|List|Map)<[^>]+>", 1.5, 4)

        // ---------------- Kotlin
        f("kotlin", "package ", "^\\s*package\\s+[\\w.]+\\s*$", 4.0, 1)
        f("kotlin", "import ", "^\\s*import\\s+[\\w.*]+(\\s+as\\s+\\w+)?\\s*$", 1.5, 3)
        f("kotlin", "fun ", "^\\s*((private|internal|public|protected|override|open|suspend|inline|abstract|operator|infix)\\s+)*fun\\s+(<[^>]*>\\s*)?[\\w.]+\\s*\\(", 5.0, 8)
        f("kotlin", null, "\\b(val|var)\\s+\\w+\\s*(:\\s*[\\w<>?,. ]+)?\\s*(=|by\\b)", 3.0, 8)
        f("kotlin", "companion", "\\bcompanion\\s+object\\b", 5.0, 2)
        f("kotlin", "data class", "\\bdata\\s+class\\b", 5.0, 2)
        f("kotlin", "println", "\\bprintln\\(", 1.0, 3)
        f("kotlin", null, "\\?\\.|\\?:|!!", 2.0, 4)
        f("kotlin", "when", "\\bwhen\\s*(\\(.*\\))?\\s*\\{", 4.0, 3)
        f("kotlin", null, "\\b(lateinit|sealed\\s+class|suspend\\s+fun)\\b", 4.0, 3)
        f("kotlin", "->", "^\\s*[\\w.\"']+\\s*->\\s", 1.0, 4)
        f("kotlin", "fun main", "fun\\s+main\\b", 4.0, 1)
        f("kotlin", "Unit", ":\\s*Unit\\b|\\bit\\.", 1.0, 3)
        f("kotlin", "{ ", "\\{\\s*\\w+\\s*->", 1.5, 3)

        // ---------------- Groovy / gradle
        f("groovy", null, "^\\s*(apply\\s+plugin|dependencies|repositories|buildscript|allprojects|android|plugins)\\s*[:{]", 5.0, 4)
        f("groovy", null, "^\\s*(implementation|api|compileOnly|testImplementation|classpath)\\s*['\"(]", 5.0, 4)
        f("groovy", "def ", "^\\s*def\\s+\\w+\\s*=", 2.0, 3)
        f("groovy", "task", "^\\s*task\\s+\\w+", 3.0, 2)

        // ---------------- JavaScript / TypeScript
        f("javascript", "function", "\\bfunction\\s*\\w*\\s*\\([^)]*\\)\\s*\\{", 3.0, 6)
        f("javascript", "=>", "=>", 2.0, 5)
        f("javascript", null, "^\\s*(const|let|var)\\s+\\w+\\s*=", 3.0, 8)
        f("javascript", "console.", "console\\.(log|error|warn|info)", 5.0, 3)
        f("javascript", "require(", "\\brequire\\(['\"]", 3.0, 3)
        f("javascript", "exports", "module\\.exports|exports\\.\\w+", 4.0, 2)
        f("javascript", "import ", "^\\s*import\\s+.*\\s+from\\s+['\"]", 4.0, 3)
        f("javascript", "export ", "^\\s*export\\s+(default|const|function|class|async)\\b", 4.0, 3)
        f("javascript", null, "\\b(document|window)\\.\\w+", 3.0, 3)
        f("javascript", "===", "===|!==", 3.0, 3)
        f("javascript", null, "\\.(then|catch)\\(", 2.0, 3)
        f("javascript", "JSON.", "JSON\\.(parse|stringify)", 3.0, 2)
        f("typescript", null, ":\\s*(string|number|boolean|any|void|unknown|never)(\\[\\])?\\s*[,;)=\\s{]", 3.0, 6)
        f("typescript", "interface", "^\\s*(export\\s+)?interface\\s+\\w+", 4.0, 3)
        f("typescript", "type ", "^\\s*(export\\s+)?type\\s+\\w+(<.*>)?\\s*=", 4.0, 3)
        f("typescript", null, "@(Component|Injectable|NgModule|Input|Output)\\b", 4.0, 2)
        f("typescript", "enum", "^\\s*(export\\s+)?(const\\s+)?enum\\s+\\w+", 3.0, 2)

        // ---------------- C / C++
        f("c", "#include", "^\\s*#\\s*include\\s*[<\"]", 6.0, 3)
        f("c", "#", "^\\s*#\\s*(define|ifdef|ifndef|endif|pragma|if|elif|undef)\\b", 3.0, 4)
        f("c", "main", "\\bint\\s+main\\s*\\(", 5.0, 1)
        f("c", null, "\\b(printf|scanf|malloc|calloc|free|sizeof|memcpy|strlen)\\s*\\(", 2.0, 5)
        f("c", "struct", "\\bstruct\\s+\\w+\\s*\\{", 2.0, 3)
        f("c", "_t", "\\b(u?int\\d+_t|size_t)\\b", 2.0, 3)
        f("c", "NULL", "\\bNULL\\b", 1.0, 3)
        f("c", "typedef", "\\btypedef\\b", 3.0, 2)
        f("cpp", "std::", "std::\\w+", 5.0, 4)
        f("cpp", "cout", "\\bcout\\s*<<|\\bcin\\s*>>", 5.0, 2)
        f("cpp", "template", "\\btemplate\\s*<", 5.0, 2)
        f("cpp", "namespace", "^\\s*namespace\\s+\\w+", 3.0, 2)
        f("cpp", "#include", "#include\\s*<(iostream|vector|string|map|memory|algorithm|set|fstream|sstream)>", 6.0, 2)
        f("cpp", "class ", "^\\s*class\\s+\\w+(\\s*:\\s*(public|private|protected)\\s+[\\w:]+)?\\s*\\{?\\s*$", 3.0, 3)
        f("cpp", "nullptr", "\\bnullptr\\b", 3.0, 2)
        f("cpp", "auto", "\\bauto\\s+\\w+\\s*=", 2.0, 3)
        f("cpp", null, "\\b(virtual|override|constexpr|noexcept)\\b", 2.0, 3)
        f("cpp", "::", "\\w+::\\w+\\s*\\(", 1.5, 4)

        // ---------------- C#
        f("csharp", "using System", "^\\s*using\\s+System", 6.0, 2)
        f("csharp", "namespace", "^\\s*namespace\\s+[\\w.]+\\s*(\\{|;)?\\s*$", 2.0, 1)
        f("csharp", "Console.", "Console\\.(WriteLine|Write|ReadLine)", 6.0, 2)
        f("csharp", "get;", "\\{\\s*get;\\s*(private\\s+)?(set;|init;)?\\s*\\}", 6.0, 3)
        f("csharp", "public", "\\bpublic\\s+(static\\s+)?(async\\s+)?(Task|void|string|int|bool|override)\\b", 2.0, 4)
        f("csharp", null, "\\[(Serializable|HttpGet|HttpPost|Test|Fact|TestMethod|Authorize)\\]", 3.0, 2)
        f("csharp", "var ", "\\bvar\\s+\\w+\\s*=\\s*new\\b", 2.0, 2)
        f("csharp", "foreach", "\\bforeach\\s*\\(.*\\bin\\b", 3.0, 2)
        f("csharp", "string", "\\b(string|bool)\\s+\\w+", 1.0, 4)
        f("csharp", "#region", "#region|#endregion", 4.0, 2)

        // ---------------- Go
        f("go", "package ", "^package\\s+\\w+\\s*$", 4.0, 1)
        f("go", "func ", "^func\\s+(\\(\\w+\\s+\\*?\\w+\\)\\s*)?\\w+\\s*\\(", 5.0, 5)
        f("go", ":=", ":=", 3.0, 5)
        f("go", "fmt.", "\\bfmt\\.\\w+\\(", 5.0, 3)
        f("go", "import", "^import\\s*\\(", 4.0, 1)
        f("go", null, "\\bgo\\s+func\\b|\\bdefer\\b", 3.0, 2)
        f("go", "err", "\\bif\\s+err\\s*!=\\s*nil", 6.0, 2)
        f("go", "make(", "\\bmake\\(\\s*(\\[\\]|map|chan)", 3.0, 2)

        // ---------------- Rust
        f("rust", "fn ", "^\\s*(pub\\s+)?(async\\s+)?fn\\s+\\w+\\s*(<.*>)?\\s*\\(", 4.0, 5)
        f("rust", "let mut", "\\blet\\s+mut\\b", 5.0, 3)
        f("rust", "use ", "^\\s*use\\s+(std|crate|super|self)::", 5.0, 3)
        f("rust", "!(", "\\b(println|print|vec|format|panic|assert|assert_eq|write|writeln|eprintln)!\\s*[(\\[]", 4.0, 4)
        f("rust", "pub ", "^\\s*pub\\s+(fn|struct|enum|mod|trait|const|use)\\b", 4.0, 3)
        f("rust", "#[", "#\\[derive|#!\\[", 5.0, 2)
        f("rust", "&", "&mut\\b|&'\\w+", 2.0, 3)
        f("rust", "impl", "^\\s*impl\\b.*\\{", 3.0, 2)
        f("rust", "unwrap", "\\.unwrap\\(\\)|\\.expect\\(|\\bOption<|\\bResult<", 2.0, 3)

        // ---------------- Swift
        f("swift", "import ", "^\\s*import\\s+(UIKit|Foundation|SwiftUI|Cocoa|Combine)", 6.0, 2)
        f("swift", "func ", "\\bfunc\\s+\\w+\\s*(<.*>)?\\s*\\(.*\\)(\\s*(throws\\s*)?->\\s*[\\w\\[\\]?<>]+)?\\s*\\{", 4.0, 4)
        f("swift", "let ", "\\blet\\s+\\w+\\s*(:\\s*\\w+)?\\s*=", 1.0, 4)
        f("swift", "guard", "\\bguard\\s+let\\b|\\bif\\s+let\\b", 5.0, 2)
        f("swift", "@", "@(IBOutlet|IBAction|State|Published|ObservedObject|main|objc)\\b", 5.0, 2)
        f("swift", "struct", "\\bstruct\\s+\\w+\\s*:\\s*\\w+", 3.0, 2)

        // ---------------- Dart
        f("dart", "import ", "^\\s*import\\s+'(package|dart):", 6.0, 3)
        f("dart", "main", "\\bvoid\\s+main\\s*\\(", 4.0, 1)
        f("dart", "Widget", "StatelessWidget|StatefulWidget|Widget\\s+build", 6.0, 2)
        f("dart", "Future", "\\bFuture<", 3.0, 2)

        // ---------------- PHP
        f("php", "<?php", "<\\?php", 10.0, 1)
        f("php", "\$this", "\\\$this->", 4.0, 3)
        f("php", "$", "\\$\\w+\\s*=[^=]", 1.5, 5)
        f("php", "echo", "\\becho\\s+", 1.0, 3)
        f("php", "array(", "\\barray\\(", 2.0, 3)
        f("php", "namespace", "^\\s*(namespace|use)\\s+[\\w\\\\]+;", 3.0, 3)
        f("php", "?>", "\\?>", 3.0, 1)

        // ---------------- Shell
        f("shell", "#!", "^#!\\s*/(usr/)?(bin|system/bin)/(env\\s+)?(ba|z|k|da|a)?sh\\b", 10.0, 1)
        f("shell", "$", "\\$\\{?\\w+\\}?", 0.8, 8)
        f("shell", "[", "^\\s*(if|elif)\\s+\\[\\[?\\s", 4.0, 4)
        f("shell", null, "^\\s*(fi|done|esac)\\s*$", 3.0, 4)
        f("shell", null, "^\\s*(echo|export|cd|chmod|mkdir|rm|cp|mv|source|exit|sudo|sleep|touch|ln)\\s", 1.8, 8)
        f("shell", "|", "\\s\\|\\s*(grep|awk|sed|sort|head|tail|wc|xargs|cut|tr)\\b", 3.0, 3)
        f("shell", null, "\\b(setprop|getprop)\\b|\\bpm\\s+(install|list|path)\\b|\\bam\\s+start\\b|\\bsu\\s+-c\\b|\\bmount\\s+-o\\b", 5.0, 3)
        f("shell", null, "^\\s*for\\s+\\w+\\s+in\\b.*;\\s*do\\b|^\\s*while\\s+.*;\\s*do\\b", 4.0, 3)
        f("shell", "/dev/null", "2>&1|>\\s*/dev/null|/dev/null", 3.0, 2)
        f("shell", "$(", "\\$\\([^)]*\\)", 2.0, 3)
        f("shell", null, "^\\s*(function\\s+\\w+\\s*(\\(\\))?|\\w+\\s*\\(\\))\\s*\\{", 4.0, 3)
        f("shell", "then", "\\bthen\\s*$", 2.0, 4)

        // ---------------- Batch
        f("batch", "@echo", "^\\s*@?echo\\s+off\\b", 10.0, 1, true)
        f("batch", ":", "^\\s*:\\w+\\s*$", 3.0, 3)
        f("batch", "rem", "^\\s*rem\\b", 3.0, 3, true)
        f("batch", "%", "%\\w+%|%~\\w+|%[0-9]", 3.0, 4)
        f("batch", "goto", "\\bgoto\\b|\\bcall\\s+:", 3.0, 3, true)
        f("batch", "set ", "^\\s*set\\s+\\w+=", 3.0, 3, true)
        f("batch", "if ", "\\bif\\s+(not\\s+)?(exist|defined|errorlevel)\\b", 4.0, 3, true)

        // ---------------- PowerShell
        f("powershell", null, "^\\s*(Get|Set|New|Remove|Write|Invoke|Import|Out|Add|Start|Stop)-\\w+", 6.0, 4)
        f("powershell", "param", "\\bparam\\s*\\(", 3.0, 2, true)
        f("powershell", "[", "\\[(string|int|bool|switch|array)\\]\\s*\\$", 4.0, 3, true)
        f("powershell", " -", "\\s-(eq|ne|gt|lt|ge|le|like|match|and|or|not)\\b", 3.0, 4, true)
        f("powershell", "\$", "\\\$_\\b|\\\$PSScriptRoot|\\\$env:", 5.0, 3)

        // ---------------- SQL
        f("sql", null, "^\\s*(SELECT|INSERT\\s+INTO|UPDATE|DELETE\\s+FROM|CREATE\\s+(TABLE|INDEX|VIEW|DATABASE)|ALTER\\s+TABLE|DROP\\s+TABLE|BEGIN|COMMIT)\\b", 4.0, 6, true)
        f("sql", null, "\\b(FROM|WHERE|GROUP\\s+BY|ORDER\\s+BY|INNER\\s+JOIN|LEFT\\s+JOIN|VALUES|PRIMARY\\s+KEY|NOT\\s+NULL|AUTO_INCREMENT|VARCHAR)\\b", 2.0, 10, true)

        // ---------------- XML / HTML
        f("xml", "<?xml", "^\\s*<\\?xml", 10.0, 1)
        f("xml", "<", "<[\\w:.-]+(\\s+[\\w:.-]+\\s*=\\s*\"[^\"]*\")*\\s*/?>", 1.0, 20)
        f("xml", "</", "</[\\w:.-]+>", 1.5, 10)
        f("xml", "xmlns", "xmlns(:\\w+)?=", 4.0, 2)
        f("xml", "android:", "android:\\w+\\s*=", 5.0, 3)
        f("xml", null, "<(manifest|resources|LinearLayout|RelativeLayout|FrameLayout|ConstraintLayout|activity|string name=|item |vector|shape|selector)\\b", 5.0, 3)
        f("html", null, "<!DOCTYPE\\s+html|<html\\b|<head\\b|<body\\b|<div\\b|<script\\b|<a\\s+href|<span\\b|<p>|<br\\s*/?>|<table\\b|<ul\\b|<li\\b", 4.0, 8, true)

        // ---------------- CSS
        f("css", "{", "^\\s*[.#]?[\\w-]+(\\s*[,>+~]?\\s*[.#:]?[\\w-]+)*\\s*\\{\\s*$", 1.0, 8)
        f("css", ";", "^\\s*[a-z-]+\\s*:\\s*[^;{}]+;\\s*$", 1.5, 12)
        f("css", "@", "@(media|import|font-face|keyframes|charset|supports)\\b", 5.0, 3)
        f("css", "!important", "!important", 3.0, 2)
        f("css", "#", ":\\s*#[0-9a-fA-F]{3,8}\\b", 1.0, 4)

        // ---------------- Markdown
        f("markdown", "#", "^#{1,6}\\s+\\S", 1.5, 6)
        f("markdown", "```", "^\\s*```\\w*\\s*$", 3.0, 3)
        f("markdown", "](", "\\[[^\\]]+\\]\\([^)]+\\)", 3.0, 3)
        f("markdown", "**", "\\*\\*[^*]+\\*\\*", 2.0, 3)
        f("markdown", null, "^\\s*[-*+]\\s+\\S", 0.5, 8)
        f("markdown", null, "^\\s*>\\s+\\S", 1.0, 3)

        // ---------------- Smali
        f("smali", ".class", "^\\.class\\b", 10.0, 1)
        f("smali", ".", "^\\s*\\.(method|end method|field|super|source|locals|registers|annotation|end annotation|prologue|line)\\b", 4.0, 5)
        f("smali", "invoke-", "\\binvoke-(virtual|static|direct|interface|super)(/range)?\\b", 5.0, 3)
        f("smali", "const", "\\bconst(/\\d+|-string|/high16)?\\s+[vp]\\d+", 3.0, 3)
        f("smali", null, "\\b(move-result(-object)?|return-void|new-instance|iget|iput|sget|sput)\\b", 3.0, 3)
        f("smali", "L", "L[\\w/$]+;", 1.0, 5)

        // ---------------- Diff
        f("diff", "diff --git", "^diff --git", 10.0, 1)
        f("diff", "@@", "^@@ -\\d+(,\\d+)? \\+\\d+(,\\d+)? @@", 8.0, 2)
        f("diff", "+++", "^(\\+\\+\\+|---) \\S", 3.0, 2)
    }

    private val shebang = Regex("^#!\\s*(/usr/bin/env\\s+|/usr/bin/|/bin/|/system/bin/)?(\\w+)")

    private fun shebangLang(first: String): Language? {
        val m = shebang.find(first) ?: return null
        return when (m.groupValues[2]) {
            "python", "python2", "python3" -> Languages.PYTHON
            "lua", "luajit" -> Languages.LUA
            "sh", "bash", "zsh", "ksh", "dash", "ash" -> Languages.SHELL
            "node", "nodejs", "deno" -> Languages.JAVASCRIPT
            "ruby" -> Languages.RUBY
            "php" -> Languages.PHP
            "perl" -> Languages.SHELL
            else -> null
        }
    }

    private val jsonStart = Regex("^\\s*[\\[{]")
    private val jsonKey = Regex("\"[^\"\\\\]*\"\\s*:")
    private val yamlLine = Regex("^\\s*(-\\s+)?[\\w.\\-\"'/@]+:(\\s+\\S.*|\\s*)$")
    private val yamlItem = Regex("^\\s*-\\s+\\S")
    private val yamlNotKeys = setOf("else", "try", "finally", "default", "do", "begin", "case")
    private val kvLine = Regex("^\\s*[\\w.\\-\\[\\]/]+\\s*=\\s*.*$")
    private val iniSection = Regex("^\\s*\\[[^\\]]+\\]\\s*$")
    private val logTs = Regex("^\\s*[\\[(]?(\\d{4}[-/]\\d{2}[-/]\\d{2}[ T]\\d{2}:\\d{2}|\\d{2}-\\d{2}\\s+\\d{2}:\\d{2}:\\d{2}|\\d{2}:\\d{2}:\\d{2}|\\d{1,2}/\\w{3}/\\d{4})")
    private val logcat = Regex("^[VDIWEF]/[\\w.-]+\\s*\\(\\s*\\d+\\)")
    private val logLevel = Regex("\\b(ERROR|WARN|WARNING|INFO|DEBUG|TRACE|FATAL|SEVERE)\\b")

    /** Quick structural check for JSON on the sample: balanced brackets (outside strings) and at least one "key": pair. */
    private fun looksLikeJson(sample: String): Boolean {
        if (!jsonStart.containsMatchIn(sample)) return false
        var depth = 0
        var inStr = false
        var i = 0
        var closedAtTop = false
        val n = sample.length
        var firstNonSpace = true
        while (i < n) {
            val c = sample[i]
            if (inStr) {
                if (c == '\\') i++ else if (c == '"') inStr = false
                else if (c == '\n') return false
            } else {
                when (c) {
                    '"' -> inStr = true
                    '{', '[' -> depth++
                    '}', ']' -> {
                        depth--
                        if (depth < 0) return false
                        if (depth == 0) closedAtTop = true
                    }
                    ';' -> return false
                    '/' -> if (i + 1 < n && sample[i + 1] == '/') {
                        // json with comments: skip to end of line
                        while (i < n && sample[i] != '\n') i++
                    }
                    else -> {
                        if (closedAtTop && !c.isWhitespace()) return false
                    }
                }
            }
            i++
            firstNonSpace = false
        }
        if (firstNonSpace) return false
        return jsonKey.containsMatchIn(sample) || sample.trim().startsWith("[")
    }

    /**
     * [fileName] decides first; [sample] is the beginning of the file (first ~16 KB is plenty).
     * [complete] tells if the sample is the whole file (JSON can then be checked strictly).
     */
    fun detect(fileName: String, sample: String, complete: Boolean = false): Result {
        val byName = Languages.byFileName(fileName)
        val lines = sample.split('\n')
        val firstLine = lines.firstOrNull()?.trimEnd('\r') ?: ""

        if (byName != null) {
            // headers: .h / .m can be C++ or Objective-C; decide from content
            val ext = fileName.substringAfterLast('.', "").lowercase()
            if (ext == "h" || ext == "inc") {
                val r = scoreAll(lines)
                val cpp = r["cpp"] ?: 0.0
                if (cpp >= 5.0) return Result(Languages.CPP, true, cpp)
            }
            return Result(byName, false, 100.0)
        }
        shebangLang(firstLine)?.let { return Result(it, true, 100.0) }
        if (firstLine.startsWith("<?php")) return Result(Languages.PHP, true, 100.0)

        val head = sample.trimStart()
        if (head.isEmpty()) return Result(Languages.PLAIN, true, 0.0)

        // JSON
        if (looksLikeJson(if (complete) sample else sample.substringBeforeLast('\n', sample))) {
            return Result(Languages.JSON, true, 50.0)
        }

        val scores = scoreAll(lines)

        // ratio based families
        val nonBlank = lines.filter { it.isNotBlank() }.take(MAX_LINES)
        val total = nonBlank.size
        if (total >= 3) {
            var yaml = 0
            var yamlKeys = 0
            var kv = 0
            var ini = 0
            var ts = 0
            var lv = 0
            var comment = 0
            for (raw in nonBlank) {
                val l = if (raw.length > 240) raw.substring(0, 240) else raw.trimEnd('\r')
                val tr = l.trimStart()
                if (tr.startsWith("#") || tr.startsWith(";") || tr.startsWith("//")) {
                    comment++
                    if (logTs.containsMatchIn(l)) ts++
                    continue
                }
                if (yamlLine.matches(l) && yamlNotKeys.none { tr.startsWith("$it:") }) {
                    yaml++
                    yamlKeys++
                } else if (yamlItem.containsMatchIn(l)) {
                    yaml++
                }
                if (kvLine.matches(l)) kv++
                if (iniSection.matches(l)) ini++
                if (logTs.containsMatchIn(l) || logcat.containsMatchIn(l)) ts++
                if (logLevel.containsMatchIn(l)) lv++
            }
            val body = (total - comment).coerceAtLeast(1)
            val yr = yaml.toDouble() / body
            if (yr >= 0.75 && body >= 3 && yamlKeys >= 2 && yamlKeys.toDouble() / body >= 0.35) scores.merge("yaml", 8.0 + 8.0 * yr + (if (head.startsWith("---")) 6.0 else 0.0), Double::plus)
            val kr = kv.toDouble() / body
            if (kr >= 0.65 && body >= 3 && yr < 0.5) {
                scores.merge(if (ini > 0) "ini" else "properties", 7.0 + 8.0 * kr + ini * 3.0, Double::plus)
            }
            val tr2 = ts.toDouble() / total
            if (tr2 >= 0.4) scores.merge("log", 10.0 + 12.0 * tr2 + 4.0 * (lv.toDouble() / total), Double::plus)
            else if (lv.toDouble() / total >= 0.35) scores.merge("log", 8.0 + 6.0 * (lv.toDouble() / total), Double::plus)
        }

        // C vs C++, JS vs TS, XML vs HTML
        val c = scores["c"] ?: 0.0
        val cpp = scores["cpp"] ?: 0.0
        if (cpp >= 4.0) {
            scores["cpp"] = c * 0.9 + cpp
            scores.remove("c")
        } else if (cpp > 0.0) {
            scores["cpp"] = 0.0
        }
        val jsScore = scores["javascript"] ?: 0.0
        val tsScore = scores["typescript"] ?: 0.0
        if (tsScore >= 4.0) {
            scores["typescript"] = jsScore * 0.9 + tsScore
            scores.remove("javascript")
        } else if (tsScore > 0.0) {
            scores["typescript"] = 0.0
        }
        val xml = scores["xml"] ?: 0.0
        val html = scores["html"] ?: 0.0
        if (xml > 0 && html >= 4.0) {
            scores["html"] = xml + html
            scores.remove("xml")
        } else if (html > 0) {
            scores["html"] = 0.0
        }
        // markup only counts when the text really starts with a tag or XML declaration
        if (!(head.startsWith("<"))) {
            scores.remove("xml")
            scores.remove("html")
        }
        // markdown needs more than a few "# comment" lines
        val md = scores["markdown"] ?: 0.0
        if (md > 0) {
            val codeBest = scores.filter { it.key != "markdown" }.maxOfOrNull { it.value } ?: 0.0
            if (codeBest >= md * 0.7) scores["markdown"] = md * 0.5
        }
        // CSS needs property lines
        if ((scores["css"] ?: 0.0) < 6.0) scores.remove("css")

        var best: String? = null
        var bestScore = 0.0
        var second = 0.0
        for ((k, v) in scores) {
            if (v > bestScore) {
                second = bestScore
                bestScore = v
                best = k
            } else if (v > second) {
                second = v
            }
        }
        if (best == null || bestScore < MIN_SCORE || bestScore < second * 1.25 || bestScore - second < 2.5) {
            return Result(Languages.PLAIN, true, bestScore)
        }
        return Result(Languages.byId(best), true, bestScore)
    }

    private const val MAX_LINES = 300
    private const val MIN_SCORE = 5.0

    private fun scoreAll(lines: List<String>): HashMap<String, Double> {
        val counts = HashMap<Feat, Int>()
        val scores = HashMap<String, Double>()
        var seen = 0
        for (raw in lines) {
            if (seen >= MAX_LINES) break
            if (raw.isBlank()) continue
            seen++
            val line = (if (raw.length > 240) raw.substring(0, 240) else raw).trimEnd('\r')
            var lower: String? = null
            for (ft in feats) {
                if (ft.weight <= 0.0) continue
                val c = counts[ft] ?: 0
                if (c >= ft.cap) continue
                val h = ft.hint
                if (h != null) {
                    if (ft.re.options.contains(RegexOption.IGNORE_CASE)) {
                        if (lower == null) lower = line.lowercase()
                        if (!lower.contains(h)) continue
                    } else if (!line.contains(h)) {
                        continue
                    }
                }
                if (ft.re.containsMatchIn(line)) {
                    counts[ft] = c + 1
                    scores.merge(ft.lang, ft.weight, Double::plus)
                }
            }
        }
        // statement terminators: C-like languages end lines with ';', scripting languages do not
        var semi = 0
        var nonBlank = 0
        for (raw in lines) {
            if (nonBlank >= MAX_LINES) break
            val l = raw.trimEnd()
            if (l.isEmpty()) continue
            nonBlank++
            if (l.endsWith(";") && !l.startsWith("#") && !l.startsWith("//") && !l.startsWith("--")) semi++
        }
        if (nonBlank >= 5) {
            val ratio = semi.toDouble() / nonBlank
            if (ratio >= 0.25) {
                for (k in listOf("java", "csharp", "c", "cpp", "javascript", "typescript", "php", "dart", "sql")) {
                    if (scores.containsKey(k)) scores.merge(k, 3.0 * ratio, Double::plus)
                }
                for (k in listOf("python", "lua", "ruby", "kotlin", "go", "swift")) {
                    scores[k]?.let { scores[k] = it - 3.0 * ratio }
                }
            }
        }
        return scores
    }
}
