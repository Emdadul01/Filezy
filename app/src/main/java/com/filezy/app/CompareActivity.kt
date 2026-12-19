package com.filezy.app

import android.os.Bundle
import android.text.format.Formatter
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import kotlin.concurrent.thread

/** Shows the differences between two folders and copies missing / newer files in either direction. */
class CompareActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_A = "a"
        const val EXTRA_B = "b"
    }

    private lateinit var folderA: File
    private lateinit var folderB: File
    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private lateinit var contents: CheckBox
    private lateinit var btnAB: Button
    private lateinit var btnBA: Button
    private lateinit var adapter: JunkAdapter
    private val cats = ArrayList<JunkCategory>()
    private var job: Job? = null
    private var scanning = false
    private var identical = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Appearance.apply(this, Prefs(this))
        setContentView(R.layout.activity_compare)
        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = getString(R.string.tool_compare)

        folderA = File(intent.getStringExtra(EXTRA_A) ?: "")
        folderB = File(intent.getStringExtra(EXTRA_B) ?: "")
        findViewById<TextView>(R.id.cmpNameA).text = folderA.name.ifEmpty { "/" }
        findViewById<TextView>(R.id.cmpPathA).text = folderA.absolutePath
        findViewById<TextView>(R.id.cmpNameB).text = folderB.name.ifEmpty { "/" }
        findViewById<TextView>(R.id.cmpPathB).text = folderB.absolutePath
        status = findViewById(R.id.cmpStatus)
        progress = findViewById(R.id.cmpProgress)
        contents = findViewById(R.id.cmpContents)
        btnAB = findViewById(R.id.cmpAtoB)
        btnBA = findViewById(R.id.cmpBtoA)

        cats.add(JunkCategory(FolderCompare.ONLY_A, getString(R.string.compare_only_a)))
        cats.add(JunkCategory(FolderCompare.ONLY_B, getString(R.string.compare_only_b)))
        cats.add(JunkCategory(FolderCompare.A_NEWER, getString(R.string.compare_a_newer)))
        cats.add(JunkCategory(FolderCompare.B_NEWER, getString(R.string.compare_b_newer)))
        cats.add(JunkCategory(FolderCompare.CONFLICT, getString(R.string.compare_conflict)))
        adapter = JunkAdapter(cats) { updateButtons() }
        findViewById<RecyclerView>(R.id.cmpList).adapter = adapter
        findViewById<androidx.swiperefreshlayout.widget.SwipeRefreshLayout>(R.id.cmpSwipe).setOnRefreshListener {
            findViewById<androidx.swiperefreshlayout.widget.SwipeRefreshLayout>(R.id.cmpSwipe).isRefreshing = false
            if (!scanning) startScan()
        }

        contents.setOnCheckedChangeListener { _, _ -> if (!scanning) startScan() }
        btnAB.setOnClickListener { confirmCopy(true) }
        btnBA.setOnClickListener { confirmCopy(false) }
        startScan()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_junk, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        R.id.action_rescan -> {
            if (!scanning) startScan()
            true
        }
        else -> super.onOptionsItemSelected(item)
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    override fun onDestroy() {
        job?.cancelled = true
        super.onDestroy()
    }

    private fun startScan() {
        scanning = true
        progress.visibility = View.VISIBLE
        btnAB.isEnabled = false
        btnBA.isEnabled = false
        cats.forEach { it.items.clear() }
        adapter.rebuild()
        val j = Job()
        job = j
        j.listener = { text, _ -> runOnUiThread { if (!j.cancelled) status.text = getString(R.string.compare_scanning, text) } }
        val byContent = contents.isChecked
        thread {
            val result = try {
                FolderCompare.compare(folderA, folderB, byContent, j)
            } catch (e: Throwable) {
                null
            }
            runOnUiThread {
                if (j.cancelled || isDestroyed) return@runOnUiThread
                scanning = false
                progress.visibility = View.GONE
                if (result != null) {
                    identical = result.identical
                    for (c in cats) {
                        c.items.clear()
                        c.items.addAll(result.groups[c.id])
                        c.expanded = false
                    }
                } else {
                    status.text = getString(R.string.failed)
                }
                adapter.rebuild()
                updateButtons()
            }
        }
    }

    private fun checkedFor(aToB: Boolean): List<JunkItem> {
        val ids = if (aToB) {
            setOf(FolderCompare.ONLY_A, FolderCompare.A_NEWER, FolderCompare.CONFLICT)
        } else {
            setOf(FolderCompare.ONLY_B, FolderCompare.B_NEWER, FolderCompare.CONFLICT)
        }
        return cats.filter { it.id in ids }.flatMap { c -> c.items.filter { it.checked } }
    }

    private fun updateButtons() {
        val diffs = cats.sumOf { it.items.size }
        status.text = if (diffs == 0 && !scanning) {
            getString(R.string.compare_identical)
        } else {
            getString(R.string.compare_summary, diffs, identical)
        }
        btnAB.isEnabled = !scanning && checkedFor(true).isNotEmpty()
        btnBA.isEnabled = !scanning && checkedFor(false).isNotEmpty()
    }

    private fun confirmCopy(aToB: Boolean) {
        val items = checkedFor(aToB)
        if (items.isEmpty()) return
        val from = if (aToB) "A" else "B"
        val to = if (aToB) "B" else "A"
        MaterialAlertDialogBuilder(this)
            .setMessage(getString(R.string.compare_confirm, items.size, from, to))
            .setPositiveButton(android.R.string.ok) { _, _ -> copy(items, aToB) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun copy(items: List<JunkItem>, aToB: Boolean) {
        val j = Job()
        val label = TextView(this).apply { maxLines = 1 }
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad / 2)
            addView(label)
            addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(if (aToB) R.string.compare_a_to_b else R.string.compare_b_to_a)
            .setView(box)
            .setCancelable(false)
            .setNegativeButton(R.string.cancel) { _, _ -> j.cancelled = true }
            .create()
        dialog.show()
        j.listener = { text, pct ->
            runOnUiThread {
                label.text = text
                if (pct >= 0) bar.progress = pct
            }
        }
        thread {
            var copied = 0
            var failed = 0
            val prog = FileOps.Progress()
            for (it in items) prog.total += it.size
            try {
                for (item in items) {
                    j.check()
                    val src = if (aToB) item.file else (item.other ?: continue)
                    val dst = if (aToB) (item.other ?: continue) else item.file
                    try {
                        dst.parentFile?.mkdirs()
                        FileOps.copy(src, dst, j, prog)
                        copied++
                    } catch (e: CancelledException) {
                        throw e
                    } catch (e: Exception) {
                        failed++
                    }
                }
            } catch (e: CancelledException) {
                // stopped by the user
            }
            val done = copied
            runOnUiThread {
                dialog.dismiss()
                if (isDestroyed) return@runOnUiThread
                Toast.makeText(this, getString(R.string.compare_copied, done), Toast.LENGTH_LONG).show()
                startScan()
            }
        }
    }
}
