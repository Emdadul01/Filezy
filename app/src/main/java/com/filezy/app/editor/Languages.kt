package com.filezy.app.editor

/** A language the editor can highlight. [lexer] is null for plain text. */
class Language(
    val id: String,
    val name: String,
    val lexer: Lexer?,
    val commentPrefix: String? = null,
    val indentAfter: (String) -> Boolean = { false }
) {
    override fun toString(): String = name
}

object Languages {

    private fun endsWithAny(vararg s: String): (String) -> Boolean = { t -> s.any { t.endsWith(it) } }

    // ------------------------------------------------------------------ keyword tables

    private val pyKeywords = words(
        "and as assert async await break class continue def del elif else except finally for from global if import in is " +
            "lambda nonlocal not or pass raise return try while with yield"
    )
    private val pyConstants = words("True False None Ellipsis NotImplemented __name__ __file__ __doc__ __main__")
    private val pyBuiltins = words(
        "self cls print len range int str float list dict set tuple bool open input type isinstance issubclass super object " +
            "enumerate zip map filter sorted reversed sum min max abs any all repr hash id iter next getattr setattr hasattr " +
            "delattr callable format bytes bytearray chr ord hex oct bin round pow divmod vars dir globals locals exec eval " +
            "compile staticmethod classmethod property slice frozenset memoryview complex Exception BaseException ValueError " +
            "TypeError KeyError IndexError AttributeError RuntimeError StopIteration OSError IOError ImportError NameError " +
            "ZeroDivisionError NotImplementedError KeyboardInterrupt SystemExit FileNotFoundError PermissionError"
    )

    private val luaKeywords = words(
        "and break do else elseif end for function goto if in local not or repeat return then until while"
    )
    private val luaConstants = words("true false nil")
    private val luaBuiltins = words(
        "print pairs ipairs type tostring tonumber require pcall xpcall error assert select unpack table string math os io " +
            "coroutine setmetatable getmetatable rawget rawset rawequal rawlen next load loadstring dofile loadfile _G _ENV " +
            "gg self bit32 utf8 debug package collectgarbage"
    )

    private val javaKeywords = words(
        "abstract assert break case catch class const continue default do else enum extends final finally for goto if " +
            "implements import instanceof interface native new package private protected public return static strictfp " +
            "super switch synchronized this throw throws transient try volatile while record sealed permits yield var"
    )
    private val javaTypes = words("boolean byte char double float int long short void")
    private val javaConstants = words("true false null")

    private val ktKeywords = words(
        "as break class continue do else for fun if in interface is object package return super this throw try typealias " +
            "typeof val var when while by catch constructor delegate dynamic field file finally get import init param property " +
            "receiver set setparam value where abstract actual annotation companion const crossinline data enum expect " +
            "external final infix inline inner internal lateinit noinline open operator out override private protected public " +
            "reified sealed suspend tailrec vararg"
    )
    private val ktTypes = words("Int Long Short Byte Float Double Boolean Char String Unit Any Nothing Array List Map Set")

    private val jsKeywords = words(
        "break case catch class const continue debugger default delete do else export extends finally for function if " +
            "import in instanceof let new return super switch this throw try typeof var void while with yield async await " +
            "static get set of from as"
    )
    private val jsConstants = words("true false null undefined NaN Infinity")
    private val jsBuiltins = words(
        "console window document Math JSON Object Array String Number Boolean Promise Map Set Date RegExp Error parseInt " +
            "parseFloat setTimeout setInterval clearTimeout require module exports process Buffer"
    )
    private val tsExtra = words(
        "interface type enum namespace declare abstract implements private protected public readonly keyof infer is any " +
            "unknown never string number boolean symbol bigint override satisfies"
    )

    private val cKeywords = words(
        "auto break case const continue default do else enum extern for goto if inline register restrict return signed " +
            "sizeof static struct switch typedef union unsigned volatile while class namespace template typename public " +
            "private protected virtual override final new delete this using operator try catch throw constexpr noexcept " +
            "explicit friend mutable static_cast dynamic_cast reinterpret_cast const_cast decltype nullptr alignas alignof " +
            "thread_local export import module"
    )
    private val cTypes = words(
        "void char short int long float double bool _Bool size_t ssize_t int8_t int16_t int32_t int64_t uint8_t uint16_t " +
            "uint32_t uint64_t uintptr_t intptr_t ptrdiff_t wchar_t FILE string vector map set auto"
    )
    private val cConstants = words("true false NULL nullptr EOF")

