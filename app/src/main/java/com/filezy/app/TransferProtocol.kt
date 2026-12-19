package com.filezy.app

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.CRC32

/** One file the sender is going to send. [relPath] uses "/" and may start with a folder name ("Photos/a.jpg"). */
class TransferItem(val relPath: String, val size: Long, val modified: Long, val open: () -> InputStream)

class OfferedFile(val relPath: String, val size: Long, val modified: Long)

class Offer(val senderName: String, val files: List<OfferedFile>, val totalBytes: Long)

class TransferRejected(val reason: Int) : IOException("Rejected") {
    companion object {
        const val BY_USER = 0
        const val NO_SPACE = 2
    }
}

class TransferFormatException(message: String) : IOException(message)

class SendResult(val failedOnReceiver: Int)

class ReceiveResult(val saved: Int, val failed: Int, val bytes: Long, val savedPaths: List<File>)

/** Live numbers for the progress screen and the notification. */
class TransferProgress {
    @Volatile
    var done = 0L

    @Volatile
    var total = 0L

    @Volatile
    var file = ""

    @Volatile
    var index = 0

    @Volatile
    var count = 0

    @Volatile
    private var startNs = 0L

    fun start() {
        startNs = System.nanoTime()
        done = 0L
    }

    /** Average speed since the transfer started, in bytes per second. */
    fun bytesPerSecond(): Long {
        if (startNs == 0L) return 0L
        val seconds = (System.nanoTime() - startNs) / 1e9
        return if (seconds < 0.5) 0L else (done / seconds).toLong()
    }

    fun etaSeconds(): Long {
        val speed = bytesPerSecond()
        return if (speed <= 0L) -1L else (total - done) / speed
    }
}

/**
 * The wire format of a phone-to-phone transfer. It only needs a pair of streams (a TCP socket over Wi-Fi Direct),
 * which keeps it easy to test.
 *
 *   sender   -> receiver : MAGIC, version, sender name, file count, total bytes, then per file: path, size, modified
 *   receiver -> sender   : 1 = accept, 0 = refused by the user, 2 = not enough space
 *   sender   -> receiver : for every file its bytes, then a CRC32 of those bytes
 *   receiver -> sender   : 1 = all files fine, 0 = some failed, followed by the number of failed files
 */
object TransferProtocol {
    const val PORT = 8988

    private const val MAGIC = 0x465A5931 // "FZY1"
    private const val VERSION = 1
    private const val MAX_FILES = 100_000
    private const val MAX_NAME = 1024
    private const val BUFFER = 256 * 1024

    /**
     * Cleans a path that came from the other phone. Returns null when it is not safe: absolute paths, "." / ".."
     * parts, empty parts, control characters. Characters that some file systems refuse are replaced by "_".
     */
    fun sanitize(rel: String): String? {
        if (rel.isEmpty() || rel.length > MAX_NAME) return null
        val parts = rel.split('/')
        val out = ArrayList<String>()
        for (part in parts) {
            if (part.isEmpty() || part == "." || part == "..") return null
            if (part.length > 255) return null
            val sb = StringBuilder(part.length)
            for (c in part) {
                if (c.code < 32 || c.code == 127) return null
                sb.append(if (c == '\\' || c == ':' || c == '*' || c == '?' || c == '"' || c == '<' || c == '>' || c == '|') '_' else c)
            }
            val clean = sb.toString().trim()
            if (clean.isEmpty() || clean == "." || clean == "..") return null
            out.add(clean)
        }
        return out.joinToString("/")
    }

    fun humanSize(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var v = bytes.toDouble()
        var i = -1
        while (v >= 1024 && i < units.size - 1) {
            v /= 1024
            i++
        }
        return String.format(java.util.Locale.US, if (v >= 100) "%.0f %s" else "%.1f %s", v, units[i])
    }

    // ------------------------------------------------------------------ sender

    /**
     * Sends [items] and returns when the other phone confirmed. [setTimeout] changes the read timeout of the socket
     * (in ms): a long one while the other user decides, a short one while data flows.
     */
    fun send(
        input: InputStream,
        output: OutputStream,
        deviceName: String,
        items: List<TransferItem>,
        job: Job,
        progress: TransferProgress,
        setTimeout: (Int) -> Unit = {}
    ): SendResult {
        if (items.isEmpty() || items.size > MAX_FILES) throw TransferFormatException("bad file count")
        val out = DataOutputStream(BufferedOutputStream(output, BUFFER))
        val inp = DataInputStream(BufferedInputStream(input))
        var total = 0L
        for (item in items) total += item.size
        progress.total = total
        progress.count = items.size

        out.writeInt(MAGIC)
        out.writeByte(VERSION)
        out.writeUTF(deviceName.take(60))
        out.writeInt(items.size)
        out.writeLong(total)
        for (item in items) {
            out.writeUTF(item.relPath)
            out.writeLong(item.size)
            out.writeLong(item.modified)
        }
        out.flush()

        setTimeout(120_000) // the other user has to tap "Accept"
        val decision = pollByte(inp, job)
        if (decision != 1) throw TransferRejected(decision)
        setTimeout(30_000)

        progress.start()
        val buf = ByteArray(BUFFER)
        for ((index, item) in items.withIndex()) {
            job.check()
            progress.index = index + 1
            progress.file = item.relPath.substringAfterLast('/')
            val crc = CRC32()
            var left = item.size
            item.open().use { src ->
                while (left > 0) {
                    job.check()
                    val n = src.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
                    if (n < 0) throw IOException("File changed while sending: " + item.relPath)
                    out.write(buf, 0, n)
                    crc.update(buf, 0, n)
                    left -= n
                    progress.done += n
                    job.report(progress.file + "  (" + progress.index + "/" + progress.count + ")  " +
                        humanSize(progress.bytesPerSecond()) + "/s", progress.done, progress.total)
                }
            }
            out.writeLong(crc.value)
        }
        out.flush()

        setTimeout(60_000)
        val status = pollByte(inp, job)
        val failed = inp.readInt()
        return SendResult(if (status == 1) 0 else maxOf(1, failed))
    }

