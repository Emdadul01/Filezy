package com.filezy.app

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.os.Environment
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale
import kotlin.concurrent.thread
import android.app.job.JobService as AndroidJobService

/** One automation rule: "in this folder, files like this (and older than N days) -> delete / move / copy". */
class Rule(
    var id: String,
    var name: String,
    var enabled: Boolean,
    var source: String,
    var subfolders: Boolean,
    var kind: Int,            // see KIND_*
    var ext: String,          // KIND_EXT: comma separated extensions
    var nameContains: String, // only files whose name contains this (empty = any)
    var olderDays: Int,       // 0 = any age
    var minSizeMb: Int,       // 0 = any size
    var action: Int,          // ACTION_*
    var dest: String,         // folder for move / copy
    var lastRun: Long,
    var lastText: String
) {
    companion object {
        const val KIND_ANY = 0
        const val KIND_IMAGES = 1
        const val KIND_VIDEOS = 2
        const val KIND_AUDIO = 3
        const val KIND_DOCS = 4
        const val KIND_ARCHIVES = 5
        const val KIND_APK = 6
        const val KIND_SCREENSHOTS = 7
        const val KIND_EXT = 8

        const val ACTION_DELETE = 0
        const val ACTION_MOVE = 1
        const val ACTION_COPY = 2

        fun newId(): String = System.currentTimeMillis().toString(36) + (Math.random() * 1000).toInt().toString(36)

        fun fromJson(o: JSONObject): Rule = Rule(
            o.optString("id", newId()), o.optString("name", ""), o.optBoolean("enabled", true), o.optString("source", ""),
            o.optBoolean("sub", false), o.optInt("kind", 0), o.optString("ext", ""), o.optString("contains", ""),
            o.optInt("days", 0), o.optInt("minMb", 0), o.optInt("action", 0), o.optString("dest", ""),
            o.optLong("lastRun", 0L), o.optString("lastText", "")
        )
    }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("enabled", enabled).put("source", source).put("sub", subfolders)
        .put("kind", kind).put("ext", ext).put("contains", nameContains).put("days", olderDays).put("minMb", minSizeMb)
        .put("action", action).put("dest", dest).put("lastRun", lastRun).put("lastText", lastText)
}

object AutomationStore {
    fun load(ctx: Context): MutableList<Rule> {
        val res = ArrayList<Rule>()
        try {
            val arr = JSONArray(Prefs(ctx).autoRules)
            for (i in 0 until arr.length()) res.add(Rule.fromJson(arr.getJSONObject(i)))
        } catch (e: Exception) {
            // damaged text: start with no rules
        }
        return res
    }

    fun save(ctx: Context, rules: List<Rule>) {
        val arr = JSONArray()
        for (r in rules) arr.put(r.toJson())
        Prefs(ctx).autoRules = arr.toString()
    }
}

/** Finds the files a rule applies to, and does the work. */
object AutomationRunner {

