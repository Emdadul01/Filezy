package com.filezy.app

import java.io.File
import java.io.FileInputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream

/**
 * Finds out what a file really is from its first bytes, whatever its name says: a Minecraft .mcaddon / .mcpack / .mcworld
 * is a ZIP, a file without extension may be a PNG, level.dat is NBT. The answer is an extension ("zip", "png", "nbt", ...)
 * that the rest of the app already understands (icon, archive menu, viewers). Only names whose extension is not known are
 * looked at, and every answer is remembered (path + size + date), so a folder is read once.
 */
object ContentSniffer {

    private val cache = ConcurrentHashMap<String, String>()

    private val known: Set<String> by lazy {
        val s = HashSet<String>()
        s.addAll(
            listOf(
                "apk", "jar", "zip", "7z", "rar", "gz", "bz2", "xz", "tar", "tgz", "tbz", "tbz2", "txz", "cbz", "cbr",
                "xapk", "apks", "dex", "nbt", "mcstructure"
            )
        )
        s.addAll(FileTypes.knownExtensions())
        s
    }

    /** Other extensions that already say what a file is, so its bytes are not looked at. */
    private val namedByExtension: Set<String> = (
        "zipx wim deb rpm iso nrg mdf cue img odex vdex so obb mid midi ape mka ac3 dts aiff tif tiff ico raw dng cr2 nef " +
            "ts mpg mpeg mts m2ts vob rmvb ogv dot dotx xlsm ods pps ppsx odp xhtml mht mhtml epub mobi fb2 azw azw3 djvu " +
            "ttf otf woff woff2 ttc bak backup ab tib bkp rom nes smc sfc gba gbc gb n64 z64 nds 3ds sms gen mtz theme hwt ftz " +
            "db sqlite class bin dat"
        ).split(' ').toSet()

    private fun worthSniffing(ext: String): Boolean {
        if (ext.isEmpty()) return true
        if (ext in known) return false
        if (ext.all { it.isDigit() }) return false // .001 .002 ... parts of a split archive stay as they are
        return ext !in namedByExtension
    }

    /** [nameExt] when the name already says what it is (or nothing is recognised), otherwise the real type. */
    fun effectiveExt(path: String, nameExt: String, size: Long, modified: Long): String {
        if (size < 4L || !worthSniffing(nameExt)) return nameExt
        val key = "$path|$size|$modified"
        val hit = cache[key]
        if (hit != null) return if (hit.isEmpty()) nameExt else hit
        val f = File(path)
        val found = if (f.isFile && f.canRead()) sniff(f) else null
        if (cache.size > 20000) cache.clear()
        cache[key] = found ?: ""
        return found ?: nameExt
    }

    /** Looks at [f] right now (no cache). */
    fun sniff(f: File): String? {
        val b = ByteArray(300)
        val n = try {
            FileInputStream(f).use { it.read(b) }
        } catch (e: Exception) {
            return null
        }
        if (n < 4) return null

        fun at(i: Int): Int = if (i < n) b[i].toInt() and 0xFF else -1
        fun starts(vararg v: Int): Boolean {
            for (i in v.indices) if (at(i) != v[i]) return false
            return true
        }
        fun ascii(off: Int, s: String): Boolean {
            for (i in s.indices) if (at(off + i) != s[i].code) return false
            return true
        }

        return when {
            starts(0x50, 0x4B, 0x03, 0x04) || starts(0x50, 0x4B, 0x05, 0x06) -> "zip"
            starts(0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C) -> "7z"
            ascii(0, "Rar!") -> "rar"
            starts(0x1F, 0x8B) -> if (gzipIsNbt(f)) "nbt" else "gz"
            ascii(0, "BZh") -> "bz2"
            starts(0xFD, 0x37, 0x7A, 0x58, 0x5A, 0x00) -> "xz"
            ascii(257, "ustar") -> "tar"
            starts(0x89, 0x50, 0x4E, 0x47) -> "png"
            starts(0xFF, 0xD8, 0xFF) -> "jpg"
            ascii(0, "GIF8") -> "gif"
            ascii(0, "RIFF") && ascii(8, "WEBP") -> "webp"
            ascii(0, "RIFF") && ascii(8, "WAVE") -> "wav"
            ascii(0, "%PDF") -> "pdf"
            ascii(0, "SQLite format 3") -> "db"
            starts(0x7F, 0x45, 0x4C, 0x46) -> "so"
            ascii(0, "dex\n") -> "dex"
            ascii(0, "OggS") -> "ogg"
            ascii(0, "fLaC") -> "flac"
            ascii(0, "ID3") -> "mp3"
            starts(0x1A, 0x45, 0xDF, 0xA3) -> "mkv"
            ascii(4, "ftyp") -> when {
                ascii(8, "M4A ") -> "m4a"
                ascii(8, "heic") || ascii(8, "heix") || ascii(8, "mif1") || ascii(8, "avif") -> "heic"
                ascii(8, "qt  ") -> "mov"
                ascii(8, "3gp") -> "3gp"
                else -> "mp4"
            }
            isNbt(b, n, f.length()) -> "nbt"
            else -> null
        }
    }

    private fun le32(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or
            ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)

    private fun gzipIsNbt(f: File): Boolean = try {
        GZIPInputStream(FileInputStream(f)).use { g ->
            val h = ByteArray(3)
            g.read(h) == 3 && h[0].toInt() == 10 && h[1].toInt() == 0
        }
    } catch (e: Exception) {
        false
    }

    /** Bedrock level.dat (version + length + NBT), or raw NBT (Java servers.dat, .mcstructure ...). */
    private fun isNbt(b: ByteArray, n: Int, len: Long): Boolean {
        if (n >= 12) {
            val ver = le32(b, 0)
            val l = le32(b, 4)
            if (ver in 1..64 && l.toLong() == len - 8 && b[8].toInt() == 10) return true
        }
        if (b[0].toInt() != 10) return false
        val b1 = b[1].toInt() and 0xFF
        val b2 = b[2].toInt() and 0xFF
        for (nl in intArrayOf((b1 shl 8) or b2, b1 or (b2 shl 8))) {
            if (nl >= 64 || 3 + nl >= n) continue
            var ok = true
            for (i in 0 until nl) {
                val c = b[3 + i].toInt() and 0xFF
                if (c < 0x20 || c > 0x7E) ok = false
            }
            val t = b[3 + nl].toInt() and 0xFF
            if (ok && t in 0..12) return true
        }
        return false
    }
}
