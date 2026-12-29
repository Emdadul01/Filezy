package com.filezy.app

import java.io.File

data class FileEntry(
    val path: String,
    val name: String,
    val isDir: Boolean,
    val size: Long,
    val modified: Long,
    val perms: String = "",
    val isUp: Boolean = false,
    val count: Int = -1
) {
    val file: File get() = File(path)

    // computed once (sorting and icon binding read these thousands of times)
    val nameExt: String = name.substringAfterLast('.', "").lowercase()

    /** What the file really is: the name's extension, or, when that says nothing, the type found in its first bytes. */
    val ext: String = if (isDir || isUp) nameExt else ContentSniffer.effectiveExt(path, nameExt, size, modified)
    val nameLower: String = name.lowercase()
}

fun File.toEntry(): FileEntry {
    val dir = isDirectory
    return FileEntry(
        absolutePath,
        name,
        dir,
        if (dir) 0L else length(),
        lastModified(),
        "",
        false,
        -1 // item count of folders is loaded lazily by the adapter (listing every folder here made refresh slow)
    )
}

object FileTypes {
    const val OTHER = 0
    const val ARCHIVE = 1
    const val IMAGE = 2
    const val VIDEO = 3
    const val AUDIO = 4
    const val APK = 5
    const val DOC = 6

    private val image = setOf("jpg", "jpeg", "png", "gif", "bmp", "webp", "heic", "heif")
    private val video = setOf("mp4", "mkv", "avi", "mov", "3gp", "webm", "flv", "wmv", "m4v")
    private val audio = setOf("mp3", "wav", "flac", "aac", "ogg", "m4a", "opus", "wma", "amr")
    private val doc = setOf(
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "rtf",
        "odt", "csv", "md", "json", "xml", "html", "log"
    )

    private val text = setOf(
        "txt", "log", "md", "json", "xml", "html", "htm", "csv", "ini", "conf", "cfg",
        "properties", "sh", "js", "css", "java", "kt", "kts", "py", "yml", "yaml", "srt", "vtt",
        "gradle", "c", "cpp", "h", "hpp", "php", "sql", "bat", "toml", "lrc", "lua", "ts", "tsx",
        "jsx", "rb", "go", "rs", "swift", "smali", "pl", "r", "ps1", "cs", "dart", "vue", "env",
        "gitignore", "prop", "rc", "list", "tsv", "tex", "svg", "cmake", "mk", "txt2", "text"
    )

    fun isText(e: FileEntry): Boolean = !e.isDir && e.ext in text

    fun knownExtensions(): Set<String> = image + video + audio + doc + text

    /** True if the first bytes of the file look like text (no NUL bytes, few control chars). */
    fun looksLikeText(f: File): Boolean {
        if (!f.isFile || !f.canRead() || f.length() > 2L * 1024 * 1024) return false
        return try {
            f.inputStream().use { ins ->
                val buf = ByteArray(4096)
                val n = ins.read(buf)
                if (n <= 0) {
                    true
                } else {
                    var bad = 0
                    for (i in 0 until n) {
                        val b = buf[i].toInt() and 0xFF
                        if (b == 0) return false
                        if (b < 9 || b in 14..31) bad++
                    }
                    bad * 100 / n < 5
                }
            }
        } catch (e: Exception) {
            false
        }
    }

    private val packed = setOf("zip", "7z", "rar", "tar", "gz", "bz2", "xz", "tgz", "tbz", "tbz2", "txz", "jar", "zipx")

    /** The category from a file name's extension alone (for lists where opening every file would be too slow). */
    fun ofExtension(x: String): Int = when {
        x == "apk" -> APK
        x in image -> IMAGE
        x in video -> VIDEO
        x in audio -> AUDIO
        x in doc -> DOC
        x in packed -> ARCHIVE
        else -> OTHER
    }

    fun of(e: FileEntry): Int {
        if (e.isDir) return OTHER
        val x = e.ext
        return when {
            x == "apk" -> APK
            x in image -> IMAGE
            x in video -> VIDEO
            x in audio -> AUDIO
            x in doc -> DOC
            Archives.detect(e) != null -> ARCHIVE
            else -> OTHER
        }
    }
}
