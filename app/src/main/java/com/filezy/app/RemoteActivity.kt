package com.filezy.app

import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.InputType
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.util.concurrent.Executors

fun downloadFile(name: String): File {
    val dir = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
    dir.mkdirs()
    var f = File(dir, name)
    var i = 1
    while (f.exists()) f = File(dir, "(${i++}) $name")
    return f
}

fun android.content.Context.uriName(uri: Uri): String =
    contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    } ?: "file"

class RemoteActivity : PlainActivity() {
    private val io = Executors.newSingleThreadExecutor()
    private var remote: Remote? = null
    private var dir = "/"
    private var items = listOf<RemoteItem>()
    private lateinit var list: ListView

    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) task { r -> contentResolver.openInputStream(uri)!!.use { r.put(it, path(uriName(uri))) } }
    }

    private fun path(name: String) = dir.trimEnd('/') + "/" + name

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "FTP / SFTP"
        val saved = getSharedPreferences("remote", MODE_PRIVATE)
        fun field(h: String, key: String, type: Int = InputType.TYPE_CLASS_TEXT) = EditText(this).apply {
            hint = h
            inputType = type
            setText(saved.getString(key, ""))
        }
        val host = field("Host / IP", "host", InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_CLASS_TEXT)
        val port = field("Port (empty = default)", "port", InputType.TYPE_CLASS_NUMBER)
        val user = field("Username", "user")
        val pass = field("Password", "none", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val sftp = CheckBox(this).apply { text = "SFTP (encrypted)"; isChecked = saved.getBoolean("sftp", true) }
        val connect = Button(this).apply { text = "Connect" }
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 20, 40, 20)
            listOf(host, port, user, pass, sftp, connect).forEach { addView(it) }
        }
        content.addView(form)
        connect.setOnClickListener {
            val h = host.text.toString().trim()
            val u = user.text.toString().trim()
            val pw = pass.text.toString()
            val secure = sftp.isChecked
            val p = port.text.toString().toIntOrNull() ?: if (secure) 22 else 21
            saved.edit().putString("host", h).putString("port", port.text.toString())
                .putString("user", u).putBoolean("sftp", secure).apply()
            connect.isEnabled = false
            task(done = { connect.isEnabled = true }) {
                val r = if (secure) SftpRemote(applicationContext, h, p, u, pw) else FtpRemote(h, p, u, pw)
                remote = r
                dir = r.home()
                runOnUiThread { showList() }
            }
        }
    }

    private fun showList() {
        content.removeAllViews()
        list = ListView(this)
        content.addView(list)
        list.setOnItemClickListener { _, _, i, _ ->
            if (i == 0) { dir = dir.substringBeforeLast('/').ifEmpty { "/" }; task {} }
            else {
                val item = items[i - 1]
                if (item.isDir) { dir = path(item.name); task {} }
                else ask("Download " + item.name + "?") { download(item.name) }
            }
        }
        list.setOnItemLongClickListener { _, _, i, _ ->
            if (i > 0) {
                val item = items[i - 1]
                ask("Delete " + item.name + " from server?") { task { it.delete(path(item.name), item.isDir) } }
            }
            true
        }
        invalidateOptionsMenu()
        task {}
    }

    private fun ask(message: String, yes: () -> Unit) {
        MaterialAlertDialogBuilder(this).setMessage(message)
            .setPositiveButton("Yes") { _, _ -> yes() }.setNegativeButton("Cancel", null).show()
    }

    private fun download(name: String) {
        val from = path(name)
        task { r ->
            val to = downloadFile(File(name).name)
            val part = File(to.path + ".part")
            try {
                part.outputStream().use { r.get(from, it) }
                part.renameTo(to)
            } finally {
                part.delete()
            }
            runOnUiThread { Toast.makeText(this, "Saved in Download: " + to.name, Toast.LENGTH_LONG).show() }
        }
    }

    /** Runs on the network thread, then reloads the folder. */
    private fun task(done: () -> Unit = {}, work: (Remote) -> Unit) {
        supportActionBar?.subtitle = "Working..."
        io.execute {
            var error: String? = null
            var fresh: List<RemoteItem>? = null
            try {
                val r = remote
                if (r == null) work(object : Remote by Unconnected {}) else {
                    work(r)
                    fresh = r.list(dir).filter { it.name != "." && it.name != ".." }
                        .sortedWith(compareBy({ !it.isDir }, { it.name.lowercase() }))
                }
            } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
            }
            runOnUiThread {
                done()
                supportActionBar?.subtitle = if (remote != null) dir else null
                error?.let { Toast.makeText(this, it, Toast.LENGTH_LONG).show() }
                fresh?.let { new ->
                    items = new
                    val rows = listOf("⬆ ..") + new.map { if (it.isDir) "📁 " + it.name else "📄 ${it.name}  (${it.size / 1024} KB)" }
                    list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, rows)
                }
            }
        }
    }

    override fun onCreateOptionsMenu(menu: android.view.Menu): Boolean {
        if (remote == null) return false
        menu.add("Upload file").setOnMenuItemClickListener { picker.launch(arrayOf("*/*")); true }
        menu.add("New folder").setOnMenuItemClickListener {
            val input = EditText(this)
            MaterialAlertDialogBuilder(this).setTitle("New folder").setView(input)
                .setPositiveButton("Create") { _, _ -> task { it.mkdir(path(input.text.toString().trim())) } }.show()
            true
        }
        return true
    }

    override fun onDestroy() {
        io.execute { remote?.close() }
        io.shutdown()
        super.onDestroy()
    }
}

/** Stand-in used only while connecting. */
private object Unconnected : Remote {
    override fun home() = "/"
    override fun list(dir: String) = emptyList<RemoteItem>()
    override fun get(path: String, to: java.io.OutputStream) {}
    override fun put(from: java.io.InputStream, path: String) {}
    override fun mkdir(path: String) {}
    override fun delete(path: String, isDir: Boolean) {}
    override fun close() {}
}
