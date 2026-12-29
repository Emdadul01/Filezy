package com.filezy.app

import android.content.Context
import android.provider.MediaStore
import java.io.File

/** Files of the whole shared storage by category, read from Android's media index (no folder walk needed). */
object Library {

    class Summary(val sizes: LongArray, val recent: List<FileEntry>)

    private class Row(val path: String, val size: Long, val modified: Long, val category: Int)

    /** Calls [each] for every indexed file. Call from a background thread. */
    private fun scan(context: Context, each: (Row) -> Unit) {
        val columns = arrayOf(
            MediaStore.MediaColumns.DATA,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED
        )
        try {
            context.contentResolver.query(
                MediaStore.Files.getContentUri("external"), columns,
                MediaStore.MediaColumns.SIZE + " > 0", null, null
            )?.use { c ->
                while (c.moveToNext()) {
                    val path = c.getString(0) ?: continue
                    val ext = path.substringAfterLast('/').substringAfterLast('.', "").lowercase()
                    each(Row(path, c.getLong(1), c.getLong(2) * 1000L, FileTypes.ofExtension(ext)))
                }
            }
        } catch (e: Exception) {
            // no index, or no permission yet: the screen simply shows nothing
        }
    }

    private fun hidden(path: String) = path.contains("/.")

    private fun entry(r: Row) = FileEntry(r.path, r.path.substringAfterLast('/'), false, r.size, r.modified)

    fun summary(context: Context, recentCount: Int): Summary {
        val sizes = LongArray(FileTypes.DOC + 1)
        val newest = ArrayList<Row>()
        scan(context) { r ->
            sizes[r.category] += r.size
            if (!hidden(r.path) && (newest.size < recentCount * 4 || r.modified > newest.last().modified)) {
                val at = newest.indexOfFirst { it.modified < r.modified }
                if (at < 0) newest.add(r) else newest.add(at, r)
                if (newest.size > recentCount * 4) newest.removeAt(newest.size - 1)
            }
        }
        // the index can lag behind: keep only files that are still there
        val recent = newest.asSequence().filter { File(it.path).isFile }.take(recentCount).map { entry(it) }.toList()
        return Summary(sizes, recent)
    }

    /** The newest [limit] files of one category (a [FileTypes] value), or of every category when it is negative. */
    fun files(context: Context, category: Int, showHidden: Boolean, limit: Int = 3000): List<FileEntry> {
        val rows = ArrayList<Row>()
        scan(context) { r ->
            if ((category < 0 || r.category == category) && (showHidden || !hidden(r.path))) rows.add(r)
        }
        rows.sortByDescending { it.modified }
        return rows.asSequence().filter { File(it.path).isFile }.take(limit).map { entry(it) }.toList()
    }
}
