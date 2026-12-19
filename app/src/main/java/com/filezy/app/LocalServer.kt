package com.filezy.app

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * A small HTTP server for one folder (no library): files are served with the right type and Range support (video
 * seeking), folders show a file list, a folder with index.html is shown as a website. Nothing outside the folder can be
 * reached, and an optional password (HTTP Basic) protects it. Only GET and HEAD are answered.
 */
class LocalServer(
    root: File,
    private val port: Int,
    private val lan: Boolean,
    private val password: String
) {
    private val root: File = try {
        root.canonicalFile
    } catch (e: IOException) {
        root.absoluteFile
    }
    private val rootPath: String = this.root.path

    @Volatile
    private var server: ServerSocket? = null
    private var pool: ExecutorService? = null

    @Volatile
    var requests = 0L
        private set

    val running: Boolean get() = server?.isClosed == false

    /** Starts listening. Throws when the port is taken. */
    fun start() {
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(java.net.InetSocketAddress(if (lan) null else InetAddress.getByName("127.0.0.1"), port), 64)
        server = ss
        val ex = Executors.newCachedThreadPool()
        pool = ex
        Thread {
            while (!ss.isClosed) {
                try {
                    val s = ss.accept()
                    ex.execute { handle(s) }
                } catch (e: IOException) {
                    break
                } catch (e: RuntimeException) {
                    break
                }
            }
        }.also {
            it.isDaemon = true
            it.name = "filezy-http"
            it.start()
        }
    }

    fun stop() {
        try {
            server?.close()
        } catch (e: IOException) {
            // already closed
        }
        server = null
        pool?.shutdownNow()
        pool = null
    }

    // ------------------------------------------------------------------ one connection

    private fun handle(s: Socket) {
        try {
            s.soTimeout = 20_000
            s.tcpNoDelay = true
            val ins = BufferedInputStream(s.getInputStream(), 8192)
            val os = BufferedOutputStream(s.getOutputStream(), 32768)
            val first = readLine(ins) ?: return
            val parts = first.split(' ')
            if (parts.size < 2) return
            val method = parts[0].uppercase(Locale.US)
            val target = parts[1]
            val headers = HashMap<String, String>()
            var count = 0
            while (count++ < 100) {
                val line = readLine(ins) ?: return
                if (line.isEmpty()) break
                val i = line.indexOf(':')
                if (i > 0) headers[line.substring(0, i).trim().lowercase(Locale.US)] = line.substring(i + 1).trim()
            }
            requests++
            if (method != "GET" && method != "HEAD") {
                sendText(os, 405, "Method Not Allowed", "Only GET and HEAD are supported.", method == "HEAD", "Allow: GET, HEAD")
                return
            }
            if (password.isNotEmpty() && !authorized(headers["authorization"])) {
                sendText(
                    os, 401, "Unauthorized", "Password required.", method == "HEAD",
                    "WWW-Authenticate: Basic realm=\"Filezy\", charset=\"UTF-8\""
                )
                return
            }
            serve(os, method == "HEAD", target, headers)
            os.flush()
        } catch (e: SocketTimeoutException) {
            // idle connection
        } catch (e: IOException) {
            // client went away
        } catch (e: RuntimeException) {
            // never let one bad request kill the server
        } finally {
            try {
                s.close()
            } catch (e: IOException) {
                // ignore
            }
        }
    }

    private fun readLine(ins: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = ins.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) break
            if (c != '\r'.code) sb.append(c.toChar())
            if (sb.length > 8192) throw IOException("line too long")
        }
        return sb.toString()
    }

    private fun authorized(h: String?): Boolean {
        if (h == null || !h.startsWith("Basic ", true)) return false
        return try {
            val raw = String(android.util.Base64.decode(h.substring(6).trim(), android.util.Base64.DEFAULT), Charsets.UTF_8)
            val given = raw.substringAfter(':', "")
            // same time for every wrong guess of the same length
            java.security.MessageDigest.isEqual(given.toByteArray(Charsets.UTF_8), password.toByteArray(Charsets.UTF_8))
        } catch (e: IllegalArgumentException) {
            false
        }
    }

    // ------------------------------------------------------------------ routing

    private fun serve(os: OutputStream, head: Boolean, target: String, headers: Map<String, String>) {
        val rawPath = target.substringBefore('?').substringBefore('#')
        val decoded = try {
            URLDecoder.decode(rawPath.replace("+", "%2B"), "UTF-8")
        } catch (e: IllegalArgumentException) {
            sendText(os, 400, "Bad Request", "Bad address.", head)
            return
        }
        if (decoded.contains('\u0000') || !decoded.startsWith("/")) {
            sendText(os, 400, "Bad Request", "Bad address.", head)
            return
        }
        val f = try {
            File(root, decoded.trimStart('/')).canonicalFile
        } catch (e: IOException) {
            sendText(os, 404, "Not Found", "Not found.", head)
            return
        }
        // nothing outside the shared folder (also through ".." or links)
        if (f.path != rootPath && !f.path.startsWith(rootPath + File.separator)) {
            sendText(os, 403, "Forbidden", "Forbidden.", head)
            return
        }
        if (!f.exists()) {
            sendText(os, 404, "Not Found", "Not found: " + escHtml(decoded), head)
            return
        }
        if (f.isDirectory) {
            // the address must end with a real "/" (also when an old link wrote it as %2F), or the page links would break
            if (!rawPath.endsWith("/")) {
                sendRaw(os, 301, "Moved Permanently", head, "Location: " + encodePath(decoded.trimEnd('/')) + "/", ByteArray(0), "text/plain")
                return
            }
            val index = listOf("index.html", "index.htm").map { File(f, it) }.firstOrNull { it.isFile }
            if (index != null) {
                sendFile(os, head, index, headers)
            } else {
                sendListing(os, head, f, decoded)
            }
            return
        }
        sendFile(os, head, f, headers)
    }

    // ------------------------------------------------------------------ answers

    private val dateFmt: SimpleDateFormat
        get() = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).also { it.timeZone = TimeZone.getTimeZone("GMT") }

    private fun statusLine(os: OutputStream, code: Int, text: String) {
        os.write(("HTTP/1.1 $code $text\r\n").toByteArray(Charsets.ISO_8859_1))
    }

    private fun header(os: OutputStream, line: String) {
        os.write((line + "\r\n").toByteArray(Charsets.ISO_8859_1))
    }

    private fun sendRaw(os: OutputStream, code: Int, text: String, head: Boolean, extra: String, body: ByteArray, type: String) {
        statusLine(os, code, text)
        header(os, "Content-Type: $type")
        header(os, "Content-Length: " + body.size)
        header(os, "Connection: close")
        header(os, "Cache-Control: no-cache")
        header(os, "X-Content-Type-Options: nosniff")
        if (extra.isNotEmpty()) header(os, extra)
        header(os, "")
        if (!head) os.write(body)
        os.flush()
    }

    private fun sendText(os: OutputStream, code: Int, text: String, message: String, head: Boolean, extra: String = "") {
        val html = "<!doctype html><meta charset=utf-8><meta name=viewport content=\"width=device-width,initial-scale=1\">" +
            "<title>$code $text</title><body style=\"font-family:sans-serif;margin:2em\"><h2>$code $text</h2><p>" +
            message + "</p></body>"
        sendRaw(os, code, text, head, extra, html.toByteArray(Charsets.UTF_8), "text/html; charset=utf-8")
    }

    private fun sendFile(os: OutputStream, head: Boolean, f: File, headers: Map<String, String>) {
        val len = f.length()
        val type = mimeOf(f.name)
        var start = 0L
        var end = len - 1
        var partial = false
        val range = headers["range"]
        if (range != null && range.startsWith("bytes=") && !range.contains(",")) {
            val spec = range.substring(6).trim()
            val dash = spec.indexOf('-')
            if (dash >= 0) {
                val a = spec.substring(0, dash).trim()
                val b = spec.substring(dash + 1).trim()
                try {
                    if (a.isEmpty()) {
                        val n = b.toLong()
                        start = maxOf(0L, len - n)
                    } else {
                        start = a.toLong()
                        if (b.isNotEmpty()) end = minOf(b.toLong(), len - 1)
                    }
                    partial = true
                } catch (e: NumberFormatException) {
                    partial = false
                    start = 0L
                    end = len - 1
                }
            }
            if (partial && (start > end || start >= len)) {
                statusLine(os, 416, "Range Not Satisfiable")
                header(os, "Content-Range: bytes */$len")
                header(os, "Content-Length: 0")
                header(os, "Connection: close")
                header(os, "")
                os.flush()
                return
            }
        }
        val count = if (len == 0L) 0L else end - start + 1
        if (partial) statusLine(os, 206, "Partial Content") else statusLine(os, 200, "OK")
        header(os, "Content-Type: $type")
        header(os, "Content-Length: $count")
        header(os, "Accept-Ranges: bytes")
        if (partial) header(os, "Content-Range: bytes $start-$end/$len")
        header(os, "Last-Modified: " + dateFmt.format(Date(f.lastModified())))
        header(os, "Cache-Control: no-cache")
        header(os, "X-Content-Type-Options: nosniff")
        header(os, "Connection: close")
        header(os, "")
        if (head || count == 0L) {
            os.flush()
            return
        }
        RandomAccessFile(f, "r").use { r ->
            r.seek(start)
            val buf = ByteArray(64 * 1024)
            var left = count
            while (left > 0) {
                val n = r.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (n <= 0) break
                os.write(buf, 0, n)
                left -= n
            }
        }
        os.flush()
    }

    private fun sendListing(os: OutputStream, head: Boolean, dir: File, urlPath: String) {
        val kids = dir.listFiles()?.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase(Locale.ROOT) })) ?: emptyList()
        val sb = StringBuilder()
        sb.append("<!doctype html><html><head><meta charset=utf-8>")
        sb.append("<meta name=viewport content=\"width=device-width,initial-scale=1\">")
        sb.append("<title>Index of ").append(escHtml(urlPath)).append("</title>")
        sb.append("<style>body{font-family:system-ui,sans-serif;margin:0;padding:16px;background:#fafafa;color:#222}")
        sb.append("h2{font-size:18px;word-break:break-all}table{border-collapse:collapse;width:100%;max-width:900px}")
        sb.append("td{padding:9px 6px;border-bottom:1px solid #ddd}td.s{text-align:right;color:#666;white-space:nowrap}")
        sb.append("td.d{color:#666;white-space:nowrap}a{color:#1565c0;text-decoration:none;word-break:break-all}")
        sb.append("@media(prefers-color-scheme:dark){body{background:#121212;color:#eee}td{border-color:#333}a{color:#82b1ff}}")
        sb.append("@media(max-width:600px){td.d{display:none}}</style></head><body>")
        // every link is a full path from the server root (/rom/jj.zip), so it never depends on how the page address was typed
        val dirPath = if (urlPath.endsWith("/")) urlPath else "$urlPath/"
        val baseUrl = encodePath(dirPath)
        sb.append("<h2>").append(escHtml(dirPath)).append("</h2><table>")
        if (dirPath != "/") {
            val parent = dirPath.trimEnd('/').substringBeforeLast('/') + "/"
            sb.append("<tr><td colspan=3><a href=\"").append(encodePath(parent)).append("\">&#8593; ..</a></td></tr>")
        }
        val df = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        for (k in kids) {
            val name = k.name + if (k.isDirectory) "/" else ""
            // the "/" that ends a folder link must stay a real slash (not %2F), only the name itself is encoded
            sb.append("<tr><td><a href=\"").append(baseUrl).append(encodeSegment(k.name)).append(if (k.isDirectory) "/" else "")
            sb.append("\">")
            sb.append(if (k.isDirectory) "&#128193; " else "&#128196; ").append(escHtml(name)).append("</a></td>")
            sb.append("<td class=s>").append(if (k.isDirectory) "" else sizeText(k.length())).append("</td>")
            sb.append("<td class=d>").append(df.format(Date(k.lastModified()))).append("</td></tr>")
        }
        if (kids.isEmpty()) sb.append("<tr><td colspan=3>(empty)</td></tr>")
        sb.append("</table></body></html>")
        sendRaw(os, 200, "OK", head, "", sb.toString().toByteArray(Charsets.UTF_8), "text/html; charset=utf-8")
    }

    private fun sizeText(n: Long): String = when {
        n < 1024 -> "$n B"
        n < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", n / 1024.0)
        n < 1024L * 1024 * 1024 -> String.format(Locale.US, "%.1f MB", n / 1048576.0)
        else -> String.format(Locale.US, "%.2f GB", n / 1073741824.0)
    }

    private fun escHtml(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun encodeSegment(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private fun encodePath(p: String): String = p.split('/').joinToString("/") { encodeSegment(it) }

    companion object {

        private val TYPES = mapOf(
            "html" to "text/html; charset=utf-8", "htm" to "text/html; charset=utf-8",
            "css" to "text/css; charset=utf-8", "js" to "text/javascript; charset=utf-8",
            "mjs" to "text/javascript; charset=utf-8", "json" to "application/json; charset=utf-8",
            "map" to "application/json; charset=utf-8", "webmanifest" to "application/manifest+json",
            "txt" to "text/plain; charset=utf-8", "md" to "text/plain; charset=utf-8", "csv" to "text/csv; charset=utf-8",
            "xml" to "application/xml; charset=utf-8", "svg" to "image/svg+xml", "png" to "image/png",
            "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "gif" to "image/gif", "webp" to "image/webp",
            "avif" to "image/avif", "ico" to "image/x-icon", "bmp" to "image/bmp",
            "woff" to "font/woff", "woff2" to "font/woff2", "ttf" to "font/ttf", "otf" to "font/otf",
            "mp4" to "video/mp4", "webm" to "video/webm", "ogv" to "video/ogg", "mkv" to "video/x-matroska",
            "mp3" to "audio/mpeg", "wav" to "audio/wav", "ogg" to "audio/ogg", "m4a" to "audio/mp4",
            "flac" to "audio/flac", "pdf" to "application/pdf", "wasm" to "application/wasm",
            "zip" to "application/zip", "apk" to "application/vnd.android.package-archive"
        )

        fun mimeOf(name: String): String =
            TYPES[name.substringAfterLast('.', "").lowercase(Locale.ROOT)] ?: "application/octet-stream"

        /** Folder that looks like a website: an index.html, or an html file next to .js / .css files. */
        fun looksLikeWebsite(dir: File): Boolean {
            val names = try {
                dir.list() ?: return false
            } catch (e: SecurityException) {
                return false
            }
            if (names.size > 20000) return false
            var html = false
            var assets = false
            for (n in names) {
                val l = n.lowercase(Locale.ROOT)
                if (l == "index.html" || l == "index.htm") return true
                if (l.endsWith(".html") || l.endsWith(".htm")) html = true
                if (l.endsWith(".js") || l.endsWith(".mjs") || l.endsWith(".css")) assets = true
            }
            return html && assets
        }

        /** IPv4 addresses of this phone on Wi-Fi / hotspot / USB tethering (not 127.0.0.1). */
        fun addresses(): List<String> {
            val res = ArrayList<String>()
            try {
                val en = NetworkInterface.getNetworkInterfaces() ?: return res
                for (ni in en) {
                    if (!ni.isUp || ni.isLoopback) continue
                    for (a in ni.inetAddresses) {
                        if (a is java.net.Inet4Address && !a.isLoopbackAddress && !a.isLinkLocalAddress) {
                            a.hostAddress?.let { res.add(it) }
                        }
                    }
                }
            } catch (e: Exception) {
                // no network
            }
            return res
        }
    }
}
