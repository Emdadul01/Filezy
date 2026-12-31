package com.filezy.app

import android.content.Context
import androidx.core.content.pm.PackageInfoCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.FileInputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * "Backup with app data (Root)" - modelled on the way Android-DataBackup (XayahSuSuSu) saves an app.
 *
 * What can be saved (every part is optional):
 *   apk      base.apk + split APKs
 *   user     /data/user/N/<pkg>            internal app data (databases, shared_prefs, files, no_backup ...)
 *   user_de  /data/user_de/N/<pkg>         device-protected app data
 *   data     /data/media/N/Android/data/<pkg>
 *   obb      /data/media/N/Android/obb/<pkg>
 *   media    /data/media/N/Android/media/<pkg>
 *   perms    granted / denied runtime permissions
 *   ssaid    the per-app device id (Settings.Secure.ANDROID_ID), many apps tie their login to it
 *
 * A backup is ONE `.fzb` file (a zip): meta.json + the APKs + one `part_<name>.tar` for every folder.
 * The tar data is streamed straight from `su tar` into the zip (and back on restore), so no big temp copy is made.
 */
object AppDataBackup {

    const val EXT = "fzb"
    private const val META = "meta.json"
    private const val FORMAT = 2

    const val P_APK = "apk"
    const val P_USER = "user"
    const val P_USER_DE = "user_de"
    const val P_DATA = "data"
    const val P_OBB = "obb"
    const val P_MEDIA = "media"
    const val P_PERMS = "perms"
    const val P_SSAID = "ssaid"

    /** All parts in display order. */
    val ALL_PARTS = listOf(P_APK, P_USER, P_USER_DE, P_DATA, P_OBB, P_MEDIA, P_PERMS, P_SSAID)
    private val TAR_PARTS = listOf(P_USER, P_USER_DE, P_DATA, P_OBB, P_MEDIA)

    fun labelRes(part: String): Int = when (part) {
        P_APK -> R.string.part_apk
        P_USER -> R.string.part_user
        P_USER_DE -> R.string.part_user_de
        P_DATA -> R.string.part_data
        P_OBB -> R.string.part_obb
        P_MEDIA -> R.string.part_media
        P_PERMS -> R.string.part_perms
        else -> R.string.part_ssaid
    }

    fun shortName(part: String): String = when (part) {
        P_APK -> "APK"
        P_USER -> "User"
        P_USER_DE -> "User DE"
        P_DATA -> "Data"
        P_OBB -> "OBB"
        P_MEDIA -> "Media"
        P_PERMS -> "Permissions"
        else -> "SSAID"
    }

    fun parseParts(s: String): Set<String> = s.split(',').map { it.trim() }.filter { it in ALL_PARTS }.toSet()
    fun joinParts(parts: Set<String>): String = ALL_PARTS.filter { it in parts }.joinToString(",")

    /** What a backup needs to know about the app. */
    class Source(
        val label: String,
        val pkg: String,
        val versionName: String,
        val versionCode: Long,
        val sourceDir: String,
        val splits: List<String>
    )

    class Meta(
        val label: String,
        val pkg: String,
        val versionName: String,
        val versionCode: Long,
        val time: Long,
        val apks: List<String>,
        /** part -> name of its tar entry inside the zip */
        val tars: Map<String, String>,
        val perms: List<Pair<String, Boolean>>,
        val ssaid: String
    ) {
        /** Parts this backup contains, in display order. */
        val parts: List<String>
            get() = ALL_PARTS.filter {
                when (it) {
                    P_APK -> apks.isNotEmpty()
                    P_PERMS -> perms.isNotEmpty()
                    P_SSAID -> ssaid.isNotEmpty()
                    else -> tars.containsKey(it)
                }
            }

        fun summary(): String = parts.joinToString(" + ") { shortName(it) }
    }

    class Result(val error: String?, val note: String? = null)

    private fun userId(): Int = android.os.Process.myUid() / 100000

    private fun baseOf(part: String): String = when (part) {
        P_USER -> "/data/user/${userId()}"
        P_USER_DE -> "/data/user_de/${userId()}"
        P_DATA -> "/data/media/${userId()}/Android/data"
        P_OBB -> "/data/media/${userId()}/Android/obb"
        else -> "/data/media/${userId()}/Android/media"
    }

