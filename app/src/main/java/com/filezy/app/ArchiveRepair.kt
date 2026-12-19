package com.filezy.app

import com.github.junrar.Archive
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.GregorianCalendar
import java.util.zip.CRC32
import java.util.zip.DataFormatException
import java.util.zip.Inflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** What a recovery did: files that came out whole, files that are cut short or damaged, and files that could not be read. */
class RecoveryReport(
    val whole: Int,
    val damaged: Int,
    val skipped: Int,
    val bytes: Long,
    val output: File,
    val damagedNames: List<String>,
    val note: String
)

/**
 * Damaged archives: "extract what can be read" for every format, and "repair" for ZIP (a new, valid ZIP with everything that
 * could be recovered). A ZIP is read entry by entry from the local headers, so it works even when the end of the file
 * (the central directory) is lost, for example after an interrupted download. The original file is never changed.
 */
object ArchiveRepair {

    private const val SIG_LOCAL = 0x04034b50L
    private const val SIG_CENTRAL = 0x02014b50L
    private const val SIG_END = 0x06054b50L
    private const val SIG_DESC = 0x08074b50L

    // ------------------------------------------------------------------ entry points

    /** Writes every readable file into [dest]. Files that are cut short are kept as far as they could be read. */
    fun extractReadable(src: File, type: ArchiveType, dest: File, job: Job): RecoveryReport {
        dest.mkdirs()
        val tally = Tally()
        when (type) {
            ArchiveType.ZIP -> scanZip(src, job, DiskSink(dest, tally))
            ArchiveType.TAR, ArchiveType.TAR_GZ, ArchiveType.TAR_BZ2, ArchiveType.TAR_XZ -> extractTar(src, type, dest, job, tally)
            ArchiveType.GZ, ArchiveType.BZ2, ArchiveType.XZ -> extractSingle(src, type, dest, job, tally)
            ArchiveType.SEVENZ -> extract7z(src, dest, job, tally)
            ArchiveType.RAR -> extractRar(src, dest, job, tally)
        }
        return tally.report(dest)
    }

    /** ZIP only: [out] becomes a clean ZIP with every recovered file. [keepDamaged] also keeps files that are cut short. */
    fun repairZip(src: File, out: File, keepDamaged: Boolean, job: Job): RecoveryReport {
        val tally = Tally()
        val tmp = File(out.parentFile, out.name + ".filezy-part")
        try {
            ZipOutputStream(FileOutputStream(out).buffered(256 * 1024)).use { zos ->
                zos.setLevel(6)
                scanZip(src, job, ZipSink(zos, tmp, keepDamaged, tally))
            }
        } catch (t: Throwable) {
            out.delete()
            throw t
        } finally {
            tmp.delete()
        }
        if (tally.whole + tally.damaged == 0) {
            out.delete()
            throw IOException("Nothing could be recovered from this file")
        }
        return tally.report(out)
    }

    // ------------------------------------------------------------------ bookkeeping

    private class Tally {
        var whole = 0
        var damaged = 0
        var skipped = 0
        var bytes = 0L
        val names = ArrayList<String>()
        var note = ""

        fun bad(name: String) {
            damaged++
            if (names.size < 30) names.add(name)
        }

        fun report(out: File) = RecoveryReport(whole, damaged, skipped, bytes, out, names, note)
    }

    private class ZEntry(val name: String, val dir: Boolean, val time: Long)

    /** Receives what the ZIP scanner finds. */
    private interface Sink {
        /** Where the data of this file goes; null = skip the file. */
        fun begin(e: ZEntry): OutputStream?

        /** state: 0 whole, 1 cut short or CRC mismatch, 2 nothing readable. */
        fun end(e: ZEntry, state: Int, bytes: Long)

        fun skipped(e: ZEntry, why: String)
    }

    private fun safeChild(dest: File, name: String): File? {
        val clean = name.replace('\\', '/').trimStart('/')
        if (clean.isEmpty()) return null
        if (clean == ".." || clean.startsWith("../") || clean.endsWith("/..") || clean.contains("/../")) return null
        return File(dest, clean)
    }

    // ------------------------------------------------------------------ ZIP: read the local headers one by one

