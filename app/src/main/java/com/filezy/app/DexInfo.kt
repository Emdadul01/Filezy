package com.filezy.app

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

/** What is inside a classes.dex: the header numbers and the list of classes (no code is run or decompiled). */
class DexInfo(
    val version: String,
    val fileSize: Long,
    val strings: Int,
    val types: Int,
    val protos: Int,
    val fields: Int,
    val methods: Int,
    val classes: List<DexClass>
) {
    class DexClass(
        val name: String,           // com.example.Main
        val access: Int,
        val superName: String,      // "" when none
        val interfaces: Int,
        val source: String          // source file name or ""
    ) {
        val flags: String
            get() {
                val sb = StringBuilder()
                if (access and 0x0001 != 0) sb.append("public ")
                if (access and 0x0010 != 0) sb.append("final ")
                if (access and 0x0400 != 0) sb.append("abstract ")
                if (access and 0x4000 != 0) sb.append("enum ")
                if (access and 0x2000 != 0) sb.append("annotation ")
                if (access and 0x0200 != 0) sb.append("interface ")
                return sb.toString().trim()
            }
    }

    companion object {

        fun isDex(f: File): Boolean = try {
            f.inputStream().use { ins ->
                val h = ByteArray(8)
                ins.read(h) == 8 && h[0] == 'd'.code.toByte() && h[1] == 'e'.code.toByte() && h[2] == 'x'.code.toByte() &&
                    h[3] == '\n'.code.toByte()
            }
        } catch (e: Exception) {
            false
        }

        fun parse(f: File): DexInfo {
            RandomAccessFile(f, "r").use { raf ->
                val len = raf.length()
                if (len < 0x70) throw IOException("Not a DEX file (too small)")
                if (len > Int.MAX_VALUE) throw IOException("DEX file too big")
                val map: MappedByteBuffer = raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, len)
                map.order(ByteOrder.LITTLE_ENDIAN)
                if (map.get(0).toInt() != 'd'.code || map.get(1).toInt() != 'e'.code || map.get(2).toInt() != 'x'.code) {
                    throw IOException("Not a DEX file")
                }
                val version = String(byteArrayOf(map.get(4), map.get(5), map.get(6)), Charsets.US_ASCII)
                fun u4(pos: Int): Long = map.getInt(pos).toLong() and 0xFFFFFFFFL
                val strSize = u4(56).toInt()
                val strOff = u4(60).toInt()
                val typeSize = u4(64).toInt()
                val typeOff = u4(68).toInt()
                val protoSize = u4(72).toInt()
                val fieldSize = u4(80).toInt()
                val methodSize = u4(88).toInt()
                val classSize = u4(96).toInt()
                val classOff = u4(100).toInt()

                fun readString(idx: Int): String {
                    if (idx < 0 || idx >= strSize) return ""
                    var p = u4(strOff + idx * 4).toInt()
                    if (p <= 0 || p >= len) return ""
                    // uleb128 length (in UTF-16 units), then the MUTF-8 bytes up to a zero byte
                    while (p < len && (map.get(p).toInt() and 0x80) != 0) p++
                    p++
                    val start = p
                    while (p < len && map.get(p).toInt() != 0) p++
                    val bytes = ByteArray(p - start)
                    for (i in bytes.indices) bytes[i] = map.get(start + i)
                    return String(bytes, Charsets.UTF_8)
                }

                fun typeName(typeIdx: Int): String {
                    if (typeIdx < 0 || typeIdx >= typeSize) return ""
                    val d = u4(typeOff + typeIdx * 4).toInt()
                    return pretty(readString(d))
                }

                val classes = ArrayList<DexClass>(classSize.coerceIn(0, 200000))
                for (i in 0 until classSize) {
                    val base = classOff + i * 32
                    if (base + 32 > len) break
                    val ci = u4(base).toInt()
                    val acc = u4(base + 4).toInt()
                    val sup = u4(base + 8)
                    val ifaceOff = u4(base + 12).toInt()
                    val srcIdx = u4(base + 16)
                    var ifaces = 0
                    if (ifaceOff > 0 && ifaceOff + 4 <= len) ifaces = u4(ifaceOff).toInt()
                    val supName = if (sup == 0xFFFFFFFFL) "" else typeName(sup.toInt())
                    val src = if (srcIdx == 0xFFFFFFFFL) "" else readString(srcIdx.toInt())
                    classes.add(DexClass(typeName(ci), acc, supName, ifaces, src))
                }
                return DexInfo(version, len, strSize, typeSize, protoSize, fieldSize, methodSize, classes)
            }
        }

        /** Lcom/example/Main; -> com.example.Main, [I -> int[] */
        fun pretty(desc: String): String {
            var d = desc
            var dims = 0
            while (d.startsWith("[")) {
                dims++
                d = d.substring(1)
            }
            val base = when {
                d.startsWith("L") && d.endsWith(";") -> d.substring(1, d.length - 1).replace('/', '.')
                d == "I" -> "int"
                d == "J" -> "long"
                d == "Z" -> "boolean"
                d == "B" -> "byte"
                d == "S" -> "short"
                d == "C" -> "char"
                d == "F" -> "float"
                d == "D" -> "double"
                d == "V" -> "void"
                else -> d
            }
            return base + "[]".repeat(dims)
        }
    }
}
