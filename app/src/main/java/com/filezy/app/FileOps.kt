package com.filezy.app

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.nio.file.Files

object FileOps {

    /** [total] is filled in by a background scan while the job already runs, so it can still be 0 (= unknown). */
    class Progress(@Volatile var done: Long = 0L, @Volatile var total: Long = 0L)

    /** One system call that tells file / folder / link and the size (the old code needed three for the same). */
    private fun lstat(f: File): StructStat? = try {
        Os.lstat(f.path)
    } catch (e: Exception) {
        null
    }

    fun isLink(f: File): Boolean = try {
        Files.isSymbolicLink(f.toPath())
    } catch (e: Exception) {
        false
    }

    fun sizeOf(f: File): Long {
        val st = lstat(f) ?: return 0L
        if (OsConstants.S_ISLNK(st.st_mode)) return 0L
        if (!OsConstants.S_ISDIR(st.st_mode)) return st.st_size
        var s = 0L
        f.list()?.forEach { s += sizeOf(File(f, it)) }
        return s
    }

    /** acc[0] = bytes, acc[1] = files, acc[2] = folders (recursive, links are not followed). */
    fun stats(f: File, acc: LongArray) {
        val st = lstat(f) ?: return
        if (OsConstants.S_ISLNK(st.st_mode)) return
        if (OsConstants.S_ISDIR(st.st_mode)) {
            acc[2]++
            f.list()?.forEach { stats(File(f, it), acc) }
        } else {
            acc[0] += st.st_size
            acc[1]++
        }
    }

    /** Big chunks: the kernel copies file to file itself (sendfile), the data never goes through the app. */
    private const val CHUNK = 8L * 1024 * 1024

    fun copy(src: File, dst: File, job: Job, p: Progress) {
        job.check()
        val st = lstat(src)
        if (st != null && OsConstants.S_ISDIR(st.st_mode)) {
            dst.mkdirs()
            src.list()?.forEach { copy(File(src, it), File(dst, it), job, p) }
            dst.setLastModified(src.lastModified())
            return
        }
        // a link to a folder is not followed; a link to a file is copied as the file
        if (st != null && OsConstants.S_ISLNK(st.st_mode) && src.isDirectory) return
        copyFile(src, dst, job, p)
        dst.setLastModified(src.lastModified())
    }

    private fun copyFile(src: File, dst: File, job: Job, p: Progress) {
        if (!src.exists()) throw FileNotFoundException(src.path)
        FileInputStream(src).use { ins ->
            FileOutputStream(dst).use { os ->
                val inCh = ins.channel
                val outCh = os.channel
                val size = inCh.size()
                var pos = 0L
                while (pos < size) {
                    job.check()
                    val n = inCh.transferTo(pos, minOf(CHUNK, size - pos), outCh)
                    if (n <= 0L) break
                    pos += n
                    p.done += n
                    job.report(src.name, p.done, p.total)
                }
                // files that report no size (or a source that cannot be copied by the kernel): plain read / write
                if (pos < size || size == 0L) {
                    inCh.position(pos)
                    val buf = ByteArray(1024 * 1024)
                    while (true) {
                        job.check()
                        val n = ins.read(buf)
                        if (n < 0) break
                        os.write(buf, 0, n)
                        p.done += n
                        job.report(src.name, p.done, p.total)
                    }
                }
            }
        }
    }

    /**
     * Deletes a file or a folder with everything in it. A file costs ONE system call (no checking first); only a
     * folder that is not empty is listed. Links are removed, never followed.
     */
    fun delete(f: File, job: Job): Boolean {
        job.check()
        try {
            Os.remove(f.path)
            return true
        } catch (e: ErrnoException) {
            if (e.errno != OsConstants.ENOTEMPTY && e.errno != OsConstants.EEXIST) return false
        }
        var ok = true
        f.list()?.forEach { if (!delete(File(f, it), job)) ok = false }
        return try {
            Os.remove(f.path)
            ok
        } catch (e: ErrnoException) {
            false
        }
    }

    fun isInside(child: File, parent: File): Boolean {
        val c = child.canonicalPath
        val p = parent.canonicalPath
        return c == p || c.startsWith(p + File.separator)
    }

    fun uniqueTarget(dir: File, name: String, exists: (File) -> Boolean): File {
        var t = File(dir, name)
        if (!exists(t)) return t
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (exists(t)) {
            t = File(dir, "$base ($i)$ext")
            i++
        }
        return t
    }
}
