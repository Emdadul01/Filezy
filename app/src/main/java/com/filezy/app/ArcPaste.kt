package com.filezy.app

import java.io.File

/**
 * What "Copy" inside an archive leaves on the clipboard (ZArchiver style): only the selection, nothing is unpacked.
 * "Paste" then unpacks the selected items straight into the folder that is open at that moment, in ONE pass over the
 * archive. There is no temporary copy and no second copy step, which matters for big archives (a 2 GB ZIP is read once).
 *
 * [id] identifies the state of the archive at copy time (see MainActivity.arcId), [strip] is the archive folder that was
 * shown when copying, so the selected items land directly in the target folder. [items] are entries whose path is
 * "arc://" + the path inside the archive.
 */
class ArcClip(
    val file: File,
    val type: ArchiveType,
    var pw: String?,
    val id: String,
    val strip: String,
    var items: List<FileEntry>
)

/** Kept with the queued paste job, so the password can be asked and the job queued again. */
class ArcPasteMeta(val clip: ArcClip, val dest: File, val decisions: Map<String, Int>)

object ArcPaste {

    const val PREFIX = "arc://"

    fun innerOf(e: FileEntry): String = e.path.removePrefix(PREFIX)

    /**
     * Unpacks [items] into [dest]. [decisions] = answers of the "already exists" dialog (PasteConflicts.*, keyed by entry
     * path). [reuse] = entry path -> a file that was already unpacked for viewing and is still unchanged: that file is
     * copied (fast, local) instead of unpacking the entry again. Returns how many items failed.
     * Password problems and cancelling are thrown, like in a normal extract.
     */
    fun run(
        clip: ArcClip,
        items: List<FileEntry>,
        dest: File,
        decisions: Map<String, Int>,
        reuse: Map<String, File>,
        job: Job
    ): Int {
        var failed = 0
        val direct = LinkedHashSet<String>()
        val renamed = ArrayList<FileEntry>()
        val swapped = ArrayList<FileEntry>()
        val cached = ArrayList<Pair<File, File>>()
        for (e in items) {
            job.check()
            val action = decisions[e.path]
            if (action == PasteConflicts.SKIP) continue
            val named = File(dest, e.name)
            if (named.exists()) {
                // not replaced: the item gets a new name (" (1)") like in a normal paste
                if (action != PasteConflicts.REPLACE) {
                    renamed.add(e)
                    continue
                }
                // a file where a folder is wanted (or the other way round): unpack first, swap afterwards
                if (named.isDirectory != e.isDir) {
                    swapped.add(e)
                    continue
                }
            }
            val c = reuse[e.path]
            if (c != null && !e.isDir) cached.add(Pair(c, named)) else direct.add(innerOf(e))
        }

        // everything without a clash is unpacked right into the target folder, one pass over the archive
        if (direct.isNotEmpty()) {
            Archives.extract(clip.file, clip.type, clip.pw, dest, job, direct, clip.strip)
        }

        if (cached.isNotEmpty()) {
            val prog = FileOps.Progress(0L, cached.sumOf { it.first.length() })
            for ((from, to) in cached) {
                try {
                    FileOps.copy(from, to, job, prog)
                } catch (ex: CancelledException) {
                    throw ex
                } catch (ex: Exception) {
                    failed++
                }
            }
        }

        // items whose name is taken: unpacked next to the target (same storage), then renamed, no second copy
        val staged = renamed + swapped
        if (staged.isNotEmpty()) {
            val tmp = File(dest, ".filezy-unpack-" + System.nanoTime())
            try {
                tmp.mkdirs()
                Archives.extract(clip.file, clip.type, clip.pw, tmp, job, staged.map { innerOf(it) }.toSet(), clip.strip)
                for (e in staged) {
                    val made = File(tmp, e.name)
                    if (!made.exists()) {
                        failed++
                        continue
                    }
                    val ok = if (e in swapped) {
                        FileOps.swapIn(made, File(dest, e.name))
                    } else {
                        made.renameTo(FileOps.uniqueTarget(dest, e.name) { it.exists() })
                    }
                    if (!ok) failed++
                }
            } finally {
                tmp.deleteRecursively()
            }
        }
        return failed
    }
}
