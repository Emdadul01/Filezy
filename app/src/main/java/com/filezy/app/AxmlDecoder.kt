package com.filezy.app

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Turns the compiled (binary) XML of an APK - AndroidManifest.xml and the xml files in res/ - back into readable text.
 * Resource references stay as @0x7f0b0001 because the resource table is not read.
 */
object AxmlDecoder {

    private const val XML_MAGIC = 0x0003
    private const val POOL = 0x0001
    private const val START_NS = 0x0100
    private const val END_NS = 0x0101
    private const val START_EL = 0x0102
    private const val END_EL = 0x0103
    private const val CDATA = 0x0104

    fun isAxml(f: File): Boolean = try {
        f.inputStream().use { ins ->
            val h = ByteArray(4)
            ins.read(h) == 4 && h[0].toInt() == 0x03 && h[1].toInt() == 0x00 && h[2].toInt() == 0x08 && h[3].toInt() == 0x00
        }
    } catch (e: Exception) {
        false
    }

    fun decode(data: ByteArray): String {
        val b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        if (data.size < 8 || (b.getShort(0).toInt() and 0xFFFF) != XML_MAGIC) throw IOException("Not a binary XML file")
        var pos = (b.getShort(2).toInt() and 0xFFFF)
        var strings: List<String> = emptyList()
        val out = StringBuilder()
        out.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
        val nsDecl = ArrayList<Pair<String, String>>()           // prefix, uri waiting for the next element
        val prefixOf = HashMap<String, String>()                  // uri -> prefix
        var depth = 0
        var lastWasStart = false
        var guard = 0

        fun str(i: Int): String = if (i >= 0 && i < strings.size) strings[i] else ""

        while (pos + 8 <= data.size && guard++ < 5_000_000) {
            val type = b.getShort(pos).toInt() and 0xFFFF
            val headerSize = b.getShort(pos + 2).toInt() and 0xFFFF
            val size = b.getInt(pos + 4)
            if (size < 8 || pos + size > data.size) break
            when (type) {
                POOL -> strings = readPool(b, pos)
                START_NS -> {
                    val prefix = str(b.getInt(pos + 16))
                    val uri = str(b.getInt(pos + 20))
                    nsDecl.add(prefix to uri)
                    prefixOf[uri] = prefix
                }
                END_NS -> {
                    // nothing to print
                }
                START_EL -> {
                    val base = pos + headerSize
                    val ns = b.getInt(base)
                    val name = str(b.getInt(base + 4))
                    val attrStart = b.getShort(base + 8).toInt() and 0xFFFF
                    val attrSize = b.getShort(base + 10).toInt() and 0xFFFF
                    val attrCount = b.getShort(base + 12).toInt() and 0xFFFF
                    indent(out, depth)
                    out.append('<')
                    if (ns != -1 && prefixOf[str(ns)]?.isNotEmpty() == true) out.append(prefixOf[str(ns)]).append(':')
                    out.append(name)
                    for ((prefix, uri) in nsDecl) {
                        out.append("\n")
                        indent(out, depth + 2)
                        out.append("xmlns")
                        if (prefix.isNotEmpty()) out.append(':').append(prefix)
                        out.append("=\"").append(esc(uri)).append('"')
                    }
                    nsDecl.clear()
                    for (i in 0 until attrCount) {
                        val a = base + attrStart + i * (if (attrSize > 0) attrSize else 20)
                        if (a + 20 > data.size) break
                        val ans = b.getInt(a)
                        val aname = str(b.getInt(a + 4))
                        val raw = b.getInt(a + 8)
                        val dtype = b.get(a + 15).toInt() and 0xFF
                        val ddata = b.getInt(a + 16)
                        out.append("\n")
                        indent(out, depth + 2)
                        if (ans != -1 && prefixOf[str(ans)]?.isNotEmpty() == true) out.append(prefixOf[str(ans)]).append(':')
                        out.append(aname).append("=\"")
                        out.append(esc(if (raw != -1) str(raw) else typed(dtype, ddata, ::str))).append('"')
                    }
                    out.append('>')
                    out.append('\n')
                    depth++
                    lastWasStart = true
                }
                END_EL -> {
                    val base = pos + headerSize
                    val ns = b.getInt(base)
                    val name = str(b.getInt(base + 4))
                    depth = maxOf(0, depth - 1)
                    indent(out, depth)
                    out.append("</")
                    if (ns != -1 && prefixOf[str(ns)]?.isNotEmpty() == true) out.append(prefixOf[str(ns)]).append(':')
                    out.append(name).append(">\n")
                    lastWasStart = false
                }
                CDATA -> {
                    val text = str(b.getInt(pos + 16)).trim()
                    if (text.isNotEmpty()) {
                        indent(out, depth)
                        out.append(esc(text)).append('\n')
                    }
                }
                else -> {
                    // resource map (0x0180) and anything unknown: skipped
                }
            }
            pos += size
        }
        if (lastWasStart && depth < 0) out.append("")
        return out.toString()
    }

