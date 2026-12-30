package com.filezy.app

import android.os.Bundle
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

/** Finds empty folders, 0-byte files, thumbnail caches, installed APKs and temp files, then cleans them. */
class JunkCleanerActivity : AppCompatActivity() {

    private lateinit var status: TextView
    private lateinit var totalText: TextView
    private lateinit var progress: ProgressBar
    private lateinit var cleanBtn: Button
    private lateinit var adapter: JunkAdapter
    private lateinit var vm: JunkViewModel
    private val cats get() = vm.cats
    private var cleanDialog: androidx.appcompat.app.AlertDialog? = null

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

        vm = androidx.lifecycle.ViewModelProvider(this)[JunkViewModel::class.java]
        val first = cats.isEmpty()
        if (first) {
            cats.add(JunkCategory(JunkScanner.EMPTY_DIRS, getString(R.string.junk_cat_empty_dirs)))
            cats.add(JunkCategory(JunkScanner.ZERO_FILES, getString(R.string.junk_cat_zero)))
            cats.add(JunkCategory(JunkScanner.THUMBS, getString(R.string.junk_cat_thumbs)))
            cats.add(JunkCategory(JunkScanner.APKS, getString(R.string.junk_cat_apks)))
            cats.add(JunkCategory(JunkScanner.TEMP, getString(R.string.junk_cat_temp)))
        }

        adapter = JunkAdapter(cats) { updateCleanButton() }
        findViewById<RecyclerView>(R.id.junkList).adapter = adapter
        findViewById<androidx.swiperefreshlayout.widget.SwipeRefreshLayout>(R.id.junkSwipe).setOnRefreshListener {
            findViewById<androidx.swiperefreshlayout.widget.SwipeRefreshLayout>(R.id.junkSwipe).isRefreshing = false
            if (!vm.cleaning) vm.scan()
        }
        cleanBtn.setOnClickListener { confirmClean() }
        vm.changed.observe(this) { render() }
        vm.progress.observe(this) { if (vm.scanning) status.text = getString(R.string.junk_scanning, it) }
        if (first) vm.scan()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_junk, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        R.id.action_rescan -> {
            if (!vm.cleaning) vm.scan()
            true
        }
        else -> super.onOptionsItemSelected(item)
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    override fun onDestroy() {
        cleanDialog?.dismiss()
        super.onDestroy()
    }

    private fun render() {
        progress.visibility = if (vm.scanning) View.VISIBLE else View.GONE
        adapter.rebuild()
        if (vm.scanning) {
            cleanBtn.isEnabled = false
            totalText.text = "…"
            status.text = getString(R.string.junk_scanning, vm.progress.value ?: "")
        } else {
            findViewById<RecyclerView>(R.id.junkList).scheduleLayoutAnimation()
            updateCleanButton()
            vm.error?.let { status.text = getString(R.string.junk_scan_failed, it) }
        }
        if (vm.cleaning) {
            if (cleanDialog == null) showCleaning()
        } else {
            cleanDialog?.dismiss()
            cleanDialog = null
        }
        vm.freed?.let {
            vm.freed = null
            Toast.makeText(this, getString(R.string.junk_freed, Formatter.formatShortFileSize(this, it)), Toast.LENGTH_LONG).show()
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
        cleanBtn.isEnabled = sel.isNotEmpty() && !vm.scanning && !vm.cleaning
    }

    private fun confirmClean() {
        val sel = selectedItems()
        if (sel.isEmpty()) return
        MaterialAlertDialogBuilder(this)
            .setMessage(getString(R.string.junk_confirm, sel.size))
            .setPositiveButton(android.R.string.ok) { _, _ -> vm.clean(sel) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showCleaning() {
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
        cleanDialog = dialog
    }
}
