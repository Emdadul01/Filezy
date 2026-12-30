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
import com.filezy.app.github.TokenStore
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
 *    pre-release "ci-latest" as "Filezy-<version>-dev<N>.apk". (Actions artifacts themselves cannot be
 *    downloaded without a GitHub login, a pre-release asset can.) It also looks at the latest Release, and offers
 *    that one when its version is higher than the CI build's.
 *  Neither channel needs a login.
 */
object Updater {
    /** The GitHub repository that Filezy updates itself from. */
    const val REPO = "Emdadul01/Filezy"

    const val CHANNEL_RELEASE = 0
    const val CHANNEL_CI = 1

    private const val AUTO_INTERVAL_MS = 6L * 60 * 60 * 1000
    private val CI_NAME = Regex("^Filezy-(.+-dev\\d+)\\.apk$")

    @Volatile
    private var autoChecked = false

    /**
     * One entry of the change list: a CI build or a release, with what changed in it. [groups] is New / Fixes / Changes
     * in that order, each with its lines. [build] is 0 for a release.
     */
    class Entry(
        val kind: String,
        val version: String,
        val build: Long,
        val timeMs: Long,
        val intro: String,
        val groups: List<Pair<String, List<String>>>
    )

    class Update(
        val channel: Int,
        val label: String,
        val notes: String,
        val url: String,
        val size: Long,
        /** The change list read from [notes], newest first (empty when the notes are not in the structured format). */
        val entries: List<Entry> = emptyList(),
        /** The GitHub page of this release. */
        val page: String = "",
        /** The version name of the new version, for example 0.27. */
        val version: String = "",
        /** The build number of the new version (CI builds), 0 for a release. */
        val build: Long = 0L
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

    /** Positive when [a] is newer than [b]. Order: 1.0 < 1.1-dev1 < 1.1-dev2 < 1.1 (release) < 1.2-dev1. */
    fun compareVersions(a: String, b: String): Int {
        fun numbers(v: String) = Regex("\\d+").findAll(v.substringBefore("-dev")).map { it.value.toLongOrNull() ?: 0L }.toList()
        fun dev(v: String) = if (v.contains("-dev")) v.substringAfter("-dev").toLongOrNull() ?: 0L else Long.MAX_VALUE
        val x = numbers(a)
        val y = numbers(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val c = x.getOrElse(i) { 0L }.compareTo(y.getOrElse(i) { 0L })
            if (c != 0) return c
        }
        return dev(a).compareTo(dev(b))
    }

    // ---------------------------------------------------------------- GitHub requests

    private const val API_HOST = "api.github.com"

    private fun connect(url: String, accept: String, token: String? = null): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15000
        c.readTimeout = 30000
        c.instanceFollowRedirects = false
        c.setRequestProperty("User-Agent", "Filezy-Updater")
        c.setRequestProperty("Accept", accept)
        c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        if (!token.isNullOrEmpty()) c.setRequestProperty("Authorization", "Bearer $token")
        return c
    }