    private fun pollByte(inp: DataInputStream, job: Job): Int {
        job.check()
        return inp.readUnsignedByte()
    }

    // ------------------------------------------------------------------ receiver

    /**
     * Receives into [destDir]. [decide] is called with the offer and returns true to accept; it may block while the
     * user thinks. Free space is checked before [decide] is asked.
     */
    fun receive(
        input: InputStream,
        output: OutputStream,
        destDir: File,
        job: Job,
        progress: TransferProgress,
        decide: (Offer) -> Boolean,
        setTimeout: (Int) -> Unit = {}
    ): ReceiveResult {
        val inp = DataInputStream(BufferedInputStream(input, BUFFER))
        val out = DataOutputStream(BufferedOutputStream(output))

        setTimeout(60_000)
        if (inp.readInt() != MAGIC) throw TransferFormatException("This is not a Filezy transfer")
        val version = inp.readUnsignedByte()
        if (version != VERSION) throw TransferFormatException("Different app version (protocol $version)")
        val sender = inp.readUTF()
        val count = inp.readInt()
        val total = inp.readLong()
        if (count < 1 || count > MAX_FILES || total < 0) throw TransferFormatException("bad offer")

        val files = ArrayList<OfferedFile>(count)
        val cleanPaths = ArrayList<String>(count)
        var sum = 0L
        for (i in 0 until count) {
            val rel = inp.readUTF()
            val size = inp.readLong()
            val modified = inp.readLong()
            val clean = sanitize(rel) ?: throw TransferFormatException("Unsafe file name: refused")
            if (size < 0 || sum + size < 0) throw TransferFormatException("bad size")
            sum += size
            files.add(OfferedFile(clean, size, modified))
            cleanPaths.add(clean)
        }
        if (sum != total) throw TransferFormatException("size mismatch")

        destDir.mkdirs()
        if (!destDir.isDirectory) throw IOException("Cannot create " + destDir.path)
        if (total > destDir.usableSpace) {
            out.writeByte(TransferRejected.NO_SPACE)
            out.flush()
            throw TransferRejected(TransferRejected.NO_SPACE)
        }
        val offer = Offer(sender, files, total)
        if (!decide(offer)) {
            out.writeByte(TransferRejected.BY_USER)
            out.flush()
            throw TransferRejected(TransferRejected.BY_USER)
        }
        out.writeByte(1)
        out.flush()
        setTimeout(30_000)

        progress.total = total
        progress.count = count
        progress.start()
        val destCanonical = destDir.canonicalPath
        val topNames = HashMap<String, String>()
        val saved = ArrayList<File>()
        val buf = ByteArray(BUFFER)
        var failed = 0
        var bytes = 0L

        for ((index, f) in files.withIndex()) {
            job.check()
            progress.index = index + 1
            progress.file = f.relPath.substringAfterLast('/')
            val top = f.relPath.substringBefore('/')
            val rest = if (f.relPath.contains('/')) f.relPath.substringAfter('/') else ""
            // a single file gets its own free name; files of a folder share one (possibly renamed) top folder
            val target = if (rest.isEmpty()) {
                FileOps.uniqueTarget(destDir, top) { it.exists() }
            } else {
                val mappedTop = topNames.getOrPut(top) { FileOps.uniqueTarget(destDir, top) { it.exists() }.name }
                File(File(destDir, mappedTop), rest)
            }
            var writeOk = target.canonicalPath.startsWith(destCanonical + File.separator)
            val part = File(target.path + ".part")
            var fos: FileOutputStream? = null
            if (writeOk) {
                try {
                    target.parentFile?.mkdirs()
                    fos = FileOutputStream(part)
                } catch (e: IOException) {
                    writeOk = false
                }
            }
            val crc = CRC32()
            var left = f.size
            try {
                while (left > 0) {
                    job.check()
                    val n = inp.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
                    if (n < 0) throw IOException("Connection closed")
                    crc.update(buf, 0, n)
                    left -= n
                    progress.done += n
                    if (writeOk) {
                        try {
                            fos?.write(buf, 0, n)
                        } catch (e: IOException) {
                            writeOk = false // keep reading so that the stream stays in step
                        }
                    }
                    job.report(progress.file + "  (" + progress.index + "/" + progress.count + ")  " +
                        humanSize(progress.bytesPerSecond()) + "/s", progress.done, progress.total)
                }
                val sentCrc = inp.readLong()
                try {
                    fos?.close()
                } catch (e: IOException) {
                    writeOk = false
                }
                fos = null
                if (writeOk && sentCrc == crc.value && part.renameTo(target)) {
                    if (f.modified > 0L) target.setLastModified(f.modified)
                    saved.add(target)
                    bytes += f.size
                } else {
                    part.delete()
                    failed++
                }
            } catch (e: IOException) {
                try {
                    fos?.close()
                } catch (ignored: IOException) {
                }
                part.delete()
                throw e
            } catch (e: CancelledException) {
                try {
                    fos?.close()
                } catch (ignored: IOException) {
                }
                part.delete()
                throw e
            }
        }
        out.writeByte(if (failed == 0) 1 else 0)
        out.writeInt(failed)
        out.flush()
        return ReceiveResult(saved.size, failed, bytes, saved)
    }
}