    private val csKeywords = words(
        "abstract as base break case catch checked class const continue default delegate do else enum event explicit " +
            "extern finally fixed for foreach goto if implicit in interface internal is lock namespace new operator out " +
            "override params private protected public readonly ref return sealed sizeof stackalloc static struct switch this " +
            "throw try typeof unchecked unsafe using virtual volatile while var async await yield partial get set value " +
            "record init required where select from"
    )
    private val csTypes = words("bool byte char decimal double float int long object sbyte short string uint ulong ushort void dynamic")

    private val goKeywords = words(
        "break case chan const continue default defer else fallthrough for func go goto if import interface map package " +
            "range return select struct switch type var"
    )
    private val goTypes = words(
        "bool byte complex64 complex128 error float32 float64 int int8 int16 int32 int64 rune string uint uint8 uint16 " +
            "uint32 uint64 uintptr any"
    )
    private val goBuiltins = words("append cap close copy delete len make new panic print println recover")

    private val rustKeywords = words(
        "as async await break const continue crate dyn else enum extern fn for if impl in let loop match mod move mut pub " +
            "ref return self Self static struct super trait type unsafe use where while"
    )
    private val rustTypes = words(
        "i8 i16 i32 i64 i128 isize u8 u16 u32 u64 u128 usize f32 f64 bool char str String Vec Option Result Box Rc Arc " +
            "HashMap HashSet BTreeMap"
    )

    private val swiftKeywords = words(
        "associatedtype class deinit enum extension fileprivate func import init inout internal let open operator private " +
            "protocol public rethrows static struct subscript typealias var break case continue default defer do else " +
            "fallthrough for guard if in repeat return switch where while as catch is super self Self throw throws try " +
            "async await actor some any override final lazy weak unowned mutating"
    )

    private val dartKeywords = words(
        "abstract as assert async await break case catch class const continue covariant default deferred do dynamic else " +
            "enum export extends extension external factory final finally for Function get hide if implements import in " +
            "interface is late library mixin new on operator part required rethrow return set show static super switch sync " +
            "this throw try typedef var void while with yield"
    )

    private val phpKeywords = words(
        "abstract and array as break callable case catch class clone const continue declare default do echo else elseif " +
            "empty enddeclare endfor endforeach endif endswitch endwhile eval exit extends final finally fn for foreach " +
            "function global goto if implements include include_once instanceof insteadof interface isset list match " +
            "namespace new or print private protected public readonly require require_once return static switch throw trait " +
            "try unset use var while xor yield"
    )

    private val rubyKeywords = words(
        "BEGIN END alias and begin break case class def defined do else elsif end ensure for if in module next not or redo " +
            "rescue retry return super then undef unless until when while yield self"
    )
    private val rubyBuiltins = words("puts print require require_relative attr_accessor attr_reader attr_writer include extend raise lambda proc p")

    private val shKeywords = words(
        "if then else elif fi for while until do done case esac in function select time return exit break continue local " +
            "export readonly declare typeset unset set shift source alias unalias eval exec trap wait"
    )
    private val shBuiltins = words(
        "echo printf read cd pwd test ls cat grep sed awk chmod chown mkdir rm cp mv cut sort uniq tr head tail find xargs " +
            "curl wget tar su sudo pm am getprop setprop kill ps ln touch mount umount dd id date sleep"
    )
    private val shConstants = words("true false")

    private val batKeywords = words(
        "if else for in do goto call set echo exit setlocal endlocal shift pause cd md mkdir rd rmdir del copy move ren " +
            "type cls title start not exist defined errorlevel equ neq lss leq gtr geq off on"
    )

    private val psKeywords = words(
        "function if else elseif foreach for while do until switch return param begin process end try catch finally throw " +
            "break continue exit in class using filter workflow"
    )