    private fun le16(b: ByteArray, o: Int): Int = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)

    private fun le32(b: ByteArray, o: Int): Long =
        (le16(b, o).toLong()) or (le16(b, o + 2).toLong() shl 16)

    private fun dosTime(date: Int, time: Int): Long = try {
        val y = ((date shr 9) and 0x7F) + 1980
        val mo = ((date shr 5) and 0x0F).coerceIn(1, 12)
        val d = (date and 0x1F).coerceIn(1, 31)
        val h = ((time shr 11) and 0x1F).coerceIn(0, 23)
        val mi = ((time shr 5) and 0x3F).coerceIn(0, 59)
        val s = ((time and 0x1F) * 2).coerceIn(0, 59)
        GregorianCalendar(y, mo - 1, d, h, mi, s).timeInMillis
    } catch (e: Exception) {
        System.currentTimeMillis()
    }

    /** Position of the next "PK 03 04" at or after [from], or -1. */
    private fun nextLocal(r: RandomAccessFile, from: Long, len: Long): Long {
        val buf = ByteArray(256 * 1024)
        var pos = from
        while (pos + 4 <= len) {
            r.seek(pos)
            val n = r.read(buf, 0, minOf(buf.size.toLong(), len - pos).toInt())
            if (n < 4) return -1
            for (i in 0..n - 4) {
                if (buf[i] == 0x50.toByte() && buf[i + 1] == 0x4B.toByte() && buf[i + 2] == 0x03.toByte() && buf[i + 3] == 0x04.toByte()) {
                    return pos + i
                }
            }
            pos += (n - 3).toLong()
        }
        return -1
    }

    private fun sigAt(r: RandomAccessFile, pos: Long, len: Long): Boolean {
        if (pos < 0 || pos + 4 > len) return false
        val b = ByteArray(4)
        r.seek(pos)
        r.readFully(b)
        if (b[0] != 0x50.toByte() || b[1] != 0x4B.toByte()) return false
        val x = b[2].toInt()
        val y = b[3].toInt()
        return (x == 3 && y == 4) || (x == 1 && y == 2) || (x == 5 && y == 6)
    }

    private fun scanZip(src: File, job: Job, sink: Sink) {
        RandomAccessFile(src, "r").use { r ->
            val len = r.length()
            var pos = 0L
            val hdr = ByteArray(30)
            var firstProblemNoted = false
            while (pos + 30 <= len) {
                job.check()
                job.report(src.name, pos, len)
                r.seek(pos)
                r.readFully(hdr)
                val sig = le32(hdr, 0)
                if (sig == SIG_CENTRAL || sig == SIG_END) break
                if (sig != SIG_LOCAL) {
                    if (!firstProblemNoted) firstProblemNoted = true
                    val n = nextLocal(r, pos + 1, len)
                    if (n < 0) break
                    pos = n
                    continue
                }
                val flags = le16(hdr, 6)
                val method = le16(hdr, 8)
                val time = le16(hdr, 10)
                val date = le16(hdr, 12)
                val crcHdr = le32(hdr, 14)
                val csize = le32(hdr, 18)
                val nlen = le16(hdr, 26)
                val elen = le16(hdr, 28)
                if (pos + 30 + nlen + elen > len) break
                val nameBytes = ByteArray(nlen)
                r.readFully(nameBytes)
                val name = if (flags and 0x800 != 0) String(nameBytes, Charsets.UTF_8) else String(nameBytes, Archives.zipCharset)
                val dataStart = pos + 30 + nlen + elen
                val hasDesc = flags and 8 != 0
                val sizeKnown = !hasDesc && csize in 1L..0xFFFFFFFEL
                val entry = ZEntry(name, name.endsWith("/"), dosTime(date, time))

                if (entry.dir) {
                    sink.begin(entry)
                    sink.end(entry, 0, 0)
                    pos = dataStart
                    continue
                }
                if (flags and 1 != 0 || (method != 0 && method != 8) || (method == 0 && hasDesc && csize == 0L)) {
                    sink.skipped(entry, if (flags and 1 != 0) "encrypted" else "method $method")
                    var n = if (sizeKnown) dataStart + csize else -1L
                    if (n < 0 || !sigAt(r, n, len)) n = nextLocal(r, dataStart, len)
                    if (n < 0) break
                    pos = n
                    continue
                }

                val os = sink.begin(entry)
                val crc = CRC32()
                var outBytes = 0L
                var complete = false
                var consumed = 0L
                var failed = false
                if (method == 0) {
                    val want = csize
                    val have = minOf(want, len - dataStart)
                    r.seek(dataStart)
                    val buf = ByteArray(64 * 1024)
                    var left = have
                    while (left > 0) {
                        val n = r.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                        if (n <= 0) break
                        crc.update(buf, 0, n)
                        os?.write(buf, 0, n)
                        outBytes += n
                        left -= n
                    }
                    consumed = have
                    complete = have == want
                } else {
                    val inf = Inflater(true)
                    val inBuf = ByteArray(64 * 1024)
                    val outBuf = ByteArray(64 * 1024)
                    var rp = dataStart
                    try {
                        while (!inf.finished()) {
                            if (inf.needsInput()) {
                                r.seek(rp)
                                val n = r.read(inBuf, 0, minOf(inBuf.size.toLong(), len - rp).toInt().coerceAtLeast(0))
                                if (n <= 0) break
                                inf.setInput(inBuf, 0, n)
                                rp += n
                            }
                            val k = inf.inflate(outBuf)
                            if (k > 0) {
                                crc.update(outBuf, 0, k)
                                os?.write(outBuf, 0, k)
                                outBytes += k
                            } else if (inf.needsDictionary()) {
                                failed = true
                                break
                            }
                        }
                        complete = inf.finished()
                    } catch (e: DataFormatException) {
                        failed = true
                    }
                    consumed = if (complete) (rp - inf.remaining) - dataStart else rp - dataStart
                    inf.end()
                }

                // the stored CRC: in the header, or after the data when the writer used a data descriptor
                var expected = crcHdr
                var descLen = 0L
                if (hasDesc && complete) {
                    val dp = dataStart + consumed
                    if (dp + 12 <= len) {
                        val d = ByteArray(16)
                        r.seek(dp)
                        r.read(d, 0, minOf(16L, len - dp).toInt())
                        if (le32(d, 0) == SIG_DESC) {
                            expected = le32(d, 4)
                            descLen = 16
                        } else {
                            expected = le32(d, 0)
                            descLen = 12
                        }
                    }
                }
                val crcOk = complete && crc.value == expected
                val state = when {
                    crcOk -> 0
                    outBytes > 0 -> 1
                    complete -> 0              // an empty file
                    else -> 2
                }
                // a stream that stopped only because the last byte was missing, but the data matches: still whole
                sink.end(entry, if (failed && state == 0 && !crcOk) 1 else state, outBytes)

                var next = if (complete) dataStart + consumed + descLen else -1L
                if (sizeKnown && dataStart + csize <= len && sigAt(r, dataStart + csize, len)) next = dataStart + csize
                if (next < 0 || !sigAt(r, next, len)) next = nextLocal(r, if (next in dataStart until len) next else dataStart, len)
                if (next < 0) break
                pos = next
            }
        }
    }

    private class DiskSink(val dest: File, val tally: Tally) : Sink {
        private var current: FileOutputStream? = null

        override fun begin(e: ZEntry): OutputStream? {
            val out = safeChild(dest, e.name) ?: return null
            if (e.dir) {
                out.mkdirs()
                return null
            }
            return try {
                out.parentFile?.mkdirs()
                val os = FileOutputStream(out)
                current = os
                os
            } catch (ex: IOException) {
                null
            }
        }

        override fun end(e: ZEntry, state: Int, bytes: Long) {
            try {
                current?.close()
            } catch (ex: IOException) {
                // ignore
            }
            current = null
            if (e.dir) return
            val out = safeChild(dest, e.name)
            if (out == null) {
                tally.skipped++
                return
            }
            when (state) {
                0 -> {
                    tally.whole++
                    tally.bytes += bytes
                    out.setLastModified(e.time)
                }
                1 -> {
                    tally.bad(e.name)
                    tally.bytes += bytes
                }
                else -> {
                    tally.skipped++
                    out.delete()
                }
            }
        }

        override fun skipped(e: ZEntry, why: String) {
            tally.skipped++
            if (tally.note.isEmpty()) tally.note = why
        }
    }

    private class ZipSink(val zos: ZipOutputStream, val tmp: File, val keepDamaged: Boolean, val tally: Tally) : Sink {
        private val used = HashSet<String>()
        private var os: FileOutputStream? = null

        override fun begin(e: ZEntry): OutputStream? {
            if (e.dir) return null
            return try {
                val o = FileOutputStream(tmp)
                os = o
                o
            } catch (ex: IOException) {
                null
            }
        }

        override fun end(e: ZEntry, state: Int, bytes: Long) {
            try {
                os?.close()
            } catch (ex: IOException) {
                // ignore
            }
            os = null
            val name = e.name.replace('\\', '/').trimStart('/')
            if (name.isEmpty() || !used.add(name)) {
                if (!e.dir) tally.skipped++
                return
            }
            if (e.dir) {
                val ze = ZipEntry(name)
                ze.time = e.time
                zos.putNextEntry(ze)
                zos.closeEntry()
                return
            }
            if (state == 2 || (state == 1 && !keepDamaged)) {
                if (state == 1) tally.bad(e.name) else tally.skipped++
                return
            }
            val ze = ZipEntry(name)
            ze.time = e.time
            zos.putNextEntry(ze)
            FileInputStream(tmp).use { ins ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    zos.write(buf, 0, n)
                }
            }
            zos.closeEntry()
            tally.bytes += bytes
            if (state == 0) tally.whole++ else tally.bad(e.name)
        }

        override fun skipped(e: ZEntry, why: String) {
            tally.skipped++
            if (tally.note.isEmpty()) tally.note = why
        }
    }

    // ------------------------------------------------------------------ other formats

    private fun decompress(type: ArchiveType, raw: InputStream): InputStream = when (type) {
        ArchiveType.TAR_GZ, ArchiveType.GZ -> GzipCompressorInputStream(raw)
        ArchiveType.TAR_BZ2, ArchiveType.BZ2 -> BZip2CompressorInputStream(raw)
        ArchiveType.TAR_XZ, ArchiveType.XZ -> XZCompressorInputStream(raw)
        else -> raw
    }

    /** Copies until the end or until the data breaks. Returns bytes copied; [ok][0] tells whether it ended cleanly. */
    private fun copyTolerant(ins: InputStream, os: OutputStream, job: Job, name: String, ok: BooleanArray): Long {
        val buf = ByteArray(128 * 1024)
        var total = 0L
        try {
            while (true) {
                job.check()
                val n = ins.read(buf)
                if (n < 0) break
                os.write(buf, 0, n)
                total += n
                job.report(name, total, 0)
            }
            ok[0] = true
        } catch (e: CancelledException) {
            throw e
        } catch (e: Exception) {
            ok[0] = false
        }
        return total
    }

    private fun extractTar(src: File, type: ArchiveType, dest: File, job: Job, tally: Tally) {
        val raw = BufferedInputStream(FileInputStream(src), 128 * 1024)
        val ins = try {
            decompress(type, raw)
        } catch (e: IOException) {
            raw.close()
            throw IOException("The start of the archive is damaged, nothing can be read", e)
        }
        TarArchiveInputStream(ins).use { tis ->
            while (true) {
                job.check()
                var next: org.apache.commons.compress.archivers.tar.TarArchiveEntry? = null
                try {
                    next = tis.nextTarEntry
                } catch (e: IOException) {
                    tally.note = "The archive ends here: " + (e.message ?: "damaged data")
                }
                val ent = next ?: break
                val out = safeChild(dest, ent.name)
                if (out == null) {
                    tally.skipped++
                    continue
                }
                if (ent.isDirectory) {
                    out.mkdirs()
                    continue
                }
                if (!ent.isFile) {
                    tally.skipped++
                    continue
                }
                out.parentFile?.mkdirs()
                val ok = BooleanArray(1)
                val n = FileOutputStream(out).use { os -> copyTolerant(tis, os, job, ent.name, ok) }
                tally.bytes += n
                if (ok[0] && n == ent.size) {
                    tally.whole++
                    out.setLastModified(ent.modTime.time)
                } else {
                    tally.bad(ent.name)
                    if (n == 0L) out.delete()
                    // the stream is broken from here on
                    if (!ok[0]) {
                        tally.note = "The archive ends here"
                        break
                    }
                }
            }
        }
    }

    private fun extractSingle(src: File, type: ArchiveType, dest: File, job: Job, tally: Tally) {
        val base = src.name.substringBeforeLast('.', src.name).ifEmpty { "recovered" }
        val out = File(dest, base)
        val raw = BufferedInputStream(FileInputStream(src), 128 * 1024)
        val ins = try {
            decompress(type, raw)
        } catch (e: IOException) {
            raw.close()
            throw IOException("The start of the file is damaged, nothing can be read", e)
        }
        val ok = BooleanArray(1)
        val n = ins.use { i -> FileOutputStream(out).use { os -> copyTolerant(i, os, job, base, ok) } }
        tally.bytes += n
        if (n == 0L) {
            out.delete()
            tally.skipped++
        } else if (ok[0]) {
            tally.whole++
        } else {
            tally.bad(base)
        }
    }

    private fun extract7z(src: File, dest: File, job: Job, tally: Tally) {
        val sz = try {
            SevenZFile(src)
        } catch (e: Exception) {
            throw IOException("The 7z header is damaged or the file is encrypted, nothing can be read", e)
        }
        sz.use {
            val buf = ByteArray(256 * 1024)
            var failedInRow = 0
            while (true) {
                job.check()
                var nextEntry: org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry? = null
                try {
                    nextEntry = sz.nextEntry
                } catch (e: IOException) {
                    tally.note = "The archive ends here: " + (e.message ?: "damaged data")
                }
                val cur = nextEntry ?: break
                val out = safeChild(dest, cur.name)
                if (out == null) {
                    tally.skipped++
                    continue
                }
                if (cur.isDirectory) {
                    out.mkdirs()
                    continue
                }
                out.parentFile?.mkdirs()
                var total = 0L
                var clean = true
                try {
                    FileOutputStream(out).use { os ->
                        while (true) {
                            job.check()
                            val n = sz.read(buf)
                            if (n < 0) break
                            os.write(buf, 0, n)
                            total += n
                            job.report(cur.name, total, cur.size)
                        }
                    }
                } catch (e: CancelledException) {
                    throw e
                } catch (e: Exception) {
                    clean = false
                }
                tally.bytes += total
                if (clean && total == cur.size) {
                    tally.whole++
                    failedInRow = 0
                } else {
                    tally.bad(cur.name)
                    if (total == 0L) out.delete()
                    failedInRow++
                    // inside a damaged solid block every following file fails too: stop after a few
                    if (failedInRow >= 5) {
                        tally.note = "The rest of the archive could not be read"
                        break
                    }
                }
            }
        }
    }

    private fun extractRar(src: File, dest: File, job: Job, tally: Tally) {
        val noPassword: String? = null
        val ar = try {
            Archive(src, noPassword)
        } catch (e: Exception) {
            throw IOException("The RAR header is damaged or the file is encrypted, nothing can be read", e)
        }
        ar.use {
            val headers = try {
                ar.fileHeaders
            } catch (e: Exception) {
                throw IOException("The RAR file list is damaged", e)
            }
            var failedInRow = 0
            for (h in headers) {
                job.check()
                val name = h.fileName.replace('\\', '/')
                val out = safeChild(dest, name)
                if (out == null) {
                    tally.skipped++
                    continue
                }
                if (h.isDirectory) {
                    out.mkdirs()
                    continue
                }
                if (h.isEncrypted) {
                    tally.skipped++
                    if (tally.note.isEmpty()) tally.note = "encrypted"
                    continue
                }
                out.parentFile?.mkdirs()
                var clean = true
                try {
                    FileOutputStream(out).use { os -> ar.extractFile(h, os) }
                } catch (e: CancelledException) {
                    throw e
                } catch (e: Exception) {
                    clean = false
                }
                job.report(name, 0, 0)
                val len = out.length()
                tally.bytes += len
                if (clean) {
                    tally.whole++
                    failedInRow = 0
                } else {
                    tally.bad(name)
                    if (len == 0L) out.delete()
                    failedInRow++
                    if (failedInRow >= 5) {
                        tally.note = "The rest of the archive could not be read"
                        break
                    }
                }
            }
        }
    }
}
