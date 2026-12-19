package com.filezy.app.drive

import android.content.Context
import com.filezy.app.github.MiniJson
import com.filezy.app.github.jList
import com.filezy.app.github.jLong
import com.filezy.app.github.jMap
import com.filezy.app.github.jStr
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant

/** One backup file on Google Drive. */
class RemoteBackup(
    val id: String,
    val name: String,
    val size: Long,
    val createdMs: Long,
    val sourcePath: String,
    val sourceKey: String,
    val fingerprint: String,
    val fileCount: Long,
    val rawBytes: Long
)

/** What the caller needs to stop a long request: true = stop now. */
typealias CancelCheck = () -> Boolean

/**
 * The few Google Drive REST calls Filezy needs (v3): one app folder, upload with the resumable protocol, list,
 * download, delete. Plain HttpURLConnection, no library. With the "drive.file" scope only files created by Filezy
 * are visible, which is exactly what backups are.
 */
class DriveApi(ctx: Context, private val clientId: String, private val cancelled: CancelCheck = { false }) {

    companion object {
        const val ROOT_NAME = "Filezy Backups"
        const val CHUNK = 8L * 1024 * 1024            // must be a multiple of 256 KiB
        private const val FILES = "https://www.googleapis.com/drive/v3/files"
        private const val UPLOAD = "https://www.googleapis.com/upload/drive/v3/files"
        private const val FOLDER_MIME = "application/vnd.google-apps.folder"
        private const val MAX_TRIES = 6

        private val lock = Any()
        private var cachedToken: String? = null
        private var cachedExpiry = 0L

        /** Forget the short-lived token (the account or the client changed). */
        fun invalidateToken() {
            synchronized(lock) {
                cachedToken = null
                cachedExpiry = 0L
            }
        }
    }

    private val app = ctx.applicationContext

    /** Thrown when an upload session is gone and the upload has to start over. */
    class SessionLost : Exception("Upload session lost")

