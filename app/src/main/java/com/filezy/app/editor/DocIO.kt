package com.filezy.app.editor

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** How a file was encoded, so it can be written back the same way. */
class DocInfo(
    @JvmField var charset: Charset,
    @JvmField var bom: ByteArray?,
    @JvmField var eol: String,
    @JvmField var indentUnit: String,
    @JvmField var mixedEol: Boolean = false,
    @JvmField var hasNul: Boolean = false
) {
    val charsetName: String
        get() {
            val n = charset.name()
            return when {
                n == "UTF-8" && bom != null -> "UTF-8 BOM"
                n == "UTF-16LE" -> "UTF-16 LE"
                n == "UTF-16BE" -> "UTF-16 BE"
                n == "ISO-8859-1" -> "Latin-1"
                else -> n
            }
        }

    val eolName: String
        get() = when (eol) {
            "\r\n" -> "CRLF"
            "\r" -> "CR"
            else -> "LF"
        }
}

object DocIO {

    class Loaded(@JvmField val lines: ArrayList<String>, @JvmField val info: DocInfo, @JvmField val sample: String)

    /** Reads [file] into lines. Throws on I/O errors. Never reads the whole file into one big array. */
    fun load(file: File): Loaded {
        var skip = 0
        var cs: Charset = Charsets.UTF_8
        var bom: ByteArray? = null
        FileInputStream(file).use { ins ->
            val head = ByteArray(4)
            val n = ins.read(head)
            if (n >= 3 && head[0] == 0xEF.toByte() && head[1] == 0xBB.toByte() && head[2] == 0xBF.toByte()) {
                skip = 3
                bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
            } else if (n >= 2 && head[0] == 0xFF.toByte() && head[1] == 0xFE.toByte()) {
                skip = 2
                cs = Charsets.UTF_16LE
                bom = byteArrayOf(0xFF.toByte(), 0xFE.toByte())
            } else if (n >= 2 && head[0] == 0xFE.toByte() && head[1] == 0xFF.toByte()) {
                skip = 2
                cs = Charsets.UTF_16BE
                bom = byteArrayOf(0xFE.toByte(), 0xFF.toByte())
            }
        }
        val first = try {
            decode(file, cs, skip, true)
        } catch (e: java.nio.charset.CharacterCodingException) {
            null
        }
        val result = first ?: decode(file, Charsets.ISO_8859_1, 0, false).also { bom = null; cs = Charsets.ISO_8859_1 }
        val d = result
        d.info.charset = cs
        d.info.bom = bom
        return d
    }

    private class Sink {
        val lines = ArrayList<String>()
        var cur = StringBuilder()
        var pendingCr = false
        var crlf = 0
        var lf = 0
        var cr = 0
        var nul = false

        fun consume(a: CharArray, len: Int) {
            var start = 0
            var i = 0
            if (pendingCr) {
                pendingCr = false
                if (len > 0 && a[0] == '\n') {
                    // the CR already ended the line; this LF completes a CRLF
                    cr--
                    crlf++
                    start = 1
                    i = 1
                }
            }
            while (i < len) {
                val c = a[i]
                if (c == '\n') {
                    endLine(a, start, i)
                    lf++
                    start = i + 1
                } else if (c == '\r') {
                    endLine(a, start, i)
                    if (i + 1 < len) {
                        if (a[i + 1] == '\n') {
                            crlf++
                            i++
                        } else {
                            cr++
                        }
                    } else {
                        cr++
                        pendingCr = true
                    }
                    start = i + 1
                } else if (c == '\u0000') {
                    nul = true
                }
                i++
            }
            if (start < len) cur.append(a, start, len - start)
        }

        private fun endLine(a: CharArray, from: Int, to: Int) {
            if (cur.isEmpty()) {
                lines.add(String(a, from, to - from))
            } else {
                cur.append(a, from, to - from)
                lines.add(cur.toString())
                cur.setLength(0)
                if (cur.capacity() > 1 shl 16) cur = StringBuilder()
            }
        }

        fun finish() {
            lines.add(cur.toString())
            cur.setLength(0)
        }
    }

