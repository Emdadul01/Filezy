package com.filezy.app

import android.os.Bundle
import android.text.InputType
import android.util.LruCache
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import java.io.RandomAccessFile
import kotlin.concurrent.thread

/** Read-only viewer for very large text files: lines are indexed once and read from disk on demand. */
class LargeTextActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PATH = "path"
        private const val MAX_LINES = 6_000_000
        private const val MAX_LINE_BYTES = 4000
    }

    @Volatile
    private var offsets = LongArray(1 shl 16)

    @Volatile
    private var lineCount = 0

    @Volatile
    private var indexing = true

    private var fileLen = 0L
    private lateinit var file: File
    private lateinit var raf: RandomAccessFile
    private lateinit var list: RecyclerView
    private lateinit var status: TextView
    private lateinit var adapter: LineAdapter
    private val cache = LruCache<Int, String>(3000)

    private class VH(v: View) : RecyclerView.ViewHolder(v) {
        val no: TextView = v.findViewById(R.id.lineNo)
        val text: TextView = v.findViewById(R.id.lineText)
    }

    private inner class LineAdapter : RecyclerView.Adapter<VH>() {
        override fun getItemCount(): Int = lineCount

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_large_line, parent, false))

        override fun onBindViewHolder(holder: VH, position: Int) {
            holder.no.text = (position + 1).toString()
            holder.text.text = readLine(position)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_large)
        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        file = File(intent.getStringExtra(EXTRA_PATH) ?: "")
        title = file.name
        status = findViewById(R.id.largeStatus)
        list = findViewById(R.id.largeList)
        fileLen = file.length()
        try {
            raf = RandomAccessFile(file, "r")
        } catch (e: Exception) {
            Toast.makeText(this, R.string.failed, Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        adapter = LineAdapter()
        list.adapter = adapter
        status.text = getString(R.string.editor_large_note)
        buildIndex()
    }

    private fun buildIndex() {
        thread {
            val buf = ByteArray(1 shl 20)
            var pos = 0L
            var count = 1
            offsets[0] = 0L
            lineCount = 1
            var lastUi = 0L
            try {
                RandomAccessFile(file, "r").use { r ->
                    var stop = false
                    while (!stop) {
                        val n = r.read(buf)
                        if (n < 0) break
                        for (i in 0 until n) {
                            if (buf[i] == '\n'.code.toByte()) {
                                val next = pos + i + 1
                                if (next < fileLen) {
                                    if (count >= MAX_LINES) {
                                        stop = true
                                        break
                                    }
                                    if (count >= offsets.size) offsets = offsets.copyOf(offsets.size * 2)
                                    offsets[count++] = next
                                }
                            }
                        }
                        pos += n
                        lineCount = count
                        val now = System.currentTimeMillis()
                        if (now - lastUi > 200) {
                            lastUi = now
                            runOnUiThread {
                                adapter.notifyDataSetChanged()
                                status.text = getString(R.string.editor_indexing, lineCount)
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                // show what was indexed
            }
            indexing = false
            runOnUiThread {
                adapter.notifyDataSetChanged()
                status.text = getString(R.string.editor_large_note) + " - " + lineCount + " lines"
            }
        }
    }

    private fun readLine(i: Int): String {
        cache.get(i)?.let { return it }
        if (i < 0 || i >= lineCount) return ""
        val start = offsets[i]
        val end = if (i + 1 < lineCount) offsets[i + 1] else fileLen
        val len = (end - start).coerceIn(0L, MAX_LINE_BYTES.toLong()).toInt()
        val b = ByteArray(len)
        try {
            synchronized(raf) {
                raf.seek(start)
                raf.readFully(b)
            }
        } catch (e: Exception) {
            return ""
        }
        val s = String(b, Charsets.UTF_8).trimEnd('\n', '\r')
        cache.put(i, s)
        return s
    }

    private fun scrollToLine(line: Int) {
        (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(line.coerceIn(0, maxOf(0, lineCount - 1)), 0)
    }

    private fun lineOfOffset(pos: Long): Int {
        var lo = 0
        var hi = lineCount - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (offsets[mid] <= pos) lo = mid else hi = mid - 1
        }
        return lo
    }

    private fun firstVisibleLine(): Int = (list.layoutManager as LinearLayoutManager).findFirstVisibleItemPosition().coerceAtLeast(0)

    private fun askText(titleRes: Int, numeric: Boolean, onOk: (String) -> Unit) {
        val input = EditText(this).apply {
            inputType = if (numeric) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT
            setSingleLine()
        }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val box = FrameLayout(this).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(input, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(titleRes)
            .setView(box)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val t = input.text.toString()
                if (t.isNotEmpty()) onOk(t)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Streams through the file looking for [query] (case sensitive), starting after the first visible line. */
    private fun find(query: String) {
        val pattern = query.toByteArray(Charsets.UTF_8)
        val from = firstVisibleLine() + 1
        val startPos = if (from < lineCount) offsets[from] else 0L
        thread {
            val found = searchBytes(pattern, startPos) ?: searchBytes(pattern, 0L)
            runOnUiThread {
                if (found == null) {
                    Toast.makeText(this, R.string.editor_no_match, Toast.LENGTH_SHORT).show()
                } else {
                    scrollToLine(lineOfOffset(found))
                }
            }
        }
    }

    private fun searchBytes(pattern: ByteArray, startPos: Long): Long? {
        if (pattern.isEmpty()) return null
        val buf = ByteArray(1 shl 20)
        var pos = startPos
        try {
            RandomAccessFile(file, "r").use { r ->
                r.seek(pos)
                var carry = 0
                while (true) {
                    val n = r.read(buf, carry, buf.size - carry)
                    if (n < 0) break
                    val total = carry + n
                    var i = 0
                    while (i <= total - pattern.size) {
                        var j = 0
                        while (j < pattern.size && buf[i + j] == pattern[j]) j++
                        if (j == pattern.size) return pos - carry + i
                        i++
                    }
                    carry = minOf(pattern.size - 1, total)
                    System.arraycopy(buf, total - carry, buf, 0, carry)
                    pos += n
                }
            }
        } catch (e: Exception) {
            return null
        }
        return null
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_large, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_find -> askText(R.string.editor_find, false) { find(it) }
            R.id.action_goto -> askText(R.string.editor_goto, true) { s -> s.toIntOrNull()?.let { scrollToLine(it - 1) } }
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    override fun onDestroy() {
        if (isFinishing) intent.getStringExtra(EXTRA_PATH)?.let { RootFiles.discard(this, File(it)) }
        try {
            raf.close()
        } catch (e: Exception) {
            // ignore
        }
        super.onDestroy()
    }
}