    /** GET [url] and follow redirects (GitHub sends file downloads to another host). The token only goes to the API host. */
    private fun get(url: String, accept: String, token: String? = null): HttpURLConnection {
        var u = url
        for (hop in 0 until 6) {
            val c = connect(u, accept, if (URL(u).host == API_HOST) token else null)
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

    /** Where [url] redirects to (null when it does not redirect). Throws nothing for 404, returns null. */
    private fun redirectOf(url: String): String? {
        val c = connect(url, "text/html")
        try {
            val code = c.responseCode
            if (code !in 300..399) return null
            val loc = c.getHeaderField("Location") ?: return null
            return URL(URL(url), loc).toString()
        } finally {
            c.disconnect()
        }
    }

    /** Page text of a normal github.com web page, or null when it does not exist (404). */
    private fun pageText(url: String): String? {
        val c = get(url, "text/html")
        try {
            val code = c.responseCode
            if (code == 404) return null
            if (code !in 200..299) throw RuntimeException("GitHub said $code")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    /** The GitHub API. Uses the saved GitHub login when there is one (a much higher limit), and retries without it if GitHub refuses it. */
    private fun getJson(ctx: Context, url: String): Any? {
        val token = TokenStore.token(ctx)
        val first = apiOnce(url, token)
        if (first.first == 401 && !token.isNullOrEmpty()) {
            val second = apiOnce(url, null)
            return parseApi(second.first, second.second)
        }
        return parseApi(first.first, first.second)
    }

    private fun apiOnce(url: String, token: String?): Pair<Int, String> {
        val c = get(url, "application/vnd.github+json", token)
        try {
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            return Pair(code, text)
        } finally {
            c.disconnect()
        }
    }

    private fun parseApi(code: Int, text: String): Any? {
        if (code in 200..299) return MiniJson.parse(text)
        val msg = try {
            MiniJson.parse(text).jMap().jStr("message")
        } catch (e: Exception) {
            ""
        }
        val tip = if (msg.contains("rate limit", ignoreCase = true)) {
            "\n\nGitHub allows only a few checks per hour from one network. Try again later, or sign in to GitHub (menu > Push folder to GitHub) for a higher limit."
        } else {
            ""
        }
        throw RuntimeException("GitHub said $code" + (if (msg.isNotEmpty()) ": $msg" else "") + tip)
    }

    // ---------------------------------------------------------------- check

    /** Blocking, call from a background thread. */
    fun lookup(ctx: Context, channel: Int): Result {
        val r = try {
            if (channel == CHANNEL_CI) checkCiAndRelease(ctx) else checkRelease(ctx).let { r ->
                // do not offer a release that Android would refuse to install
                if (r.update != null && !canGoOverInstalled(ctx, r.update)) Result(null, null, r.latest) else r
            }
        } catch (e: Exception) {
            Result(null, e.message ?: e.javaClass.simpleName, "")
        }
        if (r.error == null) savePending(ctx, r.update)
        return r
    }

    /**
     * CI type: check the CI build and also the latest Release. The Release wins only when its version is higher than
     * the CI one (for example 1.6 is released while the newest CI build is still 1.5).
     */
    private fun checkCiAndRelease(ctx: Context): Result {
        val ci = try {
            checkCi(ctx)
        } catch (e: Exception) {
            Result(null, e.message ?: e.javaClass.simpleName, "")
        }
        val rel = try {
            checkRelease(ctx)
        } catch (e: Exception) {
            null
        }
        val release = rel?.update
        if (release == null || !canGoOverInstalled(ctx, release)) {
            // Make Release removes the CI builds: no CI build + a good release check = up to date, not an error
            return if (ci.error == noCiYet().error && rel != null && rel.error == null) Result(null, null, rel.latest) else ci
        }
        val build = ci.update
        if (build != null && compareVersions(build.version, release.version) >= 0) return ci
        return Result(release, null, release.version)
    }

    /**
     * Android refuses to install a lower build number. The build number is the minutes since 1970, so a release
     * made before the installed build cannot be installed over it. Unknown release time = let it try.
     */
    private fun canGoOverInstalled(ctx: Context, u: Update): Boolean {
        val time = u.entries.firstOrNull()?.timeMs ?: 0L
        return time == 0L || time / 60000L >= installedCode(ctx)
    }

    // ---------------------------------------------------------------- the update waiting to be installed

    /** Remembered so the banner is still there after the app restarts. */
    private fun savePending(ctx: Context, u: Update?) {
        Prefs(ctx).updatePending = if (u == null) "" else org.json.JSONObject()
            .put("channel", u.channel).put("label", u.label).put("notes", u.notes).put("url", u.url)
            .put("size", u.size).put("page", u.page).put("version", u.version).put("build", u.build)
            .toString()
    }

    /** The saved update, or null when there is none or it is already installed. */
    fun pending(ctx: Context): Update? = try {
        val prefs = Prefs(ctx)
        val j = org.json.JSONObject(prefs.updatePending)
        val channel = j.getInt("channel")
        val version = j.getString("version")
        val build = j.getLong("build")
        val newer = if (channel == CHANNEL_CI) build > installedCode(ctx) else compareVersions(version, installedName(ctx)) > 0
        val notes = j.getString("notes")
        // with update type CI, a Release can be the waiting update too
        val releaseOnCi = channel == CHANNEL_RELEASE && prefs.updateChannel == CHANNEL_CI
        if (!newer || (channel != prefs.updateChannel && !releaseOnCi)) null else Update(
            channel, j.getString("label"), notes, j.getString("url"), j.getLong("size"),
            parseNotes(notes), j.getString("page"), version, build
        ).takeIf { !releaseOnCi || canGoOverInstalled(ctx, it) }
    } catch (e: Exception) {
        null
    }

    /** Shows or hides the "new version" bar at the top of the screen (screens without the bar are skipped). */
    fun refreshBanner(a: Activity) {
        val bar = a.findViewById<android.view.View>(R.id.updateBanner) ?: return
        val u = pending(a)
        bar.visibility = if (u == null) android.view.View.GONE else android.view.View.VISIBLE
        if (u == null) return
        a.findViewById<TextView>(R.id.updateBannerText).text = a.getString(R.string.update_banner, u.version)
        bar.setOnClickListener {
            // CI files are replaced by every build, so fetch a fresh link first
            if (u.channel == CHANNEL_CI) checkNow(a, Prefs(a), silent = false) else showUpdate(a, u)
        }
    }

    /**
     * "What's new" for a release (best effort, only shown in the "Update available" box). The release carries a small
     * notes.md file (a normal download, no API limit); the API text is the second choice.
     */
    private fun notesFor(ctx: Context, tag: String): String {
        try {
            val c = get("https://github.com/$REPO/releases/download/$tag/notes.md", "text/plain")
            try {
                if (c.responseCode in 200..299) {
                    val t = c.inputStream.bufferedReader().use { it.readText() }.take(20000)
                    if (t.isNotBlank()) return t.trim()
                }
            } finally {
                c.disconnect()
            }
        } catch (e: Exception) {
            // fall through to the API
        }
        return try {
            getJson(ctx, "https://api.github.com/repos/$REPO/releases/tags/$tag").jMap().jStr("body").trim()
        } catch (e: Exception) {
            ""
        }
    }

    private class Draft(val head: String) {
        val intro = StringBuilder()
        val groups = LinkedHashMap<String, MutableList<String>>()
        var current: MutableList<String>? = null
        var introDone = false
    }

    private fun parseTime(s: String): Long = try {
        java.time.LocalDateTime.parse(s.substring(0, 16).replace(' ', 'T')).toInstant(java.time.ZoneOffset.UTC).toEpochMilli()
    } catch (e: Exception) {
        0L
    }

    /**
     * Reads the notes.md written by the workflows:
     *   ### Build 29961800 · v0.27 · 2026-12-20 04:30 UTC · abc1234     (CI, one per build, newest first)
     *   ### Release v0.27 · 2026-12-20 04:30 UTC                         (a release)
     *   [a description]  then  #### New / #### Fixes / #### Changes  with "- " lines. "---" ends the entry's text.
     */
    fun parseNotes(text: String): List<Entry> {
        val drafts = ArrayList<Draft>()
        var d: Draft? = null
        for (raw in text.lines()) {
            val line = raw.trimEnd()
            if (line.startsWith("### Build ") || line.startsWith("### Release ")) {
                d = Draft(line.substring(4).trim())
                drafts.add(d)
                continue
            }
            val cur = d ?: continue
            when {
                line.startsWith("#### ") -> {
                    val name = line.substring(5).trim()
                    val list = cur.groups.getOrPut(name) { ArrayList() }
                    cur.current = list
                    cur.introDone = true
                }
                line == "---" -> {
                    cur.current = null
                    cur.introDone = true
                }
                line.startsWith("- ") -> cur.current?.add(line.substring(2).trim())
                cur.introDone -> {}
                line.isBlank() -> if (cur.intro.isNotEmpty() && !cur.intro.endsWith("\n\n")) cur.intro.append("\n")
                else -> {
                    if (cur.intro.isNotEmpty() && !cur.intro.endsWith("\n")) cur.intro.append("\n")
                    cur.intro.append(line.trim())
                }
            }
        }
        val dateShape = Regex("^\\d{4}-\\d\\d-\\d\\d \\d\\d:\\d\\d.*")
        val versionShape = Regex("^v\\d.*")
        val out = ArrayList<Entry>()
        for (x in drafts) {
            val parts = x.head.split(" \u00B7 ").map { it.trim() }
            val kind = parts[0].substringBefore(' ')
            val first = parts[0].substringAfter(' ', "")
            var version = ""
            var build = 0L
            var time = 0L
            if (kind == "Build") build = first.toLongOrNull() ?: 0L else version = first.removePrefix("v")
            for (p in parts.drop(1)) {
                if (versionShape.matches(p)) version = p.removePrefix("v") else if (dateShape.matches(p)) time = parseTime(p)
            }
            val groups = ArrayList<Pair<String, List<String>>>()
            for (g in listOf("New", "Fixes", "Changes")) {
                val items = x.groups[g]
                if (items != null && items.isNotEmpty()) groups.add(Pair(g, items.toList()))
            }
            for ((name, items) in x.groups) {
                if (name !in listOf("New", "Fixes", "Changes") && items.isNotEmpty()) groups.add(Pair(name, items.toList()))
            }
            out.add(Entry(kind, version, build, time, x.intro.toString().trim(), groups))
        }
        return out
    }

    /** Release text is Markdown; make it easy to read in a plain dialog. */
    fun plainNotes(t: String): String =
        t.lines()
            .filter { it.trim() != "---" }
            .joinToString("\n") { line ->
                var x = line.trimEnd().replace(Regex("^#{1,6}\\s*"), "").replace("**", "").replace("`", "")
                if (x.startsWith("- ")) x = "\u2022 " + x.substring(2)
                x
            }
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()

    private fun checkRelease(ctx: Context): Result {
        // 1) the normal web pages: GitHub does not count them against the small API limit
        val web = try {
            webRelease(ctx)
        } catch (e: Exception) {
            null
        }
        if (web != null) return web
        // 2) the API
        val j = getJson(ctx, "https://api.github.com/repos/$REPO/releases/latest").jMap()
        val tag = j.jStr("tag_name")
        if (tag.isEmpty()) return Result(null, "No release has been published yet", "")
        val asset = j["assets"].jList().map { it.jMap() }.firstOrNull { it.jStr("name").lowercase().endsWith(".apk") }
            ?: return Result(null, "Release $tag has no APK file", tag)
        if (compareVersions(tag, installedName(ctx)) <= 0) return Result(null, null, tag)
        val name = j.jStr("name").ifEmpty { "Filezy $tag" }
        val body = j.jStr("body").trim()
        return Result(
            Update(
                CHANNEL_RELEASE, name, body, asset.jStr("browser_download_url"), asset.jLong("size"),
                parseNotes(body), "https://github.com/$REPO/releases/tag/" + java.net.URLEncoder.encode(tag, "UTF-8"),
                tag.removePrefix("v")
            ),
            null, tag
        )
    }

    /** Null = the web pages did not give a clear answer (use the API instead). */
    private fun webRelease(ctx: Context): Result? {
        val loc = redirectOf("https://github.com/$REPO/releases/latest") ?: return null
        val raw = loc.substringAfter("/releases/tag/", "").substringBefore('?').trim('/')
        if (raw.isEmpty()) return Result(null, "No release has been published yet", "")
        val tag = java.net.URLDecoder.decode(raw, "UTF-8")
        if (compareVersions(tag, installedName(ctx)) <= 0) return Result(null, null, tag)
        val html = pageText("https://github.com/$REPO/releases/expanded_assets/$raw") ?: return null
        val file = Regex("/releases/download/" + Regex.escape(raw) + "/([^\"?#<>\\s]+?\\.apk)").find(html)?.groupValues?.get(1)
            ?: return null
        val notes = notesFor(ctx, raw)
        return Result(
            Update(
                CHANNEL_RELEASE, "Filezy $tag", notes, "https://github.com/$REPO/releases/download/$raw/$file", 0L,
                parseNotes(notes), "https://github.com/$REPO/releases/tag/$raw", tag.removePrefix("v")
            ),
            null, tag
        )
    }

    private fun checkCi(ctx: Context): Result {
        val web = try {
            webCi(ctx)
        } catch (e: Exception) {
            null
        }
        if (web != null) return web
        val j = try {
            getJson(ctx, "https://api.github.com/repos/$REPO/releases/tags/ci-latest").jMap()
        } catch (e: RuntimeException) {
            if (e.message?.contains("404") == true) return noCiYet()
            throw e
        }
        val names = j["assets"].jList().map { it.jMap() }
        return pickCi(ctx, names.map { Triple(it.jStr("name"), it.jStr("browser_download_url"), it.jLong("size")) }) { j.jStr("body").trim() }
    }

    private fun noCiYet() = Result(
        null,
        "No CI build has been published yet. Push a commit to the main branch and wait for \"Build Filezy CI\" to finish.",
        ""
    )

    private fun webCi(ctx: Context): Result? {
        val html = pageText("https://github.com/$REPO/releases/expanded_assets/ci-latest") ?: return noCiYet()
        val files = Regex("/releases/download/ci-latest/([^\"?#<>\\s]+?\\.apk)").findAll(html).map { it.groupValues[1] }.distinct().toList()
        if (files.isEmpty()) return null
        val assets = files.map { Triple(it, "https://github.com/$REPO/releases/download/ci-latest/$it", 0L) }
        return pickCi(ctx, assets) { notesFor(ctx, "ci-latest") }
    }

    /** From (file name, url, size) take the CI build with the highest version (-dev number). */
    private fun pickCi(ctx: Context, assets: List<Triple<String, String, Long>>, notes: () -> String): Result {
        var best: Triple<String, String, Long>? = null
        var bestVer = ""
        for (a in assets) {
            val m = CI_NAME.matchEntire(a.first) ?: continue
            val v = m.groupValues[1]
            if (best == null || compareVersions(v, bestVer) > 0) {
                best = a
                bestVer = v
            }
        }
        val asset = best ?: return Result(null, "The CI release has no APK yet (a build may be running). Try again in a few minutes.", "")
        // the file name has no build number: Android's versionCode is read from the change list
        val text = notes()
        val entries = parseNotes(text)
        val code = entries.firstOrNull { it.kind == "Build" && it.version == bestVer }?.build
            ?: return Result(null, "The CI change list is not ready yet. Try again in a few minutes.", "")
        if (code <= installedCode(ctx)) return Result(null, null, bestVer)
        return Result(
            Update(
                CHANNEL_CI, "Filezy $bestVer", text, asset.second, asset.third,
                entries, "https://github.com/$REPO/releases/tag/ci-latest", bestVer, code
            ),
            null, bestVer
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
            Toast.makeText(a, R.string.update_allow, Toast.LENGTH_LONG).show()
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
        refreshBanner(a)
        UpdateWatch.askPermission(a, prefs)
        if (!prefs.updateAuto || autoChecked) return
        val now = System.currentTimeMillis()
        if (now - prefs.updateLastCheck < AUTO_INTERVAL_MS) return
        autoChecked = true
        checkNow(a, prefs, silent = true)
    }

    fun checkNow(a: Activity, prefs: Prefs, silent: Boolean) {
        val channel = prefs.updateChannel
        if (!silent) Toast.makeText(a, R.string.update_checking, Toast.LENGTH_SHORT).show()
        thread {
            val r = lookup(a, channel)
            if (r.error == null) prefs.updateLastCheck = System.currentTimeMillis()
            a.runOnUiThread {
                if (a.isFinishing || a.isDestroyed) return@runOnUiThread
                refreshBanner(a)
                when {
                    // the automatic check only shows the bar, no popup
                    silent -> {}
                    r.update != null -> showUpdate(a, r.update)
                    r.error != null -> MaterialAlertDialogBuilder(a)
                        .setTitle(R.string.update_check_failed)
                        .setMessage(r.error)
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                    else -> Toast.makeText(
                        a, if (r.latest.isEmpty()) a.getString(R.string.update_current, installedName(a))
                        else a.getString(R.string.update_current_latest, installedName(a), r.latest),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun showUpdate(a: Activity, u: Update) {
        UpdateSheet.show(a, u) { startDownload(a, u) }
    }

    private fun startDownload(a: Activity, u: Update) {
        val density = a.resources.displayMetrics.density
        val pad = (24 * density).toInt()
        val text = TextView(a).apply { this.text = a.getString(R.string.update_starting) }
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
            .setTitle(R.string.update_downloading)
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
                        .setTitle(R.string.update_failed)
                        .setMessage(e.message ?: e.javaClass.simpleName)
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            }
        }
    }
}
