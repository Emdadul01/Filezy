package com.filezy.app.drive

import android.content.Context
import com.filezy.app.github.MiniJson
import com.filezy.app.github.jLong
import com.filezy.app.github.jMap
import com.filezy.app.github.jStr
import net.lingala.zip4j.io.inputstream.ZipInputStream
import net.lingala.zip4j.io.outputstream.ZipOutputStream
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.CompressionLevel
import net.lingala.zip4j.model.enums.CompressionMethod
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Shared stop switch: [cancelled] ends the work, [discard] also throws away the half-finished upload. */
class Ctl {
    @Volatile
    var cancelled = false

    @Volatile
    var discard = false

    fun check() {
        if (cancelled) throw DriveCancelled()
    }
}

/** (what is happening, bytes done, bytes total or -1 when unknown) */
typealias Progress = (String, Long, Long) -> Unit

class BackupSettings(
    val folders: List<File>,
    val keep: Int,                // newest backups kept per folder, 0 = keep all
    val skipUnchanged: Boolean,
    val rootId: String,
    val allKeys: Set<String>      // keys of ALL chosen folders (a one-folder run must not touch the others' unfinished uploads)
)

class FolderResult(val dir: File, val status: Int, val bytes: Long, val message: String, val skipped: Long = 0L) {
    companion object {
        const val OK = 0
        const val UNCHANGED = 1
        const val EMPTY = 2
        const val FAILED = 3
    }
}

class RestoreResult(val files: Long, val skipped: Long, val bytes: Long)

/**
 * Backup = one ZIP per chosen folder (everything inside, subfolders too) uploaded to "Filezy Backups" on Google Drive.
 * Restore = the ZIP is streamed from Drive and unpacked straight into a folder (no big temporary file).
 */
object BackupEngine {

    private const val STATE = "filezy_drive_state"

    /** Files that are already compressed: stored without wasting time on deflate. */
    private val PACKED = setOf(
        "zip", "rar", "7z", "gz", "bz2", "xz", "tgz", "jpg", "jpeg", "png", "webp", "gif", "heic", "heif", "avif",
        "mp4", "mkv", "mov", "avi", "webm", "3gp", "m4v", "mp3", "aac", "m4a", "ogg", "opus", "flac", "apk", "jar",
        "pdf", "docx", "xlsx", "pptx", "odt", "epub"
    )

    /** [skipped] = folders and files that cannot be read. It is part of [text], so a change of access is noticed. */
    class Fp(val files: Long, val bytes: Long, val newest: Long, val skipped: Long = 0L) {
        val text: String get() = "$files-$bytes-$newest" + (if (skipped > 0) "-s$skipped" else "")
    }

    fun sourceKey(dir: File): String {
        val d = MessageDigest.getInstance("SHA-1").digest(dir.absolutePath.toByteArray(Charsets.UTF_8))
        return d.joinToString("") { String.format("%02x", it) }.take(16)
    }

    /** Where the temporary ZIP is built: app storage on the big (external) partition when there is one. */
    fun workDir(ctx: Context): File {
        val base = ctx.getExternalFilesDir(null) ?: ctx.cacheDir
        return File(base, "drive-backup")
    }

    // ------------------------------------------------------------------ walking a folder

    private fun walk(root: File, skip: File?, ctl: Ctl, unreadable: () -> Unit, visit: (File, String, Boolean) -> Unit) {
        val stack = ArrayDeque<Pair<File, String>>()
        stack.add(Pair(root, ""))
        while (stack.isNotEmpty()) {
            val (dir, rel) = stack.removeLast()
            val kids = dir.listFiles()
            if (kids == null) {
                unreadable()
                continue
            }
            for (f in kids) {
                ctl.check()
                if (skip != null && f.canonicalFile == skip.canonicalFile) continue
                if (Files.isSymbolicLink(f.toPath())) continue
                val r = if (rel.isEmpty()) f.name else rel + "/" + f.name
                if (f.isDirectory) {
                    visit(f, r, true)
                    stack.add(Pair(f, r))
                } else if (f.isFile) {
                    visit(f, r, false)
                } else if (!f.exists()) {
                    unreadable() // cannot even be looked at
                }
            }
        }
    }

    fun scan(dir: File, skip: File?, ctl: Ctl, onCount: (Long) -> Unit = {}): Fp {
        var files = 0L
        var bytes = 0L
        var newest = 0L
        var skipped = 0L
        walk(dir, skip, ctl, { skipped++ }) { f, _, isDir ->
            files++
            if (!isDir) {
                bytes += f.length()
                if (!f.canRead()) skipped++
            }
            val m = f.lastModified()
            if (m > newest) newest = m
            if (files % 500 == 0L) onCount(files)
        }
        return Fp(files, bytes, newest, skipped)
    }