    private fun decode(file: File, cs: Charset, skip: Int, strict: Boolean): Loaded {
        val sink = Sink()
        val action = if (strict) CodingErrorAction.REPORT else CodingErrorAction.REPLACE
        val dec = cs.newDecoder().onMalformedInput(action).onUnmappableCharacter(action)
        FileInputStream(file).use { ins ->
            if (skip > 0) ins.skip(skip.toLong())
            val ch = ins.channel
            val bb = ByteBuffer.allocate(1 shl 16)
            val cb = CharBuffer.allocate(1 shl 16)
            var eof = false
            while (!eof) {
                val n = ch.read(bb)
                eof = n < 0
                bb.flip()
                while (true) {
                    cb.clear()
                    val res = dec.decode(bb, cb, eof)
                    cb.flip()
                    if (cb.hasRemaining()) sink.consume(cb.array(), cb.limit())
                    if (res.isError) res.throwException()
                    if (res.isUnderflow) break
                }
                bb.compact()
            }
            while (true) {
                cb.clear()
                val res = dec.flush(cb)
                cb.flip()
                if (cb.hasRemaining()) sink.consume(cb.array(), cb.limit())
                if (res.isUnderflow) break
            }
        }
        sink.finish()
        val eol = when {
            sink.crlf >= sink.lf && sink.crlf >= sink.cr && sink.crlf > 0 -> "\r\n"
            sink.cr > sink.lf && sink.cr > sink.crlf -> "\r"
            else -> "\n"
        }
        val kinds = (if (sink.crlf > 0) 1 else 0) + (if (sink.lf > 0) 1 else 0) + (if (sink.cr > 0) 1 else 0)
        val info = DocInfo(cs, null, eol, detectIndent(sink.lines), kinds > 1, sink.nul)
        return Loaded(sink.lines, info, sampleOf(sink.lines))
    }

    private fun sampleOf(lines: List<String>): String {
        val sb = StringBuilder()
        for (i in 0 until minOf(lines.size, 400)) {
            if (sb.length > 16000) break
            if (i > 0) sb.append('\n')
            val l = lines[i]
            if (l.length > 400) sb.append(l, 0, 400) else sb.append(l)
        }
        return sb.toString()
    }

    /** Looks at the first lines to decide whether the file indents with tabs or 2 / 4 / 8 spaces. */
    fun detectIndent(lines: List<String>): String {
        var tabs = 0
        var spaces = 0
        var d2 = 0
        var d4 = 0
        var d8 = 0
        var seen = 0
        for (l in lines) {
            if (seen > 1500) break
            if (l.isEmpty()) continue
            seen++
            val c = l[0]
            if (c == '\t') {
                tabs++
            } else if (c == ' ') {
                var n = 0
                while (n < l.length && l[n] == ' ') n++
                if (n == l.length) continue
                spaces++
                if (n % 2 == 0) d2++
                if (n % 4 == 0) d4++
                if (n % 8 == 0) d8++
            }
        }
        if (tabs > spaces && tabs >= 3) return "\t"
        if (spaces == 0) return "    "
        // a file indented by 2 has many lines of 2 mod 4
        val twoOnly = d2 - d4
        return when {
            twoOnly * 4 >= spaces -> "  "
            d4 * 10 >= spaces * 6 -> "    "
            d2 * 10 >= spaces * 8 -> "  "
            else -> "    "
        }
    }

    /** Result of [save]. */
    class SaveResult(@JvmField val ok: Boolean, @JvmField val charsetChanged: Boolean, @JvmField val error: String?)

    /**
     * Writes [text] (lines already joined with the right line separator) to [file] using the encoding in [info].
     * If a character cannot be represented, the file is saved as UTF-8 instead and [DocInfo.charset] is updated.
     */
    fun save(file: File, text: String, info: DocInfo): SaveResult {
        var changed = false
        var cs = info.charset
        var bytes: ByteArray? = null
        try {
            val enc = cs.newEncoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
            val bb = enc.encode(CharBuffer.wrap(text))
            bytes = ByteArray(bb.remaining())
            bb.get(bytes)
        } catch (e: java.nio.charset.CharacterCodingException) {
            cs = Charsets.UTF_8
            changed = true
            bytes = text.toByteArray(Charsets.UTF_8)
        }
        return try {
            val bom = if (changed) null else info.bom
            FileOutputStream(file).use { out ->
                if (bom != null) out.write(bom)
                out.write(bytes)
                out.flush()
                try {
                    out.fd.sync()
                } catch (e: Exception) {
                    // not fatal
                }
            }
            if (changed) {
                info.charset = cs
                info.bom = null
            }
            SaveResult(true, changed, null)
        } catch (e: Exception) {
            SaveResult(false, false, e.message)
        }
    }
}