    private val sqlKeywords = words(
        "add all alter and any as asc between by case check column constraint create cross database default delete desc " +
            "distinct drop else end exists foreign from full group having in index inner insert into is join key left like " +
            "limit not null on or order outer primary references right select set table then top union unique update values " +
            "view when where with begin commit rollback transaction trigger procedure function returns return declare if " +
            "while loop pragma offset fetch next rows only using natural replace truncate explain analyze vacuum"
    )
    private val sqlTypes = words(
        "int integer bigint smallint tinyint varchar char text date datetime timestamp boolean bool float double decimal " +
            "numeric blob real serial bit time year json uuid"
    )
    private val sqlBuiltins = words(
        "count sum avg min max coalesce ifnull isnull now length lower upper trim substr substring concat round abs cast"
    )

    private val groovyExtra = words("def task apply plugins dependencies repositories android implementation api compileOnly buildscript")

    // ------------------------------------------------------------------ language objects

    private val clikeBraces = endsWithAny("{", "(", "[")

    val PLAIN = Language("plain", "Plain text", null)

    val PYTHON = Language(
        "python", "Python",
        CodeLexer(
            CodeSpec(
                keywords = pyKeywords, constants = pyConstants, builtins = pyBuiltins,
                lineComments = listOf("#"), tripleQuotes = "\"'", stringPrefixes = true, decorators = true,
                declWords = mapOf("def" to K.FUNCTION, "class" to K.TYPE)
            )
        ),
        "#", { it.endsWith(":") || it.endsWith("(") || it.endsWith("[") || it.endsWith("{") }
    )

    val LUA = Language(
        "lua", "Lua",
        CodeLexer(
            CodeSpec(
                keywords = luaKeywords, constants = luaConstants, builtins = luaBuiltins,
                lineComments = listOf("--"), luaLong = true, declWords = mapOf("function" to K.FUNCTION)
            )
        ),
        "--", { t ->
            t.endsWith("then") || t.endsWith("do") || t.endsWith("else") || t.endsWith("repeat") || t.endsWith("{") ||
                t.endsWith("(") || Regex("function\\s*[\\w.:]*\\s*\\(.*\\)$").containsMatchIn(t)
        }
    )

    val JAVA = Language(
        "java", "Java",
        CodeLexer(
            CodeSpec(
                keywords = javaKeywords, types = javaTypes, constants = javaConstants,
                lineComments = listOf("//"), blockOpen = "/*", blockClose = "*/", tripleQuotes = "\"",
                decorators = true, typeHeuristic = true, dollarInIdent = true,
                declWords = mapOf("class" to K.TYPE, "interface" to K.TYPE, "enum" to K.TYPE, "record" to K.TYPE)
            )
        ),
        "//", clikeBraces
    )

    val KOTLIN = Language(
        "kotlin", "Kotlin",
        CodeLexer(
            CodeSpec(
                keywords = ktKeywords, types = ktTypes, constants = javaConstants,
                lineComments = listOf("//"), blockOpen = "/*", blockClose = "*/", tripleQuotes = "\"",
                decorators = true, typeHeuristic = true,
                declWords = mapOf("fun" to K.FUNCTION, "class" to K.TYPE, "interface" to K.TYPE, "object" to K.TYPE, "typealias" to K.TYPE)
            )
        ),
        "//", clikeBraces
    )

    val GROOVY = Language(
        "groovy", "Gradle / Groovy",
        CodeLexer(
            CodeSpec(
                keywords = javaKeywords + groovyExtra, types = javaTypes, constants = javaConstants,
                lineComments = listOf("//"), blockOpen = "/*", blockClose = "*/", tripleQuotes = "\"'",
                decorators = true, typeHeuristic = true, dollarInIdent = true,
                declWords = mapOf("class" to K.TYPE, "def" to K.FUNCTION)
            )
        ),
        "//", clikeBraces
    )

    private fun jsSpec(ts: Boolean) = CodeSpec(
        keywords = if (ts) jsKeywords + tsExtra else jsKeywords, constants = jsConstants, builtins = jsBuiltins,
        lineComments = listOf("//"), blockOpen = "/*", blockClose = "*/", quotes = "\"'", backtickMulti = true,
        decorators = ts, typeHeuristic = true, dollarInIdent = true,
        declWords = mapOf("function" to K.FUNCTION, "class" to K.TYPE, "interface" to K.TYPE, "enum" to K.TYPE, "type" to K.TYPE)
    )

    val JAVASCRIPT = Language("javascript", "JavaScript", CodeLexer(jsSpec(false)), "//", clikeBraces)
    val TYPESCRIPT = Language("typescript", "TypeScript", CodeLexer(jsSpec(true)), "//", clikeBraces)