    // ------------------------------------------------------------------ zip

    /** Returns how many folders and files could not be read and are therefore missing from the ZIP. */
    private fun zipFolder(dir: File, out: File, skip: File?, total: Long, ctl: Ctl, progress: Progress): Long {
        var skipped = 0L
        var done = 0L
        var lastReport = 0L
        val buf = ByteArray(256 * 1024)
        ZipOutputStream(BufferedOutputStream(FileOutputStream(out), 256 * 1024)).use { zos ->
            walk(dir, skip, ctl, { skipped++ }) { f, rel, isDir ->
                val p = ZipParameters()
                p.lastModifiedFileTime = f.lastModified()
                if (isDir) {
                    p.fileNameInZip = "$rel/"
                    p.compressionMethod = CompressionMethod.STORE
                    zos.putNextEntry(p)
                    zos.closeEntry()
                } else {
                    val ins = try {
                        FileInputStream(f)
                    } catch (e: IOException) {
                        skipped++
                        null // unreadable file: left out, the backup goes on
                    }
                    if (ins != null) {
                        ins.use {
                            val size = f.length()
                            p.fileNameInZip = rel
                            p.entrySize = size
                            p.compressionMethod = CompressionMethod.DEFLATE
                            p.compressionLevel =
                                if (rel.substringAfterLast('.', "").lowercase() in PACKED) CompressionLevel.NO_COMPRESSION
                                else CompressionLevel.FAST
                            zos.putNextEntry(p)
                            var left = size
                            while (left > 0) {
                                ctl.check()
                                val n = ins.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                                if (n < 0) {
                                    // the file got shorter while it was being read: fill up so the entry stays valid
                                    java.util.Arrays.fill(buf, 0.toByte())
                                    while (left > 0) {
                                        val z = minOf(buf.size.toLong(), left).toInt()
                                        zos.write(buf, 0, z)
                                        left -= z
                                    }
                                    break
                                }
                                zos.write(buf, 0, n)
                                left -= n
                                done += n
                                val now = System.currentTimeMillis()
                                if (now - lastReport > 200) {
                                    lastReport = now
                                    progress("Packing  $rel", done, total)
                                }
                            }
                            zos.closeEntry()
                        }
                    }
                }
            }
        }
        return skipped
    }

    // ------------------------------------------------------------------ pending (unfinished) uploads

    private class Pending(
        val src: String,
        val zip: String,
        val session: String,
        val total: Long,
        val name: String,
        val desc: String,
        val props: Map<String, String>
    )

    private fun savePending(ctx: Context, p: Pending) {
        val json = MiniJson.write(
            mapOf(
                "zip" to p.zip, "session" to p.session, "total" to p.total,
                "name" to p.name, "desc" to p.desc, "props" to p.props
            )
        )
        ctx.getSharedPreferences(STATE, Context.MODE_PRIVATE).edit().putString("pend_" + p.src, json).apply()
    }

    private fun loadPending(ctx: Context, src: String): Pending? {
        val text = ctx.getSharedPreferences(STATE, Context.MODE_PRIVATE).getString("pend_$src", null) ?: return null
        return try {
            val j = MiniJson.parse(text).jMap()
            val props = LinkedHashMap<String, String>()
            for ((k, v) in j["props"].jMap()) props[k] = v?.toString() ?: ""
            Pending(src, j.jStr("zip"), j.jStr("session"), j.jLong("total"), j.jStr("name"), j.jStr("desc"), props)
        } catch (e: Exception) {
            null
        }
    }

    private fun clearPending(ctx: Context, src: String) {
        val sp = ctx.getSharedPreferences(STATE, Context.MODE_PRIVATE)
        loadPending(ctx, src)?.let { File(it.zip).delete() }
        sp.edit().remove("pend_$src").apply()
    }

    /** Leftovers of folders that are not in the list any more, and stray temporary files. */
    fun cleanup(ctx: Context, keepKeys: Set<String>) {
        val sp = ctx.getSharedPreferences(STATE, Context.MODE_PRIVATE)
        val live = HashSet<String>()
        for (k in sp.all.keys.toList()) {
            if (!k.startsWith("pend_")) continue
            val src = k.removePrefix("pend_")
            if (src in keepKeys) {
                val p = loadPending(ctx, src)
                if (p != null && File(p.zip).isFile) live.add(File(p.zip).absolutePath) else clearPending(ctx, src)
            } else {
                clearPending(ctx, src)
            }
        }
        workDir(ctx).listFiles()?.forEach { if (it.absolutePath !in live) it.delete() }
    }

    // ------------------------------------------------------------------ backup

