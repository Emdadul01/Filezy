package com.filezy.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.os.ParcelFileDescriptor
import android.widget.ImageView
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.drawable.toBitmap
import com.bumptech.glide.Glide
import com.bumptech.glide.signature.ObjectKey
import java.io.File

object FileIcons {

    private fun folderRes(name: String): Int = when (name.lowercase()) {
        "android" -> R.drawable.ic_folder_android
        "dcim" -> R.drawable.ic_folder_camera
        "download", "downloads" -> R.drawable.ic_folder_download
        "music" -> R.drawable.ic_folder_music
        "movies" -> R.drawable.ic_folder_movies
        "pictures" -> R.drawable.ic_folder_pictures
        "documents" -> R.drawable.ic_folder_documents
        else -> R.drawable.ic_folder
    }

    /**
     * Sets the icon for an entry: yellow folder (with a badge for well-known folders), a document icon
     * with the extension on it, or a thumbnail / APK icon / PDF page / album art when enabled.
     * [onExtra] receives extra info that arrives later (the version name of an APK).
     */
    fun bind(icon: ImageView, e: FileEntry, prefs: Prefs, onExtra: ((String) -> Unit)? = null) {
        icon.tag = e.path
        clearGlide(icon)
        if (icon.scaleType != ImageView.ScaleType.FIT_CENTER) icon.scaleType = ImageView.ScaleType.FIT_CENTER
        if (icon.colorFilter != null) icon.clearColorFilter()
        if (e.isDir) {
            val pkg = if (prefs.appFolderIcons) PkgFolders.packageOf(e.path) else null
            if (pkg != null && !PkgFolders.isMissing(pkg)) {
                bindAppFolder(icon, e, pkg, onExtra)
                return
            }
            icon.setImageResource(folderRes(e.name))
            return
        }

        val cat = FileTypes.of(e)
        val base: Drawable = ExtIconDrawable.of(icon.context, e.ext, cat)
        icon.setImageDrawable(base)
        if (prefs.archiveLockIcons && cat == FileTypes.ARCHIVE && ArcLock.applies(e)) bindLock(icon, e, base)

        // No File.canRead() here: it is a disk call on the UI thread. An unreadable file simply keeps its icon.
        val file = File(e.path)
        val square = prefs.squareThumbs

        when {
            cat == FileTypes.IMAGE && prefs.thumbImages -> glideThumb(icon, file, base, square)
            cat == FileTypes.VIDEO && prefs.thumbVideos -> glideThumb(icon, file, base, square)
            ApkInstaller.isBundle(e.name) && prefs.apkIcons -> {
                val key = "bundle:" + e.path + ":" + e.modified
                asyncBitmap(icon, e.path, key, false, {
                    BundleInfo.read(icon.context.applicationContext, file)?.also { i ->
                        if (i.version.isNotEmpty()) IconLoader.putExtra(key, i.version)
                    }?.icon
                }, onExtra)
            }
            cat == FileTypes.APK && prefs.apkIcons -> {
                val key = "apk:" + e.path + ":" + e.modified
                asyncBitmap(icon, e.path, key, false, { apkIcon(icon.context, e.path, key) }, onExtra)
            }
            cat == FileTypes.DOC && e.ext == "pdf" && prefs.thumbPdf -> {
                val key = "pdf:" + e.path + ":" + e.modified
                asyncBitmap(icon, e.path, key, false, { pdfThumb(e.path) }, null)
            }
            cat == FileTypes.AUDIO && prefs.albumArt -> {
                val key = "art:" + e.path + ":" + e.modified
                asyncBitmap(icon, e.path, key, square, { albumArt(e.path) }, null)
            }
        }
    }

    /** A folder named after an installed app: the app icon sits on the folder, the app name goes under its name ([onExtra]). */
    private fun bindAppFolder(icon: ImageView, e: FileEntry, pkg: String, onExtra: ((String) -> Unit)?) {
        val ctx = icon.context
        val key = PkgFolders.key(pkg)
        val cached = IconLoader.cached(key)
        icon.setImageDrawable(appFolder(ctx, e.name, cached))
        if (cached != null) {
            IconLoader.extraOf(key)?.let { onExtra?.invoke(it) }
            return
        }
        val appCtx = ctx.applicationContext
        val path = e.path
        IconLoader.load(key, { PkgFolders.produce(appCtx, pkg) }, { icon.tag == path }) { bmp ->
            if (bmp != null && icon.tag == path) {
                icon.setImageDrawable(appFolder(icon.context, e.name, bmp))
                IconLoader.extraOf(key)?.let { onExtra?.invoke(it) }
            }
        }
    }

