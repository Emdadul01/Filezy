package com.filezy.app

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/** Raw file splitting (name.ext.001, .002, ...) and joining, like 7-Zip volumes. */
object Splitter {

    private val partRegex = Regex("^(.*)\\.(\\d{3})$")

    fun isFirstPart(name: String): Boolean = name.endsWith(".001")

    fun baseName(first: File): String = first.name.removeSuffix(".001")

    /** The consecutive parts name.001, name.002, ... that exist next to the first part. */
    fun partsOf(first: File): List<File> {
        val base = baseName(first)
        val dir = first.parentFile ?: return listOf(first)
        val parts = ArrayList<File>()
        var i = 1
        while (true) {
            val f = File(dir, base + "." + "%03d".format(i))
            if (!f.isFile) break
            parts.add(f)
            i++
        }
        return parts
    }

    fun split(src: File, partSize: Long, job: Job): List<File> {
        val total = src.length()
        val count = ((total + partSize - 1) / partSize).toInt()
        if (count > 999) throw IllegalArgumentException("split_too_many")
        val dir = src.parentFile ?: throw IllegalArgumentException("no folder")
        val parts = ArrayList<File>()
        var done = 0L
        val buf = ByteArray(128 * 1024)
        try {
            FileInputStream(src).use { ins ->
                for (i in 1..count) {
                    val part = File(dir, src.name + "." + "%03d".format(i))
                    parts.add(part)
                    FileOutputStream(part).use { os ->
                        var left = minOf(partSize, total - (i - 1).toLong() * partSize)
                        while (left > 0) {
                            job.check()
                            val n = ins.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                            if (n < 0) break
                            os.write(buf, 0, n)
                            left -= n
                            done += n
                            job.report(part.name, done, total)
                        }
                    }
                }
            }
        } catch (e: Throwable) {
            parts.forEach { it.delete() }
            throw e
        }
        return parts
    }

    fun join(parts: List<File>, out: File, job: Job) {
        if (parts.isEmpty()) throw IllegalStateException("no parts")
        var total = 0L
        parts.forEach { total += it.length() }
        var done = 0L
        val buf = ByteArray(128 * 1024)
        out.parentFile?.mkdirs()
        try {
            FileOutputStream(out).use { os ->
                for (p in parts) {
                    FileInputStream(p).use { ins ->
                        while (true) {
                            job.check()
                            val n = ins.read(buf)
                            if (n < 0) break
                            os.write(buf, 0, n)
                            done += n
                            job.report(p.name, done, total)
                        }
                    }
                }
            }
        } catch (e: Throwable) {
            out.delete()
            throw e
        }
    }
}