    private fun safeName(s: String): String =
        s.replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_").trim('_', '.').ifEmpty { "storage" }

    /**
     * Backs up every folder of [st]. A problem with one folder is noted and the next folder is still done;
     * a sign-in problem, a full Drive or a cancel stops everything (thrown).
     */
    fun backup(ctx: Context, api: DriveApi, st: BackupSettings, ctl: Ctl, progress: Progress): List<FolderResult> {
        val work = workDir(ctx)
        work.mkdirs()
        cleanup(ctx, st.allKeys + st.folders.map { sourceKey(it) })
        progress("Checking Google Drive", 0, -1)
        val remote = ArrayList(api.listBackups(st.rootId))
        val results = ArrayList<FolderResult>()
        for (dir in st.folders) {
            ctl.check()
            try {
                results.add(backupOne(ctx, api, st, dir, work, remote, ctl, progress))
            } catch (e: DriveCancelled) {
                throw e
            } catch (e: DriveSignInNeeded) {
                throw e
            } catch (e: DriveException) {
                if (e.reason == "storageQuotaExceeded") throw e
                results.add(FolderResult(dir, FolderResult.FAILED, 0, e.message ?: "Error"))
            } catch (e: IOException) {
                val full = (e.message ?: "").let { it.contains("ENOSPC") || it.contains("No space", true) }
                results.add(
                    FolderResult(
                        dir, FolderResult.FAILED, 0,
                        if (full) "Not enough free space on the phone for the temporary backup file" else (e.message ?: "I/O error")
                    )
                )
            }
        }
        return results
    }

    private fun backupOne(
        ctx: Context, api: DriveApi, st: BackupSettings, dir: File, work: File,
        remote: MutableList<RemoteBackup>, ctl: Ctl, progress: Progress
    ): FolderResult {
        if (!dir.isDirectory) return FolderResult(dir, FolderResult.FAILED, 0, "Folder not found")
        val key = sourceKey(dir)
        var pending = loadPending(ctx, key)
        if (pending != null && !(File(pending.zip).isFile && File(pending.zip).length() == pending.total)) {
            clearPending(ctx, key)
            pending = null
        }

        if (pending == null) {
            progress("Scanning  ${dir.name}", 0, -1)
            val fp = scan(dir, work, ctl) { n -> progress("Scanning  ${dir.name}  ($n)", 0, -1) }
            if (fp.files == 0L) {
                return if (fp.skipped > 0) FolderResult(dir, FolderResult.FAILED, 0, "The folder cannot be read")
                else FolderResult(dir, FolderResult.EMPTY, 0, "Folder is empty")
            }
            if (st.skipUnchanged) {
                val last = remote.filter { it.sourceKey == key }.maxByOrNull { it.createdMs }
                if (last != null && last.fingerprint == fp.text) {
                    return FolderResult(dir, FolderResult.UNCHANGED, 0, "No changes since " + last.name, fp.skipped)
                }
            }
            if (work.usableSpace < 64L * 1024 * 1024) {
                throw DriveException("Not enough free space on the phone for the temporary backup file")
            }
            val part = File(work, "$key.zip.part")
            val zip = File(work, "$key.zip")
            part.delete()
            zip.delete()
            var skipped = 0L
            try {
                skipped = zipFolder(dir, part, work, fp.bytes, ctl, progress)
                if (!part.renameTo(zip)) throw IOException("Could not finish the temporary backup file")
            } catch (e: Throwable) {
                part.delete()
                zip.delete()
                throw e
            }
            val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.US).format(Date())
            pending = Pending(
                key, zip.absolutePath, "", zip.length(),
                safeName(dir.name) + "_" + stamp + ".zip",
                dir.absolutePath,
                mapOf(
                    "filezy" to "1", "src" to key,
                    // a file that failed only while packing must not count as "unchanged" next time
                    "fp" to if (skipped > fp.skipped) fp.text + "-partial" else fp.text,
                    "files" to fp.files.toString(), "bytes" to fp.bytes.toString(), "skipped" to skipped.toString()
                )
            )
            savePending(ctx, pending)
        }

        val pend: Pending = requireNotNull(pending)
        val zipFile = File(pend.zip)
        var session = pend.session
        val total = pend.total
        var fileId = ""
        try {
            var attempt = 0
            while (true) {
                try {
                    if (session.isEmpty()) {
                        session = api.startUpload(st.rootId, pend.name, pend.desc, pend.props, total)
                        savePending(ctx, Pending(key, pend.zip, session, total, pend.name, pend.desc, pend.props))
                    }
                    fileId = api.upload(session, zipFile) { sent -> progress("Uploading  ${pend.name}", sent, total) }
                    break
                } catch (e: DriveApi.SessionLost) {
                    // the session expired: start a fresh one (once more is enough)
                    session = ""
                    if (++attempt > 2) throw DriveException("Google Drive keeps refusing the upload")
                }
            }
        } catch (e: DriveCancelled) {
            if (ctl.discard) clearPending(ctx, key)
            throw e
        }

