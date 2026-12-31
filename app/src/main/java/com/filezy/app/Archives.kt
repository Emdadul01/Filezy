package com.filezy.app

import com.github.junrar.Archive
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.exception.ZipException
import net.lingala.zip4j.io.outputstream.ZipOutputStream
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.CompressionLevel
import net.lingala.zip4j.model.enums.CompressionMethod
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.apache.commons.compress.PasswordRequiredException
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.sevenz.SevenZMethod
import org.apache.commons.compress.archivers.sevenz.SevenZMethodConfiguration
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.apache.commons.compress.compressors.gzip.GzipParameters
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorOutputStream
import net.sf.sevenzipjbinding.ExtractOperationResult
import net.sf.sevenzipjbinding.IInArchive
import net.sf.sevenzipjbinding.ISequentialOutStream
import net.sf.sevenzipjbinding.SevenZip
import net.sf.sevenzipjbinding.impl.RandomAccessFileInStream
import org.tukaani.xz.LZMA2Options
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile

enum class ArchiveType(val label: String, val ext: String) {
    ZIP("ZIP", ".zip"),
    SEVENZ("7z", ".7z"),
    RAR("RAR", ".rar"),
    TAR("TAR", ".tar"),
    TAR_GZ("TAR.GZ", ".tar.gz"),
    TAR_BZ2("TAR.BZ2", ".tar.bz2"),
    TAR_XZ("TAR.XZ", ".tar.xz"),
    GZ("GZ", ".gz"),
    BZ2("BZ2", ".bz2"),
    XZ("XZ", ".xz")
}

class PasswordRequired : Exception("Password required")
class WrongPassword : Exception("Wrong password (or the archive is damaged)")
class UnsupportedArchive(msg: String) : Exception(msg)
class NameExists : Exception("Name already exists")

/** junrar cannot read RAR5; the 7-Zip engine is used for those. */
class Rar5Exception : Exception("RAR5")

class ArchiveItem(val name: String, val size: Long, val isDir: Boolean, val modified: Long = 0L)

object Archives {

    @Volatile
    var zipCharset: java.nio.charset.Charset = Charsets.UTF_8

    @Volatile
    var sevenZLzma2: Boolean = true

    private val knownSuffixes = listOf(
        ".tar.gz", ".tar.bz2", ".tar.xz", ".tgz", ".tbz2", ".tbz", ".txz", ".tar",
        ".zip", ".jar", ".apk", ".cbz", ".xapk", ".apks", ".7z", ".rar", ".cbr",
        ".gz", ".bz2", ".xz"
    )

    fun detect(name: String): ArchiveType? {
        val n = name.lowercase()
        return when {
            n.endsWith(".tar.gz") || n.endsWith(".tgz") -> ArchiveType.TAR_GZ
            n.endsWith(".tar.bz2") || n.endsWith(".tbz2") || n.endsWith(".tbz") -> ArchiveType.TAR_BZ2
            n.endsWith(".tar.xz") || n.endsWith(".txz") -> ArchiveType.TAR_XZ
            n.endsWith(".tar") -> ArchiveType.TAR
            n.endsWith(".zip") || n.endsWith(".jar") || n.endsWith(".apk") || n.endsWith(".cbz") ||
                n.endsWith(".xapk") || n.endsWith(".apks") -> ArchiveType.ZIP
            n.endsWith(".7z") -> ArchiveType.SEVENZ
            n.endsWith(".rar") || n.endsWith(".cbr") -> ArchiveType.RAR
            n.endsWith(".gz") -> ArchiveType.GZ
            n.endsWith(".bz2") -> ArchiveType.BZ2
            n.endsWith(".xz") -> ArchiveType.XZ
            else -> null
        }
    }

    /** By name, or by content when the name says nothing (.mcaddon, .mcpack, .mcworld ... are ZIP files). */
    fun detect(e: FileEntry): ArchiveType? {
        detect(e.name)?.let { return it }
        if (e.isDir || e.ext == e.nameExt) return null
        return detect("x." + e.ext)
    }

    fun folderNameFor(name: String): String {
        val lower = name.lowercase()
        for (s in knownSuffixes) {
            if (lower.endsWith(s) && name.length > s.length) return name.substring(0, name.length - s.length)
        }
        return name.substringBeforeLast('.', name)
    }

    // ------------------------------------------------------------------ helpers

    private class CountIn(ins: InputStream) : FilterInputStream(ins) {
        var count = 0L

        override fun read(): Int {
            val b = super.read()
            if (b >= 0) count++
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = super.read(b, off, len)
            if (n > 0) count += n
            return n
        }
    }

