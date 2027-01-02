package com.filezy.app

import android.os.Environment
import java.io.File

object Trash {
    val dir = File(Environment.getExternalStorageDirectory(), ".FilezyTrash")

    /** Items already in the bin are deleted for good. */
    fun put(e: FileEntry, viaRoot: Boolean, job: Job): Boolean {
        if (e.path.startsWith(dir.path)) return if (viaRoot) RootShell.delete(e.path) else FileOps.delete(e.file, job)
        val box = File(dir, "${System.currentTimeMillis()}_${System.nanoTime() % 100000}")
        if (!box.mkdirs()) return false
        val info = File(box.path + ".path").apply { writeText(e.path) }
        val ok = move(e.file, File(box, e.name), viaRoot)
        if (!ok) { box.delete(); info.delete() }
        return ok
    }

    /** Root mv only for shared storage and SD card: system files would lose owner and permissions. */
    fun move(from: File, to: File, viaRoot: Boolean): Boolean {
        if (from.renameTo(to)) return true
        val shared = listOf(from, to).all { it.path.startsWith("/storage/") || it.path.startsWith("/sdcard/") }
        return viaRoot && shared && RootShell.run("mv -n ${RootShell.q(from.path)} ${RootShell.q(to.path)}").first == 0
    }
}
