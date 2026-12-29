package com.filezy.app

import android.os.Bundle
import android.os.Environment
import android.text.format.Formatter
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlin.concurrent.thread

/** Finds empty folders, 0-byte files, thumbnail caches, installed APKs and temp files, then cleans them. */
class JunkCleanerActivity : AppCompatActivity() {

    private lateinit var status: TextView
    private lateinit var totalText: TextView
    private lateinit var progress: ProgressBar
    private lateinit var cleanBtn: Button
    private lateinit var adapter: JunkAdapter
    private val cats = ArrayList<JunkCategory>()
    private var job: Job? = null
    private var scanning = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_junk)
        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbar))
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = getString(R.string.tool_junk)

        status = findViewById(R.id.junkStatus)
        totalText = findViewById(R.id.junkTotal)
        progress = findViewById(R.id.junkProgress)
        cleanBtn = findViewById(R.id.junkClean)

        cats.add(JunkCategory(JunkScanner.EMPTY_DIRS, getString(R.string.junk_cat_empty_dirs)))
        cats.add(JunkCategory(JunkScanner.ZERO_FILES, getString(R.string.junk_cat_zero)))
        cats.add(JunkCategory(JunkScanner.THUMBS, getString(R.string.junk_cat_thumbs)))
        cats.add(JunkCategory(JunkScanner.APKS, getString(R.string.junk_cat_apks)))
        cats.add(JunkCategory(JunkScanner.TEMP, getString(R.string.junk_cat_temp)))

        adapter = JunkAdapter(cats) { updateCleanButton() }
        findViewById<RecyclerView>(R.id.junkList).adapter = adapter
        findViewById<androidx.swiperefreshlayout.widget.SwipeRefreshLayout>(R.id.junkSwipe).setOnRefreshListener {
            findViewById<androidx.swiperefreshlayout.widget.SwipeRefreshLayout>(R.id.junkSwipe).isRefreshing = false
            if (!scanning) startScan()
        }
        cleanBtn.setOnClickListener { confirmClean() }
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
        cleanBtn.isEnabled = false
        totalText.text = "…"
        status.text = getString(R.string.junk_scanning, "")
        cats.forEach { it.items.clear() }
        adapter.rebuild()

        val j = Job()
        job = j
        j.listener = { text, _ -> runOnUiThread { if (!j.cancelled) status.text = getString(R.string.junk_scanning, text) } }
        val root = Environment.getExternalStorageDirectory()
        thread {
            val result = try {
                JunkScanner.scan(this, root, j)
            } catch (e: CancelledException) {
                null
            } catch (e: Exception) {
                null
            }
            runOnUiThread {
                if (j.cancelled || isDestroyed) return@runOnUiThread
                scanning = false
                progress.visibility = View.GONE
                if (result != null) {
                    for (c in cats) {
                        c.items.clear()
                        c.items.addAll(result[c.id].sortedByDescending { it.size })
                        c.expanded = false
                    }
                }
                adapter.rebuild()
                findViewById<RecyclerView>(R.id.junkList).scheduleLayoutAnimation()
                updateCleanButton()
            }
        }
    }

    private fun selectedItems(): List<JunkItem> = cats.flatMap { c -> c.items.filter { it.checked } }

    private fun updateCleanButton() {
        val sel = selectedItems()
        val total = cats.sumOf { c -> c.items.sumOf { it.size } }
        totalText.text = Formatter.formatShortFileSize(this, total)
        status.text = getString(
            if (cats.all { it.items.isEmpty() }) R.string.junk_none else R.string.junk_found_label
        )
        val selSize = sel.sumOf { it.size }
        cleanBtn.text = getString(R.string.junk_clean, Formatter.formatShortFileSize(this, selSize))
        cleanBtn.isEnabled = sel.isNotEmpty() && !scanning
    }

    private fun confirmClean() {
        val sel = selectedItems()
        if (sel.isEmpty()) return
        MaterialAlertDialogBuilder(this)
            .setMessage(getString(R.string.junk_confirm, sel.size))
            .setPositiveButton(android.R.string.ok) { _, _ -> clean(sel) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun clean(sel: List<JunkItem>) {
        val bar = ProgressBar(this).apply { isIndeterminate = true }
        val box = LinearLayout(this).apply {
            setPadding(48, 32, 48, 16)
            addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.junk_cleaning)
            .setView(box)
            .setCancelable(false)
            .create()
        dialog.show()
        thread {
            var freed = 0L
            val j = Job()
            for (item in sel) {
                if (FileOps.delete(item.file, j)) freed += item.size
            }
            runOnUiThread {
                dialog.dismiss()
                Toast.makeText(
                    this,
                    getString(R.string.junk_freed, Formatter.formatShortFileSize(this, freed)),
                    Toast.LENGTH_LONG
                ).show()
                startScan()
            }
        }
    }
}
