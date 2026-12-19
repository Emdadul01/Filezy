package com.filezy.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import com.filezy.app.github.MiniJson
import com.filezy.app.github.jBool
import com.filezy.app.github.jList
import com.filezy.app.github.jLong
import com.filezy.app.github.jMap
import com.filezy.app.github.jStr
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipFile
import kotlin.concurrent.thread

/**
 * Updates straight from GitHub (Settings > Updates).
 *  - Release channel: the newest GitHub Release, its .apk file (made by the "Make Release" workflow).
 *  - CI channel: the newest build of the "Build Filezy CI" workflow. That workflow keeps it on the rolling
 *    pre-release "ci-latest" as "Filezy-<version>-ci-<versionCode>.apk". (Actions artifacts themselves cannot be
 *    downloaded without a GitHub login, a pre-release asset can.)
 *  Neither channel needs a login.
 */
object Updater {
    /** The GitHub repository that Filezy updates itself from. */
    const val REPO = "Emdadul01/Filezy"

    const val CHANNEL_RELEASE = 0
    const val CHANNEL_CI = 1

    private const val AUTO_INTERVAL_MS = 6L * 60 * 60 * 1000
    private val CI_NAME = Regex("^Filezy-(.+)-ci-(\\d+)\\.apk$")

    @Volatile
    private var autoChecked = false

    class Update(
        val channel: Int,
        val label: String,
        val notes: String,
        val url: String,
        val size: Long
    )

    class Result(val update: Update?, val error: String?, val latest: String)

    // ---------------------------------------------------------------- installed app

    private fun info(ctx: Context) = ctx.packageManager.getPackageInfo(ctx.packageName, 0)

    fun installedName(ctx: Context): String = try {
        info(ctx).versionName ?: "?"
    } catch (e: Exception) {
        "?"
    }

    fun installedCode(ctx: Context): Long = try {
        PackageInfoCompat.getLongVersionCode(info(ctx))
    } catch (e: Exception) {
        0L
    }

    /** Numbers in a version ("0.26", "v1.2.3-dev") compared one by one. Positive when [a] is newer than [b]. */
    fun compareVersions(a: String, b: String): Int {
        val x = Regex("\\d+").findAll(a).map { it.value.toLongOrNull() ?: 0L }.toList()
        val y = Regex("\\d+").findAll(b).map { it.value.toLongOrNull() ?: 0L }.toList()
        for (i in 0 until maxOf(x.size, y.size)) {
            val c = (x.getOrElse(i) { 0L }).compareTo(y.getOrElse(i) { 0L })
            if (c != 0) return c
        }
        return 0
    }

    // ---------------------------------------------------------------- GitHub requests

    private fun connect(url: String, accept: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000
        c.readTimeout = 30000
        c.instanceFollowRedirects = false
        c.setRequestProperty("User-Agent", "Filezy-Updater")
        c.setRequestProperty("Accept", accept)
        c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        return c
    }

    /** GET [url] and follow redirects (GitHub sends file downloads to another host). */
    private fun get(url: String, accept: String): HttpURLConnection {
        var u = url
        for (hop in 0 until 6) {
            val c = connect(u, accept)
            val code = c.responseCode
            if (code in 300..399) {
                val loc = c.getHeaderField("Location") ?: throw RuntimeException("Redirect without a location")
                c.disconnect()
                u = URL(URL(u), loc).toString()
                continue
            }
            return c
        }
        throw RuntimeException("Too many redirects")
    }