    /**
     * Real folder of a part. For the app's own data Android tells us the exact path (dataDir / deviceProtectedDataDir),
     * which also covers phones that do not use /data/user/0.
     */
    private fun dirOf(ctx: Context, part: String, pkg: String): String {
        try {
            val ai = ctx.packageManager.getApplicationInfo(pkg, 0)
            if (part == P_USER && !ai.dataDir.isNullOrEmpty()) return ai.dataDir
            if (part == P_USER_DE && !ai.deviceProtectedDataDir.isNullOrEmpty()) return ai.deviceProtectedDataDir
        } catch (e: Exception) {
            // fall back to the standard path
        }
        return "${baseOf(part)}/$pkg"
    }

    /** Folders that are not worth saving (they are rebuilt by the app). Same list as Android-DataBackup. */
    private fun excludesOf(part: String): List<String> = when (part) {
        P_USER, P_USER_DE -> listOf(".ota", "cache", "lib", "code_cache")
        else -> listOf("cache")
    }

    // ------------------------------------------------------------------ meta

    fun readMeta(f: File): Meta? = try {
        ZipFile(f).use { z ->
            val e = z.getEntry(META) ?: return null
            val j = JSONObject(z.getInputStream(e).bufferedReader().use { it.readText() })
            val apks = ArrayList<String>()
            val ja = j.optJSONArray("apks") ?: JSONArray()
            for (i in 0 until ja.length()) apks.add(ja.getString(i))
            val tars = LinkedHashMap<String, String>()
            if (j.optInt("format", 1) >= 2) {
                val jt = j.optJSONObject("tars") ?: JSONObject()
                for (k in jt.keys()) tars[k] = jt.getString(k)
            } else {
                // format 1: "data" was /data/user, "data_de" was /data/user_de
                val jk = j.optJSONArray("kinds") ?: JSONArray()
                for (i in 0 until jk.length()) {
                    when (jk.getString(i)) {
                        "data" -> tars[P_USER] = "data.tar"
                        "data_de" -> tars[P_USER_DE] = "data_de.tar"
                    }
                }
            }
            val perms = ArrayList<Pair<String, Boolean>>()
            val jp = j.optJSONArray("perms") ?: JSONArray()
            for (i in 0 until jp.length()) {
                val o = jp.getJSONObject(i)
                perms.add(o.getString("n") to o.optBoolean("g", false))
            }
            Meta(
                j.getString("label"), j.getString("pkg"), j.optString("versionName", "?"),
                j.optLong("versionCode", 0L), j.optLong("time", f.lastModified()), apks, tars, perms,
                j.optString("ssaid", "")
            )
        }
    } catch (e: Exception) {
        null
    }

    private fun metaJson(s: Source, apks: List<String>, tars: Map<String, String>, perms: List<Pair<String, Boolean>>, ssaid: String): String {
        val j = JSONObject()
        j.put("format", FORMAT)
        j.put("label", s.label)
        j.put("pkg", s.pkg)
        j.put("versionName", s.versionName)
        j.put("versionCode", s.versionCode)
        j.put("time", System.currentTimeMillis())
        j.put("sdk", android.os.Build.VERSION.SDK_INT)
        j.put("apks", JSONArray(apks))
        val jt = JSONObject()
        for ((k, v) in tars) jt.put(k, v)
        j.put("tars", jt)
        val jp = JSONArray()
        for ((n, g) in perms) jp.put(JSONObject().put("n", n).put("g", g))
        j.put("perms", jp)
        j.put("ssaid", ssaid)
        return j.toString(2)
    }

    // ------------------------------------------------------------------ helpers

    /**
     * tar complaints that do not make the archive unusable: sockets, files that changed while reading, and (on restore)
     * chown / settime / chmod problems, e.g. on a dangling symlink. The owner is fixed afterwards with chown -R anyway.
     */
    private val warnOnly = Regex("(?i)socket|unknown file type|file changed|vanished|chown|settime|utime|chmod")

    private fun onlyWarnings(text: String): Boolean {
        val lines = text.lineSequence().filter { it.isNotBlank() }.toList()
        // the captured text is capped, so the last line can be cut in the middle
        val usable = if (text.length >= 90000 && lines.isNotEmpty()) lines.dropLast(1) else lines
        return usable.all { warnOnly.containsMatchIn(it) }
    }

    /** tar exit 1 with only "socket / file changed" style complaints still gives a usable archive. */
    private fun tarOk(code: Int, text: String, bytes: Long): Boolean {
        if (bytes <= 0L) return false
        if (code == 0) return true
        return code in 1..2 && onlyWarnings(text)
    }

    private fun q(s: String) = RootShell.q(s)