    /** The folder with the app icon on its corner. */
    private fun appFolder(ctx: Context, name: String, appIcon: Bitmap?): Drawable {
        val base = ResourcesCompat.getDrawable(ctx.resources, folderRes(name), ctx.theme) ?: ColorDrawable(Color.TRANSPARENT)
        return BadgedDrawable(base, if (appIcon == null) null else BitmapDrawable(ctx.resources, appIcon))
    }

    /** Puts a padlock on a password-protected archive; the check runs in the background and is remembered. */
    private fun bindLock(icon: ImageView, e: FileEntry, base: Drawable) {
        val known = ArcLock.peek(e)
        if (known == true) {
            icon.setImageDrawable(LockBadgeDrawable(base))
        } else if (known == null) {
            val path = e.path
            ArcLock.request(e, { icon.tag == path }) { locked ->
                if (locked && icon.tag == path) icon.setImageDrawable(LockBadgeDrawable(base))
            }
        }
    }

    /** Cancels a running thumbnail request of this ImageView. Only calls into Glide when one was started. */
    fun clearGlide(icon: ImageView) {
        if (icon.getTag(R.id.tag_glide) != null) {
            Glide.with(icon).clear(icon)
            icon.setTag(R.id.tag_glide, null)
        }
    }

    private fun glideThumb(icon: ImageView, file: File, placeholder: android.graphics.drawable.Drawable, square: Boolean) {
        icon.scaleType = if (square) ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.FIT_CENTER
        icon.setTag(R.id.tag_glide, true)
        // decode at the size of the icon, not at the size of the photo
        val lp = icon.layoutParams
        val w = if (lp != null && lp.width > 0) lp.width else 144
        val h = if (lp != null && lp.height > 0) lp.height else 144
        // the date is part of the cache key: an edited picture gets a new thumbnail
        val req = Glide.with(icon).load(file).signature(ObjectKey(file.lastModified()))
            .placeholder(placeholder).override(w, h).dontAnimate()
        if (square) req.centerCrop().into(icon) else req.fitCenter().into(icon)
    }

    private fun asyncBitmap(
        icon: ImageView,
        path: String,
        key: String,
        crop: Boolean,
        producer: () -> Bitmap?,
        onExtra: ((String) -> Unit)?
    ) {
        val cached = IconLoader.cached(key)
        if (cached != null) {
            show(icon, cached, crop)
            IconLoader.extraOf(key)?.let { onExtra?.invoke(it) }
            return
        }
        if (IconLoader.isFailed(key)) return
        IconLoader.load(key, producer, { icon.tag == path }) { bmp ->
            if (bmp != null && icon.tag == path) {
                show(icon, bmp, crop)
                IconLoader.extraOf(key)?.let { onExtra?.invoke(it) }
            }
        }
    }

    private fun show(icon: ImageView, bmp: Bitmap, crop: Boolean) {
        icon.scaleType = if (crop) ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.FIT_CENTER
        icon.setImageBitmap(bmp)
    }

    private fun apkIcon(ctx: Context, path: String, key: String): Bitmap? {
        val pm = ctx.packageManager
        val info = pm.getPackageArchiveInfo(path, 0) ?: return null
        val ai = info.applicationInfo ?: return null
        ai.sourceDir = path
        ai.publicSourceDir = path
        info.versionName?.let { IconLoader.putExtra(key, it) }
        return ai.loadIcon(pm).toBitmap(96, 96)
    }

    private fun pdfThumb(path: String): Bitmap? {
        return ParcelFileDescriptor.open(File(path), ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                if (renderer.pageCount == 0) {
                    null
                } else {
                    renderer.openPage(0).use { page ->
                        val w = 120
                        val h = (w * page.height / page.width.toFloat()).toInt().coerceAtLeast(1)
                        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        bmp
                    }
                }
            }
        }
    }

    private fun albumArt(path: String): Bitmap? {
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(path)
            val data = mmr.embeddedPicture ?: return null
            val opts = BitmapFactory.Options()
            opts.inSampleSize = 2
            return BitmapFactory.decodeByteArray(data, 0, data.size, opts)
        } finally {
            mmr.release()
        }
    }
}
