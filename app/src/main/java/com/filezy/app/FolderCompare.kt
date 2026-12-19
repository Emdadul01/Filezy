package com.filezy.app

import java.io.File
import java.io.FileInputStream
import kotlin.math.abs

object FolderCompare {
    const val ONLY_A = 0
    const val ONLY_B = 1
    const val A_NEWER = 2
    const val B_NEWER = 3
    const val CONFLICT = 4

    class Result(val groups: Array<ArrayList<JunkItem>>, val identical: Int)

    private fun index(root: File, job: Job): HashMap<String, File> {
        val map = HashMap<String, File>()
        fun walk(dir: File, prefix: String) {
            job.check()
            val kids = dir.listFiles() ?: return
            job.report(dir.absolutePath, 0, 0)
            for (k in kids) {
                if (FileOps.isLink(k)) continue
                val rel = if (prefix.isEmpty()) k.name else prefix + "/" + k.name
                if (k.isDirectory) walk(k, rel) else map[rel] = k
            }
        }
        walk(root, "")
        return map
    }

    private fun sameContent(a: File, b: File, job: Job): Boolean {
        val ba = ByteArray(64 * 1024)
        val bb = ByteArray(64 * 1024)
        FileInputStream(a).use { ia ->
            FileInputStream(b).use { ib ->
                while (true) {
                    job.check()
                    val na = readFull(ia, ba)
                    val nb = readFull(ib, bb)
                    if (na != nb) return false
                    if (na <= 0) return true
                    for (i in 0 until na) if (ba[i] != bb[i]) return false
                }
            }
        }
    }

    private fun readFull(ins: FileInputStream, buf: ByteArray): Int {
        var total = 0
        while (total < buf.size) {
            val n = ins.read(buf, total, buf.size - total)
            if (n < 0) break
            total += n
        }
        return total
    }

    fun compare(a: File, b: File, byContent: Boolean, job: Job): Result {
        val ma = index(a, job)
        val mb = index(b, job)
        val groups = Array(5) { ArrayList<JunkItem>() }
        var same = 0
        for ((rel, fa) in ma) {
            job.check()
            val fb = mb[rel]
            if (fb == null) {
                groups[ONLY_A].add(JunkItem(fa, ONLY_A, fa.length(), true, rel, File(b, rel)))
                continue
            }
            val la = fa.length()
            val lb = fb.length()
            val ta = fa.lastModified()
            val tb = fb.lastModified()
            var different = la != lb
            if (!different && byContent && abs(ta - tb) > 2000) different = !sameContent(fa, fb, job)
            if (!different) {
                same++
                continue
            }
            val cat = when {
                ta - tb > 2000 -> A_NEWER
                tb - ta > 2000 -> B_NEWER
                else -> CONFLICT
            }
            val size = if (cat == B_NEWER) lb else la
            groups[cat].add(JunkItem(fa, cat, size, cat != CONFLICT, rel, fb))
        }
        for ((rel, fb) in mb) {
            if (!ma.containsKey(rel)) {
                groups[ONLY_B].add(JunkItem(File(a, rel), ONLY_B, fb.length(), true, rel, fb))
            }
        }
        for (g in groups) g.sortBy { it.label ?: "" }
        return Result(groups, same)
    }
}
