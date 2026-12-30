package com.filezy.app

import android.app.Activity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File

/** What a file looked like when it was read, to notice changes made by other apps. */
data class FileStamp(val mtime: Long, val size: Long) {
    companion object {
        fun of(f: File): FileStamp? = if (f.exists()) FileStamp(f.lastModified(), f.length()) else null

        /** Stamp of the real file: asked from root when we are editing a staged copy. Not for the UI thread. */
        fun current(file: File, rootTarget: String?): FileStamp? =
            if (rootTarget != null) RootFiles.stamp(rootTarget) else of(file)

        fun askOverwrite(a: Activity, onYes: () -> Unit) {
            MaterialAlertDialogBuilder(a)
                .setMessage(R.string.file_changed_overwrite)
                .setPositiveButton(R.string.overwrite) { _, _ -> onYes() }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }
}
