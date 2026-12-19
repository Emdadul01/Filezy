package com.filezy.app

import android.content.Context
import java.io.File

/**
 * Files the app itself cannot read (/data/data/..., /data/system ...) but root can: text files in those folders are
 * copied to the cache, edited there, and written back with root on save.
 */
object RootFiles {

    /** Same rule as the file list: root mode on, (write: "file operations as root" on), Android/data only when allowed. */
    fun allowed(prefs: Prefs, path: String, write: Boolean): Boolean {
        if (!prefs.rootMode) return false
        if (write && !prefs.rootFileOps) return false
        val p = path.replace('\\', '/')
        if (!prefs.rootAndroidData && (p.contains("/Android/data") || p.contains("/Android/obb"))) return false
        return true
    }

    /** Names that are NBT files even when their bytes cannot be looked at (only root can read them). */
    fun isNbtName(name: String): Boolean {
        val n = name.lowercase()
        return n.startsWith("level.dat") || n.endsWith(".nbt") || n.endsWith(".mcstructure")
    }

    /** True when [path] exists but only root can read it. May run `su`, so not for the UI thread's hot paths. */
    fun needsRoot(prefs: Prefs, path: String): Boolean =
        path.isNotEmpty() && !File(path).canRead() && allowed(prefs, path, false) && RootShell.exists(path)

    /** Copy of [path] in the cache (readable and writable by the app), or null when root could not read it. */
    fun stage(ctx: Context, path: String): File? {
        val dir = File(ctx.cacheDir, "rootedit")
        dir.mkdirs()
        val f = File(dir, Integer.toHexString(path.hashCode()) + "_" + File(path).name.take(60))
        val r = RootShell.run("cat ${RootShell.q(path)} > ${RootShell.q(f.path)} && chmod 666 ${RootShell.q(f.path)}")
        return if (r.first == 0) f else null
    }

    /** Writes the edited copy over the real file; `cat >` keeps the owner, permissions and SELinux label of the target. */
    fun writeBack(staged: File, target: String): Boolean =
        RootShell.run("cat ${RootShell.q(staged.path)} > ${RootShell.q(target)}").first == 0

    /** Looks at the first 4 KB with root: no NUL bytes and almost only printable characters = text. */
    fun looksLikeText(path: String): Boolean {
        var buf = ByteArray(0)
        val r = RootShell.streamOut("head -c 4096 ${RootShell.q(path)}") { ins -> buf = ins.readBytes() }
        if (r.first != 0) return false
        if (buf.isEmpty()) return true
        var bad = 0
        for (b in buf) {
            val c = b.toInt() and 0xFF
            if (c == 0) return false
            if (c < 9 || (c in 14..31)) bad++
        }
        return bad * 100 / buf.size < 5
    }
}