    private class Src(val file: File, val rel: String)

    private inline fun pump(ins: InputStream, os: OutputStream, job: Job, onBytes: (Int) -> Unit) {
        val buf = ByteArray(256 * 1024)
        while (true) {
            job.check()
            val n = ins.read(buf)
            if (n < 0) break
            os.write(buf, 0, n)
            onBytes(n)
        }
    }

    /**
     * The file for an entry name below [dest], or null when the name would leave [dest] ("../", absolute paths).
     * Checked on the name only: resolving the real path of every single entry cost a lot of file system calls on
     * archives with many files.
     */
    private fun safeChild(dest: File, name: String): File? {
        val clean = name.replace('\\', '/').trimStart('/')
        if (clean.isEmpty()) return null
        if (clean == ".." || clean.startsWith("../") || clean.endsWith("/..") || clean.contains("/../")) return null
        return File(dest, clean)
    }

    /** An existing file is replaced only once its new content is complete (failure, cancel, wrong password). */
    private fun writeEntry(out: File, write: (OutputStream) -> Unit) {
        if (out.isFile) SafeWrite.replace(out, sync = false, write = write) else FileOutputStream(out).use { write(it) }
    }

    private fun decompress(type: ArchiveType, raw: InputStream): InputStream = when (type) {
        ArchiveType.TAR_GZ, ArchiveType.GZ -> GzipCompressorInputStream(raw)
        ArchiveType.TAR_BZ2, ArchiveType.BZ2 -> BZip2CompressorInputStream(raw)
        ArchiveType.TAR_XZ, ArchiveType.XZ -> XZCompressorInputStream(raw)
        else -> raw
    }

    private fun isZipWrongPassword(e: ZipException): Boolean =
        e.type == ZipException.Type.WRONG_PASSWORD || (e.message ?: "").contains("password", ignoreCase = true)

    /** ZIP stores times in the MS-DOS format: date in the high 16 bits, time in the low 16 bits. */
    private fun dosToMillis(dos: Long): Long {
        if (dos <= 0L) return 0L
        val c = java.util.Calendar.getInstance()
        c.clear()
        c.set(
            ((dos shr 25) and 0x7f).toInt() + 1980,
            (((dos shr 21) and 0x0f).toInt() - 1).coerceIn(0, 11),
            ((dos shr 16) and 0x1f).toInt().coerceAtLeast(1),
            ((dos shr 11) and 0x1f).toInt(),
            ((dos shr 5) and 0x3f).toInt(),
            ((dos shl 1) and 0x3e).toInt()
        )
        return c.timeInMillis
    }

    private fun norm(name: String): String = name.replace('\\', '/').trim('/')

    /** Is this entry selected? [only] holds entry paths; a folder also selects everything below it. */
    private fun wanted(name: String, only: Set<String>?): Boolean {
        if (only == null) return true
        // the entry itself or any folder above it is selected (a hash lookup per level, not a scan of the whole selection)
        var n = norm(name)
        while (true) {
            if (only.contains(n)) return true
            val i = n.lastIndexOf('/')
            if (i < 0) return false
            n = n.substring(0, i)
        }
    }

    /** Removes the folder [strip] from the front of an entry name, so that selected items land directly in the target. */
    private fun stripName(name: String, strip: String): String {
        if (strip.isEmpty()) return name
        val n = name.replace('\\', '/').trimStart('/')
        return if (n.startsWith(strip)) n.substring(strip.length) else n
    }

    // ------------------------------------------------------------------ list

    fun list(file: File, type: ArchiveType, pw: String?): List<ArchiveItem> {
        try {
            return when (type) {
                ArchiveType.ZIP -> {
                    val zf = ZipFile(file)
                    zf.charset = zipCharset
                    zf.fileHeaders.map { ArchiveItem(it.fileName, it.uncompressedSize, it.isDirectory, dosToMillis(it.lastModifiedTime)) }
                }
                ArchiveType.SEVENZ -> open7z(file, pw).use { sz ->
                    sz.entries.map {
                        ArchiveItem(it.name, it.size, it.isDirectory, if (it.hasLastModifiedDate) it.lastModifiedDate.time else 0L)
                    }
                }
                ArchiveType.RAR -> try {
                    rarOpen(file, pw).use { ar ->
                        ar.fileHeaders.map {
                            ArchiveItem(it.fileName.replace('\\', '/'), it.fullUnpackSize, it.isDirectory)
                        }
                    }
                } catch (e: Rar5Exception) {
                    listJb(file, pw)
                }
                ArchiveType.TAR, ArchiveType.TAR_GZ, ArchiveType.TAR_BZ2, ArchiveType.TAR_XZ -> {
                    val res = ArrayList<ArchiveItem>()
                    val raw = BufferedInputStream(FileInputStream(file))
                    TarArchiveInputStream(decompress(type, raw)).use { tis ->
                        while (true) {
                            val e = tis.nextTarEntry ?: break
                            res.add(ArchiveItem(e.name, e.size, e.isDirectory, e.lastModifiedDate?.time ?: 0L))
                        }
                    }
                    res
                }
                ArchiveType.GZ, ArchiveType.BZ2, ArchiveType.XZ ->
                    listOf(ArchiveItem(folderNameFor(file.name), file.length(), false))
            }
        } catch (e: PasswordRequiredException) {
            throw PasswordRequired()
        }
    }

