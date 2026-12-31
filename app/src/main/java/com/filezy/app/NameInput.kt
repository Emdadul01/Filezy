package com.filezy.app

import android.view.WindowManager
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import java.io.File

/** Where the selection of a name ends: before the extension of a file, at the end of a folder name or a ".hidden" name. */
fun baseNameEnd(name: String, isDir: Boolean): Int {
    val dot = if (isDir) -1 else name.lastIndexOf('.')
    return if (dot > 0) dot else name.length
}

/**
 * Shows the dialog with [input] focused, the keyboard open and the name selected. Without the focus the first tap
 * only placed the cursor and the selection was lost.
 */
fun AlertDialog.showNameInput(input: EditText, isDir: Boolean) {
    window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
    setOnShowListener {
        input.requestFocus()
        input.setSelection(0, baseNameEnd(input.text.toString(), isDir))
    }
    show()
}

object Renamer {
    const val OK = 0
    const val EXISTS = 1
    const val FAILED = 2

    /** Renames [src] inside its folder and never replaces another item. A change of upper / lower case works too. */
    fun rename(src: File, name: String, viaRoot: Boolean): Int {
        if (name == src.name) return OK
        val parent = src.parentFile ?: return FAILED
        val target = File(parent, name)
        fun move(a: File, b: File) = if (viaRoot) RootShell.move(a.path, b.path) else a.renameTo(b)
        fun exists(f: File) = if (viaRoot) RootShell.exists(f.path) else f.exists()

        if (!name.equals(src.name, ignoreCase = true)) {
            if (exists(target)) return EXISTS
            return if (move(src, target)) OK else FAILED
        }
        // only the case differs: on shared storage both names mean the same file, so go through a temporary name
        val temp = File(parent, ".fz-ren-" + System.nanoTime())
        if (!move(src, temp)) return FAILED
        // still there after the item left its old name: it is a second item with that name
        val taken = exists(target)
        if (!taken && move(temp, target)) return OK
        move(temp, src)
        return if (taken) EXISTS else FAILED
    }
}
