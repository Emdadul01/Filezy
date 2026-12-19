package com.filezy.app

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * One NBT tag. [value] is a Byte / Short / Int / Long / Float / Double / String / ByteArray / IntArray / LongArray, or an
 * ArrayList of child tags for a list (children have no name; [listType] is their type) and for a compound.
 */
class NbtTag(var type: Int, var name: String?, var value: Any?) {
    var listType: Int = 0
    var expanded: Boolean = false

    @Suppress("UNCHECKED_CAST")
    val children: ArrayList<NbtTag>
        get() = value as ArrayList<NbtTag>

    val isContainer: Boolean get() = type == Nbt.LIST || type == Nbt.COMPOUND
}

/** A whole file: Minecraft Bedrock level.dat (8-byte header + little-endian NBT), Java level.dat (gzip) or raw NBT. */
class NbtDoc(
    val root: NbtTag,
    val rootName: String,
    val littleEndian: Boolean,
    val gzip: Boolean,
    /** Bedrock header "storage version", -1 when the file has no header. */
    val headerVersion: Int
)

object Nbt {
    const val END = 0
    const val BYTE = 1
    const val SHORT = 2
    const val INT = 3
    const val LONG = 4
    const val FLOAT = 5
    const val DOUBLE = 6
    const val BYTE_ARRAY = 7
    const val STRING = 8
    const val LIST = 9
    const val COMPOUND = 10
    const val INT_ARRAY = 11
    const val LONG_ARRAY = 12

    val typeNames = arrayOf(
        "end", "byte", "short", "int", "long", "float", "double", "byte[]", "string", "list", "compound", "int[]", "long[]"
    )

    private fun le32(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or
            ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)

    // ------------------------------------------------------------------ read

    fun read(raw: ByteArray): NbtDoc {
        if (raw.size < 4) throw IllegalArgumentException("Not an NBT file")
        if (raw[0] == 0x1F.toByte() && raw[1] == 0x8B.toByte()) {
            val data = GZIPInputStream(ByteArrayInputStream(raw)).use { it.readBytes() }
            return parse(data, false, true, -1)
        }
        if (raw.size > 9 && le32(raw, 0) in 1..64 && le32(raw, 4) in 1..(raw.size - 8) && raw[8].toInt() == 10) {
            val data = raw.copyOfRange(8, 8 + le32(raw, 4))
            return parse(data, true, false, le32(raw, 0))
        }
        if (raw[0].toInt() == 10) {
            return try {
                parse(raw, false, false, -1)
            } catch (e: Exception) {
                parse(raw, true, false, -1)
            }
        }
        throw IllegalArgumentException("Not an NBT file")
    }

    private fun parse(data: ByteArray, le: Boolean, gz: Boolean, header: Int): NbtDoc {
        val b = ByteBuffer.wrap(data).order(if (le) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN)
        val t = b.get().toInt()
        if (t != COMPOUND) throw IllegalArgumentException("Root is not a compound")
        val rootName = readString(b)
        val root = readValue(b, COMPOUND, rootName, 0)
        root.expanded = true
        return NbtDoc(root, rootName, le, gz, header)
    }

    private fun readString(b: ByteBuffer): String {
        val n = b.short.toInt() and 0xFFFF
        if (n > b.remaining()) throw IllegalArgumentException("Bad string")
        val a = ByteArray(n)
        b.get(a)
        return String(a, Charsets.UTF_8)
    }

    private fun readValue(b: ByteBuffer, t: Int, name: String?, depth: Int): NbtTag {
        if (depth > 300) throw IllegalArgumentException("Nested too deep")
        when (t) {
            BYTE -> return NbtTag(t, name, b.get())
            SHORT -> return NbtTag(t, name, b.short)
            INT -> return NbtTag(t, name, b.int)
            LONG -> return NbtTag(t, name, b.long)
            FLOAT -> return NbtTag(t, name, b.float)
            DOUBLE -> return NbtTag(t, name, b.double)
            STRING -> return NbtTag(t, name, readString(b))
            BYTE_ARRAY -> {
                val n = b.int
                if (n < 0 || n > b.remaining()) throw IllegalArgumentException("Bad array")
                val a = ByteArray(n)
                b.get(a)
                return NbtTag(t, name, a)
            }
            INT_ARRAY -> {
                val n = b.int
                if (n < 0 || n.toLong() * 4 > b.remaining()) throw IllegalArgumentException("Bad array")
                val a = IntArray(n)
                for (i in 0 until n) a[i] = b.int
                return NbtTag(t, name, a)
            }
            LONG_ARRAY -> {
                val n = b.int
                if (n < 0 || n.toLong() * 8 > b.remaining()) throw IllegalArgumentException("Bad array")
                val a = LongArray(n)
                for (i in 0 until n) a[i] = b.long
                return NbtTag(t, name, a)
            }
            LIST -> {
                val et = b.get().toInt()
                val n = b.int
                if (n < 0 || n > b.remaining() || et < 0 || et > 12 || (et == END && n > 0)) {
                    throw IllegalArgumentException("Bad list")
                }
                val l = ArrayList<NbtTag>(n)
                for (i in 0 until n) l.add(readValue(b, et, null, depth + 1))
                val tag = NbtTag(t, name, l)
                tag.listType = et
                return tag
            }
            COMPOUND -> {
                val l = ArrayList<NbtTag>()
                while (true) {
                    val ct = b.get().toInt()
                    if (ct == END) break
                    val nm = readString(b)
                    l.add(readValue(b, ct, nm, depth + 1))
                }
                return NbtTag(t, name, l)
            }
            else -> throw IllegalArgumentException("Bad tag type $t")
        }
    }

