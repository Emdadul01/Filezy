package com.filezy.app

import android.app.Activity
import android.content.Context
import android.widget.Toast
import java.io.File
import kotlin.concurrent.thread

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

    /**
     * Calls [onReady] with the file an editor should work on. When only root can read [path], it is first copied to the
     * cache on a background thread ([showLoading] is called meanwhile) and [onReady] also gets the real path.
     */
    fun open(a: Activity, prefs: Prefs, path: String, showLoading: () -> Unit, onReady: (File, String?) -> Unit) {
        if (path.isEmpty() || File(path).canRead() || !allowed(prefs, path, false)) {
            onReady(File(path), null)
            return
        }
        showLoading()
        val app = a.applicationContext
        thread {
            val exists = RootShell.exists(path)
            val staged = if (exists) stage(app, path) else null
            a.runOnUiThread {
                if (a.isFinishing || a.isDestroyed) {
                    staged?.let { discard(app, it) }
                } else if (!exists) {
                    onReady(File(path), null)
                } else if (staged == null) {
                    Toast.makeText(a, R.string.failed, Toast.LENGTH_SHORT).show()
                    a.finish()
                } else {
                    onReady(staged, path)
                }
            }
        }
    }

    private fun stagingDir(ctx: Context) = File(ctx.cacheDir, "rootedit")

    /** Copy of [path] in its own cache folder (readable and writable by the app), or null when root could not read it. */
    private fun stage(ctx: Context, path: String): File? {
        val dir = File(stagingDir(ctx), System.nanoTime().toString())
        dir.mkdirs()
        val f = File(dir, File(path).name)
        val r = RootShell.run("cat ${RootShell.q(path)} > ${RootShell.q(f.path)} && chmod 666 ${RootShell.q(f.path)}")
        if (r.first == 0) return f
        discard(ctx, f)
        return null
    }

    /** Deletes a staged copy and its folder. Does nothing for files outside the staging folder. */
    fun discard(ctx: Context, f: File) {
        val dir = f.parentFile ?: return
        if (dir.parentFile != stagingDir(ctx)) return
        f.delete()
        dir.delete()
    }

    /** Removes copies left over by an earlier process. */
    fun purge(ctx: Context, olderThan: Long) {
        stagingDir(ctx).listFiles()?.forEach { if (it.lastModified() < olderThan) it.deleteRecursively() }
    }

    fun stamp(path: String): FileStamp? {
        val (code, out) = RootShell.run("stat -c '%Y %s' ${RootShell.q(path)}", RootShell.QUICK_SECONDS)
        if (code != 0) return null
        val p = out.trim().split(' ')
        val time = p.getOrNull(0)?.toLongOrNull() ?: return null
        val size = p.getOrNull(1)?.toLongOrNull() ?: return null
        return FileStamp(time * 1000, size)
    }

    /**
     * Writes the edited copy over the real file. `cat >` keeps the owner, permissions and SELinux label of the target;
     * a backup is made first and put back when the write fails (it stays next to the file if even that fails).
     */
    fun writeBack(staged: File, target: String): Boolean {
        val script = """
            t=${RootShell.q(target)}
            s=${RootShell.q(staged.path)}
            b="${'$'}t.fz-bak"
            if [ -e "${'$'}b" ]; then b="${'$'}t.fz-bak.${'$'}${'$'}"; fi
            if [ -e "${'$'}t" ]; then cp -p "${'$'}t" "${'$'}b" || { rm -f "${'$'}b"; exit 1; }; sync; fi
            if cat "${'$'}s" > "${'$'}t" && cmp -s "${'$'}s" "${'$'}t"; then sync; rm -f "${'$'}b"; exit 0; fi
            if [ -e "${'$'}b" ]; then cat "${'$'}b" > "${'$'}t" && rm -f "${'$'}b"; fi
            exit 1
        """.trimIndent()
        return RootShell.run(script).first == 0
    }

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