    private fun ctxOf(path: String): String {
        val (c, o) = RootShell.run("ls -Zd ${q(path)} | awk 'NF>1{print \$1}'")
        return if (c == 0) o.trim().lineSequence().firstOrNull()?.trim() ?: "" else ""
    }

    private fun gidOf(path: String): Int? {
        val (c, o) = RootShell.run("stat -c %g ${q(path)}")
        return if (c == 0) o.trim().toIntOrNull() else null
    }

    // ------------------------------------------------------------------ permissions

    private val permLine = Regex("^\\s+([A-Za-z0-9_.]+): granted=(true|false)")
    private val userLine = Regex("^\\s*User (\\d+):")

    /** Runtime permissions of [pkg] for the current user, read from `dumpsys package`. */
    private fun readPerms(pkg: String): List<Pair<String, Boolean>> {
        val (c, o) = RootShell.run("dumpsys package ${q(pkg)}")
        if (c != 0) return emptyList()
        val res = LinkedHashMap<String, Boolean>()
        var user = -1
        var inRuntime = false
        for (line in o.lineSequence()) {
            val um = userLine.find(line)
            if (um != null) {
                user = um.groupValues[1].toInt()
                inRuntime = false
                continue
            }
            if (user != userId()) continue
            val t = line.trim()
            if (t == "runtime permissions:") {
                inRuntime = true
                continue
            }
            if (inRuntime) {
                val m = permLine.find(line)
                if (m != null) res[m.groupValues[1]] = m.groupValues[2] == "true" else inRuntime = false
            }
        }
        return res.map { it.key to it.value }
    }

    private fun applyPerms(pkg: String, perms: List<Pair<String, Boolean>>) {
        val u = userId()
        val script = perms.filter { Regex("[A-Za-z0-9_.]+").matches(it.first) }.joinToString("\n") { (n, g) ->
            "pm ${if (g) "grant" else "revoke"} --user $u ${q(pkg)} $n >/dev/null 2>&1"
        }
        if (script.isNotEmpty()) RootShell.run(script + "\nexit 0")
    }

    // ------------------------------------------------------------------ SSAID

    private fun ssaidPath() = "/data/system/users/${userId()}/settings_ssaid.xml"

    private fun ssaidIsAbx(): Boolean = RootShell.run("[ \"\$(head -c 3 ${q(ssaidPath())})\" = ABX ]").first == 0

    /** The xml text of settings_ssaid.xml (converted from binary xml on Android 12+) and whether it was binary. */
    private fun readSsaidXml(): Pair<String, Boolean>? {
        val f = q(ssaidPath())
        val abx = ssaidIsAbx()
        val (c, o) = if (abx) RootShell.run("abx2xml $f - 2>/dev/null") else RootShell.run("cat $f")
        return if (c == 0 && o.contains("<settings")) o to abx else null
    }

    private val settingTag = Regex("<setting\\b[^>]*/>")
    private fun attr(tag: String, name: String): String? =
        Regex("\\b$name=\"([^\"]*)\"").find(tag)?.groupValues?.get(1)

    private fun readSsaid(pkg: String, uid: Int): String {
        val (xml, _) = readSsaidXml() ?: return ""
        val tags = settingTag.findAll(xml).map { it.value }.toList()
        val hit = tags.firstOrNull { attr(it, "name") == uid.toString() }
            ?: tags.firstOrNull { attr(it, "package") == pkg && attr(it, "name")?.toIntOrNull() != null }
        return hit?.let { attr(it, "value") } ?: ""
    }