    private fun indent(sb: StringBuilder, depth: Int) {
        for (i in 0 until depth) sb.append("  ")
    }

    private fun esc(s: String): String {
        val sb = StringBuilder(s.length + 8)
        for (c in s) {
            when (c) {
                '&' -> sb.append("&amp;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                '"' -> sb.append("&quot;")
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }

    private fun typed(type: Int, data: Int, str: (Int) -> String): String = when (type) {
        0x01 -> "@0x" + Integer.toHexString(data)
        0x02 -> "?0x" + Integer.toHexString(data)
        0x03 -> str(data)
        0x04 -> java.lang.Float.intBitsToFloat(data).toString()
        0x10 -> data.toString()
        0x11 -> "0x" + Integer.toHexString(data)
        0x12 -> if (data != 0) "true" else "false"
        in 0x1c..0x1f -> "#" + String.format("%08x", data)
        else -> "0x" + Integer.toHexString(data)
    }

    private fun readPool(b: ByteBuffer, pos: Int): List<String> {
        val count = b.getInt(pos + 8)
        val flags = b.getInt(pos + 16)
        val stringsStart = b.getInt(pos + 20)
        val headerSize = b.getShort(pos + 2).toInt() and 0xFFFF
        val utf8 = (flags and 0x100) != 0
        val res = ArrayList<String>(count.coerceIn(0, 200000))
        for (i in 0 until count) {
            val off = b.getInt(pos + headerSize + i * 4)
            var p = pos + stringsStart + off
            if (p < 0 || p >= b.limit()) {
                res.add("")
                continue
            }
            if (utf8) {
                var u16len = b.get(p).toInt() and 0xFF
                p += if (u16len and 0x80 != 0) 2 else 1
                var blen = b.get(p).toInt() and 0xFF
                if (blen and 0x80 != 0) {
                    blen = ((blen and 0x7F) shl 8) or (b.get(p + 1).toInt() and 0xFF)
                    p += 2
                } else {
                    p += 1
                }
                u16len = 0
                val end = minOf(p + blen, b.limit())
                val bytes = ByteArray(maxOf(0, end - p))
                for (k in bytes.indices) bytes[k] = b.get(p + k)
                res.add(String(bytes, Charsets.UTF_8))
            } else {
                var len = b.getShort(p).toInt() and 0xFFFF
                p += 2
                if (len and 0x8000 != 0) {
                    len = ((len and 0x7FFF) shl 16) or (b.getShort(p).toInt() and 0xFFFF)
                    p += 2
                }
                val sb = StringBuilder(len)
                var k = 0
                while (k < len && p + 2 <= b.limit()) {
                    sb.append((b.getShort(p).toInt() and 0xFFFF).toChar())
                    p += 2
                    k++
                }
                res.add(sb.toString())
            }
        }
        return res
    }
}