    private const val SCAN_LIMIT = 500_000
    private val IMAGES = setOf("jpg", "jpeg", "png", "gif", "bmp", "webp", "heic", "heif")
    private val VIDEOS = setOf("mp4", "mkv", "avi", "mov", "3gp", "webm", "flv", "wmv", "m4v")
    private val AUDIO = setOf("mp3", "wav", "flac", "aac", "ogg", "m4a", "opus", "wma", "amr")
    private val DOCS = setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "rtf", "odt", "csv", "epub")
    private val ARCHIVES = setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz", "tgz")
    private val APKS = setOf("apk", "apks", "xapk", "apkm")

    class Hit(val file: File, val size: Long)

    class Outcome(val rule: Rule, val count: Int, val bytes: Long, val failed: Int, val sample: List<String>, val error: String, val truncated: Boolean = false)

    /** A folder a rule may work in: not the storage root and not a system / app-data area. */
    fun safeSource(dir: File): String? {
        val root = Environment.getExternalStorageDirectory().canonicalPath
        val p = try {
            dir.canonicalPath
        } catch (e: Exception) {
            dir.absolutePath
        }
        if (p == "/" || p == root || p.length <= root.length && root.startsWith(p)) return "root"
        val low = p.lowercase(Locale.ROOT)
        if (low == "$root/android".lowercase(Locale.ROOT) || low.startsWith(("$root/android/").lowercase(Locale.ROOT))) return "android"
        // the top of any volume (SD card, USB drive, another user) and its Android folder
        if (Regex("^/storage/[^/]+$|^/storage/emulated/[0-9]+$|^/mnt/media_rw(/[^/]+)?$").matches(p)) return "root"
        if (Regex("^(/storage/[^/]+|/storage/emulated/[0-9]+|/mnt/media_rw/[^/]+)/android(/.*)?$").matches(low)) return "android"
        if (!dir.isDirectory) return "missing"
        return null
    }

    private fun matchesKind(r: Rule, f: File): Boolean {
        val ext = f.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when (r.kind) {
            Rule.KIND_ANY -> true
            Rule.KIND_IMAGES -> ext in IMAGES
            Rule.KIND_VIDEOS -> ext in VIDEOS
            Rule.KIND_AUDIO -> ext in AUDIO
            Rule.KIND_DOCS -> ext in DOCS
            Rule.KIND_ARCHIVES -> ext in ARCHIVES
            Rule.KIND_APK -> ext in APKS
            Rule.KIND_SCREENSHOTS -> {
                val n = f.name.lowercase(Locale.ROOT)
                ext in IMAGES && (n.startsWith("screenshot") || n.startsWith("screen_") || n.startsWith("screen shot") ||
                    (f.parentFile?.name ?: "").equals("Screenshots", true))
            }
            Rule.KIND_EXT -> {
                val set = r.ext.lowercase(Locale.ROOT).split(',', ' ', ';').map { it.trim().trimStart('.') }.filter { it.isNotEmpty() }
                ext in set
            }
            else -> false
        }
    }

    /** All files of [r] that match now. Hidden files are never touched. [stop] lets the caller cancel a long scan. */
    fun scan(r: Rule, stop: () -> Boolean = { false }, onLimit: () -> Unit = {}): List<Hit> {
        val res = ArrayList<Hit>()
        val srcDir = File(r.source)
        if (safeSource(srcDir) != null) return res
        val now = System.currentTimeMillis()
        val limit = if (r.olderDays > 0) now - r.olderDays * 86_400_000L else Long.MAX_VALUE
        val minBytes = r.minSizeMb * 1024L * 1024L
        val needle = r.nameContains.trim().lowercase(Locale.ROOT)
        val destCanon = if (r.action != Rule.ACTION_DELETE && r.dest.isNotEmpty()) {
            try {
                File(r.dest).canonicalPath
            } catch (e: Exception) {
                ""
            }
        } else {
            ""
        }
        val stack = ArrayDeque<File>()
        stack.add(srcDir)
        var visited = 0
        while (stack.isNotEmpty() && !stop() && visited < SCAN_LIMIT) {
            val d = stack.removeLast()
            val kids = d.listFiles() ?: continue
            for (k in kids) {
                visited++
                if (k.name.startsWith(".")) continue
                if (k.isDirectory) {
                    if (!r.subfolders) continue
                    // never walk into the destination (a move would find its own results again)
                    if (destCanon.isNotEmpty()) {
                        val kc = try {
                            k.canonicalPath
                        } catch (e: Exception) {
                            k.absolutePath
                        }
                        if (kc == destCanon) continue
                    }
                    if (FileOps.isLink(k)) continue
                    stack.add(k)
                    continue
                }
                if (!matchesKind(r, k)) continue
                if (needle.isNotEmpty() && !k.name.lowercase(Locale.ROOT).contains(needle)) continue
                val mod = k.lastModified()
                // 0 = the time is unknown: such a file is never "older than N days"
                if (r.olderDays > 0 && (mod <= 0L || mod > limit)) continue
                val len = k.length()
                if (minBytes > 0 && len < minBytes) continue
                res.add(Hit(k, len))
            }
        }
        if (!stop() && stack.isNotEmpty() && visited >= SCAN_LIMIT) onLimit()
        return res
    }

    /** The preview for the screen: what would happen, without doing it. */
    fun preview(r: Rule): Outcome {
        val err = safeSource(File(r.source))
        if (err != null) return Outcome(r, 0, 0, 0, emptyList(), err)
        var truncated = false
        val hits = scan(r, onLimit = { truncated = true })
        return Outcome(r, hits.size, hits.sumOf { it.size }, 0, hits.take(8).map { it.file.name }, "", truncated)
    }

    /** Does the work of one rule. Needs a worker thread. */
    fun execute(r: Rule, stop: () -> Boolean = { false }): Outcome {
        val err = safeSource(File(r.source))
        if (err != null) return Outcome(r, 0, 0, 0, emptyList(), err)
        if (r.action != Rule.ACTION_DELETE) {
            val d = File(r.dest)
            if (r.dest.isEmpty()) return Outcome(r, 0, 0, 0, emptyList(), "no destination")
            if (!d.isDirectory && !d.mkdirs()) return Outcome(r, 0, 0, 0, emptyList(), "cannot create " + d.path)
        }
        if (r.action != Rule.ACTION_DELETE && File(r.dest).canonicalPath == File(r.source).canonicalPath) {
            return Outcome(r, 0, 0, 0, emptyList(), "same folder")
        }
        var truncated = false
        val hits = scan(r, stop) { truncated = true }
        var done = 0
        var bytes = 0L
        var failed = 0
        val names = ArrayList<String>()
        for (h in hits) {
            if (stop()) break
            val ok = try {
                when (r.action) {
                    Rule.ACTION_DELETE -> h.file.delete()
                    Rule.ACTION_MOVE -> moveFile(h.file, File(r.dest))
                    else -> copyFile(h.file, File(r.dest))
                }
            } catch (e: Exception) {
                false
            }
            if (ok) {
                done++
                bytes += h.size
                if (names.size < 8) names.add(h.file.name)
            } else {
                failed++
            }
        }
        return Outcome(r, done, bytes, failed, names, "", truncated)
    }

    private fun uniqueIn(dir: File, name: String): File = FileOps.uniqueTarget(dir, name) { it.exists() }

    private fun moveFile(src: File, destDir: File): Boolean {
        val target = uniqueIn(destDir, src.name)
        if (src.renameTo(target)) return true
        // another volume: copy, check the size, then delete the original
        if (!copyTo(src, target)) return false
        return src.delete()
    }

    private fun copyFile(src: File, destDir: File): Boolean = copyTo(src, uniqueIn(destDir, src.name))

    private fun copyTo(src: File, target: File): Boolean {
        val tmp = File(target.parentFile, target.name + ".filezy-part")
        try {
            FileInputStream(src).use { ins ->
                FileOutputStream(tmp).use { os ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        os.write(buf, 0, n)
                    }
                    os.fd.sync()
                }
            }
            if (tmp.length() != src.length() || !tmp.renameTo(target)) {
                tmp.delete()
                return false
            }
            target.setLastModified(src.lastModified())
            return true
        } catch (e: Exception) {
            tmp.delete()
            return false
        }
    }

    /** Runs every enabled rule (the scheduled run). Saves the result text of each rule. */
    fun runAll(ctx: Context, stop: () -> Boolean = { false }): String {
        val rules = AutomationStore.load(ctx)
        val prefs = Prefs(ctx)
        var total = 0
        var bytes = 0L
        var failed = 0
        for (r in rules) {
            if (!r.enabled || stop()) continue
            val o = execute(r, stop)
            r.lastRun = System.currentTimeMillis()
            r.lastText = describe(ctx, o)
            total += o.count
            bytes += o.bytes
            failed += o.failed
        }
        AutomationStore.save(ctx, rules)
        val text = ctx.getString(R.string.auto_run_summary, total, android.text.format.Formatter.formatShortFileSize(ctx, bytes), failed)
        prefs.autoLastRun = System.currentTimeMillis().toString()
        prefs.autoLastText = text
        return text
    }

    fun describe(ctx: Context, o: Outcome): String {
        if (o.error.isNotEmpty()) return ctx.getString(R.string.auto_skipped, o.error)
        val size = android.text.format.Formatter.formatShortFileSize(ctx, o.bytes)
        val text = if (o.failed > 0) ctx.getString(R.string.auto_rule_done_failed, o.count, size, o.failed)
        else ctx.getString(R.string.auto_rule_done, o.count, size)
        return if (o.truncated) text + "\n" + ctx.getString(R.string.auto_scan_limit) else text
    }
}