    /** Writes the saved id for the app's (possibly new) uid. Needs a reboot to be picked up. Returns an error text or null. */
    private fun writeSsaid(ctx: Context, pkg: String, uid: Int, value: String, tmp: File): String? {
        if (!Regex("[0-9a-fA-F]+").matches(value)) return "invalid SSAID"
        val (xml, abx) = readSsaidXml() ?: return ctx.getString(R.string.apk_ssaid_unreadable)
        val tags = settingTag.findAll(xml).map { it.value }.toList()
        val existing = tags.firstOrNull { attr(it, "name") == uid.toString() }
        val newXml = if (existing != null) {
            var t = existing
            t = Regex("\\bvalue=\"[^\"]*\"").replace(t, "value=\"$value\"")
            t = if (Regex("\\bdefaultValue=\"").containsMatchIn(t)) Regex("\\bdefaultValue=\"[^\"]*\"").replace(t, "defaultValue=\"$value\"") else t
            xml.replace(existing, t)
        } else {
            val nextId = (tags.mapNotNull { attr(it, "id")?.toIntOrNull() }.maxOrNull() ?: 0) + 1
            val tag = "<setting id=\"$nextId\" name=\"$uid\" value=\"$value\" package=\"$pkg\" defaultValue=\"$value\" defaultSysSet=\"true\" />"
            val end = xml.lastIndexOf("</settings>")
            if (end < 0) return ctx.getString(R.string.apk_ssaid_unreadable)
            xml.substring(0, end) + "  " + tag + "\n" + xml.substring(end)
        }
        val src = File(tmp, "ssaid_new.xml")
        src.writeText(newXml)
        val orig = File(tmp, "ssaid_orig.bin")
        val f = q(ssaidPath())
        RootShell.run("cat $f > ${q(orig.path)}")
        val cmd = if (abx) "xml2abx ${q(src.path)} $f" else "cat ${q(src.path)} > $f"
        val (c, o) = RootShell.run(cmd)
        if (c != 0) {
            if (orig.length() > 0) RootShell.run("cat ${q(orig.path)} > $f") // put the original back
            return o.trim().take(150).ifEmpty { "write failed" }
        }
        return null
    }



    // ------------------------------------------------------------------ sizes

    /**
     * Size in bytes of every part of the app as it is on the phone right now (cache / lib are not counted, they are not saved).
     * -1 = the folder does not exist. null = no root. Call off the main thread.
     */
    fun liveSizes(ctx: Context, src: Source): Map<String, Long>? {
        if (!RootShell.isAvailable()) return null
        val res = HashMap<String, Long>()
        res[P_APK] = (listOf(src.sourceDir) + src.splits).sumOf { File(it).length() }
        for (p in TAR_PARTS) {
            val dir = dirOf(ctx, p, src.pkg)
            if (!RootShell.exists(dir)) {
                res[p] = -1L
                continue
            }
            val paths = listOf(dir) + excludesOf(p).map { "$dir/$it" }
            val out = RootShell.run(paths.joinToString("\n") { "du -sk ${q(it)} 2>/dev/null" } + "\nexit 0").second
            val kb = HashMap<String, Long>()
            for (line in out.lineSequence()) {
                val cols = line.trim().split(Regex("\\s+"), 2)
                if (cols.size == 2) cols[0].toLongOrNull()?.let { kb[cols[1].trim()] = it }
            }
            val skipped = paths.drop(1).sumOf { kb[it] ?: 0L }
            res[p] = ((kb[dir] ?: 0L) - skipped).coerceAtLeast(0L) * 1024
        }
        return res
    }

    /** Uncompressed size of every part inside a backup file. Permissions / SSAID have no size. */
    fun partSizes(f: File, meta: Meta): Map<String, Long> {
        val res = HashMap<String, Long>()
        try {
            ZipFile(f).use { z ->
                for ((p, entry) in meta.tars) res[p] = (z.getEntry(entry)?.size ?: 0L).coerceAtLeast(0L)
                res[P_APK] = meta.apks.sumOf { (z.getEntry(it)?.size ?: 0L).coerceAtLeast(0L) }
            }
        } catch (e: Exception) {
            // sizes are only informational
        }
        return res
    }

    /** "label (size)" for the check lists. */
    fun labelWithSize(ctx: Context, part: String, sizes: Map<String, Long>): String {
        val base = ctx.getString(labelRes(part))
        val s = sizes[part] ?: return base
        return if (s < 0) "$base (${ctx.getString(R.string.apk_not_found)})"
        else "$base (${android.text.format.Formatter.formatShortFileSize(ctx, s)})"
    }

    /** Bullet list of the parts with their sizes (used in the "backup done" / "restore done" messages). */
    fun describe(ctx: Context, meta: Meta, parts: Collection<String>, sizes: Map<String, Long>): String =
        ALL_PARTS.filter { it in parts && it in meta.parts }.joinToString("\n") { p ->
            val extra = if (p == P_PERMS) " (${meta.perms.size})" else ""
            "• " + (if (p == P_PERMS || p == P_SSAID) ctx.getString(labelRes(p)) + extra else labelWithSize(ctx, p, sizes))
        }

    // ------------------------------------------------------------------ check before backing up

    class Check(val part: String, val state: Int, val bytes: Long, val path: String = "") {
        companion object {
            const val OK = 0
            const val EMPTY = 1
            const val MISSING = 2
        }
    }