    val C = Language(
        "c", "C",
        CodeLexer(
            CodeSpec(
                keywords = cKeywords, types = cTypes, constants = cConstants,
                lineComments = listOf("//"), blockOpen = "/*", blockClose = "*/", preproc = true,
                declWords = mapOf("struct" to K.TYPE, "enum" to K.TYPE, "union" to K.TYPE)
            )
        ),
        "//", clikeBraces
    )

    val CPP = Language(
        "cpp", "C++",
        CodeLexer(
            CodeSpec(
                keywords = cKeywords, types = cTypes, constants = cConstants,
                lineComments = listOf("//"), blockOpen = "/*", blockClose = "*/", preproc = true,
                declWords = mapOf("class" to K.TYPE, "struct" to K.TYPE, "enum" to K.TYPE, "union" to K.TYPE, "namespace" to K.TYPE, "typename" to K.TYPE)
            )
        ),
        "//", clikeBraces
    )

    val CSHARP = Language(
        "csharp", "C#",
        CodeLexer(
            CodeSpec(
                keywords = csKeywords, types = csTypes, constants = javaConstants,
                lineComments = listOf("//"), blockOpen = "/*", blockClose = "*/", tripleQuotes = "\"",
                preproc = true, typeHeuristic = true,
                declWords = mapOf("class" to K.TYPE, "struct" to K.TYPE, "interface" to K.TYPE, "enum" to K.TYPE, "namespace" to K.TYPE)
            )
        ),
        "//", clikeBraces
    )

    val GO = Language(
        "go", "Go",
        CodeLexer(
            CodeSpec(
                keywords = goKeywords, types = goTypes, builtins = goBuiltins, constants = words("true false nil iota"),
                lineComments = listOf("//"), blockOpen = "/*", blockClose = "*/", backtickMulti = true,
                typeHeuristic = true, declWords = mapOf("func" to K.FUNCTION, "type" to K.TYPE)
            )
        ),
        "//", clikeBraces
    )

    val RUST = Language(
        "rust", "Rust",
        CodeLexer(
            CodeSpec(
                keywords = rustKeywords, types = rustTypes, constants = words("true false"),
                lineComments = listOf("//"), blockOpen = "/*", blockClose = "*/", macroBang = true, typeHeuristic = true,
                declWords = mapOf("fn" to K.FUNCTION, "struct" to K.TYPE, "enum" to K.TYPE, "trait" to K.TYPE, "impl" to K.TYPE, "mod" to K.TYPE, "type" to K.TYPE)
            )
        ),
        "//", clikeBraces
    )

    val SWIFT = Language(
        "swift", "Swift",
        CodeLexer(
            CodeSpec(
                keywords = swiftKeywords, constants = words("true false nil"),
                lineComments = listOf("//"), blockOpen = "/*", blockClose = "*/", tripleQuotes = "\"",
                decorators = true, typeHeuristic = true,
                declWords = mapOf("func" to K.FUNCTION, "class" to K.TYPE, "struct" to K.TYPE, "enum" to K.TYPE, "protocol" to K.TYPE, "extension" to K.TYPE)
            )
        ),
        "//", clikeBraces
    )

    val DART = Language(
        "dart", "Dart",
        CodeLexer(
            CodeSpec(
                keywords = dartKeywords, types = words("int double num String bool List Map Set dynamic void Object Future Stream"),
                constants = javaConstants,
                lineComments = listOf("//"), blockOpen = "/*", blockClose = "*/", tripleQuotes = "\"'",
                decorators = true, typeHeuristic = true, dollarVars = true,
                declWords = mapOf("class" to K.TYPE, "enum" to K.TYPE, "mixin" to K.TYPE)
            )
        ),
        "//", clikeBraces
    )

    val PHP = Language(
        "php", "PHP",
        CodeLexer(
            CodeSpec(
                keywords = phpKeywords, constants = words("true false null TRUE FALSE NULL"),
                lineComments = listOf("//", "#"), blockOpen = "/*", blockClose = "*/", dollarVars = true, typeHeuristic = true,
                declWords = mapOf("function" to K.FUNCTION, "class" to K.TYPE, "interface" to K.TYPE, "trait" to K.TYPE)
            )
        ),
        "//", clikeBraces
    )

