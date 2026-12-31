package com.filezy.app

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFileAttributes

/** Replaces a file's content so that a full disk or a crash never leaves a half written file behind. */
object SafeWrite {

    /** [sync] = force the data to disk before the swap (for documents; bulk copy and extract skip it). */
    fun replace(file: File, sync: Boolean = true, write: (OutputStream) -> Unit) {
        val target = file.canonicalFile // write through symlinks, do not replace the link itself
        if (target.exists() && !target.canWrite()) throw IOException("File is read-only (write permission denied)")
        val tmp = File(target.parentFile, ".fz-" + System.nanoTime() + ".tmp")
        val created = try {
            tmp.createNewFile()
        } catch (e: IOException) {
            false
        }
        if (!created) {
            inPlace(target, write)
            return
        }
        try {
            FileOutputStream(tmp).use {
                write(it)
                it.flush()
                if (sync) it.fd.sync()
            }
            if (target.exists()) copyAttributes(target, tmp)
            try {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
            } catch (e: AtomicMoveNotSupportedException) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    /** Permissions and group of the old file; shared storage does not support them, so failures are ignored. */
    private fun copyAttributes(from: File, to: File) {
        try {
            val old = Files.readAttributes(from.toPath(), PosixFileAttributes::class.java)
            val view = Files.getFileAttributeView(to.toPath(), PosixFileAttributeView::class.java) ?: return
            try {
                view.setGroup(old.group())
            } catch (e: Exception) {
                // not allowed
            }
            view.setPermissions(old.permissions())
        } catch (e: Exception) {
            // not supported here
        }
    }

    /** The folder does not allow new files: overwrite, keeping a backup to put back when the write fails. */
    private fun inPlace(target: File, write: (OutputStream) -> Unit) {
        val backup = if (target.exists()) File.createTempFile("fz-backup", null).also { target.copyTo(it, true) } else null
        try {
            FileOutputStream(target).use {
                write(it)
                it.flush()
                it.fd.sync()
            }
        } catch (e: Exception) {
            backup?.copyTo(target, true)
            backup?.delete()
            throw e
        }
        backup?.delete()
    }
}