    /** [perms] = number of runtime permissions found (-1 = not asked), [ssaidFound] = true when not asked. */
    class Preflight(val rootOk: Boolean, val checks: List<Check>, val perms: Int, val ssaidFound: Boolean, val needBytes: Long)

    private fun regexSafe(s: String) = s.replace(".", "\\.")

    /** Looks at every selected folder first: missing, "empty" (no files at all outside cache/lib), size. Call off the main thread. */
    fun preflight(ctx: Context, src: Source, parts: Set<String>): Preflight {
        if (!RootShell.isAvailable()) return Preflight(false, emptyList(), -1, true, 0L)
        val checks = ArrayList<Check>()
        var need = 0L
        for (p in TAR_PARTS) {
            if (p !in parts) continue
            val dir = dirOf(ctx, p, src.pkg)
            if (!RootShell.exists(dir)) {
                checks.add(Check(p, Check.MISSING, 0L, dir))
                continue
            }
            val skip = excludesOf(p).joinToString("|") { regexSafe(it) }
            val pattern = "^" + regexSafe(dir) + "/(" + skip + ")/"
            val (_, found) = RootShell.run("find ${q(dir)} -type f 2>/dev/null | grep -v -E ${q(pattern)} | head -n 1")
            if (found.isBlank()) {
                checks.add(Check(p, Check.EMPTY, 0L, dir))
                continue
            }
            val kb = RootShell.run("du -sk ${q(dir)}").second.trim().split(Regex("\\s+")).firstOrNull()?.toLongOrNull() ?: 0L
            need += kb * 1024
            checks.add(Check(p, Check.OK, kb * 1024, dir))
        }
        if (P_APK in parts) {
            need += (listOf(src.sourceDir) + src.splits).sumOf { File(it).length() }
        }
        val perms = if (P_PERMS in parts) readPerms(src.pkg).size else -1
        var ssaid = true
        if (P_SSAID in parts) {
            val uid = try {
                ctx.packageManager.getApplicationInfo(src.pkg, 0).uid
            } catch (e: Exception) {
                -1
            }
            ssaid = uid >= 0 && readSsaid(src.pkg, uid).isNotEmpty()
        }
        return Preflight(true, checks, perms, ssaid, need)
    }

    // ------------------------------------------------------------------ backup

