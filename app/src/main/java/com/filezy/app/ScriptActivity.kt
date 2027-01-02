package com.filezy.app

import android.os.Bundle
import android.widget.*
import java.io.File
import kotlin.concurrent.thread

/** Runs a .sh file, shows live output and sends typed lines to it. Not a full terminal (no PTY). */
class ScriptActivity : PlainActivity() {
    private var process: Process? = null
    private var pid = ""
    private var root = false
    private val log = StringBuilder()
    @Volatile private var dirty = false
    private lateinit var out: TextView
    private lateinit var scroll: ScrollView

    private val render = object : Runnable {
        override fun run() {
            if (dirty) {
                dirty = false
                out.text = synchronized(log) { log.toString() }
                scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
            }
            out.postDelayed(this, 200)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val file = File(intent.getStringExtra("path") ?: return finish())
        root = intent.getBooleanExtra("root", false)
        title = (if (root) "# " else "$ ") + file.name
        out = TextView(this).apply {
            typeface = android.graphics.Typeface.MONOSPACE
            textSize = 12f
            setTextIsSelectable(true)
        }
        scroll = ScrollView(this).apply { addView(out) }
        val input = EditText(this).apply { hint = "Input, then Enter"; setSingleLine() }
        input.setOnEditorActionListener { _, _, _ ->
            val line = input.text.toString() + "\n"
            input.setText("")
            thread { runCatching { process?.outputStream?.apply { write(line.toByteArray()); flush() } } }
            true
        }
        val stop = Button(this).apply { text = "Stop"; setOnClickListener { kill() } }
        content.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 8, 24, 8)
            addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(input)
            addView(stop)
        })
        out.post(render)
        start(file)
    }

    private fun add(s: String) {
        synchronized(log) {
            log.append(s)
            if (log.length > 60000) log.delete(0, log.length - 60000)
        }
        dirty = true
    }

    private fun start(file: File) = thread {
        try {
            val cmd = "echo $$; cd ${RootShell.q(file.parent ?: "/")} && exec sh ${RootShell.q(file.path)}"
            val p = ProcessBuilder(if (root) "su" else "sh", "-c", cmd).redirectErrorStream(true).start()
            process = p
            val r = p.inputStream.bufferedReader()
            pid = r.readLine()?.trim().orEmpty()
            val buf = CharArray(4096)
            while (true) {
                val n = r.read(buf)
                if (n < 0) break
                add(String(buf, 0, n))
            }
            add("\n[finished, exit code ${p.waitFor()}]\n")
        } catch (e: Exception) {
            add("\n[error: ${e.message}]\n")
        }
    }

    private fun kill() {
        val id = pid.toIntOrNull() ?: return
        thread {
            runCatching { ProcessBuilder(if (root) "su" else "sh", "-c", "pkill -P $id; kill $id").start().waitFor() }
        }
    }

    override fun onDestroy() {
        if (process?.isAlive == true) kill()
        super.onDestroy()
    }
}
