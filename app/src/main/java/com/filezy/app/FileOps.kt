package com.filezy.app

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files

object FileOps {

    /** [total] is filled in by a background scan while the job already runs, so it can still be 0 (= unknown). */
    class Progress(@Volatile var done: Long = 0L, @Volatile var total: Long = 0L) {
        private val samples = ArrayDeque<Pair<Long, Long>>() // time in ms to bytes done
        private var pauses = 0

        /** "45%  •  32 MB / 71 MB  •  12 MB/s  •  00:03 left"; the speed is the average of the last 5 seconds. */
        fun line(job: Job): String {
            val now = System.nanoTime() / 1_000_000
            if (pauses != job.pauses) {
                pauses = job.pauses
                samples.clear()
            }
            if (samples.isEmpty() || now - samples.last().first >= 200) samples.addLast(now to done)
            while (samples.size > 2 && now - samples.first().first > 5000) samples.removeFirst()
            val ms = now - samples.first().first
            val speed = if (ms >= 500) (done - samples.first().second) * 1000 / ms else 0L
            val known = total > 0 && total >= done
            var s = if (known) "${done * 100 / total}%  •  ${size(done)} / ${size(total)}" else size(done)
            if (speed > 0) {
                s += "  •  ${size(speed)}/s"
                if (known) s += "  •  ${android.text.format.DateUtils.formatElapsedTime((total - done) / speed)} left"
            }
            return s
        }

        private fun size(b: Long): String = when {
            b >= 1L shl 30 -> String.format(java.util.Locale.US, "%.2f GB", b / 1073741824.0)
            b >= 1L shl 20 -> String.format(java.util.Locale.US, "%.1f MB", b / 1048576.0)
            else -> "${b / 1024} KB"
        }
    }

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
    private const val CHUNK = 2L * 1024 * 1024

    fun copy(src: File, dst: File, job: Job, p: Progress) {
        job.check()
        val st = lstat(src)
        if (st != null && OsConstants.S_ISDIR(st.st_mode)) {
            dst.mkdirs()
            // never "succeed" with an empty copy: a move would delete the source afterwards
            val kids = src.list() ?: throw IOException("Cannot read folder: " + src.path)
            kids.forEach { copy(File(src, it), File(dst, it), job, p) }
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
            val write = { os: FileOutputStream ->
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
                    job.report(src.name, p.done, p.total, p.line(job))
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
                        job.report(src.name, p.done, p.total, p.line(job))
                    }
                }
            }
            // an existing file is replaced only when the new content is complete
            if (dst.isFile) SafeWrite.replace(dst, sync = false) { write(it as FileOutputStream) }
            else FileOutputStream(dst).use { write(it) }
        }
    }

    /**
     * Puts the finished [fresh] file or folder where [target] is. The old one is moved aside first, deleted only after
     * the rename worked, and put back when it did not.
     */
    fun swapIn(fresh: File, target: File): Boolean {
        if (!fresh.exists()) return false
        val old = File(target.parentFile, ".fz-old-" + System.nanoTime())
        if (target.exists() && !target.renameTo(old)) return false
        if (!fresh.renameTo(target)) {
            old.renameTo(target)
            return false
        }
        if (old.exists()) delete(old, Job())
        return true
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