    // ------------------------------------------------------------------ write

    fun write(doc: NbtDoc): ByteArray {
        val w = Writer(if (doc.littleEndian) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN)
        w.byte(COMPOUND)
        w.string(doc.rootName)
        w.payload(doc.root)
        var data = w.out.toByteArray()
        if (doc.gzip) {
            val bo = ByteArrayOutputStream()
            GZIPOutputStream(bo).use { it.write(data) }
            data = bo.toByteArray()
        }
        if (doc.headerVersion >= 0) {
            val h = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            h.putInt(doc.headerVersion)
            h.putInt(data.size)
            return h.array() + data
        }
        return data
    }

    private class Writer(order: ByteOrder) {
        val out = ByteArrayOutputStream()
        private val tmp = ByteBuffer.allocate(8).order(order)

        fun byte(v: Int) = out.write(v)

        fun short(v: Short) {
            tmp.clear()
            tmp.putShort(v)
            out.write(tmp.array(), 0, 2)
        }

        fun int(v: Int) {
            tmp.clear()
            tmp.putInt(v)
            out.write(tmp.array(), 0, 4)
        }

        fun long(v: Long) {
            tmp.clear()
            tmp.putLong(v)
            out.write(tmp.array(), 0, 8)
        }

        fun float(v: Float) {
            tmp.clear()
            tmp.putFloat(v)
            out.write(tmp.array(), 0, 4)
        }

        fun double(v: Double) {
            tmp.clear()
            tmp.putDouble(v)
            out.write(tmp.array(), 0, 8)
        }

        fun string(s: String) {
            val a = s.toByteArray(Charsets.UTF_8)
            if (a.size > 65535) throw IllegalArgumentException("String too long")
            short(a.size.toShort())
            out.write(a)
        }

        fun payload(t: NbtTag) {
            when (t.type) {
                BYTE -> byte((t.value as Byte).toInt())
                SHORT -> short(t.value as Short)
                INT -> int(t.value as Int)
                LONG -> long(t.value as Long)
                FLOAT -> float(t.value as Float)
                DOUBLE -> double(t.value as Double)
                STRING -> string(t.value as String)
                BYTE_ARRAY -> {
                    val a = t.value as ByteArray
                    int(a.size)
                    out.write(a)
                }
                INT_ARRAY -> {
                    val a = t.value as IntArray
                    int(a.size)
                    for (v in a) int(v)
                }
                LONG_ARRAY -> {
                    val a = t.value as LongArray
                    int(a.size)
                    for (v in a) long(v)
                }
                LIST -> {
                    byte(t.listType)
                    int(t.children.size)
                    for (c in t.children) payload(c)
                }
                COMPOUND -> {
                    for (c in t.children) {
                        byte(c.type)
                        string(c.name ?: "")
                        payload(c)
                    }
                    byte(END)
                }
            }
        }
    }

    // ------------------------------------------------------------------ helpers for the editor

    fun copy(t: NbtTag): NbtTag {
        val v: Any? = when (val x = t.value) {
            is ByteArray -> x.copyOf()
            is IntArray -> x.copyOf()
            is LongArray -> x.copyOf()
            is ArrayList<*> -> {
                val l = ArrayList<NbtTag>()
                for (c in x) l.add(copy(c as NbtTag))
                l
            }
            else -> x
        }
        val r = NbtTag(t.type, t.name, v)
        r.listType = t.listType
        return r
    }

    fun defaultValue(type: Int): Any? = when (type) {
        BYTE -> 0.toByte()
        SHORT -> 0.toShort()
        INT -> 0
        LONG -> 0L
        FLOAT -> 0f
        DOUBLE -> 0.0
        STRING -> ""
        BYTE_ARRAY -> ByteArray(0)
        INT_ARRAY -> IntArray(0)
        LONG_ARRAY -> LongArray(0)
        else -> ArrayList<NbtTag>()
    }

    /** Text -> value of [type]; throws NumberFormatException when the text is not valid for the type. */
    fun parseValue(type: Int, text: String): Any? {
        val s = text.trim()
        return when (type) {
            BYTE -> {
                val v = s.toInt()
                if (v < -128 || v > 255) throw NumberFormatException()
                v.toByte()
            }
            SHORT -> {
                val v = s.toInt()
                if (v < -32768 || v > 65535) throw NumberFormatException()
                v.toShort()
            }
            INT -> s.toLong().let {
                if (it < Int.MIN_VALUE || it > 4294967295L) throw NumberFormatException()
                it.toInt()
            }
            LONG -> s.toLongOrNull() ?: java.math.BigInteger(s).also {
                if (it.bitLength() > 64) throw NumberFormatException()
            }.toLong()
            FLOAT -> s.toFloat()
            DOUBLE -> s.toDouble()
            STRING -> text
            BYTE_ARRAY -> parseList(s).map { it.toInt().toByte() }.toByteArray()
            INT_ARRAY -> parseList(s).map { it.toInt() }.toIntArray()
            LONG_ARRAY -> parseList(s).toLongArray()
            else -> defaultValue(type)
        }
    }

    private fun parseList(s: String): List<Long> =
        if (s.isEmpty()) emptyList() else s.split(',', ' ', '\n').filter { it.isNotBlank() }.map { it.trim().toLong() }

    /** One-line text of a value, as shown in the list and in the edit box. */
    fun valueText(t: NbtTag): String = when (val v = t.value) {
        is String -> v
        is ByteArray -> v.joinToString(", ")
        is IntArray -> v.joinToString(", ")
        is LongArray -> v.joinToString(", ")
        is ArrayList<*> -> ""
        else -> v.toString()
    }
}