    class Resp(val code: Int, val text: String, val headers: Map<String?, List<String>>) {
        fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, true) }?.value?.firstOrNull()
    }

    // ---------------------------------------------------------------- token

    private fun accessToken(forceNew: Boolean = false): String {
        synchronized(lock) {
            val now = System.currentTimeMillis()
            val c = cachedToken
            if (!forceNew && c != null && now < cachedExpiry) return c
            val refresh = DriveTokenStore.refreshToken(app)
                ?: throw DriveSignInNeeded("Not signed in to Google")
            val (tok, exp) = GoogleAuth.refresh(clientId, refresh)
            cachedToken = tok
            cachedExpiry = exp
            return tok
        }
    }

    private fun forgetToken() {
        synchronized(lock) { cachedToken = null }
    }

    private fun check() {
        if (cancelled()) throw DriveCancelled()
    }

    private fun sleepChecking(ms: Long) {
        var left = ms
        while (left > 0) {
            check()
            val s = minOf(left, 250L)
            try {
                Thread.sleep(s)
            } catch (e: InterruptedException) {
                throw DriveCancelled()
            }
            left -= s
        }
    }

    // ---------------------------------------------------------------- plain request

    private fun errorOf(code: Int, text: String): DriveException {
        val err = try {
            MiniJson.parse(text).jMap().jMap2("error")
        } catch (e: IllegalArgumentException) {
            emptyMap()
        }
        val msg = err.jStr("message")
        val reason = err.jList("errors").firstOrNull().jMap().jStr("reason").ifEmpty { err.jStr("status") }
        val nice = when {
            reason == "storageQuotaExceeded" -> "Your Google Drive is full. Free some space in Drive and try again."
            reason == "accessNotConfigured" || reason == "SERVICE_DISABLED" || msg.contains("has not been used", true) ->
                "The Google Drive API is switched off for your Google Cloud project. Open APIs & Services > Library, search \"Google Drive API\" and press Enable."
            reason == "rateLimitExceeded" || reason == "userRateLimitExceeded" -> "Google says too many requests. It will be tried again later."
            code == 403 && msg.isNotEmpty() -> msg
            msg.isNotEmpty() -> msg
            else -> "Google Drive answered $code"
        }
        return DriveException(nice, code, reason)
    }

    private fun Map<String, Any?>.jMap2(key: String): Map<String, Any?> = this[key].jMap()

    private fun Map<String, Any?>.jList(key: String): List<Any?> = this[key].jList()

    /** JSON or text request with token refresh on 401 and retry with waiting on 429 / 5xx / network errors. */
    private fun call(
        method: String,
        url: String,
        body: ByteArray? = null,
        headers: Map<String, String> = emptyMap()
    ): Resp {
        var tries = 0
        var refreshed = false
        while (true) {
            check()
            var c: HttpURLConnection? = null
            try {
                c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 20000
                c.readTimeout = 60000
                c.instanceFollowRedirects = false
                c.requestMethod = method
                c.setRequestProperty("Authorization", "Bearer " + accessToken())
                c.setRequestProperty("Accept", "application/json")
                for ((k, v) in headers) c.setRequestProperty(k, v)
                if (body != null) {
                    c.doOutput = true
                    c.setFixedLengthStreamingMode(body.size)
                    c.outputStream.use { it.write(body) }
                }
                val code = c.responseCode
                val stream = if (code in 200..399) c.inputStream else c.errorStream
                val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                val r = Resp(code, text, c.headerFields)
                when {
                    code in 200..399 -> return r
                    code == 401 && !refreshed -> {
                        refreshed = true
                        forgetToken()
                    }
                    code == 401 -> throw DriveSignInNeeded("Google refused the saved sign-in. Sign in again.")
                    code == 429 || code >= 500 || (code == 403 && errorOf(code, text).reason.let { it == "rateLimitExceeded" || it == "userRateLimitExceeded" }) -> {
                        if (++tries >= MAX_TRIES) throw errorOf(code, text)
                        sleepChecking(minOf(1000L shl tries, 30000L))
                    }
                    else -> throw errorOf(code, text)
                }
            } catch (e: IOException) {
                if (++tries >= MAX_TRIES) throw DriveException("Network error: ${e.message ?: e.javaClass.simpleName}")
                sleepChecking(minOf(1000L shl tries, 30000L))
            } finally {
                c?.disconnect()
            }
        }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /** Escapes a value for use inside a Drive query string literal. */
    private fun q(s: String) = s.replace("\\", "\\\\").replace("'", "\\'")

    // ---------------------------------------------------------------- folder

    /**
     * The "Filezy Backups" folder: [knownId] if it still exists, else found by name, else created.
     * With [create] = false nothing is created and "" is returned when there is no such folder yet.
     */
    fun rootFolder(knownId: String, create: Boolean = true): String {
        if (knownId.isNotEmpty()) {
            try {
                val r = call("GET", "$FILES/${enc(knownId)}?fields=id,trashed,mimeType")
                val j = MiniJson.parse(r.text).jMap()
                if (j.jStr("id").isNotEmpty() && j["trashed"] != true && j.jStr("mimeType") == FOLDER_MIME) return knownId
            } catch (e: DriveException) {
                if (e.status != 404 && e.status != 403) throw e
            }
        }
        val query = "name='${q(ROOT_NAME)}' and mimeType='$FOLDER_MIME' and trashed=false"
        val r = call("GET", "$FILES?q=${enc(query)}&fields=files(id)&pageSize=1")
        val existing = MiniJson.parse(r.text).jMap().jList("files").firstOrNull().jMap().jStr("id")
        if (existing.isNotEmpty()) return existing
        if (!create) return ""
        val meta = MiniJson.write(mapOf("name" to ROOT_NAME, "mimeType" to FOLDER_MIME))
        val c = call(
            "POST", "$FILES?fields=id", meta.toByteArray(Charsets.UTF_8),
            mapOf("Content-Type" to "application/json; charset=UTF-8")
        )
        val id = MiniJson.parse(c.text).jMap().jStr("id")
        if (id.isEmpty()) throw DriveException("Google Drive did not create the backup folder")
        return id
    }

    // ---------------------------------------------------------------- list / delete

    fun listBackups(rootId: String): List<RemoteBackup> {
        val out = ArrayList<RemoteBackup>()
        var page = ""
        val query = "'${q(rootId)}' in parents and trashed=false and appProperties has { key='filezy' and value='1' }"
        do {
            check()
            val url = FILES + "?q=" + enc(query) +
                "&fields=" + enc("nextPageToken,files(id,name,size,createdTime,description,appProperties)") +
                "&orderBy=" + enc("createdTime desc") + "&pageSize=200" +
                (if (page.isNotEmpty()) "&pageToken=" + enc(page) else "")
            val j = MiniJson.parse(call("GET", url).text).jMap()
            for (f in j.jList("files")) {
                val m = f.jMap()
                val props = m.jMap2("appProperties")
                val created = try {
                    Instant.parse(m.jStr("createdTime")).toEpochMilli()
                } catch (e: Exception) {
                    0L
                }
                out.add(
                    RemoteBackup(
                        m.jStr("id"), m.jStr("name"), m.jStr("size").toLongOrNull() ?: 0L, created,
                        m.jStr("description"), props.jStr("src"), props.jStr("fp"),
                        props.jStr("files").toLongOrNull() ?: 0L, props.jStr("bytes").toLongOrNull() ?: 0L
                    )
                )
            }
            page = j.jStr("nextPageToken")
        } while (page.isNotEmpty())
        return out
    }

    fun delete(id: String) {
        try {
            call("DELETE", "$FILES/${enc(id)}")
        } catch (e: DriveException) {
            if (e.status != 404) throw e
        }
    }

    // ---------------------------------------------------------------- upload (resumable)

    /** Starts an upload session and returns its URL. */
    fun startUpload(rootId: String, name: String, description: String, props: Map<String, String>, size: Long): String {
        val meta = MiniJson.write(
            mapOf(
                "name" to name,
                "parents" to listOf(rootId),
                "description" to description,
                "mimeType" to "application/zip",
                "appProperties" to props
            )
        )
        val r = call(
            "POST", "$UPLOAD?uploadType=resumable&fields=id",
            meta.toByteArray(Charsets.UTF_8),
            mapOf(
                "Content-Type" to "application/json; charset=UTF-8",
                "X-Upload-Content-Type" to "application/zip",
                "X-Upload-Content-Length" to size.toString()
            )
        )
        return r.header("Location") ?: throw DriveException("Google Drive did not start the upload")
    }

    private class Put(val code: Int, val rangeEnd: Long, val text: String)

    private fun parseRangeEnd(range: String?): Long {
        // "bytes=0-12345" = this many bytes are stored; none = nothing yet
        val end = range?.substringAfter('-', "")?.toLongOrNull() ?: return 0L
        return end + 1
    }

    /** Asks Google how many bytes of the session it already has. Returns -1 when the upload is already complete. */
    fun uploadedBytes(session: String, total: Long): Long {
        val p = put(session, null, 0, 0, "bytes */$total")
        return when (p.code) {
            200, 201 -> -1L
            308 -> p.rangeEnd
            404, 410 -> throw SessionLost()
            else -> throw errorOf(p.code, p.text)
        }
    }

    private fun put(session: String, file: File?, from: Long, len: Long, contentRange: String, onBytes: (Long) -> Unit = {}): Put {
        val c = URL(session).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 20000
            c.readTimeout = 120000
            c.instanceFollowRedirects = false
            c.requestMethod = "PUT"
            c.doOutput = true
            c.setRequestProperty("Content-Range", contentRange)
            c.setRequestProperty("Content-Type", "application/zip")
            c.setFixedLengthStreamingMode(len)
            if (file != null && len > 0) {
                c.outputStream.use { os ->
                    FileInputStream(file).use { ins ->
                        var skipped = 0L
                        while (skipped < from) {
                            val n = ins.skip(from - skipped)
                            if (n <= 0) throw IOException("Cannot read the backup file")
                            skipped += n
                        }
                        val buf = ByteArray(64 * 1024)
                        var left = len
                        while (left > 0) {
                            check()
                            val n = ins.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                            if (n < 0) throw IOException("The backup file got shorter")
                            os.write(buf, 0, n)
                            left -= n
                            onBytes(n.toLong())
                        }
                    }
                }
            } else {
                c.outputStream.close()
            }
            val code = c.responseCode
            val stream = if (code in 200..399) c.inputStream else c.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            return Put(code, parseRangeEnd(c.getHeaderField("Range")), text)
        } finally {
            c.disconnect()
        }
    }

    /**
     * Sends [file] to the session in 8 MB pieces, continuing where Google says it stopped. Returns the Drive file id.
     * Network problems are retried with waiting; [onProgress] gets the number of bytes that are safe on Drive.
     */
    fun upload(session: String, file: File, onProgress: (Long) -> Unit): String {
        val total = file.length()
        var offset = 0L
        var needStatus = true   // ask Google where to continue: at the start and after every problem
        var fails = 0
        while (true) {
            check()
            try {
                if (needStatus) {
                    val have = uploadedBytes(session, total)
                    if (have < 0) return finishedId(session, total)
                    offset = have
                    needStatus = false
                    onProgress(offset)
                }
                if (offset >= total) return finishedId(session, total)
                val len = minOf(CHUNK, total - offset)
                val range = "bytes $offset-${offset + len - 1}/$total"
                val start = offset
                var sentInChunk = 0L
                val p = put(session, file, start, len, range) { n ->
                    sentInChunk += n
                    onProgress(start + sentInChunk)
                }
                when {
                    p.code == 200 || p.code == 201 -> {
                        val id = MiniJson.parse(p.text).jMap().jStr("id")
                        if (id.isEmpty()) throw DriveException("Google Drive did not confirm the upload")
                        onProgress(total)
                        return id
                    }
                    p.code == 308 -> {
                        if (p.rangeEnd > start) {
                            offset = p.rangeEnd   // exactly what Google stored, nothing assumed
                            fails = 0
                            onProgress(offset)
                        } else {
                            throw IOException("Google stored nothing of the piece")
                        }
                    }
                    p.code == 404 || p.code == 410 -> throw SessionLost()
                    p.code == 401 || p.code == 403 && errorOf(p.code, p.text).reason == "storageQuotaExceeded" -> throw errorOf(p.code, p.text)
                    p.code == 429 || p.code >= 500 -> throw IOException("Google answered ${p.code}")
                    else -> throw errorOf(p.code, p.text)
                }
            } catch (e: IOException) {
                if (++fails >= MAX_TRIES) throw DriveException("Network error: ${e.message ?: e.javaClass.simpleName}")
                needStatus = true
                sleepChecking(minOf(1000L shl fails, 30000L))
            }
        }
    }

    /** The upload finished earlier (or just now); find the new file's id from the session. */
    private fun finishedId(session: String, total: Long): String {
        // A finished session answers a status query with the file resource.
        val p = put(session, null, 0, 0, "bytes */$total")
        if (p.code == 200 || p.code == 201) {
            val id = MiniJson.parse(p.text).jMap().jStr("id")
            if (id.isNotEmpty()) return id
        }
        throw DriveException("Google Drive did not confirm the upload")
    }

    // ---------------------------------------------------------------- download

    /** Streams the backup file. The caller closes the stream. */
    fun openDownload(id: String): InputStream {
        var refreshed = false
        var tries = 0
        while (true) {
            check()
            val c = URL("$FILES/${enc(id)}?alt=media").openConnection() as HttpURLConnection
            try {
                c.connectTimeout = 20000
                c.readTimeout = 60000
                c.setRequestProperty("Authorization", "Bearer " + accessToken())
                val code = c.responseCode
                if (code in 200..299) {
                    val ins = c.inputStream
                    return object : InputStream() {
                        override fun read(): Int = ins.read()
                        override fun read(b: ByteArray, off: Int, len: Int): Int {
                            check()
                            return ins.read(b, off, len)
                        }

                        override fun close() {
                            try {
                                ins.close()
                            } finally {
                                c.disconnect()
                            }
                        }
                    }
                }
                val text = c.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                c.disconnect()
                when {
                    code == 401 && !refreshed -> {
                        refreshed = true
                        forgetToken()
                    }
                    code == 401 -> throw DriveSignInNeeded("Google refused the saved sign-in. Sign in again.")
                    code == 429 || code >= 500 -> {
                        if (++tries >= MAX_TRIES) throw errorOf(code, text)
                        sleepChecking(minOf(1000L shl tries, 30000L))
                    }
                    code == 404 -> throw DriveException("This backup does not exist on Google Drive any more.", 404)
                    else -> throw errorOf(code, text)
                }
            } catch (e: IOException) {
                c.disconnect()
                if (++tries >= MAX_TRIES) throw DriveException("Network error: ${e.message ?: e.javaClass.simpleName}")
                sleepChecking(minOf(1000L shl tries, 30000L))
            }
        }
    }
}
