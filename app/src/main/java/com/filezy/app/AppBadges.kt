package com.filezy.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.LruCache
import androidx.core.graphics.drawable.toBitmap
import java.io.File
import java.util.concurrent.Executors

/**
 * Folders that belong to an app show that app's icon on the folder and the app's name under the folder name (like
 * ZArchiver): Android/data/<package>, Android/obb/<package>, Android/media/<package> on internal storage and SD cards,
 * and with root also /data/data/<package>, /data/user/N/<package>, /data/user_de/N/<package> and /data/app/.../<package>-xxx.
 *
 * [packageOf] only looks at the path (no disk access, no PackageManager), so it is safe to call while binding a row.
 * The icon and the name are loaded in the background through [IconLoader] (key "pkg:<package>").
 */
object PkgFolders {

    private val pkgName = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$")
    private val parentAndroid = Regex("^.*/Android/(?:data|obb|media)$")
    private val parentData = Regex("^/data/(?:data|user/\\d+|user_de/\\d+)$")
    private val parentExpand = Regex("^/mnt/expand/[^/]+/(?:user|user_de)/\\d+$")
    private val parentMirror = Regex("^/data_mirror/(?:data_ce|data_de)/[^/]+/\\d+$")
    private val parentApp = Regex("^/data/app(?:/~~[^/]+)?$")

    /** The package a folder is named after, or null when the folder is not in one of the app-folder places. */
    fun packageOf(path: String): String? {
        if (path.startsWith("arc://")) return null
        val p = path.replace('\\', '/').trimEnd('/')
        val slash = p.lastIndexOf('/')
        if (slash <= 0) return null
        val name = p.substring(slash + 1)
        // /data/app/.../<package>-<random>: a package name never contains '-'
        val base = name.substringBefore('-')
        if (!base.contains('.') || !pkgName.matches(base)) return null
        val parent = p.substring(0, slash)
        if (parentApp.matches(parent)) return if (base.length < name.length) base else null
        if (name.length != base.length) return null
        if (parentAndroid.matches(parent) || parentData.matches(parent) ||
            parentExpand.matches(parent) || parentMirror.matches(parent)
        ) return base
        return null
    }

    fun key(pkg: String): String = "pkg:$pkg"

    /** The app is not installed (or not visible): the folder keeps its normal look. */
    fun isMissing(pkg: String): Boolean = IconLoader.isFailed(key(pkg))

    /** The app name, once it has been loaded. */
    fun labelOf(path: String): String? {
        val pkg = packageOf(path) ?: return null
        return IconLoader.extraOf(key(pkg))
    }

    /** Runs on a background thread. Also remembers the app name for [labelOf]. */
    @Suppress("DEPRECATION")
    fun produce(ctx: Context, pkg: String): Bitmap? {
        val pm = ctx.packageManager
        val info = try {
            pm.getApplicationInfo(pkg, 0)
        } catch (e: Exception) {
            return null
        }
        try {
            IconLoader.putExtra(key(pkg), info.loadLabel(pm).toString())
        } catch (e: Exception) {
            // no name: the folder just shows its item count
        }
        return info.loadIcon(pm).toBitmap(96, 96)
    }
}

/**
 * Is a ZIP / 7z / RAR protected with a password? Answers are remembered (path + size + date) and found on a background
 * thread, so scrolling a folder full of archives is not slowed down. The file list of such an archive can still be viewed
 * without the password; the password is only asked when a file inside is opened or extracted.
 */