    private fun getJson(url: String): Any? {
        val c = get(url, "application/vnd.github+json")
        try {
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                val msg = try {
                    MiniJson.parse(text).jMap().jStr("message")
                } catch (e: Exception) {
                    ""
                }
                throw RuntimeException("GitHub said $code" + (if (msg.isNotEmpty()) ": $msg" else ""))
            }
            return MiniJson.parse(text)
        } finally {
            c.disconnect()
        }
    }

    // ---------------------------------------------------------------- check

    /** Blocking, call from a background thread. */
    fun lookup(ctx: Context, channel: Int): Result {
        return try {
            if (channel == CHANNEL_CI) checkCi(ctx) else checkRelease(ctx)
        } catch (e: Exception) {
            Result(null, e.message ?: e.javaClass.simpleName, "")
        }
    }

    private fun checkRelease(ctx: Context): Result {
        val j = getJson("https://api.github.com/repos/$REPO/releases/latest").jMap()
        val tag = j.jStr("tag_name")
        if (tag.isEmpty()) return Result(null, "No release has been published yet", "")
        val asset = j["assets"].jList().map { it.jMap() }.firstOrNull { it.jStr("name").lowercase().endsWith(".apk") }
            ?: return Result(null, "Release $tag has no APK file", tag)
        if (compareVersions(tag, installedName(ctx)) <= 0) return Result(null, null, tag)
        val name = j.jStr("name").ifEmpty { "Filezy $tag" }
        return Result(
            Update(CHANNEL_RELEASE, name, j.jStr("body").trim(), asset.jStr("browser_download_url"), asset.jLong("size")),
            null, tag
        )
    }

    private fun checkCi(ctx: Context): Result {
        val j = try {
            getJson("https://api.github.com/repos/$REPO/releases/tags/ci-latest").jMap()
        } catch (e: RuntimeException) {
            if (e.message?.contains("404") == true) {
                return Result(null, "No CI build has been published yet. Push a commit to the main branch and wait for \"Build Filezy CI\" to finish.", "")
            }
            throw e
        }
        var bestCode = -1L
        var best: Map<String, Any?>? = null
        var bestVer = ""
        for (a in j["assets"].jList().map { it.jMap() }) {
            val m = CI_NAME.matchEntire(a.jStr("name")) ?: continue
            val code = m.groupValues[2].toLongOrNull() ?: continue
            if (code > bestCode) {
                bestCode = code
                best = a
                bestVer = m.groupValues[1]
            }
        }
        val asset = best ?: return Result(null, "The CI release has no APK yet (a build may be running). Try again in a few minutes.", "")
        val label = "$bestVer (CI build $bestCode)"
        if (bestCode <= installedCode(ctx)) return Result(null, null, label)
        return Result(
            Update(CHANNEL_CI, "Filezy $bestVer (CI build)", j.jStr("body").trim(), asset.jStr("browser_download_url"), asset.jLong("size")),
            null, label
        )
    }

    // ---------------------------------------------------------------- download

    /** Blocking. Returns the ready .apk. [progress] gets (bytesDone, bytesTotal or -1). */
    fun download(ctx: Context, u: Update, cancelled: () -> Boolean, progress: (Long, Long) -> Unit): File {
        val dir = File(ctx.cacheDir, "updates")
        dir.mkdirs()
        dir.listFiles()?.forEach { it.delete() }
        val raw = File(dir, "download.bin")
        val c = get(u.url, "application/octet-stream")
        try {
            val code = c.responseCode
            if (code !in 200..299) throw RuntimeException("Download failed (HTTP $code)")
            val total = c.contentLengthLong.takeIf { it > 0 } ?: u.size.takeIf { it > 0 } ?: -1L
            var done = 0L
            c.inputStream.use { ins ->
                FileOutputStream(raw).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (cancelled()) throw RuntimeException("Cancelled")
                        val n = ins.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        progress(done, total)
                    }
                }
            }
        } finally {
            c.disconnect()
        }
        return toApk(raw, File(dir, "Filezy-update.apk"))
    }

    /**
     * The download is normally the .apk itself. If it is a .zip with the .apk inside, that works too: an APK has
     * AndroidManifest.xml at the top, a zip around it does not.
     */
    private fun toApk(raw: File, out: File): File {
        var isApk = false
        var inner: String? = null
        try {
            ZipFile(raw).use { z ->
                isApk = z.getEntry("AndroidManifest.xml") != null
                if (!isApk) {
                    inner = z.entries().toList().firstOrNull { !it.isDirectory && it.name.lowercase().endsWith(".apk") }?.name
                    if (inner != null) {
                        z.getInputStream(z.getEntry(inner)).use { ins -> FileOutputStream(out).use { ins.copyTo(it) } }
                    }
                }
            }
        } catch (e: Exception) {
            throw RuntimeException("The downloaded file is not an APK")
        }
        if (isApk) {
            if (!raw.renameTo(out)) raw.copyTo(out, overwrite = true)
        } else if (inner == null) {
            throw RuntimeException("No APK found in the download")
        }
        raw.delete()
        return out
    }

    // ---------------------------------------------------------------- install

    fun install(a: Activity, apk: File) {
        if (!a.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(a, "Allow Filezy to install apps, then tap Update again", Toast.LENGTH_LONG).show()
            a.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + a.packageName))
            )
            return
        }
        val uri = FileProvider.getUriForFile(a, a.packageName + ".fileprovider", apk)
        a.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        )
    }

    // ---------------------------------------------------------------- screens

    /** At most once per app start and every 6 hours; stays silent unless a newer version exists. */
    fun autoCheck(a: Activity, prefs: Prefs) {
        if (!prefs.updateAuto || autoChecked) return
        val now = System.currentTimeMillis()
        if (now - prefs.updateLastCheck < AUTO_INTERVAL_MS) return
        autoChecked = true
        checkNow(a, prefs, silent = true)
    }

    fun checkNow(a: Activity, prefs: Prefs, silent: Boolean) {
        val channel = prefs.updateChannel
        if (!silent) Toast.makeText(a, "Checking for updates...", Toast.LENGTH_SHORT).show()
        thread {
            val r = lookup(a, channel)
            if (r.error == null) prefs.updateLastCheck = System.currentTimeMillis()
            a.runOnUiThread {
                if (a.isFinishing || a.isDestroyed) return@runOnUiThread
                when {
                    r.update != null -> showUpdate(a, r.update)
                    silent -> {}
                    r.error != null -> MaterialAlertDialogBuilder(a)
                        .setTitle("Update check failed")
                        .setMessage(r.error)
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                    else -> Toast.makeText(
                        a, "Filezy is up to date (" + installedName(a) + (if (r.latest.isNotEmpty()) ", latest: " + r.latest else "") + ")",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun showUpdate(a: Activity, u: Update) {
        val notes = if (u.notes.length > 1500) u.notes.take(1500) + "..." else u.notes
        val sizeText = if (u.size > 0) " (" + android.text.format.Formatter.formatFileSize(a, u.size) + ")" else ""
        MaterialAlertDialogBuilder(a)
            .setTitle("Update available")
            .setMessage(u.label + sizeText + "\nInstalled: " + installedName(a) + "\n\n" + notes)
            .setPositiveButton("Download and install") { _, _ -> startDownload(a, u) }
            .setNegativeButton("Later", null)
            .show()
    }

    private fun startDownload(a: Activity, u: Update) {
        val density = a.resources.displayMetrics.density
        val pad = (24 * density).toInt()
        val text = TextView(a).apply { this.text = "Starting..." }
        val bar = ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            max = 1000
        }
        val box = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad / 2)
            addView(text)
            addView(bar)
        }
        val stop = java.util.concurrent.atomic.AtomicBoolean(false)
        val dialog = MaterialAlertDialogBuilder(a)
            .setTitle("Downloading update")
            .setView(box)
            .setCancelable(false)
            .setNegativeButton(R.string.cancel) { _, _ -> stop.set(true) }
            .show()
        thread {
            try {
                val apk = download(a, u, { stop.get() }) { done, total ->
                    a.runOnUiThread {
                        val fmt = { n: Long -> android.text.format.Formatter.formatShortFileSize(a, n) }
                        if (total > 0) {
                            bar.isIndeterminate = false
                            bar.progress = (done * 1000 / total).toInt().coerceIn(0, 1000)
                            text.text = fmt(done) + " / " + fmt(total)
                        } else {
                            text.text = fmt(done)
                        }
                    }
                }
                a.runOnUiThread {
                    dialog.dismiss()
                    if (!a.isFinishing && !a.isDestroyed) install(a, apk)
                }
            } catch (e: Exception) {
                a.runOnUiThread {
                    dialog.dismiss()
                    if (stop.get() || a.isFinishing || a.isDestroyed) return@runOnUiThread
                    MaterialAlertDialogBuilder(a)
                        .setTitle("Update failed")
                        .setMessage(e.message ?: e.javaClass.simpleName)
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            }
        }
    }
}