    val RUBY = Language(
        "ruby", "Ruby",
        CodeLexer(
            CodeSpec(
                keywords = rubyKeywords, constants = words("true false nil"), builtins = rubyBuiltins,
                lineComments = listOf("#"), atVars = true, typeHeuristic = true, hashNeedsBoundary = true,
                declWords = mapOf("def" to K.FUNCTION, "class" to K.TYPE, "module" to K.TYPE)
            )
        ),
        "#", { t ->
            Regex("^\\s*(def|class|module|if|unless|while|until|case|begin|else|elsif|when|ensure|rescue)\\b").containsMatchIn(t) ||
                t.endsWith(" do") || Regex("\\bdo\\s*\\|[^|]*\\|$").containsMatchIn(t)
        }
    )

    val SHELL = Language(
        "shell", "Shell script",
        CodeLexer(
            CodeSpec(
                keywords = shKeywords, builtins = shBuiltins, constants = shConstants,
                lineComments = listOf("#"), dollarVars = true, hashNeedsBoundary = true
            )
        ),
        "#", { it.endsWith("then") || it.endsWith("do") || it.endsWith("{") || it.endsWith("else") || it.endsWith("(") }
    )

    val BATCH = Language(
        "batch", "Batch script",
        CodeLexer(
            CodeSpec(
                keywords = batKeywords, lineComments = listOf("::"), caseInsensitive = true, remComment = true, quotes = "\""
            )
        ),
        "::", { it.endsWith("(") }
    )

    val POWERSHELL = Language(
        "powershell", "PowerShell",
        CodeLexer(
            CodeSpec(
                keywords = psKeywords, constants = words("true false null"),
                lineComments = listOf("#"), blockOpen = "<#", blockClose = "#>", dollarVars = true, caseInsensitive = true,
                hashNeedsBoundary = true, declWords = mapOf("function" to K.FUNCTION)
            )
        ),
        "#", clikeBraces
    )

    val SQL = Language(
        "sql", "SQL",
        CodeLexer(
            CodeSpec(
                keywords = sqlKeywords, types = sqlTypes, builtins = sqlBuiltins, constants = words("true false null"),
                lineComments = listOf("--"), blockOpen = "/*", blockClose = "*/", quotes = "\"'`", caseInsensitive = true
            )
        ),
        "--"
    )

    val JSON = Language("json", "JSON", JsonLexer(), null, endsWithAny("{", "["))
    val XML = Language("xml", "XML", MarkupLexer(), null)
    val HTML = Language("html", "HTML", MarkupLexer(), null)
    val CSS = Language("css", "CSS", CssLexer(), null, endsWithAny("{"))
    val YAML = Language("yaml", "YAML", KeyValueLexer("#", yaml = true, sections = false), "#", endsWithAny(":"))
    val TOML = Language("toml", "TOML", KeyValueLexer("#"), "#")
    val INI = Language("ini", "INI / config", KeyValueLexer("#;"), ";")
    val PROPERTIES = Language("properties", "Properties", KeyValueLexer("#!", sections = false, colonSeparator = true), "#")
    val MARKDOWN = Language("markdown", "Markdown", MarkdownLexer(), null)
    val SMALI = Language("smali", "Smali", SmaliLexer(), "#")
    val DIFF = Language("diff", "Diff / patch", DiffLexer(), null)
    val LOG = Language("log", "Log", LogLexer(), null)

    val all: List<Language> = listOf(
        PLAIN, PYTHON, LUA, JAVA, KOTLIN, GROOVY, JAVASCRIPT, TYPESCRIPT, C, CPP, CSHARP, GO, RUST, SWIFT, DART, PHP, RUBY,
        SHELL, BATCH, POWERSHELL, SQL, JSON, XML, HTML, CSS, YAML, TOML, INI, PROPERTIES, MARKDOWN, SMALI, DIFF, LOG
    )

    fun byId(id: String): Language = all.firstOrNull { it.id == id } ?: PLAIN