    /** Writes [out] with the chosen [parts]. Call off the main thread. */
    fun backup(ctx: Context, src: Source, parts: Set<String>, out: File, progress: (String) -> Unit): Result {
        progress(ctx.getString(R.string.apk_step_root))
        if (!RootShell.isAvailable()) return Result(ctx.getString(R.string.apk_root_needed))
        if (parts.isEmpty()) return Result(ctx.getString(R.string.apk_nothing_selected))

        val part = File(out.parentFile, out.name + ".part")
        val notes = ArrayList<String>()
        try {
            if (src.pkg != ctx.packageName) {
                progress(ctx.getString(R.string.apk_step_stop))
                RootShell.run("am force-stop ${q(src.pkg)}")
            }
            val uid = try {
                ctx.packageManager.getApplicationInfo(src.pkg, 0).uid
            } catch (e: Exception) {
                -1
            }

            var perms: List<Pair<String, Boolean>> = emptyList()
            var ssaid = ""
            if (P_PERMS in parts) {
                progress(ctx.getString(R.string.apk_step_perms))
                perms = readPerms(src.pkg)
                if (perms.isEmpty()) notes.add(ctx.getString(R.string.apk_note_no_perms))
            }
            if (P_SSAID in parts) {
                progress(ctx.getString(R.string.apk_step_ssaid))
                ssaid = if (uid >= 0) readSsaid(src.pkg, uid) else ""
                if (ssaid.isEmpty()) notes.add(ctx.getString(R.string.apk_note_no_ssaid))
            }

            out.parentFile?.mkdirs()
            val apkFiles = listOf(src.sourceDir) + src.splits
            val apkNames = apkFiles.mapIndexed { i, p -> if (i == 0) "base.apk" else File(p).name }
            val tars = LinkedHashMap<String, String>()
            var apkSaved = false

            ZipOutputStream(FileOutputStream(part)).use { zos ->
                if (P_APK in parts) {
                    progress(ctx.getString(R.string.apk_step_apk))
                    zos.setLevel(Deflater.NO_COMPRESSION) // APKs are already compressed
                    for ((i, p) in apkFiles.withIndex()) {
                        zos.putNextEntry(ZipEntry(apkNames[i]))
                        FileInputStream(p).use { it.copyTo(zos) }
                        zos.closeEntry()
                    }
                    apkSaved = true
                }
                zos.setLevel(1) // fast compression for the data
                for (p in TAR_PARTS) {
                    if (p !in parts) continue
                    val dir = dirOf(ctx, p, src.pkg)
                    val base = File(dir).parent ?: baseOf(p)
                    val name = File(dir).name
                    if (!RootShell.exists(dir)) {
                        if (p == P_USER) return Result(ctx.getString(R.string.apk_no_data_dir, dir))
                        continue // optional folder this app does not have
                    }
                    progress(ctx.getString(R.string.apk_step_saving, ctx.getString(labelRes(p))))
                    val entry = "part_$p.tar"
                    val excl = excludesOf(p).joinToString(" ") { "--exclude=" + q(name + "/" + it) }
                    var bytes = 0L
                    zos.putNextEntry(ZipEntry(entry))
                    val (code, err) = RootShell.streamOut("tar -cpf - -C ${q(base)} $excl ${q(name)}") { ins ->
                        bytes = ins.copyTo(zos)
                    }
                    zos.closeEntry()
                    if (!tarOk(code, err, bytes)) {
                        val why = err.trim().take(200).ifEmpty { if (bytes <= 0L) "no data was read" else "unknown error" }
                        return Result(ctx.getString(R.string.apk_part_failed, ctx.getString(labelRes(p)), why, code))
                    }
                    tars[p] = entry
                }
                zos.setLevel(Deflater.DEFAULT_COMPRESSION)
                zos.putNextEntry(ZipEntry(META))
                zos.write(metaJson(src, if (apkSaved) apkNames else emptyList(), tars, perms, ssaid).toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }

            val meta = readMeta(part) ?: return Result(ctx.getString(R.string.failed))
            if (meta.parts.isEmpty()) return Result(ctx.getString(R.string.apk_nothing_saved))

            // test every data archive by reading it back through tar
            ZipFile(part).use { z ->
                for ((p, entry) in tars) {
                    progress(ctx.getString(R.string.apk_step_verify_part, ctx.getString(labelRes(p))))
                    val e = z.getEntry(entry) ?: return Result(ctx.getString(R.string.apk_backup_damaged))
                    val (c, o) = RootShell.streamIn("tar -tf - >/dev/null") { os -> z.getInputStream(e).use { it.copyTo(os) } }
                    if (c != 0) {
                        return Result(ctx.getString(R.string.apk_part_failed, ctx.getString(labelRes(p)), o.trim().take(200).ifEmpty { "archive test failed" }, c))
                    }
                }
            }
            if (!part.renameTo(out)) return Result(ctx.getString(R.string.failed))
            return Result(null, notes.joinToString("\n").ifEmpty { null })
        } catch (e: Exception) {
            return Result(e.message ?: ctx.getString(R.string.failed))
        } finally {
            if (part.exists()) part.delete()
        }
    }

    // ------------------------------------------------------------------ restore

    /** Restores the chosen [parts] of [bundle]. Call off the main thread. */
    fun restore(ctx: Context, bundle: File, meta: Meta, parts: Set<String>, progress: (String) -> Unit): Result {
        progress(ctx.getString(R.string.apk_step_root))
        if (!RootShell.isAvailable()) return Result(ctx.getString(R.string.apk_root_needed))
        if (meta.pkg == ctx.packageName) return Result(ctx.getString(R.string.apk_restore_self))
        val want = parts.filter { it in meta.parts }.toSet()
        if (want.isEmpty()) return Result(ctx.getString(R.string.apk_nothing_selected))

        val pm = ctx.packageManager
        val tmp = File(ctx.cacheDir, "fzb_tmp")
        RootShell.delete(tmp.path)
        tmp.mkdirs()
        val stage = "/data/local/tmp/fzb_" + meta.pkg
        val notes = ArrayList<String>()
        try {
            ZipFile(bundle).use { z ->
                // ---- read the whole backup first: nothing on the phone changes if any part is damaged
                for (p in TAR_PARTS) {
                    if (p !in want) continue
                    val entry = meta.tars[p] ?: continue
                    progress(ctx.getString(R.string.apk_step_verify_part, ctx.getString(labelRes(p))))
                    val e = z.getEntry(entry) ?: return Result(ctx.getString(R.string.apk_backup_damaged))
                    if (!intact(z, e)) return Result(ctx.getString(R.string.apk_backup_damaged))
                    val (c, _) = RootShell.streamIn("tar -tf - >/dev/null") { os -> z.getInputStream(e).use { it.copyTo(os) } }
                    if (c != 0) return Result(ctx.getString(R.string.apk_backup_damaged))
                }
                if (P_APK in want) {
                    for (n in meta.apks) {
                        val e = z.getEntry(n)
                        if (e == null || !intact(z, e)) return Result(ctx.getString(R.string.apk_backup_damaged))
                    }
                }

                // ---- install the app
                fun installedInfo() = try {
                    pm.getPackageInfo(meta.pkg, 0)
                } catch (e: Exception) {
                    null
                }

                if (P_APK in want) {
                    val installed = installedInfo()
                    val same = installed != null && PackageInfoCompat.getLongVersionCode(installed) == meta.versionCode
                    if (!same) {
                        progress(ctx.getString(R.string.apk_step_unpack))
                        val apkDir = File(tmp, "apk").also { it.mkdirs() }
                        for (n in meta.apks) {
                            val e = z.getEntry(n) ?: return Result(ctx.getString(R.string.apk_backup_damaged))
                            z.getInputStream(e).use { ins -> FileOutputStream(File(apkDir, File(n).name)).use { ins.copyTo(it) } }
                        }
                        progress(ctx.getString(R.string.apk_step_install))
                        RootShell.delete(stage)
                        RootShell.mkdir(stage)
                        RootShell.mergeCopy(apkDir.path, stage)
                        RootShell.run("chmod -R 755 ${q(stage)}")
                        val files = meta.apks.joinToString(" ") { q(stage + "/" + File(it).name) }
                        val flags = StringBuilder("-r -d -t --user ${userId()}")
                        if (android.os.Build.VERSION.SDK_INT >= 30) flags.append(" -i com.android.vending")
                        if (android.os.Build.VERSION.SDK_INT >= 34) flags.append(" --bypass-low-target-sdk-block")
                        val (_, o) = RootShell.run("pm install-multiple $flags $files")
                        RootShell.delete(stage)
                        if (!o.contains("Success")) {
                            if (installed == null) return Result(ctx.getString(R.string.install_failed, o.trim().take(200)))
                            notes.add(ctx.getString(R.string.apk_install_skipped, o.trim().take(120)))
                        }
                    }
                }

                val info = try {
                    pm.getApplicationInfo(meta.pkg, 0)
                } catch (e: Exception) {
                    return Result(ctx.getString(R.string.apk_not_installed))
                }
                val uid = info.uid
                RootShell.run("am force-stop ${q(meta.pkg)}")

                // ---- folders
                for (p in TAR_PARTS) {
                    if (p !in want) continue
                    val entry = meta.tars[p] ?: continue
                    val e = z.getEntry(entry) ?: return Result(ctx.getString(R.string.apk_backup_damaged))
                    progress(ctx.getString(R.string.apk_step_restoring, ctx.getString(labelRes(p))))
                    val err = restoreFolder(ctx, z, e, p, meta.pkg, uid)
                    if (err != null) return Result(ctx.getString(R.string.part_error, ctx.getString(labelRes(p)), err))
                }

                // ---- permissions
                if (P_PERMS in want) {
                    progress(ctx.getString(R.string.apk_step_perms))
                    applyPerms(meta.pkg, meta.perms)
                }

                // ---- SSAID
                if (P_SSAID in want) {
                    progress(ctx.getString(R.string.apk_step_ssaid))
                    val err = writeSsaid(ctx, meta.pkg, uid, meta.ssaid, tmp)
                    if (err == null) notes.add(ctx.getString(R.string.apk_note_ssaid_reboot))
                    else notes.add(ctx.getString(R.string.apk_note_ssaid_failed, err))
                }
            }
            return Result(null, notes.joinToString("\n\n").ifEmpty { null })
        } catch (e: Exception) {
            return Result(e.message ?: ctx.getString(R.string.failed))
        } finally {
            RootShell.delete(stage)
            RootShell.delete(tmp.path)
        }
    }

    /** Reads a whole entry and compares size and CRC (java.util.zip does not check them by itself). */
    fun intact(z: ZipFile, e: ZipEntry): Boolean = try {
        val crc = CRC32()
        val buf = ByteArray(256 * 1024)
        var total = 0L
        z.getInputStream(e).use { ins ->
            while (true) {
                val n = ins.read(buf)
                if (n < 0) break
                crc.update(buf, 0, n)
                total += n
            }
        }
        (e.size < 0 || total == e.size) && (e.crc < 0 || crc.value == e.crc)
    } catch (ex: Exception) {
        false
    }

    private const val EACH = "for f in ./* ./.[!.]* ./..?*; do\n  [ -e \"\$f\" ] || [ -L \"\$f\" ] || continue"

    /** Moves everything in [dest] into its sub folder [aside] ("lib" of the app data folder stays). */
    fun moveAsideScript(dest: String, aside: String, keepLib: Boolean): String = listOf(
        "mkdir -p ${q(dest)}",
        "cd ${q(dest)} || exit 11",
        "mkdir ${q(aside)} || exit 12",
        EACH,
        "  [ \"\$f\" = ${q("./$aside")} ] && continue",
        if (keepLib) "  [ \"\$f\" = \"./lib\" ] && continue" else "",
        "  mv \"\$f\" ${q("$aside/")} || exit 13",
        "done",
        "exit 0"
    ).filter { it.isNotEmpty() }.joinToString("\n")

    /** Removes what a failed extraction left behind (not [aside], not "lib"). */
    fun clearNewScript(dest: String, aside: String, keepLib: Boolean): String = listOf(
        "cd ${q(dest)} || exit 11",
        "[ -d ${q(aside)} ] || exit 12",
        EACH,
        "  [ \"\$f\" = ${q("./$aside")} ] && continue",
        if (keepLib) "  [ \"\$f\" = \"./lib\" ] && continue" else "",
        "  rm -rf \"\$f\" || exit 13",
        "done",
        "exit 0"
    ).filter { it.isNotEmpty() }.joinToString("\n")

    /** Puts the old content back and removes the then empty [aside]. */
    fun moveBackScript(dest: String, aside: String): String = listOf(
        "cd ${q("$dest/$aside")} || exit 0",
        EACH,
        "  mv \"\$f\" ${q("$dest/")} || exit 13",
        "done",
        "cd ${q(dest)} && rmdir ${q(aside)}"
    ).joinToString("\n")

    /**
     * Sets the app's folder content aside, unpacks the tar, and deletes the old content only when that worked (else it
     * is put back). Then fixes owner and SELinux context. Returns an error or null.
     */
    private fun restoreFolder(ctx: Context, z: ZipFile, e: ZipEntry, part: String, pkg: String, uid: Int): String? {
        val dest = dirOf(ctx, part, pkg)
        val base = File(dest).parent ?: baseOf(part)
        val isUser = part == P_USER || part == P_USER_DE

        // owner group: the app's own for /data/user*, the group of Android/data|obb|media for the shared folders
        val gid = if (isUser) uid else (gidOf(base) ?: uid)

        // SELinux context the folder has now (an installed app already has the right one with its categories)
        var context = ctxOf(dest)
        if (context.isEmpty()) {
            context = ctxOf(base).replace("system_data_file", "app_data_file")
        }

        val aside = ".filezy-old-" + System.nanoTime()
        val (c1, _) = RootShell.run(moveAsideScript(dest, aside, isUser))
        if (c1 != 0) {
            // nothing was deleted yet: only move back what was already moved
            RootShell.run(moveBackScript(dest, aside))
            return ctx.getString(R.string.apk_restore_step_failed, "open " + dest)
        }

        var extracted = false
        var why = ""
        try {
            val (c2, o2) = RootShell.streamIn("tar -xpf - -C ${q(base)}") { os -> z.getInputStream(e).use { it.copyTo(os) } }
            extracted = c2 == 0 || (c2 in 1..2 && onlyWarnings(o2))
            why = o2.trim().take(200)
        } finally {
            if (!extracted && RootShell.run(clearNewScript(dest, aside, isUser)).first == 0) {
                RootShell.run(moveBackScript(dest, aside))
            }
        }
        if (!extracted) return ctx.getString(R.string.apk_restore_step_failed, "extract: $why")
        RootShell.delete("$dest/$aside")

        val (c3, o3) = RootShell.run("chown -hR $uid:$gid ${q("$dest/")}")
        if (c3 != 0) return ctx.getString(R.string.apk_restore_step_failed, "owner: " + o3.trim().take(200))

        var labelled = false
        if (context.isNotEmpty()) {
            labelled = RootShell.run("chcon -hR ${q(context)} ${q("$dest/")}").first == 0
        }
        if (!labelled) RootShell.run("restorecon -R ${q(dest)}")
        return null
    }
}
