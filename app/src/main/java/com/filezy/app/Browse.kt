package com.filezy.app

import android.content.Context
import android.os.Environment
import java.io.File

/**
 * Where a person may browse. With root access on, everything. Without root, only the internal storage (/storage/emulated/0)
 * and the SD card / USB drives: there is no way up from their top folder.
 */
object Browse {

    private fun canon(f: File): String = try {
        f.canonicalPath
    } catch (e: Exception) {
        f.absolutePath
    }

    private fun within(path: String, base: String): Boolean = path == base || path.startsWith(base.trimEnd('/') + "/")

    /** The top folder [f] belongs to (internal storage, a drive, or "/" with root); null = outside, needs root. */
    fun top(ctx: Context, prefs: Prefs, f: File): File? {
        if (prefs.rootMode) return File("/")
        val p = canon(f)
        val internal = Environment.getExternalStorageDirectory()
        if (within(p, canon(internal))) return internal
        for (v in Volumes.removable(ctx)) if (within(p, canon(v.dir))) return v.dir
        return null
    }

    fun allowed(ctx: Context, prefs: Prefs, f: File): Boolean = top(ctx, prefs, f) != null

    /** May the folder above [dir] be opened? */
    fun canGoUp(ctx: Context, prefs: Prefs, dir: File): Boolean {
        if (dir.parentFile == null) return false
        if (prefs.rootMode) return true
        val top = top(ctx, prefs, dir) ?: return false
        return canon(dir) != canon(top)
    }
}
