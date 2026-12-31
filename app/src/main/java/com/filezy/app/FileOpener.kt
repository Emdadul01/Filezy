package com.filezy.app

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File

/** Opens a file the same way the main list does: built-in viewers first, then the text editor, then other apps. */
object FileOpener {

    /** Paths of the files next to [e] that have the same type, so that the gallery / player can swipe through them. */
    fun siblingPaths(e: FileEntry, all: List<FileEntry>): List<String> {
        val parent = e.file.parent
        val cat = FileTypes.of(e)
        val paths = all.filter { !it.isDir && it.file.parent == parent && FileTypes.of(it) == cat }.map { it.path }
        return if (paths.contains(e.path)) paths else listOf(e.path)
    }

    fun open(a: Activity, prefs: Prefs, e: FileEntry, all: List<FileEntry>) {
        val f = e.file
        val cat = FileTypes.of(e)
        if (!f.canRead() && RootFiles.allowed(prefs, e.path, false)) {
            // only root can read it: text opens in the editor (copy + write back with root), the rest as before
            val toEditor = { a.startActivity(Intent(a, TextEditorActivity::class.java).putExtra(TextEditorActivity.EXTRA_PATH, e.path)) }
            when {
                RootFiles.isNbtName(e.name) -> a.startActivity(Intent(a, NbtEditorActivity::class.java).putExtra(NbtEditorActivity.EXTRA_PATH, e.path))
                FileTypes.isText(e) -> toEditor()
                cat == FileTypes.OTHER -> Thread {
                    val text = RootFiles.looksLikeText(e.path)
                    a.runOnUiThread { if (text) toEditor() else openWith(a, f, false) }
                }.start()
                else -> openWith(a, f, false)
            }
            return
        }
        if (ApkInstaller.isBundle(e.name) && f.canRead()) {
            BundleInstallUi.show(a, f)
            return
        }
        if (e.ext == "nbt" || e.ext == "mcstructure") {
            a.startActivity(Intent(a, NbtEditorActivity::class.java).putExtra(NbtEditorActivity.EXTRA_PATH, e.path))
            return
        }
        if (prefs.builtInViewers && f.canRead()) {
            if (cat == FileTypes.IMAGE) {
                val paths = siblingPaths(e, all)
                a.startActivity(
                    Intent(a, GalleryActivity::class.java)
                        .putExtra(GalleryActivity.EXTRA_PATHS, paths.toTypedArray())
                        .putExtra(GalleryActivity.EXTRA_INDEX, paths.indexOf(e.path).coerceAtLeast(0))
                )
                return
            }
            if (cat == FileTypes.AUDIO || cat == FileTypes.VIDEO) {
                val paths = siblingPaths(e, all)
                a.startActivity(
                    Intent(a, PlayerActivity::class.java)
                        .putExtra(PlayerActivity.EXTRA_PATHS, paths.toTypedArray())
                        .putExtra(PlayerActivity.EXTRA_INDEX, paths.indexOf(e.path).coerceAtLeast(0))
                )
                return
            }
            if (e.ext == "pdf") {
                a.startActivity(Intent(a, PdfViewerActivity::class.java).putExtra(PdfViewerActivity.EXTRA_PATH, e.path))
                return
            }
            if (e.ext == "md" || e.ext == "markdown") {
                a.startActivity(Intent(a, MarkdownActivity::class.java).putExtra(MarkdownActivity.EXTRA_PATH, e.path))
                return
            }
        }
        val knownText = FileTypes.isText(e) && f.canRead()
        val unknownButText = cat == FileTypes.OTHER && FileTypes.looksLikeText(f)
        if (knownText || unknownButText) {
            a.startActivity(Intent(a, TextEditorActivity::class.java).putExtra(TextEditorActivity.EXTRA_PATH, e.path))
        } else {
            openWith(a, f, false)
        }
    }

    /** [chooser] = always show the "Open with" app picker instead of using the default app. */
    fun openWith(a: Activity, f: File, chooser: Boolean) {
        try {
            val uri = FileProvider.getUriForFile(a, a.packageName + ".fileprovider", f)
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "*/*"
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            intent.clipData = ClipData.newRawUri("", uri)
            if (chooser) {
                a.startActivity(
                    Intent.createChooser(intent, a.getString(R.string.open_with))
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                )
            } else {
                a.startActivity(intent)
            }
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(a, R.string.no_app, Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(a, R.string.failed, Toast.LENGTH_SHORT).show()
        }
    }
}