    // ------------------------------------------------------------------ password check (for the lock icon)

    /**
     * True when the files inside need a password. The file list of such an archive can usually still be read without it
     * (that is what "view contents" shows); formats that cannot hold a password (tar, gz ...) are never locked. Never throws.
     */
    fun isEncrypted(file: File, type: ArchiveType): Boolean = try {
        when (type) {
            ArchiveType.ZIP -> zipEncrypted(file)
            ArchiveType.SEVENZ -> sevenZEncrypted(file)
            ArchiveType.RAR -> rarEncrypted(file)
            else -> false
        }
    } catch (e: Throwable) {
        false
    }

    private fun u16(b: ByteArray, i: Int): Int = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8)

    private fun u32(b: ByteArray, i: Int): Long =
        (u16(b, i).toLong()) or (u16(b, i + 2).toLong() shl 16)

    /**
     * Reads only the end-of-central-directory record and the first file entry of the central directory
     * (bit 0 of its "general purpose flags" = encrypted), so it is fast even for a huge ZIP.
     */
    private fun zipEncrypted(file: File): Boolean {
        RandomAccessFile(file, "r").use { raf ->
            val size = raf.length()
            if (size < 22L) return false
            val n = minOf(size, 22L + 65535L).toInt()
            val tail = ByteArray(n)
            raf.seek(size - n)
            raf.readFully(tail)
            var i = n - 22
            while (i >= 0) {
                if (tail[i] == 0x50.toByte() && tail[i + 1] == 0x4B.toByte() && tail[i + 2] == 0x05.toByte() && tail[i + 3] == 0x06.toByte()) break
                i--
            }
            if (i < 0) return zip4jEncrypted(file)
            val total = u16(tail, i + 10)
            val cdOffset = u32(tail, i + 16)
            // ZIP64: the numbers are in another record, let zip4j find them
            if (total == 0xFFFF || cdOffset == 0xFFFFFFFFL || cdOffset >= size) return zip4jEncrypted(file)
            raf.seek(cdOffset)
            val head = ByteArray(46)
            var seen = 0
            while (seen < total && seen < 64) {
                raf.readFully(head)
                if (u32(head, 0) != 0x02014B50L) return false
                val flags = u16(head, 8)
                val nameLen = u16(head, 28)
                val extraLen = u16(head, 30)
                val commentLen = u16(head, 32)
                val name = ByteArray(nameLen)
                raf.readFully(name)
                raf.seek(raf.filePointer + extraLen + commentLen)
                seen++
                if (nameLen > 0 && name[nameLen - 1] == '/'.code.toByte()) continue // a folder entry says nothing
                return (flags and 1) != 0
            }
            return false
        }
    }

    private fun zip4jEncrypted(file: File): Boolean = try {
        ZipFile(file).isEncrypted
    } catch (e: Exception) {
        false
    }

    private fun sevenZEncrypted(file: File): Boolean {
        try {
            SevenZFile(file).use { sz ->
                for (e in sz.entries) {
                    if (e.isDirectory || !e.hasStream()) continue
                    val methods = e.contentMethods ?: continue
                    for (m in methods) if (m.method == SevenZMethod.AES256SHA256) return true
                    return false
                }
            }
            return false
        } catch (e: PasswordRequiredException) {
            return true // even the file list is encrypted
        }
    }

    private fun rarEncrypted(file: File): Boolean {
        try {
            rarOpen(file, null).use { ar ->
                for (h in ar.fileHeaders) {
                    if (h.isDirectory) continue
                    return h.isEncrypted
                }
            }
            return false
        } catch (e: PasswordRequired) {
            return true // header-encrypted RAR
        } catch (e: Rar5Exception) {
            return rar5Encrypted(file)
        }
    }

    private fun rar5Encrypted(file: File): Boolean {
        val raf = RandomAccessFile(file, "r")
        try {
            val ar = try {
                SevenZip.openInArchive(null, RandomAccessFileInStream(raf))
            } catch (e: Throwable) {
                val m = (e.message ?: "") + " " + (e.cause?.message ?: "")
                return m.contains("password", true) || m.contains("encrypt", true)
            }
            try {
                for (item in ar.simpleInterface.archiveItems) {
                    if (item.isFolder) continue
                    return item.isEncrypted
                }
                return false
            } finally {
                ar.close()
            }
        } finally {
            raf.close()
        }
    }

    // ------------------------------------------------------------------ edit (ZIP only)

    private fun openZip(file: File): ZipFile {
        val zf = ZipFile(file)
        zf.charset = zipCharset
        return zf
    }

    /**
     * Headers that belong to [path] (the entry itself and, for a folder, everything below it).
     * Only the "top" ones are returned: when a folder has its own entry, zip4j handles everything below it,
     * so those children are left out to avoid handling them twice.
     */
    private fun headersOf(zf: ZipFile, path: String): List<net.lingala.zip4j.model.FileHeader> {
        val hits = zf.fileHeaders.filter {
            val n = norm(it.fileName)
            n == path || n.startsWith("$path/")
        }
        val dirs = hits.filter { it.isDirectory }.map { norm(it.fileName) }
        return hits.filter { h ->
            val n = norm(h.fileName)
            dirs.none { d -> n != d && n.startsWith("$d/") }
        }
    }

    /** Renames a file or folder inside a ZIP. [path] is the entry path without a trailing slash. */
    fun zipRename(file: File, path: String, newName: String) {
        val zf = openZip(file)
        val parent = path.substringBeforeLast('/', "")
        val newPath = if (parent.isEmpty()) newName else "$parent/$newName"
        if (newPath == path) return
        val taken = zf.fileHeaders.map { norm(it.fileName) }
        if (taken.any { it == newPath || it.startsWith("$newPath/") }) throw NameExists()
        val map = LinkedHashMap<String, String>()
        for (h in headersOf(zf, path)) {
            val n = norm(h.fileName)
            val renamed = newPath + n.substring(path.length)
            map[h.fileName] = if (h.isDirectory) "$renamed/" else renamed
        }
        if (map.isEmpty()) throw IOException("Entry not found")
        zf.renameFiles(map)
    }

    /** Deletes files / folders from a ZIP. [paths] are entry paths without a trailing slash. */
    fun zipDelete(file: File, paths: Collection<String>) {
        val zf = openZip(file)
        val names = LinkedHashSet<String>()
        for (p in paths) for (h in headersOf(zf, p)) names.add(h.fileName)
        if (names.isEmpty()) return
        zf.removeFiles(names.toList())
    }

    /** Adds files / folders to a ZIP, inside the folder [prefix] ("" or "a/b/"). */
    fun zipAdd(file: File, sources: List<File>, prefix: String, pw: String?, job: Job) {
        val zf = openZip(file)
        val encrypted = zf.isEncrypted
        if (encrypted && pw.isNullOrEmpty()) throw PasswordRequired()
        // "cut" deletes the sources afterwards, so fail before adding anything if a folder cannot be listed
        collect(sources)
        for (src in sources) {
            job.check()
            job.report(src.name, 0, 0)
            val p = ZipParameters()
            p.compressionMethod = CompressionMethod.DEFLATE
            p.compressionLevel = CompressionLevel.NORMAL
            val root = prefix.trim('/')
            if (root.isNotEmpty()) p.rootFolderNameInZip = root
            if (encrypted && !pw.isNullOrEmpty()) {
                zf.setPassword(pw.toCharArray())
                p.isEncryptFiles = true
                p.encryptionMethod = EncryptionMethod.AES
                p.aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
            }
            if (src.isDirectory) zf.addFolder(src, p) else zf.addFile(src, p)
        }
    }

    // ------------------------------------------------------------------ extract

    /**
     * [only] = entry paths to extract (null = everything), [strip] = folder prefix removed from the extracted paths.
     */
    fun extract(
        file: File, type: ArchiveType, pw: String?, dest: File, job: Job,
        only: Set<String>? = null, strip: String = ""
    ) {
        dest.mkdirs()
        try {
            when (type) {
                ArchiveType.ZIP -> extractZip(file, pw, dest, job, only, strip)
                ArchiveType.SEVENZ -> extract7z(file, pw, dest, job, only, strip)
                ArchiveType.RAR -> try {
                    extractRar(file, pw, dest, job, only, strip)
                } catch (e: Rar5Exception) {
                    extractJb(file, pw, dest, job, only, strip)
                }
                ArchiveType.TAR, ArchiveType.TAR_GZ, ArchiveType.TAR_BZ2, ArchiveType.TAR_XZ ->
                    extractTar(file, type, dest, job, only, strip)
                ArchiveType.GZ, ArchiveType.BZ2, ArchiveType.XZ -> extractSingle(file, type, dest, job)
            }
        } catch (e: ZipException) {
            if (isZipWrongPassword(e)) throw WrongPassword() else throw e
        } catch (e: PasswordRequiredException) {
            throw PasswordRequired()
        }
    }

    private fun extractZip(file: File, pw: String?, dest: File, job: Job, only: Set<String>?, strip: String) {
        val zf = ZipFile(file)
        zf.charset = zipCharset
        if (zf.isEncrypted) {
            if (pw.isNullOrEmpty()) throw PasswordRequired()
            zf.setPassword(pw.toCharArray())
        }
        val headers = zf.fileHeaders.filter { wanted(it.fileName, only) }
        var total = 0L
        for (h in headers) if (!h.isDirectory) total += h.uncompressedSize
        var done = 0L
        for (h in headers) {
            job.check()
            val out = safeChild(dest, stripName(h.fileName, strip)) ?: continue
            if (h.isDirectory) {
                out.mkdirs()
                continue
            }
            out.parentFile?.mkdirs()
            zf.getInputStream(h).use { ins ->
                writeEntry(out) { os ->
                    pump(ins, os, job) { n ->
                        done += n
                        job.report(h.fileName, done, total)
                    }
                }
            }
        }
    }

    private fun open7z(file: File, pw: String?): SevenZFile = try {
        if (pw.isNullOrEmpty()) SevenZFile(file) else SevenZFile(file, pw.toCharArray())
    } catch (e: PasswordRequiredException) {
        throw PasswordRequired()
    } catch (e: IOException) {
        if (!pw.isNullOrEmpty()) throw WrongPassword() else throw e
    }

    private fun extract7z(file: File, pw: String?, dest: File, job: Job, only: Set<String>?, strip: String) {
        try {
            open7z(file, pw).use { sz ->
                var total = 0L
                for (e in sz.entries) if (!e.isDirectory && wanted(e.name, only)) total += e.size
                var done = 0L
                val buf = ByteArray(256 * 1024)
                while (true) {
                    job.check()
                    val cur: SevenZArchiveEntry = sz.nextEntry ?: break
                    if (!wanted(cur.name, only)) continue
                    val out = safeChild(dest, stripName(cur.name, strip)) ?: continue
                    if (cur.isDirectory) {
                        out.mkdirs()
                        continue
                    }
                    out.parentFile?.mkdirs()
                    writeEntry(out) { os ->
                        while (true) {
                            job.check()
                            val n = sz.read(buf)
                            if (n < 0) break
                            os.write(buf, 0, n)
                            done += n
                            job.report(cur.name, done, total)
                        }
                    }
                }
            }
        } catch (e: PasswordRequiredException) {
            throw PasswordRequired()
        } catch (e: CancelledException) {
            throw e
        } catch (e: PasswordRequired) {
            throw e
        } catch (e: WrongPassword) {
            throw e
        } catch (e: IOException) {
            val msg = e.message ?: ""
            if (!pw.isNullOrEmpty() && !msg.contains("space", true) && !msg.contains("denied", true)) {
                throw WrongPassword()
            }
            throw e
        }
    }

    private fun rarOpen(file: File, pw: String?): Archive = try {
        Archive(file, pw)
    } catch (e: Exception) {
        val n = e.javaClass.simpleName
        when {
            n.contains("V5") -> throw Rar5Exception()
            n.contains("Encrypted") -> throw if (pw.isNullOrEmpty()) PasswordRequired() else WrongPassword()
            else -> throw e
        }
    }

    private fun extractRar(file: File, pw: String?, dest: File, job: Job, only: Set<String>?, strip: String) {
        try {
            rarOpen(file, pw).use { ar ->
                val headers = ar.fileHeaders.filter { wanted(it.fileName, only) }
                var total = 0L
                for (h in headers) if (!h.isDirectory) total += h.fullUnpackSize
                var done = 0L
                for (h in headers) {
                    job.check()
                    val name = h.fileName.replace('\\', '/')
                    val out = safeChild(dest, stripName(name, strip)) ?: continue
                    if (h.isDirectory) {
                        out.mkdirs()
                        continue
                    }
                    if (h.isEncrypted && pw.isNullOrEmpty()) throw PasswordRequired()
                    out.parentFile?.mkdirs()
                    writeEntry(out) { os -> ar.extractFile(h, os) }
                    done += h.fullUnpackSize
                    job.report(name, done, total)
                }
            }
        } catch (e: CancelledException) {
            throw e
        } catch (e: PasswordRequired) {
            throw e
        } catch (e: WrongPassword) {
            throw e
        } catch (e: UnsupportedArchive) {
            throw e
        } catch (e: Rar5Exception) {
            throw e
        } catch (e: Exception) {
            val n = e.javaClass.simpleName
            if (n.contains("Crc", true) && !pw.isNullOrEmpty()) throw WrongPassword()
            throw e
        }
    }

    // ---- RAR5 (and anything else 7-Zip can read) through 7-Zip-JBinding

    private fun findCancel(t: Throwable): CancelledException? {
        var c: Throwable? = t
        var depth = 0
        while (c != null && depth < 10) {
            if (c is CancelledException) return c
            c = c.cause
            depth++
        }
        return null
    }

    private fun openJb(file: File, pw: String?, raf: RandomAccessFile): IInArchive = try {
        if (pw.isNullOrEmpty()) {
            SevenZip.openInArchive(null, RandomAccessFileInStream(raf))
        } else {
            SevenZip.openInArchive(null, RandomAccessFileInStream(raf), pw)
        }
    } catch (e: Throwable) {
        throw UnsupportedArchive("Cannot open this RAR5 archive: " + (e.message ?: e.javaClass.simpleName))
    }

    private fun listJb(file: File, pw: String?): List<ArchiveItem> {
        val raf = RandomAccessFile(file, "r")
        try {
            val ar = openJb(file, pw, raf)
            try {
                return ar.simpleInterface.archiveItems.map {
                    ArchiveItem(it.path.replace('\\', '/'), it.size ?: 0L, it.isFolder)
                }
            } finally {
                ar.close()
            }
        } finally {
            raf.close()
        }
    }

    private fun extractJb(file: File, pw: String?, dest: File, job: Job, only: Set<String>?, strip: String) {
        val raf = RandomAccessFile(file, "r")
        try {
            val ar = openJb(file, pw, raf)
            try {
                val items = ar.simpleInterface.archiveItems.filter { wanted(it.path, only) }
                var total = 0L
                for (it in items) if (!it.isFolder) total += it.size ?: 0L
                var done = 0L
                for (item in items) {
                    job.check()
                    val name = item.path.replace('\\', '/')
                    val out = safeChild(dest, stripName(name, strip)) ?: continue
                    if (item.isFolder) {
                        out.mkdirs()
                        continue
                    }
                    if (item.isEncrypted && pw.isNullOrEmpty()) throw PasswordRequired()
                    out.parentFile?.mkdirs()
                    writeEntry(out) { os ->
                        val sink = ISequentialOutStream { data ->
                            job.check()
                            os.write(data)
                            done += data.size
                            job.report(name, done, total)
                            data.size
                        }
                        val res = try {
                            if (pw.isNullOrEmpty()) item.extractSlow(sink) else item.extractSlow(sink, pw)
                        } catch (e: Throwable) {
                            val c = findCancel(e)
                            if (c != null) throw c
                            throw e
                        }
                        if (res != ExtractOperationResult.OK) {
                            if (!pw.isNullOrEmpty() || res == ExtractOperationResult.WRONG_PASSWORD) throw WrongPassword()
                            throw UnsupportedArchive("Extraction error: $res")
                        }
                    }
                }
            } finally {
                ar.close()
            }
        } finally {
            raf.close()
        }
    }

    private fun extractTar(file: File, type: ArchiveType, dest: File, job: Job, only: Set<String>?, strip: String) {
        val len = file.length()
        val raw = CountIn(BufferedInputStream(FileInputStream(file)))
        TarArchiveInputStream(decompress(type, raw)).use { tis ->
            while (true) {
                job.check()
                val e: TarArchiveEntry = tis.nextTarEntry ?: break
                if (e.isSymbolicLink || e.isLink) continue
                if (!wanted(e.name, only)) continue
                val out = safeChild(dest, stripName(e.name, strip)) ?: continue
                if (e.isDirectory) {
                    out.mkdirs()
                    continue
                }
                out.parentFile?.mkdirs()
                writeEntry(out) { os ->
                    pump(tis, os, job) { job.report(e.name, raw.count, len) }
                }
            }
        }
    }

    private fun extractSingle(file: File, type: ArchiveType, dest: File, job: Job) {
        val len = file.length()
        val raw = CountIn(BufferedInputStream(FileInputStream(file)))
        val outName = folderNameFor(file.name).ifEmpty { file.name + ".out" }
        val out = safeChild(dest, outName) ?: throw IOException("Invalid name")
        decompress(type, raw).use { ins ->
            writeEntry(out) { os ->
                pump(ins, os, job) { job.report(outName, raw.count, len) }
            }
        }
    }

    // ------------------------------------------------------------------ compress

    private fun collect(roots: List<File>): List<Src> {
        val out = ArrayList<Src>()
        fun add(f: File, rel: String) {
            out.add(Src(f, rel))
            if (f.isDirectory && !FileOps.isLink(f)) {
                // an unreadable folder must not look empty: "delete sources" would remove what was never archived
                val kids = f.listFiles() ?: throw IOException("Cannot read folder: " + f.path)
                kids.sortedBy { it.name }.forEach { add(it, rel + "/" + it.name) }
            }
        }
        roots.forEach { add(it, it.name) }
        return out
    }

    /**
     * Writes name.ext.001, name.ext.002, ... each at most [size] bytes, while the archive is being created.
     * Same volume format as 7-Zip / ZArchiver.
     */
    private class VolumeOutputStream(private val base: File, private val size: Long) : OutputStream() {
        val parts = ArrayList<File>()
        private var cur: OutputStream? = null
        private var written = 0L

        private fun next() {
            cur?.close()
            if (parts.size >= 999) throw IllegalArgumentException("split_too_many")
            val f = File(base.parentFile, base.name + "." + "%03d".format(parts.size + 1))
            parts.add(f)
            cur = BufferedOutputStream(FileOutputStream(f), 128 * 1024)
            written = 0L
        }

        override fun write(b: Int) {
            write(byteArrayOf(b.toByte()), 0, 1)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            var o = off
            var left = len
            while (left > 0) {
                if (cur == null || written >= size) next()
                val n = minOf(left.toLong(), size - written).toInt()
                cur!!.write(b, o, n)
                written += n
                o += n
                left -= n
            }
        }

        override fun flush() {
            cur?.flush()
        }

        override fun close() {
            if (cur == null) next() // empty archive still gets a first volume
            cur?.close()
            cur = null
        }
    }

    /**
     * level: 0 = no compression, 1 = fastest, 2 = fast, 3 = normal, 4 = maximum, 5 = ultra.
     * encryption (ZIP with password only): 0 = ZipCrypto, 1 = AES-128, 2 = AES-256.
     *
     * AES-192 used to be option 2 here. It is not part of WinZip's actual AE-1/AE-2 spec (which only ever
     * defines 128-bit and 256-bit AES keys for .zip) — zip4j's AesKeyStrength enum happens to let you ask
     * for it anyway, but nothing downstream, including this same app's own extraction/recovery path reading
     * the file back, agrees on what a "192-bit AE entry" actually is, which is what surfaced as the
     * "invalid key strength" failure when compressing with it selected. Dropped rather than fixed, since
     * there is no spec-compliant behavior to fix it *to*. encryption==3 is kept mapping to AES-256 below
     * (not an error) purely so an old saved preference of 3 (AES-256 before this change) still means
     * AES-256 after it, same as a stray 2 (the old AES-192) now safely falling through to AES-256 too.
     * volumeSize > 0 splits the result into volumes of that many bytes (out.name + ".001", ".002", ...).
     */
    fun compress(
        sources: List<File>, out: File, type: ArchiveType, level: Int, pw: String?, job: Job,
        volumeSize: Long = 0L, encryption: Int = 3
    ) {
        val items = collect(sources)
        var total = 0L
        for (s in items) if (!s.file.isDirectory) total += s.file.length()
        val vol = if (volumeSize > 0 && type != ArchiveType.SEVENZ) VolumeOutputStream(out, volumeSize) else null
        try {
            when (type) {
                ArchiveType.ZIP -> compressZip(items, vol ?: FileOutputStream(out), level, pw, encryption, total, job)
                ArchiveType.SEVENZ -> {
                    // 7z needs a seekable file, so it is written first and then cut into volumes
                    compress7z(items, out, level, total, job)
                    if (volumeSize > 0) {
                        Splitter.split(out, volumeSize, job)
                        out.delete()
                    }
                }
                ArchiveType.TAR, ArchiveType.TAR_GZ, ArchiveType.TAR_BZ2, ArchiveType.TAR_XZ ->
                    compressTar(items, vol ?: FileOutputStream(out), type, level, total, job)
                else -> throw UnsupportedArchive("Creating ${type.label} archives is not supported")
            }
        } catch (e: Throwable) {
            out.delete()
            vol?.parts?.forEach { it.delete() }
            throw e
        }
    }

    private fun compressZip(
        items: List<Src>, os: OutputStream, level: Int, pw: String?, encryption: Int, total: Long, job: Job
    ) {
        val zos = if (pw.isNullOrEmpty()) ZipOutputStream(os) else ZipOutputStream(os, pw.toCharArray())
        var done = 0L
        zos.use {
            for (s in items) {
                job.check()
                val isDir = s.file.isDirectory
                val p = ZipParameters()
                p.fileNameInZip = if (isDir) s.rel + "/" else s.rel
                p.compressionMethod = if (level == 0) CompressionMethod.STORE else CompressionMethod.DEFLATE
                p.compressionLevel = when (level) {
                    1 -> CompressionLevel.FASTEST
                    2 -> CompressionLevel.FAST
                    3 -> CompressionLevel.NORMAL
                    4 -> CompressionLevel.MAXIMUM
                    else -> CompressionLevel.ULTRA
                }
                p.lastModifiedFileTime = s.file.lastModified()
                if (!isDir) p.entrySize = s.file.length()
                if (!isDir && !pw.isNullOrEmpty()) {
                    p.isEncryptFiles = true
                    if (encryption == 0) {
                        p.encryptionMethod = EncryptionMethod.ZIP_STANDARD
                    } else {
                        p.encryptionMethod = EncryptionMethod.AES
                        p.aesKeyStrength = when (encryption) {
                            1 -> AesKeyStrength.KEY_STRENGTH_128
                            else -> AesKeyStrength.KEY_STRENGTH_256 // covers 2 (AES-256) and any stray old value
                        }
                    }
                }
                zos.putNextEntry(p)
                if (!isDir) {
                    FileInputStream(s.file).use { ins ->
                        pump(ins, zos, job) { n ->
                            done += n
                            job.report(s.rel, done, total)
                        }
                    }
                }
                zos.closeEntry()
            }
        }
    }

    /** LZMA2 preset for a level; capped at 7 because higher presets need hundreds of MB of RAM. */
    private fun lzmaPreset(level: Int): Int = when (level) {
        0, 1 -> 1
        2 -> 3
        3 -> 5
        4 -> 6
        else -> 7
    }

    private fun compress7z(items: List<Src>, out: File, level: Int, total: Long, job: Job) {
        var done = 0L
        val buf = ByteArray(256 * 1024)
        SevenZOutputFile(out).use { so ->
            if (level == 0) {
                so.setContentCompression(SevenZMethod.COPY)
            } else {
                if (sevenZLzma2) {
                    so.setContentMethods(
                        listOf(SevenZMethodConfiguration(SevenZMethod.LZMA2, LZMA2Options(lzmaPreset(level))))
                    )
                } else {
                    so.setContentMethods(listOf(SevenZMethodConfiguration(SevenZMethod.LZMA)))
                }
            }
            for (s in items) {
                job.check()
                val entry = so.createArchiveEntry(s.file, s.rel)
                so.putArchiveEntry(entry)
                if (!s.file.isDirectory) {
                    FileInputStream(s.file).use { ins ->
                        while (true) {
                            job.check()
                            val n = ins.read(buf)
                            if (n < 0) break
                            so.write(buf, 0, n)
                            done += n
                            job.report(s.rel, done, total)
                        }
                    }
                }
                so.closeArchiveEntry()
            }
            so.finish()
        }
    }

    private fun compressTar(items: List<Src>, os: OutputStream, type: ArchiveType, level: Int, total: Long, job: Job) {
        val bos = BufferedOutputStream(os)
        val wrapped: OutputStream = when (type) {
            ArchiveType.TAR_GZ -> {
                val gp = GzipParameters()
                gp.compressionLevel = when (level) {
                    0 -> 0
                    1 -> 1
                    2 -> 3
                    3 -> 6
                    4 -> 8
                    else -> 9
                }
                GzipCompressorOutputStream(bos, gp)
            }
            ArchiveType.TAR_BZ2 -> BZip2CompressorOutputStream(bos)
            ArchiveType.TAR_XZ -> XZCompressorOutputStream(bos, lzmaPreset(level))
            else -> bos
        }
        var done = 0L
        TarArchiveOutputStream(wrapped).use { to ->
            to.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
            to.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX)
            for (s in items) {
                job.check()
                val entry = TarArchiveEntry(s.file, s.rel)
                to.putArchiveEntry(entry)
                if (!s.file.isDirectory) {
                    FileInputStream(s.file).use { ins ->
                        pump(ins, to, job) { n ->
                            done += n
                            job.report(s.rel, done, total)
                        }
                    }
                }
                to.closeArchiveEntry()
            }
            to.finish()
        }
    }
}
