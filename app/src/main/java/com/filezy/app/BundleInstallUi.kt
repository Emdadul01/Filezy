package com.filezy.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.Settings
import android.text.format.Formatter
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.graphics.drawable.toBitmap
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.util.zip.ZipFile
import kotlin.concurrent.thread

/** The app inside a bundle (APKS / XAPK / APKM). */
class BundleInfo(val label: String, val pkg: String, val version: String, val icon: Bitmap?) {
    companion object {
        private const val MAX_BASE = 400L * 1024 * 1024

        /** Unpacks the base APK to the cache to ask the system about it. Not for the UI thread. */
        fun read(ctx: Context, bundle: File): BundleInfo? = try {
            ZipFile(bundle).use { zf ->
                val apks = zf.entries().toList().filter { !it.isDirectory && it.name.lowercase().endsWith(".apk") }
                val base = apks.firstOrNull { it.name.substringAfterLast('/') == "base.apk" }
                    ?: apks.filter {
                        val n = it.name.substringAfterLast('/')
                        !n.startsWith("split_") && !n.startsWith("config.")
                    }.maxByOrNull { it.size }
                val png = zf.getEntry("icon.png")?.let { e -> zf.getInputStream(e).use { BitmapFactory.decodeStream(it) } }
                var info: BundleInfo? = null
                if (base != null && base.size <= MAX_BASE) {
                    val tmp = File.createTempFile("bundle", ".apk", ctx.cacheDir)
                    try {
                        zf.getInputStream(base).use { i -> tmp.outputStream().use { i.copyTo(it) } }
                        val pm = ctx.packageManager
                        val pi = pm.getPackageArchiveInfo(tmp.path, 0)
                        val ai = pi?.applicationInfo
                        if (pi != null && ai != null) {
                            ai.sourceDir = tmp.path
                            ai.publicSourceDir = tmp.path
                            info = BundleInfo(
                                ai.loadLabel(pm).toString(), pi.packageName, pi.versionName ?: "",
                                ai.loadIcon(pm).toBitmap(96, 96)
                            )
                        }
                    } finally {
                        tmp.delete()
                    }
                }
                info ?: png?.let { BundleInfo(bundle.name, "", "", it) }
            }
        } catch (e: Exception) {
            null
        }
    }
}

/** Filezy's own install screen for bundles: what will be installed, copy progress and the result. */
object BundleInstallUi {

    /** [onView] adds a "View contents" button. */
    fun show(a: Activity, f: File, onView: (() -> Unit)? = null) {
        val app = a.applicationContext
        val view = Views(a)
        view.text.text = Formatter.formatShortFileSize(a, f.length())
        view.bar.visibility = android.view.View.GONE
        val builder = MaterialAlertDialogBuilder(a)
            .setTitle(f.name)
            .setView(view.box)
            .setPositiveButton(R.string.install) { _, _ -> start(a, f, view.icon.drawable) }
            .setNegativeButton(R.string.cancel, null)
        if (onView != null) builder.setNeutralButton(R.string.view_contents) { _, _ -> onView() }
        val dialog = builder.create()
        dialog.show()
        thread {
            val info = BundleInfo.read(app, f) ?: return@thread
            a.runOnUiThread {
                if (a.isDestroyed || !dialog.isShowing) return@runOnUiThread
                info.icon?.let { view.icon.setImageBitmap(it) }
                dialog.setTitle(info.label)
                view.text.text = listOf(info.version, Formatter.formatShortFileSize(a, f.length()), info.pkg)
                    .filter { it.isNotEmpty() }.joinToString("  |  ")
            }
        }
    }

    private fun start(a: Activity, f: File, icon: android.graphics.drawable.Drawable?) {
        if (!a.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(a, R.string.install_allow, Toast.LENGTH_LONG).show()
            a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + a.packageName)))
            return
        }
        val app = a.applicationContext
        val view = Views(a)
        view.icon.setImageDrawable(icon)
        view.text.setText(R.string.installing)
        val job = Job()
        val dialog = MaterialAlertDialogBuilder(a)
            .setTitle(f.name)
            .setView(view.box)
            .setCancelable(false)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.open, null)
            .create()
        dialog.show()
        val cancel = dialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE)
        val open = dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE)
        open.visibility = android.view.View.GONE
        cancel.setOnClickListener { job.cancelled = true }

        fun finished(text: String) {
            view.bar.visibility = android.view.View.GONE
            view.text.text = text
            cancel.setText(R.string.close)
            cancel.isEnabled = true
            cancel.setOnClickListener { dialog.dismiss() }
        }

        job.listener = { _, pct ->
            a.runOnUiThread {
                view.bar.isIndeterminate = pct < 0
                if (pct >= 0) {
                    view.bar.progress = pct
                    view.text.text = a.getString(R.string.install_copying, pct)
                }
            }
        }
        thread {
            val err = ApkInstaller.installBundle(app, f, job, onCommit = {
                // copied: from here Android does the work, and it can no longer be cancelled from here
                a.runOnUiThread {
                    view.bar.isIndeterminate = true
                    view.text.setText(R.string.installing)
                    cancel.setText(R.string.install_hide)
                    cancel.setOnClickListener { dialog.dismiss() }
                }
            }) { ok, message, pkg ->
                // false = this screen is gone, so the receiver shows a toast instead
                if (a.isDestroyed || !dialog.isShowing) {
                    false
                } else {
                    finished(if (ok) a.getString(R.string.install_ok) else a.getString(R.string.install_failed, message))
                    val launch = if (ok) a.packageManager.getLaunchIntentForPackage(pkg) else null
                    if (launch != null) {
                        open.visibility = android.view.View.VISIBLE
                        open.setOnClickListener {
                            dialog.dismiss()
                            a.startActivity(launch)
                        }
                    }
                    true
                }
            }
            if (err != null) {
                a.runOnUiThread {
                    if (a.isDestroyed || !dialog.isShowing) return@runOnUiThread
                    if (job.cancelled) dialog.dismiss() else finished(a.getString(R.string.install_failed, err))
                }
            }
        }
    }

    private class Views(private val a: Activity) {
        private fun dp(v: Int) = (v * a.resources.displayMetrics.density).toInt()

        val icon = ImageView(a)
        val text = TextView(a)
        val bar = ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            isIndeterminate = true
        }
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(16), dp(24), dp(8))
            addView(icon, LinearLayout.LayoutParams(dp(56), dp(56)))
            addView(text)
            addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }
}
