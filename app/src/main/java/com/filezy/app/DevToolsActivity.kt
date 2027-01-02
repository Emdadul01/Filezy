package com.filezy.app

import android.graphics.Bitmap
import android.os.Bundle
import android.os.Environment
import android.text.InputType
import android.widget.*
import com.arthenica.ffmpegkit.FFmpegKit
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import com.googlecode.tesseract.android.TessBaseAPI
import org.luaj.vm2.lib.jse.JsePlatform
import com.arthenica.ffmpegkit.ReturnCode
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.bitmap.DownsampleStrategy
import com.bumptech.glide.request.target.Target
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.apache.ftpserver.ConnectionConfigFactory
import org.apache.ftpserver.FtpServer
import org.apache.ftpserver.FtpServerFactory
import org.apache.ftpserver.listener.ListenerFactory
import org.apache.ftpserver.usermanager.PropertiesUserManagerFactory
import org.apache.ftpserver.usermanager.impl.BaseUser
import org.apache.ftpserver.usermanager.impl.WritePermission
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.diff.DiffFormatter
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URL
import kotlin.concurrent.thread

private object Ftp { var server: FtpServer? = null }

/** Developer tools: databases, git, GitHub Actions, syntax check, media, OCR, FTP server. */
class DevToolsActivity : PlainActivity() {
    private val sd get() = Environment.getExternalStorageDirectory()
    private val outDir get() = File(sd, "Filezy").apply { mkdirs() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "Dev tools"
        val menu = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(8)) }
        listOf<Pair<String, () -> Unit>>(
            "Upstash Redis viewer" to { upstash() }, "Cloudflare D1 viewer" to { d1() },
            "Git diff / history" to { git() }, "GitHub Actions" to { actions() },
            "Lua / Python syntax check" to { syntax() }, "Video to GIF" to { gif() },
            "Image compress / resize" to { image() }, "Image to text (OCR)" to { ocr() },
            "FTP server" to { ftp() }
        ).forEach { (name, f) -> menu.addView(Button(this).apply { text = name; setOnClickListener { f() } }) }
        content.addView(ScrollView(this).apply { addView(menu) })
    }

    private fun dialog(title: String) = MaterialAlertDialogBuilder(this).setTitle(title)

    private fun view(title: String, body: String) {
        val t = TextView(this).apply {
            text = body.takeLast(60000).ifBlank { "(empty)" }
            typeface = android.graphics.Typeface.MONOSPACE
            textSize = 11f
            setTextIsSelectable(true)
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        dialog(title).setView(ScrollView(this).apply { addView(t) }).setPositiveButton(android.R.string.ok, null).show()
    }

    private fun list(title: String, items: List<String>, tap: (Int) -> Unit) {
        dialog(title).setItems(items.toTypedArray()) { _, i -> tap(i) }.show()
    }

    /** Text fields that remember their last values. */
    private fun form(title: String, vararg hints: String, done: (List<String>) -> Unit) {
        val saved = getSharedPreferences("devtools", MODE_PRIVATE)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), 0, dp(20), 0) }
        val fields = hints.map { h ->
            EditText(this).apply {
                hint = h
                setSingleLine()
                if ("token" in h || "password" in h)
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                setText(saved.getString("$title/$h", ""))
                box.addView(this)
            }
        }
        dialog(title).setView(box).setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val values = fields.map { it.text.toString().trim() }
                saved.edit().apply { hints.indices.forEach { putString("$title/${hints[it]}", values[it]) } }.apply()
                done(values)
            }.show()
    }

    private fun pick(folder: Boolean, dir: File = sd, done: (File) -> Unit) {
        val kids = dir.listFiles().orEmpty().filter { !folder || it.isDirectory }
            .sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
        val names = listOf("..") + kids.map { if (it.isDirectory) it.name + "/" else it.name }
        val d = dialog(dir.path).setItems(names.toTypedArray()) { _, i ->
            val f = if (i == 0) dir.parentFile ?: dir else kids[i - 1]
            if (f.isDirectory) pick(folder, f, done) else done(f)
        }
        if (folder) d.setPositiveButton("Use this folder") { _, _ -> done(dir) }
        d.show()
    }

    private fun <T> bg(work: () -> T, done: (T) -> Unit) {
        toast("Working…")
        thread {
            val r = runCatching(work)
            runOnUiThread { if (!isDestroyed) r.fold({ done(it) }, { showError(it) }) }
        }
    }

    private fun http(url: String, token: String?, body: String? = null, accept: String? = null): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = false // log downloads redirect; the token must not follow
        c.connectTimeout = 15000
        c.readTimeout = 30000
        if (token != null) c.setRequestProperty("Authorization", "Bearer $token")
        if (accept != null) c.setRequestProperty("Accept", accept)
        if (body != null) {
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = c.responseCode
        if (code in 300..399) return http(c.getHeaderField("Location"), null)
        val s = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code >= 400) error("HTTP $code\n${s.take(500)}")
        return s
    }

    // ---- databases (read only) ----
    private fun upstash() = form("Upstash", "REST URL", "REST token (read-only)", "Command, e.g. SCAN 0 COUNT 100") { v ->
        val cmd = v[2].split(Regex("\\s+"))
        val safe = setOf("GET", "MGET", "SCAN", "TYPE", "TTL", "EXISTS", "HGETALL", "SMEMBERS", "LRANGE", "ZRANGE", "DBSIZE")
        if (cmd[0].uppercase() !in safe || !v[0].startsWith("https://")) showMessage("Blocked", "Use https and a read command: $safe")
        else bg({ JSONObject(http(v[0], v[1], JSONArray(cmd).toString())).toString(2) }) { view(v[2], it) }
    }

    private fun d1() = form("D1", "Account ID", "Database ID", "API token (D1 read)", "SELECT query") { v ->
        val sql = v[3].trimEnd(';')
        if (!sql.startsWith("select", true) || ';' in sql) showMessage("Blocked", "Only one SELECT query is allowed.")
        else bg({
            val url = "https://api.cloudflare.com/client/v4/accounts/${v[0]}/d1/database/${v[1]}/query"
            JSONObject(http(url, v[2], JSONObject().put("sql", sql).toString())).toString(2)
        }) { view("Result", it) }
    }

    // ---- git (local repository, JGit) ----
    private fun git() = pick(true) { dir ->
        list(dir.name, listOf("Uncommitted changes", "Commit history")) { choice ->
            if (choice == 0) bg({
                Git.open(dir).use { g ->
                    val o = ByteArrayOutputStream()
                    g.diff().setCached(true).setOutputStream(o).call()
                    g.diff().setOutputStream(o).call()
                    "Untracked: ${g.status().call().untracked}\n\n$o"
                }
            }) { view("Diff", it) }
            else bg({ Git.open(dir).use { g -> g.log().setMaxCount(100).call().toList() } }) { commits ->
                list("History", commits.map { "${it.name.take(7)}  ${it.shortMessage}" }) { i ->
                    val c = commits[i]
                    bg({
                        Git.open(dir).use { g ->
                            val o = ByteArrayOutputStream()
                            if (c.parentCount > 0) DiffFormatter(o).use { f ->
                                f.setRepository(g.repository)
                                f.format(f.scan(g.repository.resolve("${c.name}^^{tree}"), g.repository.resolve("${c.name}^{tree}")))
                            }
                            "${c.authorIdent.name}\n${c.fullMessage}\n$o"
                        }
                    }) { view(c.name.take(7), it) }
                }
            }
        }
    }

    // ---- GitHub Actions ----
    private fun actions() = form("GitHub Actions", "owner/repo", "token (Actions read)") { v ->
        val api = "https://api.github.com/repos/${v[0]}/actions"
        val token = v[1].ifEmpty { null }
        fun items(url: String, key: String): List<JSONObject> {
            val a = JSONObject(http(url, token)).getJSONArray(key)
            return (0 until a.length()).map { a.getJSONObject(it) }
        }
        fun label(o: JSONObject) = o.getString("name") + "  " +
            (if (o.isNull("conclusion")) o.getString("status") else o.getString("conclusion"))
        bg({ items("$api/runs?per_page=30", "workflow_runs") }) { runs ->
            list("Runs", runs.map { "#${it.getInt("run_number")} ${label(it)}" }) { i ->
                bg({ items("$api/runs/${runs[i].getLong("id")}/jobs", "jobs") }) { jobs ->
                    list("Jobs (tap for log)", jobs.map { label(it) }) { j ->
                        bg({ http("$api/jobs/${jobs[j].getLong("id")}/logs", token) }) { view("Log", it) }
                    }
                }
            }
        }
    }

    // ---- syntax check: compiles only, never runs the file ----
    private fun syntax() = pick(false) { f ->
        val ext = f.extension.lowercase()
        if (ext != "py" && ext != "lua") showMessage("Unsupported", "Pick a .py or .lua file")
        else bg({
            val source = f.readText()
            runCatching {
                if (ext == "py") {
                    if (!Python.isStarted()) Python.start(AndroidPlatform(applicationContext))
                    Python.getInstance().builtins.callAttr("compile", source, f.name, "exec")
                } else JsePlatform.standardGlobals().load(source, f.name)
            }.fold({ "OK: no syntax errors" }, { it.message ?: it.toString() })
        }) { view(f.name, it) }
    }

    // ---- OCR (Tesseract inside the app; language files download once) ----
    private fun ocr() = pick(false) { f ->
        bg({
            val data = File(filesDir, "tessdata").apply { mkdirs() }
            for (lang in listOf("eng", "ben")) {
                val file = File(data, "$lang.traineddata")
                if (file.exists()) continue
                val tmp = File(data, "$lang.tmp")
                val url = "https://raw.githubusercontent.com/tesseract-ocr/tessdata_fast/main/$lang.traineddata"
                URL(url).openStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
                if (!tmp.renameTo(file)) error("Could not save $lang data")
            }
            val image = Glide.with(applicationContext).asBitmap().load(f).disallowHardwareConfig()
                .downsample(DownsampleStrategy.CENTER_INSIDE).submit(3000, 3000).get()
            val api = TessBaseAPI()
            try {
                if (!api.init(filesDir.path, "eng+ben")) error("OCR could not start")
                api.setImage(image.copy(Bitmap.Config.ARGB_8888, false))
                api.getUTF8Text().orEmpty()
            } finally {
                api.recycle()
            }
        }) { view("Text (long press to copy)", it) }
    }

    // ---- media ----
    private fun gif() = pick(false) { f ->
        val out = File(outDir, "${f.nameWithoutExtension}-${System.currentTimeMillis()}.gif")
        bg({
            val s = FFmpegKit.executeWithArguments(arrayOf("-y", "-t", "15", "-i", f.path, "-vf",
                "fps=12,scale=480:-1:flags=lanczos,split[a][b];[a]palettegen[p];[b][p]paletteuse", out.path))
            if (!ReturnCode.isSuccess(s.returnCode)) error(s.allLogsAsString.takeLast(800))
        }) { showMessage("GIF saved (first 15 s)", out.path) }
    }

    private fun image() = pick(false) { f ->
        form("Image", "New width (blank = same)", "JPEG quality 1-100 (blank = lossless PNG)") { v ->
            bg({
                var b: Bitmap = Glide.with(applicationContext).asBitmap().load(f)
                    .downsample(DownsampleStrategy.NONE).submit(Target.SIZE_ORIGINAL, Target.SIZE_ORIGINAL).get()
                val w = v[0].toIntOrNull()
                if (w != null && w in 1..10000) b = Bitmap.createScaledBitmap(b, w, maxOf(1, b.height * w / b.width), true)
                val q = v[1].toIntOrNull()?.coerceIn(1, 100)
                val out = File(outDir, "${f.nameWithoutExtension}-${System.currentTimeMillis()}.${if (q == null) "png" else "jpg"}")
                out.outputStream().use {
                    b.compress(if (q == null) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, q ?: 100, it)
                }
                "${out.path}\n${f.length() / 1024} KB -> ${out.length() / 1024} KB"
            }) { showMessage("Saved", it) }
        }
    }

    // ---- FTP server ----
    private fun ftp() {
        Ftp.server?.let { s ->
            dialog("FTP is running").setMessage(address()).setNegativeButton(android.R.string.ok, null)
                .setPositiveButton("Stop") { _, _ -> s.stop(); Ftp.server = null }.show()
            return
        }
        form("FTP server", "user", "password (6+ characters)") { v ->
            if (v[0].isEmpty() || v[1].length < 6) return@form showMessage("Weak login", "Set a user and a 6+ character password.")
            bg({
                val users = PropertiesUserManagerFactory().createUserManager()
                users.save(BaseUser().apply {
                    name = v[0]
                    password = v[1]
                    homeDirectory = sd.path
                    authorities = listOf(WritePermission())
                })
                val factory = FtpServerFactory()
                factory.setUserManager(users)
                factory.addListener("default", ListenerFactory().apply { setPort(2121) }.createListener())
                factory.setConnectionConfig(ConnectionConfigFactory().apply { setAnonymousLoginEnabled(false) }.createConnectionConfig())
                Ftp.server = factory.createServer().also { it.start() }
            }) { showMessage("FTP started", address()) }
        }
    }

    private fun address(): String {
        val ips = NetworkInterface.getNetworkInterfaces().asSequence().flatMap { it.inetAddresses.asSequence() }
            .filter { it is Inet4Address && it.isSiteLocalAddress }.map { "ftp://${it.hostAddress}:2121" }.toList()
        return ips.joinToString("\n").ifEmpty { "Connect to Wi-Fi first" } + "\nNot encrypted: use on your own network only."
    }
}
