package com.filezy.app

import android.app.Activity
import android.content.Context
import java.io.File

/** Copy / move / delete jobs for screens that have no clipboard of their own (the dual-pane screen). */
object FileTransfer {

    /** Is root allowed for this path, for reading or writing, according to the ROOT settings? */
    fun rootAllowed(prefs: Prefs, path: String, write: Boolean): Boolean {
        if (!prefs.rootMode) return false
        if (write && !prefs.rootFileOps) return false
        val p = path.replace('\\', '/')
        if (!prefs.rootAndroidData && (p.contains("/Android/data") || p.contains("/Android/obb"))) return false
        return true
    }

    private fun isSystemPath(p: String): Boolean =
        p.startsWith("/data") || p.startsWith("/system") || p.startsWith("/sys")

    /** True when one of the folders in [items] contains [dest] (copying a folder into itself). */
    fun intoSelf(items: List<FileEntry>, dest: File): Boolean =
        items.any { it.isDir && FileOps.isInside(dest, it.file) }

    /** True when every item already lives in [dest]. */
    fun alreadyThere(items: List<FileEntry>, dest: File): Boolean =
        items.all { it.file.parentFile == dest }

    /**
     * Copy / move with the "already exists" question: clashes are asked first (see [PasteConflicts]),
     * then the job is queued. [onQueued] runs only if a job was queued (not when the user cancelled).
     */
    fun transfer(
        activity: Activity,
        prefs: Prefs,
        items: List<FileEntry>,
        dest: File,
        cut: Boolean,
        onQueued: () -> Unit = {}
    ) {
        val viaRoot = rootAllowed(prefs, dest.path, true) && (!dest.canWrite() || items.any { !it.file.canRead() })
        PasteConflicts.resolve(activity, prefs, items, dest, cut, viaRoot) { decisions ->
            if (decisions != null) {
                enqueueTransfer(activity, prefs, items, dest, cut, decisions)
                onQueued()
            }
        }
    }

    /** [decisions]: source path -> PasteConflicts.REPLACE / RENAME / SKIP. Items without an entry get " (1)" if the name is taken. */
    fun enqueueTransfer(
        ctx: Context,
        prefs: Prefs,
        items: List<FileEntry>,
        dest: File,
        cut: Boolean,
        decisions: Map<String, Int> = emptyMap()
    ): JobQueue.Task {
        val viaRoot = rootAllowed(prefs, dest.path, true) && (!dest.canWrite() || items.any { !it.file.canRead() })
        val title = ctx.getString(if (cut) R.string.moving else R.string.copying) + " (" + items.size + ")"
        return JobQueue.enqueue(ctx, title, "paste") { job ->
            val prog = FileOps.Progress()
            // the copy starts at once; the total (for the percent) is counted on the side and appears when it is known
            if (!viaRoot) {
                val scan = items.map { it.file }
                kotlin.concurrent.thread(isDaemon = true, name = "size-scan") {
                    var t = 0L
                    for (f in scan) t += FileOps.sizeOf(f)
                    prog.total = t
                }
            }
            var failed = 0
            for (e in items) {
                job.check()
                val src = e.file
                try {
                    if (cut && src.parentFile == dest) continue
                    if (e.isDir && FileOps.isInside(dest, src)) {
                        failed++
                        continue
                    }
                    val action = decisions[e.path]
                    if (action == PasteConflicts.SKIP) continue
                    val named = File(dest, e.name)
                    // never "replace" a file with itself (copy into its own folder)
                    val replace = action == PasteConflicts.REPLACE && (viaRoot || !sameFile(src, named))
                    if (viaRoot) {
                        val target = if (replace) named else FileOps.uniqueTarget(dest, e.name) { RootShell.exists(it.path) }
                        val ok = rootTransfer(e, target, cut, replace)
                        if (!ok) {
                            failed++
                        } else if (prefs.rootSelinux && isSystemPath(target.path)) {
                            RootShell.restorecon(target.path)
                        }
                    } else {
                        val target = if (replace) named else FileOps.uniqueTarget(dest, e.name) { it.exists() }
                        if (!localTransfer(src, e.isDir, target, cut, replace, job, prog)) failed++
                    }
                } catch (ex: CancelledException) {
                    throw ex
                } catch (ex: Exception) {
                    failed++
                }
            }
            failed
        }
    }

    private fun sameFile(a: File, b: File): Boolean = try {
        a.canonicalPath == b.canonicalPath
    } catch (e: Exception) {
        false
    }

    /** Returns false when something could not be processed. */
    private fun localTransfer(
        src: File,
        isDir: Boolean,
        target: File,
        cut: Boolean,
        replace: Boolean,
        job: Job,
        prog: FileOps.Progress
    ): Boolean {
        // file <-> folder with the same name: the old one has to go first
        if (replace && target.exists() && target.isDirectory != isDir) {
            if (!FileOps.delete(target, job)) return false
        }
        if (cut) {
            if (!src.renameTo(target)) {
                // other storage, or a folder that must be merged into an existing one
                FileOps.copy(src, target, job, prog)
                return FileOps.delete(src, job)
            }
            return true
        }
        if (replace && !isDir && target.exists()) {
            // copy next to the old file first, so a failed or cancelled copy never destroys it
            val tmp = FileOps.uniqueTarget(target.parentFile ?: return false, "." + target.name + ".part") { it.exists() }
            try {
                FileOps.copy(src, tmp, job, prog)
                if (!target.delete() || !tmp.renameTo(target)) {
                    tmp.delete()
                    return false
                }
            } catch (ex: Exception) {
                tmp.delete()
                throw ex
            }
            return true
        }
        // new name, or a folder onto a folder (merged: same names overwritten, the rest stays)
        FileOps.copy(src, target, job, prog)
        return true
    }

    private fun rootTransfer(e: FileEntry, target: File, cut: Boolean, replace: Boolean): Boolean {
        if (replace && RootShell.exists(target.path)) {
            if (e.isDir && RootShell.isDir(target.path)) {
                // folder onto folder: merge
                return RootShell.mergeCopy(e.path, target.path) && (!cut || RootShell.delete(e.path))
            }
            if (!RootShell.delete(target.path)) return false
        }
        return if (cut) RootShell.move(e.path, target.path) else RootShell.copy(e.path, target.path)
    }

    fun enqueueDelete(ctx: Context, prefs: Prefs, items: List<FileEntry>): JobQueue.Task {
        val title = ctx.getString(R.string.deleting) + " (" + items.size + ")"
        return JobQueue.enqueue(ctx, title, "delete") { job ->
            var failed = 0
            for (e in items) {
                job.check()
                job.report(e.name, 0, 0)
                val f = e.file
                val viaRoot = rootAllowed(prefs, f.path, true) && f.parentFile?.canWrite() != true
                val ok = if (viaRoot) RootShell.delete(e.path) else FileOps.delete(f, job)
                if (!ok) failed++
            }
            failed
        }
    }
}