    private val byExt: Map<String, Language> = HashMap<String, Language>().apply {
        fun reg(l: Language, vararg exts: String) {
            for (e in exts) put(e, l)
        }
        reg(PYTHON, "py", "pyw", "pyi", "pyx", "gyp", "bzl", "star")
        reg(LUA, "lua", "luau", "rockspec")
        reg(JAVA, "java")
        reg(KOTLIN, "kt", "kts")
        reg(GROOVY, "gradle", "groovy", "gvy")
        reg(JAVASCRIPT, "js", "mjs", "cjs", "jsx", "gs")
        reg(TYPESCRIPT, "ts", "tsx", "mts", "cts")
        reg(C, "c", "h", "m")
        reg(CPP, "cpp", "cc", "cxx", "hpp", "hh", "hxx", "ino", "mm", "inl", "ipp", "tpp")
        reg(CSHARP, "cs", "csx")
        reg(GO, "go")
        reg(RUST, "rs")
        reg(SWIFT, "swift")
        reg(DART, "dart")
        reg(PHP, "php", "phtml", "php3", "php4", "php5", "inc")
        reg(RUBY, "rb", "rake", "gemspec", "ru")
        reg(SHELL, "sh", "bash", "zsh", "ksh", "mk", "mak", "cmake", "pl", "pm", "r", "rc", "profile", "bashrc", "zshrc", "service", "desktop")
        reg(BATCH, "bat", "cmd")
        reg(POWERSHELL, "ps1", "psm1", "psd1")
        reg(SQL, "sql", "ddl", "dml", "psql", "mysql")
        reg(JSON, "json", "jsonc", "json5", "map", "webmanifest", "geojson", "ipynb", "har", "lock")
        reg(XML, "xml", "xsd", "xsl", "xslt", "plist", "rss", "atom", "xaml", "resx", "csproj", "vcxproj", "wsdl", "kml", "gpx", "dtd", "iml", "pom", "manifest")
        reg(HTML, "html", "htm", "xhtml", "svg", "vue", "jsp", "asp", "aspx", "erb", "ejs", "hbs", "mustache", "tmpl")
        reg(CSS, "css", "scss", "sass", "less")
        reg(YAML, "yml", "yaml")
        reg(TOML, "toml")
        reg(INI, "ini", "cfg", "conf", "config", "cnf", "inf", "reg", "editorconfig", "gitconfig", "npmrc", "prefs")
        reg(PROPERTIES, "properties", "prop", "env", "gitignore", "gitattributes", "dockerignore", "list", "local")
        reg(MARKDOWN, "md", "markdown", "mdown", "mkd", "rst")
        reg(SMALI, "smali")
        reg(DIFF, "diff", "patch")
        reg(LOG, "log", "logcat")
    }

    private val byName: Map<String, Language> = mapOf(
        "makefile" to SHELL, "gnumakefile" to SHELL, "dockerfile" to SHELL, "cmakelists.txt" to SHELL,
        ".bashrc" to SHELL, ".bash_profile" to SHELL, ".zshrc" to SHELL, ".profile" to SHELL, "build.prop" to PROPERTIES,
        "gradle.properties" to PROPERTIES, "local.properties" to PROPERTIES, "proguard-rules.pro" to PROPERTIES,
        "androidmanifest.xml" to XML, "rakefile" to RUBY, "gemfile" to RUBY, "vagrantfile" to RUBY, "podfile" to RUBY,
        "jenkinsfile" to GROOVY, "build.gradle" to GROOVY, "settings.gradle" to GROOVY, ".gitignore" to PROPERTIES,
        "hosts" to PROPERTIES, "init.rc" to SHELL, "fstab" to PROPERTIES, "readme" to MARKDOWN
    )

    /** Language from the file name only (extension or well-known file name). Null when unknown or plain text. */
    fun byFileName(fileName: String): Language? {
        val lower = fileName.lowercase()
        byName[lower]?.let { return it }
        val dot = lower.lastIndexOf('.')
        if (dot >= 0 && dot < lower.length - 1) {
            byExt[lower.substring(dot + 1)]?.let { return it }
        } else if (dot < 0) {
            byExt[lower]?.let { if (lower in setOf("profile", "bashrc", "zshrc")) return it }
        }
        return null
    }

    /** Extensions that say "this is text, content decides" (never a reason to pick a language by name alone). */
    fun isGenericTextName(fileName: String): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return ext.isEmpty() || ext in setOf("txt", "text", "dat", "out", "tmp", "bak", "old", "orig", "new", "me", "1", "csv", "tsv", "lst", "ini2")
    }
}