object ArcLock {

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            r.run()
        }.apply { isDaemon = true; name = "arc-lock" }
    }
    private val main = Handler(Looper.getMainLooper())
    private val cache = LruCache<String, Boolean>(4000)

    private fun key(e: FileEntry) = e.path + "\u0000" + e.size + "\u0000" + e.modified

    /** Only archive formats that can hold a password are looked at (APK / JAR never do). */
    fun applies(e: FileEntry): Boolean {
        if (e.isDir || e.isUp || e.size < 22L || e.path.startsWith("arc://")) return false
        val type = Archives.detect(e) ?: return false
        if (type != ArchiveType.ZIP && type != ArchiveType.SEVENZ && type != ArchiveType.RAR) return false
        val x = e.ext
        return x != "apk" && x != "jar" && x != "apks" && x != "xapk"
    }

    /** Cached answer, or null when it is not known yet. */
    fun peek(e: FileEntry): Boolean? = cache.get(key(e))

    /** Finds the answer (unless [wanted] turns false before the work starts) and calls [done] on the UI thread. */
    fun request(e: FileEntry, wanted: () -> Boolean, done: (Boolean) -> Unit) {
        val k = key(e)
        val path = e.path
        executor.execute {
            if (!wanted()) return@execute
            val locked: Boolean = cache.get(k) ?: run {
                val type = Archives.detect(e)
                val v = type != null && Archives.isEncrypted(File(path), type)
                cache.put(k, v)
                v
            }
            main.post { done(locked) }
        }
    }
}

/** Draws [base] and a small black padlock with a white outline in its bottom right corner. */
class LockBadgeDrawable(private val base: Drawable) : Drawable() {

    override fun draw(canvas: Canvas) {
        val b = bounds
        base.setBounds(b.left, b.top, b.right, b.bottom)
        base.draw(canvas)
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        if (w <= 0f || h <= 0f) return
        val s = minOf(w, h) * 0.38f
        val x0 = b.left + w * 0.93f - s
        val y0 = b.top + h * 0.96f - s

        // body and shackle, first as a wide white outline, then in black
        val cx = x0 + s * 0.5f
        val cy = y0 + s * 0.31f
        val r = s * 0.22f
        val bodyL = x0 + s * 0.10f
        val bodyR = x0 + s * 0.90f
        val bodyT = y0 + s * 0.46f
        val bodyB = y0 + s * 0.98f
        val corner = s * 0.10f

        shackle.reset()
        shackle.moveTo(cx - r, bodyT + s * 0.02f)
        shackle.lineTo(cx - r, cy)
        oval.set(cx - r, cy - r, cx + r, cy + r)
        shackle.arcTo(oval, 180f, 180f)
        shackle.lineTo(cx + r, bodyT + s * 0.02f)

        halo.strokeWidth = s * 0.13f + s * 0.14f
        canvas.drawPath(shackle, halo)
        haloFill.strokeWidth = s * 0.14f
        oval.set(bodyL, bodyT, bodyR, bodyB)
        canvas.drawRoundRect(oval, corner, corner, haloFill)

        ink.strokeWidth = s * 0.13f
        canvas.drawPath(shackle, ink)
        canvas.drawRoundRect(oval, corner, corner, inkFill)
        // keyhole
        canvas.drawCircle(cx, bodyT + (bodyB - bodyT) * 0.42f, s * 0.07f, keyhole)
        canvas.drawRect(cx - s * 0.03f, bodyT + (bodyB - bodyT) * 0.42f, cx + s * 0.03f, bodyT + (bodyB - bodyT) * 0.74f, keyhole)
    }

    override fun setAlpha(alpha: Int) {
        base.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        base.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    override fun getIntrinsicWidth(): Int = base.intrinsicWidth

    override fun getIntrinsicHeight(): Int = base.intrinsicHeight

    // the same paints are reused by every icon (drawing happens on the UI thread only)
    private companion object {
        val shackle = Path()
        val oval = RectF()
        val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.parseColor("#111111")
            strokeCap = Paint.Cap.BUTT
        }
        val inkFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.parseColor("#111111")
        }
        val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.WHITE
            strokeCap = Paint.Cap.BUTT
        }
        val haloFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL_AND_STROKE
            color = Color.WHITE
            strokeJoin = Paint.Join.ROUND
        }
        val keyhole = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.WHITE
        }
    }
}
