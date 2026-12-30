package com.filezy.app

import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.pm.PackageInfoCompat
import java.io.File

class JunkItem(
    val file: File,
    val category: Int,
    val size: Long,
    var checked: Boolean = true,
    val label: String? = null,
    val other: File? = null
)

class JunkCategory(val id: Int, val title: String) {
    val items = ArrayList<JunkItem>()
    var expanded = false
}

object JunkScanner {
    const val EMPTY_DIRS = 0
    const val ZERO_FILES = 1
    const val THUMBS = 2
    const val APKS = 3
    const val TEMP = 4

    private val thumbDirs = setOf(".thumbnails", ".thumbs", ".thumbcache")
    private val tempExts = setOf("tmp", "temp", "crdownload", "part", "partial", "download", "dmp")

    private fun isInstalled(pm: PackageManager, f: File): Boolean {
        val info = pm.getPackageArchiveInfo(f.path, 0) ?: return false
        val installed = try {
            pm.getPackageInfo(info.packageName, 0)
        } catch (e: Exception) {
            return false
        }
        return PackageInfoCompat.getLongVersionCode(installed) >= PackageInfoCompat.getLongVersionCode(info)
    }

    /** Returns the junk found, one list per category (see the constants above). */
    fun scan(ctx: Context, root: File, job: Job): Array<ArrayList<JunkItem>> {
        val out = Array(5) { ArrayList<JunkItem>() }
        val pm = ctx.packageManager

        fun classify(f: File) {
            val lower = f.name.lowercase()
            val len = f.length()
            when {
                lower.startsWith(".thumbdata") || lower == "thumbs.db" || lower == ".ds_store" ->
                    out[THUMBS].add(JunkItem(f, THUMBS, len))
                len == 0L && lower != ".nomedia" -> out[ZERO_FILES].add(JunkItem(f, ZERO_FILES, 0L))
                lower.endsWith(".apk") -> if (isInstalled(pm, f)) out[APKS].add(JunkItem(f, APKS, len))
                lower.substringAfterLast('.', "") in tempExts || lower.endsWith("~") ->
                    out[TEMP].add(JunkItem(f, TEMP, len))
            }
        }

        /** Returns true if the folder holds any real content (so it is not an empty folder). */
        fun walk(dir: File): Boolean {
            job.check()
            val kids = dir.listFiles() ?: return true
            job.report(dir.absolutePath, 0, 0)
            var hasContent = false
            val emptyKids = ArrayList<File>()
            for (k in kids) {
                if (FileOps.isLink(k)) {
                    hasContent = true
                    continue
                }
                if (k.isDirectory) {
                    val n = k.name.lowercase()
                    if (n in thumbDirs) {
                        out[THUMBS].add(JunkItem(k, THUMBS, FileOps.sizeOf(k)))
                        hasContent = true
                    } else if (dir == root && k.name == "Android") {
                        hasContent = true
                    } else if (walk(k)) {
                        hasContent = true
                    } else {
                        emptyKids.add(k)
                    }
                } else {
                    hasContent = true
                    classify(k)
                }
            }
            if (!hasContent) return false
            emptyKids.forEach { out[EMPTY_DIRS].add(JunkItem(it, EMPTY_DIRS, 0L)) }
            return true
        }

        if (root.listFiles() == null) throw java.io.IOException(ctx.getString(R.string.junk_no_access))
        walk(root)
        return out
    }
}