        clearPending(ctx, key)
        remote.add(
            RemoteBackup(
                fileId, pend.name, total, System.currentTimeMillis(), pend.desc, key,
                pend.props["fp"] ?: "", (pend.props["files"] ?: "0").toLongOrNull() ?: 0L,
                (pend.props["bytes"] ?: "0").toLongOrNull() ?: 0L
            )
        )

        // keep only the newest N backups of this folder; an incomplete one never pushes older ones out
        val missing = (pend.props["skipped"] ?: "0").toLongOrNull() ?: 0L
        if (st.keep > 0 && missing == 0L) {
            progress("Removing old backups", 0, -1)
            val mine = remote.filter { it.sourceKey == key }.sortedByDescending { it.createdMs }
            for (old in mine.filter { it.id != fileId }.drop(st.keep - 1)) {
                try {
                    api.delete(old.id)
                    remote.remove(old)
                } catch (e: DriveException) {
                    // an old backup that cannot be removed now is removed by the next run
                }
            }
        }
        return FolderResult(dir, FolderResult.OK, total, pend.name, missing)
    }

    // ------------------------------------------------------------------ restore

    private class Counting(ins: InputStream, val onBytes: (Long) -> Unit) : FilterInputStream(ins) {
        var count = 0L

        override fun read(): Int {
            val b = super.read()
            if (b >= 0) {
                count++
                onBytes(count)
            }
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = super.read(b, off, len)
            if (n > 0) {
                count += n
                onBytes(count)
            }
            return n
        }
    }

    private fun safeChild(dest: File, name: String): File? {
        val clean = name.replace('\\', '/').trimStart('/')
        if (clean.isEmpty()) return null
        if (clean.split('/').any { it == ".." }) return null
        return File(dest, clean)
    }

    /**
     * Unpacks backup [b] into [dest]. [overwrite] = replace files that already exist (a replaced file is written to a
     * temporary name first, so a failure keeps the old file); false = existing files are left alone.
     */
    fun restore(api: DriveApi, b: RemoteBackup, dest: File, overwrite: Boolean, ctl: Ctl, progress: Progress): RestoreResult {
        dest.mkdirs()
        if (!dest.isDirectory) throw DriveException("Cannot create the folder " + dest.absolutePath)
        var files = 0L
        var skipped = 0L
        var bytes = 0L
        var lastReport = 0L
        val buf = ByteArray(256 * 1024)
        val total = if (b.size > 0) b.size else -1L
        val raw = api.openDownload(b.id)
        val counting = Counting(BufferedInputStream(raw, 256 * 1024)) { n ->
            val now = System.currentTimeMillis()
            if (now - lastReport > 200) {
                lastReport = now
                progress("Restoring  ${b.name}", n, total)
            }
        }
        try {
            ZipInputStream(counting).use { zin ->
                while (true) {
                    ctl.check()
                    val h = zin.nextEntry ?: break
                    val target = safeChild(dest, h.fileName) ?: continue
                    if (h.isDirectory) {
                        if (target.isFile) {
                            skipped++
                        } else {
                            target.mkdirs()
                        }
                        continue
                    }
                    if (target.isDirectory || (target.exists() && !overwrite)) {
                        skipped++
                        continue
                    }
                    target.parentFile?.mkdirs()
                    val tmp = File(target.parentFile, target.name + ".filezy-tmp")
                    val sink = try {
                        FileOutputStream(tmp)
                    } catch (e: IOException) {
                        null // e.g. a file is in the way of a folder: this entry is left out, the rest goes on
                    }
                    if (sink == null) {
                        skipped++
                        continue
                    }
                    try {
                        sink.use { os ->
                            while (true) {
                                ctl.check()
                                val n = zin.read(buf)
                                if (n < 0) break
                                os.write(buf, 0, n)
                                bytes += n
                            }
                        }
                        if (target.exists()) target.delete()
                        if (!tmp.renameTo(target)) throw IOException("Could not write " + target.name)
                        val t = h.lastModifiedTimeEpoch
                        if (t > 0) target.setLastModified(t)
                        files++
                    } catch (e: Throwable) {
                        tmp.delete()
                        throw e
                    }
                }
            }
        } finally {
            try {
                raw.close()
            } catch (e: IOException) {
                // already closed
            }
        }
        return RestoreResult(files, skipped, bytes)
    }
}