/** The periodic job that runs the rules by themselves. */
object AutomationScheduler {

    const val JOB_ID = 7201

    /** Choices (hours); 0 = only when I press Run now. Same order as [LABELS]. */
    val HOURS = intArrayOf(0, 1, 3, 6, 12, 24, 168)
    val LABELS = listOf(
        "Off (only when I press Run now)", "Every hour", "Every 3 hours", "Every 6 hours", "Every 12 hours",
        "Every day", "Every week"
    )

    fun sync(ctx: Context) {
        try {
            val app = ctx.applicationContext
            val js = app.getSystemService(JobScheduler::class.java) ?: return
            val p = Prefs(app)
            val hours = HOURS[p.autoInterval.coerceIn(0, HOURS.size - 1)]
            val any = AutomationStore.load(app).any { it.enabled }
            if (hours == 0 || !any) {
                js.cancel(JOB_ID)
                return
            }
            val interval = maxOf(hours * 3_600_000L, JobInfo.getMinPeriodMillis())
            val old = js.getPendingJob(JOB_ID)
            if (old != null && old.intervalMillis == interval) return
            js.schedule(
                JobInfo.Builder(JOB_ID, ComponentName(app, AutomationJobService::class.java))
                    .setPeriodic(interval)
                    .setRequiresBatteryNotLow(true)
                    .setPersisted(true)
                    .build()
            )
        } catch (e: Exception) {
            // the "Run now" button still works
        }
    }
}

class AutomationJobService : AndroidJobService() {

    @Volatile
    private var stopped = false

    override fun onStartJob(params: JobParameters): Boolean {
        stopped = false
        val app = applicationContext
        thread {
            try {
                AutomationRunner.runAll(app) { stopped }
            } catch (e: Exception) {
                // try again at the next run
            }
            if (!stopped) jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        stopped = true
        return true
    }
}
